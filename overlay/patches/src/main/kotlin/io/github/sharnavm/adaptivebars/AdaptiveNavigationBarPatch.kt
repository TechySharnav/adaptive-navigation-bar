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
private const val PLAYER = "Lapp/morphe/extension/youtube/shared/PlayerType;"
private const val HELPER = "Lio/github/sharnavm/adaptivebars/AdaptiveNavigationBar;"
private const val VIEW = "Landroid/view/View;"
private const val DRAWABLE = "Landroid/graphics/drawable/Drawable;"

@Suppress("unused")
val adaptiveNavigationBarPatch = patch(
    name = "Adaptive navigation bar blur (Android 12–13)",
    description = "Experimental: restore blur only with no active video surface; fade to an opaque background when video opens. Requires Morphe's Navigation bar patch.",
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

        // Match the actual capsule-background call, not an obfuscated YouTube class.
        val glassCalls = glass.methods.flatMap { method ->
            method.implementation?.instructions?.mapIndexedNotNull { index, insn ->
                val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference
                if (ref == null || ref.name != "setAppBackground" ||
                    !ref.definingClass.endsWith("/GlassCapsuleDrawable;") ||
                    ref.parameterTypes.map { it.toString() } != listOf(DRAWABLE) ||
                    ref.returnType != "V") null
                else {
                    val target = "${ref.definingClass}->${ref.name}($DRAWABLE)V"
                    // Capture the original invoke exactly (registers and range form).
                    val (arg, originalCall) = when {
                        insn is FiveRegisterInstruction && insn.opcode == Opcode.INVOKE_VIRTUAL &&
                            insn.registerCount == 2 -> {
                            insn.registerD to "invoke-virtual {v${insn.registerC}, v${insn.registerD}}, $target"
                        }
                        insn is RegisterRangeInstruction && insn.opcode == Opcode.INVOKE_VIRTUAL_RANGE &&
                            insn.registerCount == 2 -> {
                            val last = insn.startRegister + 1
                            last to "invoke-virtual/range {v${insn.startRegister} .. v$last}, $target"
                        }
                        else -> throw PatchException("Unexpected glass background invocation.")
                    }
                    if (arg > 255) throw PatchException("Unsupported glass argument register.")
                    Triple(method, index, arg to originalCall)
                }
            } ?: emptyList()
        }
        if (glassCalls.isEmpty()) throw PatchException("Glass background hook missing; update custom patch.")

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
        pivot.addInstructions(0, "invoke-static/range {p0 .. p0}, $HELPER->registerPivot($VIEW)V")
        state.addInstructions(0, "invoke-static/range {p0 .. p0}, $HELPER->playerChanging(Ljava/lang/String;)V")
        glassCalls.groupBy { it.first }.forEach { (method, calls) ->
            calls.sortedByDescending { it.second }.forEach { (_, index, call) ->
                val (arg, originalCall) = call
                // Replace the original invocation in place to preserve its labels.
                // Adding before it would allow an existing branch to skip the wrapper.
                method.replaceInstruction(
                    index,
                    "invoke-static/range {v$arg .. v$arg}, $HELPER->wrapGlassBackground($DRAWABLE)$DRAWABLE",
                )
                method.addInstructions(
                    index + 1,
                    """
                        move-result-object v$arg
                        $originalCall
                    """,
                )
            }
        }
    }
}
