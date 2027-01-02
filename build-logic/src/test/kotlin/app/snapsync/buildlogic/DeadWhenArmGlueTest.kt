package app.snapsync.buildlogic

import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import kotlin.test.Test
import kotlin.test.assertEquals

/** What [DeadWhenArmGlue] excuses of an exhaustive `when`'s dead arm, and what it must not. */
class DeadWhenArmGlueTest {

    @Test
    fun `a switch's default into the block excuses the block's instructions on the when's line`() {
        assertEquals(listOf(glue(WHEN_LINE, instructions = 7)), found { switchInto { subject() } })
    }

    @Test
    fun `the last is arm's jump into the block is one branch, on the arm's own line`() {
        assertEquals(listOf(glue(ARM_LINE, branches = 1)), found { jumpInto(ARM_LINE) { subject() } })
    }

    @Test
    fun `a jump on the when's own line excuses its branch and the block's instructions`() {
        assertEquals(
            listOf(glue(WHEN_LINE, branches = 1), glue(WHEN_LINE, instructions = 7)),
            found { jumpInto(WHEN_LINE) { subject() } },
        )
    }

    @Test
    fun `a subject boxed for the call belongs to the block`() {
        assertEquals(
            listOf(glue(WHEN_LINE, instructions = 8)),
            found {
                switchInto {
                    visitVarInsn(Opcodes.ILOAD, 2)
                    boxBoolean()
                }
            },
        )
    }

    @Test
    fun `a nullable value class's null check is part of the block, its two arms too`() {
        assertEquals(
            listOf(glue(WHEN_LINE, instructions = 7), glue(WHEN_LINE, branches = 2)),
            found { switchInto { nullableBox() } },
        )
    }

    @Test
    fun `a computed boolean's box is part of the block`() {
        assertEquals(listOf(glue(ARM_LINE, branches = 1)), found { jumpInto(ARM_LINE) { computedBoolean() } })
    }

    @Test
    fun `a block something else runs in, or runs into, excuses nothing`() {
        assertEquals(
            emptyList(),
            found {
                switchInto {
                    visitMethodInsn(Opcodes.INVOKESTATIC, "app/core/Log", "warn", "()V", false)
                    subject()
                }
            },
            "a call in the block",
        )
        assertEquals(emptyList(), found { deadBlock { subject() } }, "plain fall-through")
    }

    @Test
    fun `a call of anything else is not the shape`() {
        assertEquals(emptyList(), found { switchInto(thrower = "app/core/Thrower") { subject() } })
    }

    @Test
    fun `a live arm's miss beside the dead one still fails`() {
        val glue = found { jumpInto(WHEN_LINE) { subject() } }
        val sources = mapOf(FILE to listOf(List(20) { "" }))
        fun judged(instructions: Int, branches: Int) =
            CoverageZero.judge(report(instructions, branches), sources, glue)
        assertEquals(emptyList(), judged(7, 1).misses)
        assertEquals(listOf(WHEN_LINE), judged(7, 2).misses.map { it.line }, "another arm")
        assertEquals(listOf(WHEN_LINE), judged(9, 1).misses.map { it.line }, "another instruction")
    }

    private fun glue(line: Int, instructions: Int = 0, branches: Int = 0) =
        CoverageZero.Glue(FILE, line, instructions, branches, "app.core.Kinds.of", "dead when arm")

    private fun report(instructions: Int, branches: Int) =
        """<report name="m"><package name="app/core"><sourcefile name="Kinds.kt">""" +
            """<line nr="$WHEN_LINE" mi="$instructions" ci="5" mb="$branches" cb="1"/></sourcefile></package>""" +
            """<counter type="INSTRUCTION" missed="$instructions" covered="5"/>""" +
            """<counter type="BRANCH" missed="$branches" covered="1"/></report>"""

    /** A `when` compiled to a switch whose default is the dead block. */
    private fun MethodVisitor.switchInto(thrower: String = THROWER, subject: MethodVisitor.() -> Unit) {
        val arm = Label()
        val dead = Label()
        visitVarInsn(Opcodes.ILOAD, 2)
        visitTableSwitchInsn(0, 0, dead, arm)
        line(ARM_LINE, arm)
        answer()
        line(WHEN_LINE, dead)
        deadBlock(thrower, subject)
    }

