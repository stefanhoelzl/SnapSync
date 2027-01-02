package app.snapsync.buildlogic

import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.LineNumberNode
import org.objectweb.asm.tree.LookupSwitchInsnNode
import org.objectweb.asm.tree.TableSwitchInsnNode

/*
 * The bytecode reading the zero coverage gate's glue recognisers ([ComposeGlue], [SerializationGlue],
 * [InvalidProgramStateGlue], [DeadWhenArmGlue]) and [TailCallTrace] share: a class file as a tree, the report key of
 * its source, and the jumps and lines of its code.
 */

/** [bytes] (one compiled class) read as a tree, without the stack map frames no glue reader looks at. */
internal fun readClass(bytes: ByteArray): ClassNode =
    ClassNode().also { ClassReader(bytes).accept(it, ClassReader.SKIP_FRAMES) }

/** The class's source file keyed as Kover's report names it, `<package path>/<file name>`; null when it names none. */
internal fun ClassNode.reportKey(): String? = sourceFile?.let { file ->
    val pkg = name.substringBeforeLast('/', "")
    if (pkg.isEmpty()) file else "$pkg/$file"
}

/** The labels this instruction can jump to: a jump's target, a switch's cases and default; none for anything else. */
internal fun AbstractInsnNode.jumpTargets(): List<LabelNode> = when (this) {
    is JumpInsnNode -> listOf(label)
    is TableSwitchInsnNode -> labels + dflt
    is LookupSwitchInsnNode -> labels + dflt
    else -> emptyList()
}

/** The source line of [code]'s instruction at [index]: the last line number at or before it, or null. */
internal fun lineAt(code: Array<AbstractInsnNode>, index: Int): Int? =
    code.take(index + 1).filterIsInstance<LineNumberNode>().lastOrNull()?.line

/** The opcodes after which control never falls through to the next instruction. */
private val ENDS_FLOW = setOf(
    Opcodes.GOTO, Opcodes.ATHROW, Opcodes.RETURN, Opcodes.ARETURN, Opcodes.IRETURN, Opcodes.LRETURN,
    Opcodes.FRETURN, Opcodes.DRETURN, Opcodes.TABLESWITCH, Opcodes.LOOKUPSWITCH,
)

/**
 * The indices of the conditional arms leading into the block that opens at real instruction [start] — a
 * conditional jump falling through into it or jumping to it, a switch case naming it — or null when it is also
 * entered by plain fall-through or a `goto`.
 */
internal fun armsInto(code: Array<AbstractInsnNode>, real: List<Int>, start: Int): List<Int>? {
    val before = real.getOrNull(start - 1)
    val labels = ((before?.plus(1) ?: 0) until real[start]).map { code[it] }.filterIsInstance<LabelNode>().toSet()
    val fallingIn = if (before == null) emptyList() else fallThroughArm(code, before)
    val jumpingIn = jumpArms(code, labels)
    return if (fallingIn == null || jumpingIn == null) null else fallingIn + jumpingIn
}

/**
 * What falls through from the real instruction at [before] into the block after it: its arm when it is a
 * conditional jump, nothing when it ends the flow, and null — plain fall-through — for anything else.
 */
private fun fallThroughArm(code: Array<AbstractInsnNode>, before: Int): List<Int>? {
    val node = code[before]
    return when {
        node is JumpInsnNode && node.opcode != Opcodes.GOTO -> listOf(before)
        node.opcode in ENDS_FLOW -> emptyList()
        else -> null
    }
}

/**
 * The indices of the jumps and switches into [labels], one per target naming them, or null when a `goto` is
 * among them.
 */
private fun jumpArms(code: Array<AbstractInsnNode>, labels: Set<LabelNode>): List<Int>? {
    val into = code.indices
        .associateWith { index -> code[index].jumpTargets().count { it in labels } }
        .filterValues { it > 0 }
    return into.takeUnless { arms -> arms.keys.any { code[it].opcode == Opcodes.GOTO } }
        ?.flatMap { (index, count) -> List(count) { index } }
}
