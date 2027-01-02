package app.snapsync.buildlogic

import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.TypeInsnNode

/**
 * A throw of `InvalidProgramState`, the one thing a person writes that [CoverageZero] excuses (its KDoc says why no
 * input reaches it), recognised in the BYTECODE together with the one conditional arm that alone leads into it.
 */
object InvalidProgramStateGlue {

    private const val INVALID_PROGRAM_STATE = "app/snapsync/domain/program/InvalidProgramState"

    /**
     * The throw, one test per real instruction:
     * `new InvalidProgramState; dup; ldc "<because>"; invokespecial <init>(String); athrow`.
     */
    private val THROW: List<(AbstractInsnNode) -> Boolean> = listOf(
        { it is TypeInsnNode && it.opcode == Opcodes.NEW && it.desc == INVALID_PROGRAM_STATE },
        { it.opcode == Opcodes.DUP },
        { it is LdcInsnNode && it.cst is String },
        {
            it is MethodInsnNode && it.opcode == Opcodes.INVOKESPECIAL && it.owner == INVALID_PROGRAM_STATE &&
                it.name == "<init>" && it.desc == "(Ljava/lang/String;)V"
        },
        { it.opcode == Opcodes.ATHROW },
    )

    /**
     * Every throw of `InvalidProgramState` in [classFiles] (the module's compiled classes): its block's instructions on
     * each line they are attributed to, and — where exactly one conditional arm (a jump's, or a switch case's) leads
     * into the block — that arm's one branch, on its jump's line. A block entered by plain fall-through or a `goto` is
     * not this shape and excuses nothing: something else runs on the way in. A block several arms lead into excuses its
     * instructions only: which arm is the impossible one is not the bytecode's to say.
     */
    fun find(classFiles: Iterable<ByteArray>): List<CoverageZero.Glue> = classFiles.flatMap { bytes ->
        val cls = readClass(bytes)
        val key = cls.reportKey() ?: return@flatMap emptyList()
        cls.methods.flatMap { method ->
            val site = "${cls.name.replace('/', '.')}.${method.name}"
            throwsIn(method.instructions.toArray()).flatMap { t ->
                t.lines.map { (line, instructions) ->
                    CoverageZero.Glue(key, line, instructions, 0, site, "invalid program state")
                } + listOfNotNull(
                    t.armLine?.let { CoverageZero.Glue(key, it, 0, 1, site, "invalid program state's arm") },
                )
            }
        }
    }

    /**
     * One recognised throw: its block's instructions by the line each is attributed to — an elvis broken before its
     * `?:` puts the `pop` on the line above the throw — and the line of the one arm into it, when there is one.
     */
    private class Throw(val lines: Map<Int, Int>, val armLine: Int?)

    private fun throwsIn(code: Array<AbstractInsnNode>): List<Throw> {
        val real = code.indices.filter { code[it].opcode >= 0 }
        return real.indices.mapNotNull { at ->
            if (!isThrow(real.drop(at).take(THROW.size).map { code[it] })) return@mapNotNull null
            val popped = at > 0 && code[real[at - 1]].opcode == Opcodes.POP
            val start = if (popped) at - 1 else at
            val hop = (start - 1).takeIf { it >= 0 && onlyHopsInto(code, real, start) }
            val arms = armsInto(code, real, hop ?: start) ?: return@mapNotNull null
            val block = linesOf(code, hop?.let { listOf(real[it]) } ?: real.subList(start, at + THROW.size))
                ?: return@mapNotNull null
            Throw(block.groupingBy { it }.eachCount(), arms.singleOrNull()?.let { lineAt(code, it) })
        }
    }

    /** The line of each of [block]'s instructions, or null when one has none. */
    private fun linesOf(code: Array<AbstractInsnNode>, block: List<Int>): List<Int>? =
        block.mapNotNull { lineAt(code, it) }.takeIf { it.size == block.size }

    /**
     * Whether the block at real instruction [start] is entered only by the `goto` just before it, a jump to the next
     * instruction. Kotlin 2.5 writes one after the test an inlined `isEmpty()` ends in. Kover then counts the throw
     * with its line, which ran, and only the `goto` as missed: so the `goto` is the block.
     */
    private fun onlyHopsInto(code: Array<AbstractInsnNode>, real: List<Int>, start: Int): Boolean {
        val hop = code[real[start - 1]]
        if (hop.opcode != Opcodes.GOTO) return false
        val labels = (real[start - 1] until real[start]).map { code[it] }.toSet()
        return code.filter { insn -> insn.jumpTargets().any { it in labels } } == listOf(hop)
    }

    private fun isThrow(shape: List<AbstractInsnNode>): Boolean =
        shape.size == THROW.size && shape.zip(THROW).all { (insn, matches) -> matches(insn) }
}
