package app.snapsync.buildlogic

import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes
import kotlin.test.Test
import kotlin.test.assertEquals

/** What [TailCallTrace] reads as the compiler's own of a suspend function's tail call, and what stays the author's. */
class TailCallTraceTest {

    @Test
    fun `the trace is its names, line, locals and call - not the call's own arguments or the continuation`() {
        val trace = CoverageZero.Glue("app/core/Work.kt", 7, 6 + 2 * 4 + 1, 0, "app.core.Work.run", "tail call trace")
        assertEquals(listOf(trace), TailCallTrace.generated(listOf(tailCall(HELPER))))
    }

    @Test
    fun `the same arguments to anything else are the author's`() {
        assertEquals(emptyList(), TailCallTrace.generated(listOf(tailCall("app/core/Tracing"))))
    }

    /** `suspend fun run(a) = next("user", a)` on line 7, as Kotlin 2.5 compiles it, tracing through [helper]. */
    private fun tailCall(helper: String): ByteArray {
        val cw = ClassWriter(ClassWriter.COMPUTE_MAXS)
        cw.visit(Opcodes.V1_6, Opcodes.ACC_PUBLIC, "app/core/Work", null, "java/lang/Object", null)
        cw.visitSource("Work.kt", null)
        val desc = "(Ljava/lang/Object;Lkotlin/coroutines/Continuation;)Ljava/lang/Object;"
        val mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "run", desc, null, null)
        mv.visitCode()
        val start = Label()
        mv.visitLabel(start)
        mv.visitLineNumber(7, start)
        mv.visitLdcInsn("user")
        mv.visitVarInsn(Opcodes.ALOAD, 1)
        listOf("app.core.Work", "run", "Work.kt").forEach(mv::visitLdcInsn)
        mv.visitIntInsn(Opcodes.BIPUSH, 7)
        mv.visitInsn(Opcodes.ICONST_2)
        mv.visitTypeInsn(Opcodes.ANEWARRAY, "java/lang/Object")
        listOf(Opcodes.ICONST_0, Opcodes.ICONST_1).forEachIndexed { local, index ->
            mv.visitInsn(Opcodes.DUP)
            mv.visitInsn(index)
            mv.visitVarInsn(Opcodes.ALOAD, local)
            mv.visitInsn(Opcodes.AASTORE)
        }
        mv.visitVarInsn(Opcodes.ALOAD, 2)
        val wrap = "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I[Ljava/lang/Object;" +
            "Lkotlin/coroutines/Continuation;)Lkotlin/coroutines/Continuation;"
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, helper, "wrapContinuation", wrap, false)
        val next = "(Ljava/lang/String;Ljava/lang/Object;Lkotlin/coroutines/Continuation;)Ljava/lang/Object;"
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "app/core/Next", "next", next, false)
        mv.visitInsn(Opcodes.ARETURN)
        mv.visitMaxs(0, 0)
        mv.visitEnd()
        cw.visitEnd()
        return cw.toByteArray()
    }

    private companion object {
        const val HELPER = "kotlin/coroutines/jvm/internal/TailCallAsyncStackTraceEntryKt"
    }
}