    /** A `when` whose last arm, on [armLine], tests `is` and jumps to the dead block. */
    private fun MethodVisitor.jumpInto(armLine: Int, subject: MethodVisitor.() -> Unit) {
        val dead = Label()
        line(armLine, Label())
        visitVarInsn(Opcodes.ALOAD, 1)
        visitTypeInsn(Opcodes.INSTANCEOF, "app/core/Kind")
        visitJumpInsn(Opcodes.IFEQ, dead)
        line(ARM_LINE + 1, Label())
        answer()
        line(WHEN_LINE, dead)
        deadBlock(subject = subject)
    }

    private fun MethodVisitor.deadBlock(thrower: String = THROWER, subject: MethodVisitor.() -> Unit) {
        subject()
        val desc = "(Ljava/lang/Object;)Ljava/lang/Void;"
        visitMethodInsn(Opcodes.INVOKESTATIC, thrower, "throwNoWhenBranchMatchedException", desc, false)
        visitInsn(Opcodes.POP)
        visitTypeInsn(Opcodes.NEW, NOTHING_VALUE)
        visitInsn(Opcodes.DUP)
        visitMethodInsn(Opcodes.INVOKESPECIAL, NOTHING_VALUE, "<init>", "()V", false)
        visitInsn(Opcodes.ATHROW)
    }

    private fun MethodVisitor.subject() = visitVarInsn(Opcodes.ALOAD, 1)

    private fun MethodVisitor.boxBoolean() = visitMethodInsn(
        Opcodes.INVOKESTATIC,
        "kotlin/coroutines/jvm/internal/Boxing",
        "boxBoolean",
        "(Z)Ljava/lang/Boolean;",
        false,
    )

    private fun MethodVisitor.nullableBox() {
        val none = Label()
        val boxed = Label()
        visitVarInsn(Opcodes.ALOAD, 1)
        visitInsn(Opcodes.DUP)
        visitJumpInsn(Opcodes.IFNULL, none)
        visitMethodInsn(Opcodes.INVOKESTATIC, "app/core/Id", "box-impl", "(Ljava/lang/Object;)Lapp/core/Id;", false)
        visitJumpInsn(Opcodes.GOTO, boxed)
        visitLabel(none)
        visitInsn(Opcodes.POP)
        visitInsn(Opcodes.ACONST_NULL)
        visitLabel(boxed)
    }

    private fun MethodVisitor.computedBoolean() {
        val no = Label()
        val boxed = Label()
        visitVarInsn(Opcodes.ILOAD, 2)
        visitJumpInsn(Opcodes.IFEQ, no)
        visitInsn(Opcodes.ICONST_1)
        visitJumpInsn(Opcodes.GOTO, boxed)
        visitLabel(no)
        visitInsn(Opcodes.ICONST_0)
        visitLabel(boxed)
        boxBoolean()
    }

    private fun MethodVisitor.answer() {
        visitInsn(Opcodes.ACONST_NULL)
        visitInsn(Opcodes.ARETURN)
    }

    private fun MethodVisitor.line(number: Int, at: Label) {
        visitLabel(at)
        visitLineNumber(number, at)
    }

    /** What is found in `app.core.Kinds.of`, a method opening on [WHEN_LINE] with [body]. */
    private fun found(body: MethodVisitor.() -> Unit): List<CoverageZero.Glue> {
        val cw = ClassWriter(ClassWriter.COMPUTE_MAXS)
        cw.visit(Opcodes.V1_6, Opcodes.ACC_PUBLIC, "app/core/Kinds", null, "java/lang/Object", null)
        cw.visitSource("Kinds.kt", null)
        val mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "of", "(Ljava/lang/Object;Z)Ljava/lang/Object;", null, null)
        mv.visitCode()
        mv.line(WHEN_LINE, Label())
        mv.visitInsn(Opcodes.NOP)
        mv.body()
        mv.visitMaxs(0, 0)
        mv.visitEnd()
        cw.visitEnd()
        return DeadWhenArmGlue.find(listOf(cw.toByteArray()))
    }

    private companion object {
        const val FILE = "app/core/Kinds.kt"
        const val WHEN_LINE = 9
        const val ARM_LINE = 11
        const val THROWER = "kotlin/internal/ThrowNoWhenBranchMatchedExceptionKt"
        const val NOTHING_VALUE = "kotlin/KotlinNothingValueException"
    }
}
