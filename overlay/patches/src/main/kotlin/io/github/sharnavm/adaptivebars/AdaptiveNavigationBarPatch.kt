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
private const val BACKDROP = "Lapp/morphe/extension/shared/ui/glass/GlassBackdrop;"
private const val CANVAS = "Landroid/graphics/Canvas;"
private const val PLAYER = "Lapp/morphe/extension/youtube/shared/PlayerType;"
private const val HELPER = "Lio/github/sharnavm/adaptivebars/AdaptiveNavigationBar;"
private const val VIEW = "Landroid/view/View;"
private const val DRAWABLE = "Landroid/graphics/drawable/Drawable;"

@Suppress("unused")
val adaptiveNavigationBarPatch = patch(
    name = "Adaptive navigation bar blur (Android 12–13)",
    description = "Preserve live browse blur including thumbnail previews; fade to the themed opaque background when the main player opens. Requires Morphe's Navigation bar patch.",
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
        val blurRefs = blurBody.instructions.mapNotNull {
            (it as? ReferenceInstruction)?.reference as? MethodReference
        }
        val modernDraw = nav.methods.singleOrNull {
            it.name == "drawNavigationBarBlurSource" &&
                it.parameterTypes.map { p -> p.toString() } == listOf(VIEW, CANVAS) && it.returnType == "V"
        }
        // v2.4.0: the SDK 34 gate disabled all native blur on API 31–33.
        // v2.5.0: the SDK 31 gate, player-motion check and recording guard
        // allow blur there, but the new capture path filters video surfaces.
        val modern = blurBody.instructions.any { it is NarrowLiteralInstruction && it.narrowLiteral == 31 } &&
            blurRefs.any { it.definingClass == NAV && it.name == "isPlayerMovingOrCoveringBar" && it.returnType == "Z" } &&
            blurRefs.any { it.definingClass == BACKDROP && it.name == "isRecording" && it.returnType == "Z" }
        val legacy = modernDraw == null &&
            blurBody.instructions.any { it is NarrowLiteralInstruction && it.narrowLiteral == 34 }
        if (blurBody.registerCount < 2 ||
            blurBody.instructions.none {
                val ref = (it as? ReferenceInstruction)?.reference as? FieldReference
                ref != null && ref.definingClass == "Landroid/os/Build\$VERSION;" && ref.name == "SDK_INT"
            } ||
            (!modern && !legacy)) {
            throw PatchException("Unsupported Morphe navigation blur policy. Expected v2.4.0 or v2.5.0 hooks.")
        }
        if (modern) {
            val draw = modernDraw ?: throw PatchException("Missing Morphe v2.5.0 blur capture hook.")
            val body = draw.implementation ?: throw PatchException("Missing blur capture implementation.")
            val refs = body.instructions.mapNotNull {
                (it as? ReferenceInstruction)?.reference as? MethodReference
            }
            if (body.registerCount < 3 ||
                refs.none { it.definingClass == BACKDROP && it.name == "drawWithoutSurfaceViews" &&
                    it.parameterTypes.map { p -> p.toString() } == listOf(CANVAS, VIEW) && it.returnType == "V" } ||
                refs.none { it.definingClass == BACKDROP && it.name == "isRecording" && it.returnType == "Z" } ||
                refs.none { it.definingClass == VIEW && it.name == "draw" &&
                    it.parameterTypes.map { p -> p.toString() } == listOf(CANVAS) && it.returnType == "V" }) {
                throw PatchException("Morphe's surface-filtered capture path changed. Review before proceeding.")
            }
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

        // Only override the translucent style on SDK 31–33. With v2.5.0,
        // intersect our policy with Morphe's original gate: a positive adaptive
        // result must not bypass its motion / nested backdrop recording checks.
        // With v2.4.0, a positive result must bypass the original SDK 34 gate.
        blur.addInstructionsWithLabels(
            0,
            """
                invoke-static {}, $HELPER->usesAdaptivePolicy()Z
                move-result v0
                if-eqz v0, :upstream
                invoke-static/range {p0 .. p0}, $HELPER->allowLegacyBlur(Z)Z
                move-result v0
                ${if (modern) "if-nez v0, :upstream" else ""}
                return v0
            """,
            ExternalLabel("upstream", 0),
        )
        if (modern) {
            // Preserve v1.0.2's live View.draw capture while safely browsing,
            // rather than switching our capsule to the copied/surface-filtered
            // renderer. Keep the upstream nested-recording guard. The helper
            // rechecks the adaptive gate at the actual capture, so a late state
            // change cannot cause an unguarded draw. All other styles / APIs
            // continue through the untouched official capture method.
            modernDraw!!.addInstructionsWithLabels(
                0,
                """
                    invoke-static {}, $HELPER->usesAdaptivePolicy()Z
                    move-result v0
                    if-eqz v0, :upstream
                    invoke-static {}, $BACKDROP->isRecording()Z
                    move-result v0
                    if-nez v0, :skip
                    invoke-static/range {p0 .. p1}, $HELPER->drawBrowseBlurSource($VIEW$CANVAS)V
                    :skip
                    return-void
                """,
                ExternalLabel("upstream", 0),
            )
        }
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
