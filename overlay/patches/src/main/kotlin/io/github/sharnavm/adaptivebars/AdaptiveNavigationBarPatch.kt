package io.github.sharnavm.adaptivebars

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.FieldReference

private const val NAV = "Lapp/morphe/extension/youtube/patches/NavigationBarPatch;"
private const val GLASS = "Lapp/morphe/extension/youtube/patches/YouTubeGlassNavigationBar;"
private const val CAPSULE = "Lapp/morphe/extension/shared/ui/glass/GlassCapsuleDrawable;"
private const val CANVAS = "Landroid/graphics/Canvas;"
private const val PLAYER = "Lapp/morphe/extension/youtube/shared/PlayerType;"
private const val HELPER = "Lio/github/sharnavm/adaptivebars/AdaptiveNavigationBar;"
private const val VIEW = "Landroid/view/View;"
private const val DRAWABLE = "Landroid/graphics/drawable/Drawable;"

@Suppress("unused")
val adaptiveNavigationBarPatch = patch(
    name = "Adaptive navigation bar blur (Android 12–13)",
    description = "Experimental: restore browse blur including thumbnail previews; fade to the themed opaque background when the main player opens. Requires Morphe's Navigation bar patch.",
    default = false,
) {
    compatibleWith(Compatibility(name = "YouTube", packageName = "com.google.android.youtube"))
    extendWith("extensions/extension.mpe")

    // A separate bundle cannot directly depend on a patch object defined in the
    // official bundle. Finalize after all selected patches' execute blocks instead.
    finalize {
        val nav = mutableClassDefBy(NAV)
        val glass = mutableClassDefBy(GLASS)
        val player = mutableClassDefBy(PLAYER)
        val capsule = mutableClassDefBy(CAPSULE)
        val blur = nav.methods.singleOrNull {
            it.name == "useNavigationBarBlur" &&
                it.parameterTypes.map { p -> p.toString() } == listOf("Z") && it.returnType == "Z"
        } ?: throw PatchException("Unsupported Morphe blur hook.")
        val included = nav.methods.singleOrNull {
            it.name == "isPatchIncluded" && it.parameterTypes.isEmpty() && it.returnType == "Z"
        } ?: throw PatchException("Missing Morphe Navigation bar patch marker.")
        if (included.implementation?.instructions?.none {
                it is NarrowLiteralInstruction && it.opcode == Opcode.CONST_4 && it.narrowLiteral == 1
            } != false) {
            throw PatchException("Enable Morphe's official Navigation bar patch first.")
        }
        val container = nav.methods.singleOrNull {
            it.name == "hideNavigationBar" && it.parameterTypes.map { p -> p.toString() } == listOf(VIEW)
                && it.returnType == "V"
        } ?: throw PatchException("Unsupported bottom bar container hook.")
        val glassContainer = nav.methods.singleOrNull {
            it.name == "setNavigationBarGlass" && it.parameterTypes.map { p -> p.toString() } == listOf(VIEW)
                && it.returnType == "V"
        } ?: throw PatchException("Unsupported glass container hook.")
        val pivot = nav.methods.singleOrNull {
            it.name == "getNavigationBarBottomPadding" &&
                it.parameterTypes.map { p -> p.toString() } == listOf(VIEW, "I") && it.returnType == "I"
        } ?: throw PatchException("Unsupported pivot bar hook.")
        val state = player.methods.singleOrNull {
            it.name == "setFromString" && it.parameterTypes.map { p -> p.toString() } == listOf("Ljava/lang/String;")
                && it.returnType == "V"
        } ?: throw PatchException("Unsupported player state hook.")

        val blurBody = blur.implementation ?: throw PatchException("No blur implementation.")
        if (blurBody.registerCount < 2 ||
            blurBody.instructions.none {
                val ref = (it as? ReferenceInstruction)?.reference as? FieldReference
                ref != null && ref.definingClass == "Landroid/os/Build\$VERSION;" && ref.name == "SDK_INT"
            } ||
            blurBody.instructions.none { it is NarrowLiteralInstruction && it.narrowLiteral == 34 }) {
            throw PatchException("Morphe's legacy Android blur guard has changed. Review before proceeding.")
        }

        // Register only navigation capsules, leaving the original native drawable
        // and Morphe's own opaque / null drawable filtering intact.
        // Match the actual capsule-background call, not an obfuscated YouTube class.
        val glassCalls = glass.methods.flatMap { method ->
            method.implementation?.instructions?.mapIndexedNotNull { index, insn ->
                val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference
                if (ref == null || ref.name != "setAppBackground" ||
                    ref.definingClass != CAPSULE ||
                    ref.parameterTypes.map { it.toString() } != listOf(DRAWABLE) ||
                    ref.returnType != "V") null
                else {
                    val target = "${ref.definingClass}->${ref.name}($DRAWABLE)V"
                    // Capture the original invoke exactly (registers and range form).
                    val (registration, originalCall) = when {
                        insn is FiveRegisterInstruction && insn.opcode == Opcode.INVOKE_VIRTUAL &&
                            insn.registerCount == 2 -> {
                            val args = "{v${insn.registerC}, v${insn.registerD}}"
                            "invoke-static $args, $HELPER->registerGlassBackground(Ljava/lang/Object;$DRAWABLE)V" to
                                "invoke-virtual $args, $target"
                        }
                        insn is RegisterRangeInstruction && insn.opcode == Opcode.INVOKE_VIRTUAL_RANGE &&
                            insn.registerCount == 2 -> {
                            val last = insn.startRegister + 1
                            val args = "{v${insn.startRegister} .. v$last}"
                            "invoke-static/range $args, $HELPER->registerGlassBackground(Ljava/lang/Object;$DRAWABLE)V" to
                                "invoke-virtual/range $args, $target"
                        }
                        else -> throw PatchException("Unexpected glass background invocation.")
                    }
                    Triple(method, index, registration to originalCall)
                }
            } ?: emptyList()
        }
        if (glassCalls.isEmpty()) throw PatchException("Glass background hook missing; update custom patch.")

        // Insert after the fill and sheen but before the indicator and rim. The
        // shared drawable is also used by the miniplayer: the runtime hook only
        // draws on instances registered by YouTubeGlassNavigationBar.
        val capsuleDraw = capsule.methods.singleOrNull {
            it.name == "draw" && it.parameterTypes.map { p -> p.toString() } == listOf(CANVAS)
                && it.returnType == "V"
        } ?: throw PatchException("Unsupported glass draw method.")
        if (capsule.fields.none { it.name == "capsulePath" && it.type == "Landroid/graphics/Path;" } ||
            capsule.fields.none { it.name == "view" && it.type == VIEW }) {
            throw PatchException("Unsupported glass capsule shape.")
        }
        val drawBody = capsuleDraw.implementation ?: throw PatchException("Missing glass draw implementation.")
        val indicatorCalls = drawBody.instructions.mapIndexedNotNull { index, insn ->
            val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference
            if (ref?.definingClass == CAPSULE && ref.name == "drawIndicator" &&
                ref.parameterTypes.map { it.toString() } == listOf(CANVAS) && ref.returnType == "V") index
            else null
        }
        val indicatorIndex = indicatorCalls.singleOrNull()
            ?: throw PatchException("Unexpected glass indicator rendering; review drawing order.")
        val indicator = drawBody.instructions[indicatorIndex]
        val indicatorTarget = "$CAPSULE->drawIndicator($CANVAS)V"
        val (fallbackCall, originalIndicatorCall) = when {
            indicator is FiveRegisterInstruction && indicator.registerCount == 2 &&
                indicator.opcode in listOf(Opcode.INVOKE_DIRECT, Opcode.INVOKE_VIRTUAL) -> {
                val invoke = if (indicator.opcode == Opcode.INVOKE_DIRECT) "invoke-direct" else "invoke-virtual"
                val args = "{v${indicator.registerC}, v${indicator.registerD}}"
                "invoke-static $args, $HELPER->drawGlassFallback(Ljava/lang/Object;$CANVAS)V" to
                    "$invoke $args, $indicatorTarget"
            }
            indicator is RegisterRangeInstruction && indicator.registerCount == 2 &&
                indicator.opcode in listOf(Opcode.INVOKE_DIRECT_RANGE, Opcode.INVOKE_VIRTUAL_RANGE) -> {
                val invoke = if (indicator.opcode == Opcode.INVOKE_DIRECT_RANGE) "invoke-direct/range" else "invoke-virtual/range"
                val args = "{v${indicator.startRegister} .. v${indicator.startRegister + 1}}"
                "invoke-static/range $args, $HELPER->drawGlassFallback(Ljava/lang/Object;$CANVAS)V" to
                    "$invoke $args, $indicatorTarget"
            }
            else -> throw PatchException("Unexpected glass indicator invocation.")
        }
        capsuleDraw.replaceInstruction(
            indicatorIndex,
            fallbackCall,
        )
        capsuleDraw.addInstructions(indicatorIndex + 1, originalIndicatorCall)

        // Only bypass the upstream policy on SDK 31–33. For all other versions,
        // jump into precisely the original method, preserving Morphe behavior.
        blur.addInstructionsWithLabels(
            0,
            """
                invoke-static {}, $HELPER->handlesRuntime()Z
                move-result v0
                if-eqz v0, :upstream
                invoke-static/range {p0 .. p0}, $HELPER->allowLegacyBlur(Z)Z
                move-result v0
                return v0
            """,
            ExternalLabel("upstream", 0),
        )
        container.addInstructions(0, "invoke-static/range {p0 .. p0}, $HELPER->registerContainer($VIEW)V")
        glassContainer.addInstructions(0, "invoke-static/range {p0 .. p0}, $HELPER->registerContainer($VIEW)V")
        pivot.addInstructions(0, "invoke-static/range {p0 .. p0}, $HELPER->registerPivot($VIEW)V")
        state.addInstructions(0, "invoke-static/range {p0 .. p0}, $HELPER->playerChanging(Ljava/lang/String;)V")
        glassCalls.groupBy { it.first }.forEach { (method, calls) ->
            calls.sortedByDescending { it.second }.forEach { (_, index, call) ->
                val (registration, originalCall) = call
                // Preserve labels and original argument registers.
                method.replaceInstruction(index, registration)
                method.addInstructions(index + 1, originalCall)
            }
        }
    }
}
