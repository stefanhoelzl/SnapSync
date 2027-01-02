package app.snapsync.buildlogic

import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.LineNumberNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.VarInsnNode

/**
 * The call that ends an exhaustive `when` no branch matched: `throwNoWhenBranchMatchedException(subject)`, which
 * Kotlin 2.5 writes in place of `new NoWhenBranchMatchedException`. Only the compiler can write it: the function is
 * internal to the stdlib.
 */
internal fun AbstractInsnNode.isNoWhenBranchCall() =
    this is MethodInsnNode && opcode == Opcodes.INVOKESTATIC && name == "throwNoWhenBranchMatchedException" &&
        owner == "kotlin/internal/ThrowNoWhenBranchMatchedExceptionKt"

/**
 * The dead arm of an exhaustive `when` outside Compose's group calls (those are [ComposeGlue]'s): the block that hands
 * the subject to [isNoWhenBranchCall], which no value reaches, recognised in the BYTECODE.
 *
 * Kover filters the block Kotlin wrote before 2.5 and not yet this one (kotlinx-kover#845, the fix proposed as
 * intellij-coverage#68). Once it does, the gate prints no "dead when arm" any more, and this object goes
 * (`PENDING_CLEANUPS.md`).
 *
 * What a site holds is what Kover counts as missed there, measured on every dead arm of this repo (Kover 0.9.11, Kotlin
 * 2.5.0):
 *  - a conditional jump into the block (a sealed `when`'s last `is` arm) is one missed branch, on the jump's line;
 *  - a switch's default into it is no branch;
 *  - the block's instructions are missed only on the line of the jump or switch that leads to it, and only up to the
 *    next label: from there Kover counts by line, and the line ran.
 */
object DeadWhenArmGlue {

    private const val SHAPE = "dead when arm"

    /** Instructions and branches on a line. */
    private data class Count(val line: Int, val instructions: Int, val branches: Int)

    /** Every dead arm in [classFiles] (the module's compiled classes), as the misses Kover reports for it. */
    fun find(classFiles: Iterable<ByteArray>): List<CoverageZero.Glue> = classFiles.flatMap { bytes ->
        val cls = readClass(bytes)
        val key = cls.reportKey() ?: return@flatMap emptyList()
        cls.methods.flatMap { method ->
            val site = "${cls.name.replace('/', '.')}.${method.name}"
            val code = method.instructions.toArray()
            val real = code.indices.filter { code[it].opcode >= 0 }
            real.indices.filter { code[real[it]].isNoWhenBranchCall() }.flatMap { call ->
                deadArm(code, real, call).map {
                    CoverageZero.Glue(key, it.line, it.instructions, it.branches, site, SHAPE)
                }
            }
        }
    }

    /** What the dead arm ending in the call at real instruction [call] misses; nothing when it is not this shape. */
    private fun deadArm(code: Array<AbstractInsnNode>, real: List<Int>, call: Int): List<Count> {
        val before = real.take(call).map { code[it] }
        val boxed = endsIn(before, NULLABLE_BOX)
        val start = when {
            boxed -> call - NULLABLE_BOX.size
            endsIn(before, BOOLEAN_BOX) -> call - BOOLEAN_BOX.size
            else -> subjectStart(before)
        }
        val line = lineAt(code, real[start])
        val arms = armsInto(code, real, start)
        if (line == null || arms.isNullOrEmpty()) return emptyList()
        val jumps = arms.filter { code[it] is JumpInsnNode }.mapNotNull { lineAt(code, it) }.map { Count(it, 0, 1) }
        val onTheLine = if (arms.any { lineAt(code, it) == line }) {
            // A nullable value class is boxed by a null check, whose join is the next label Kover counts from.
            Count(line, if (boxed) NULLABLE_BOX.size else upToLabel(code, real[start]), 0)
        } else {
            null
        }
        val boxing = Count(line, 0, 2).takeIf { boxed }
        return jumps + listOfNotNull(onTheLine, boxing)
    }

    /** Where the subject's load starts in [before], the real instructions up to the call: the load, and its boxing. */
    private fun subjectStart(before: List<AbstractInsnNode>): Int {
        val boxing = before.takeLastWhile { it.boxesSubject() }.size
        val load = before.size - boxing - 1
        return if (before.getOrNull(load)?.isLoad() == true) load else before.size
    }

    private fun upToLabel(code: Array<AbstractInsnNode>, start: Int): Int =
        code.drop(start).takeWhile { it !is LabelNode && it !is LineNumberNode }.count { it.opcode >= 0 }

    private fun AbstractInsnNode.isLoad() = this is VarInsnNode && opcode in Opcodes.ILOAD..Opcodes.ALOAD

    private fun AbstractInsnNode.boxesSubject() = opcode == Opcodes.CHECKCAST || isBoxing()

    /** A primitive's box (the JDK's, or the coroutine runtime's) or a value class's. */
    private fun AbstractInsnNode.isBoxing() = this is MethodInsnNode && opcode == Opcodes.INVOKESTATIC &&
        (
            name == "box-impl" || owner == "kotlin/coroutines/jvm/internal/Boxing" ||
                (name == "valueOf" && owner.startsWith("java/lang/"))
            )

    /** A nullable value class's load and box, one test per real instruction. */
    private val NULLABLE_BOX: List<(AbstractInsnNode) -> Boolean> = listOf(
        { it.isLoad() },
        { it.opcode == Opcodes.DUP },
        { it.opcode == Opcodes.IFNULL },
        { it.isBoxing() },
        { it.opcode == Opcodes.GOTO },
        { it.opcode == Opcodes.POP },
        { it.opcode == Opcodes.ACONST_NULL },
    )

    /** A computed boolean's load and box: `if (subject) 1 else 0`, boxed. Kover leaves its jump out. */
    private val BOOLEAN_BOX: List<(AbstractInsnNode) -> Boolean> = listOf(
        { it.isLoad() },
        { it.opcode == Opcodes.IFEQ },
        { it.opcode == Opcodes.ICONST_1 },
        { it.opcode == Opcodes.GOTO },
        { it.opcode == Opcodes.ICONST_0 },
        { it.isBoxing() },
    )

    private fun endsIn(before: List<AbstractInsnNode>, shape: List<(AbstractInsnNode) -> Boolean>): Boolean =
        before.size >= shape.size && before.takeLast(shape.size).zip(shape).all { (insn, matches) -> matches(insn) }
}
