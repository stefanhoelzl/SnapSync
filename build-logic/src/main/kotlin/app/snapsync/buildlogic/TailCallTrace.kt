package app.snapsync.buildlogic

import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.TypeInsnNode

/**
 * What Kotlin 2.5 writes at every tail call of a suspend function for a debugger's async stack trace, recognised in the
 * BYTECODE: the class, method, file and line, and every local in an array, handed to the stdlib's `wrapContinuation`,
 * which answers the continuation it was given. Up to seventy instructions a call that nobody wrote, so the integration
 * measurement leaves them out ([GeneratedCode]). Reachable code: the zero gate still holds the unit tests to all of it.
 */
object TailCallTrace {

    private const val HELPER = "kotlin/coroutines/jvm/internal/TailCallAsyncStackTraceEntryKt"

    /** The instructions that open it: three names, the line, the count of locals, the array. */
    private const val OPENING = 6
    private const val NAMES = 3

    /** Every trace in [classFiles] (the module's compiled classes), by the line it is attributed to. */
    fun generated(classFiles: Iterable<ByteArray>): List<CoverageZero.Glue> = classFiles.flatMap { bytes ->
        val cls = readClass(bytes)
        val key = cls.reportKey() ?: return@flatMap emptyList()
        cls.methods.flatMap { method ->
            val site = "${cls.name.replace('/', '.')}.${method.name}"
            val code = method.instructions.toArray()
            val real = code.indices.filter { code[it].opcode >= 0 }
            real.indices.filter { code[real[it]].isWrapCall() }.mapNotNull { call ->
                val trace = traceBefore(real.take(call).map { code[it] })
                val line = lineAt(code, real[call])
                if (trace == null || line == null) return@mapNotNull null
                val arms = 2 * trace.count { it is JumpInsnNode && it.opcode != Opcodes.GOTO }
                CoverageZero.Glue(key, line, trace.size + 1, arms, site, "tail call trace")
            }
        }
    }

    /** The trace's arguments at the end of [before], without the continuation loaded after them; null when not it. */
    private fun traceBefore(before: List<AbstractInsnNode>): List<AbstractInsnNode>? {
        val array = before.indices.lastOrNull { at -> opensAt(before, at - OPENING + 1) } ?: return null
        val opening = before.subList(array - OPENING + 1, array + 1)
        return opening + before.drop(array + 1).dropLastWhile { it.opcode != Opcodes.AASTORE }
    }

    private fun opensAt(code: List<AbstractInsnNode>, at: Int): Boolean {
        val opening = code.drop(maxOf(at, 0)).take(OPENING)
        val array = opening.lastOrNull()
        return at >= 0 && opening.take(NAMES).all { it is LdcInsnNode && it.cst is String } &&
            array is TypeInsnNode && array.opcode == Opcodes.ANEWARRAY && array.desc == "java/lang/Object"
    }

    private fun AbstractInsnNode.isWrapCall() =
        this is MethodInsnNode && opcode == Opcodes.INVOKESTATIC && owner == HELPER && name == "wrapContinuation"
}
