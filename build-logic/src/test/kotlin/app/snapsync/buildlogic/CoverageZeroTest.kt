package app.snapsync.buildlogic

import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CoverageZeroTest {

    private val screen = """
        package app.ui

        @Composable
        fun Screen(
            title: String,
            onPick: (Int) -> Unit,
            hint: String = "a (paren",
            footer: @Composable () -> Unit = {},
        ) {
            if (title.isEmpty()) Text("none")
        }

        @Composable
        private fun Label(text: String) = Text(text)

        fun plain(x: Int) {
            if (x > 0) println(x)
        }
    """.trimIndent().lines()

    @Test
    fun `a declaration runs from fun through the body's brace, across function types, defaults and literals`() {
        assertEquals(
            listOf(
                ComposableDeclarations.Declaration("Screen", 4..9),
                ComposableDeclarations.Declaration("Label", 14..14),
            ),
            ComposableDeclarations.scan(screen),
        )
    }

    @Test
    fun `an abstract composable has no body and no range`() {
        val src = """
            interface Slot {
                @Composable
                fun Render(x: Int)

                @Composable
                fun Other(): Unit
            }
        """.trimIndent().lines()
        assertEquals(emptyList(), ComposableDeclarations.scan(src))
    }

    @Test
    fun `a composable function type is not a declaration`() {
        val src = listOf("class A(", "    val content: @Composable () -> Unit,", ")")
        assertEquals(emptyList(), ComposableDeclarations.scan(src))
    }

    @Test
    fun `misses on declaration lines are excused and counted, a body miss fails`() {
        val v = CoverageZero.judge(
            report(
                methods = listOf("Screen" to COMPOSABLE, "Label" to COMPOSABLE, "Screen\$lambda\$0" to COMPOSABLE),
                lines = listOf(Line(4, mi = 3, mb = 2), Line(9, mi = 1), Line(10, mi = 2, mb = 1), Line(14, mi = 1)),
            ),
            mapOf("app/ui/Screen.kt" to listOf(screen)),
        )
        assertEquals(CoverageZero.Tally(lines = 3, instructions = 5, branches = 2), v.excused)
        assertEquals(listOf(10), v.misses.map { it.line })
        assertEquals("if (title.isEmpty()) Text(\"none\")", v.misses.single().text)
        assertEquals(emptyList(), v.mismatches)
    }

    @Test
    fun `a fully covered module passes`() {
        val v = CoverageZero.judge(
            report(listOf("Screen" to COMPOSABLE, "Label" to COMPOSABLE), listOf(Line(10))),
            mapOf("app/ui/Screen.kt" to listOf(screen)),
        )
        assertTrue(v.passes)
    }

    @Test
    fun `a composable the scan did not find fails rather than excusing nothing silently`() {
        val v = CoverageZero.judge(
            report(listOf("Screen" to COMPOSABLE, "Label" to COMPOSABLE, "Hidden" to COMPOSABLE), listOf(Line(10))),
            mapOf("app/ui/Screen.kt" to listOf(screen)),
        )
        assertTrue(v.mismatches.single().contains("Hidden"), v.mismatches.toString())
    }

    @Test
    fun `a declaration the bytecode does not hold fails too`() {
        val v = CoverageZero.judge(
            report(listOf("Screen" to COMPOSABLE), listOf(Line(10))),
            mapOf("app/ui/Screen.kt" to listOf(screen)),
        )
        assertTrue(v.mismatches.single().contains("Label"), v.mismatches.toString())
    }

    @Test
    fun `mangled names match their declarations - an internal member's, a value-class taker's`() {
        val v = CoverageZero.judge(
            report(
                listOf("Screen\$ui" to COMPOSABLE, "Label-RPmYEkk" to COMPOSABLE, "plain" to "(I)V"),
                listOf(Line(10)),
            ),
            mapOf("app/ui/Screen.kt" to listOf(screen)),
        )
        assertEquals(emptyList(), v.mismatches)
    }

    @Test
    fun `a report whose line counts do not add up to its totals is refused`() {
        val xml = report(listOf("Screen" to COMPOSABLE, "Label" to COMPOSABLE), listOf(Line(10)))
            .replace(
                """<counter type="INSTRUCTION" missed="0" covered="1"/></report>""",
                """<counter type="INSTRUCTION" missed="7" covered="1"/></report>""",
            )
        val v = CoverageZero.judge(xml, mapOf("app/ui/Screen.kt" to listOf(screen)))
        assertTrue(v.mismatches.single().contains("INSTRUCTION"), v.mismatches.toString())
    }

    @Test
    fun `a report with no line counts is refused, never passed vacuously`() {
        val v = CoverageZero.judge("""<report name="x"></report>""", emptyMap())
        assertTrue(!v.passes && v.mismatches.single().contains("no package"), v.mismatches.toString())
    }

    @Test
    fun `a miss in a file with no located source still fails`() {
        val v = CoverageZero.judge(report(emptyList(), listOf(Line(3, mi = 1))), emptyMap())
        assertEquals(listOf(3), v.misses.map { it.line })
    }

    @Test
    fun `literals and comments are not code`() {
        assertEquals("""val s = "   " """, ComposableDeclarations.codeOf("""val s = "({=" // {"""))
        assertEquals("""'\'' + x""".length, ComposableDeclarations.codeOf("""'\'' + x""").length)
    }

    @Test
    fun `the index keys a file by its package path`() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val f = dir.resolve("Screen.kt").apply { writeText("package app.ui\n\nfun x() {}\n") }
        val root = dir.resolve("Root.kt").apply { writeText("fun y() {}\n") }
        assertEquals(
            setOf("app/ui/Screen.kt", "Root.kt"),
            CoverageZero.index(listOf(f, root, dir.resolve("a.txt"))).keys,
        )
        dir.deleteRecursively()
    }

    // ---- kotlinx-serialization's zero-mask missing-field check ---------------------------------------------------

    @Test
    fun `a zero-mask missing-field check is recognised with its block's instructions and its one branch`() {
        assertEquals(
            listOf(
                CoverageZero.Glue(
                    "app/ui/Screen.kt",
                    17,
                    instructions = 5,
                    branches = 1,
                    site = "app.ui.Settings.<init>",
                ),
            ),
            SerializationGlue.find(listOf(deserializingConstructor(mask = 0))),
        )
    }

    @Test
    fun `a class with a required field is never excused - its check is real and a test reaches it`() {
        assertEquals(emptyList(), SerializationGlue.find(listOf(deserializingConstructor(mask = 1))))
        assertEquals(emptyList(), SerializationGlue.find(listOf(deserializingConstructor(mask = 0x40))))
    }

    @Test
    fun `nothing but the exact shape is recognised`() {
        assertEquals(
            emptyList(),
            SerializationGlue.find(listOf(deserializingConstructor(mask = 0, slot = 2))),
            "another slot",
        )
        assertEquals(
            emptyList(),
            SerializationGlue.find(listOf(deserializingConstructor(mask = 0, throws = false))),
            "no throw",
        )
        assertEquals(
            emptyList(),
            SerializationGlue.find(listOf(deserializingConstructor(mask = 0, marker = false))),
            "no marker",
        )
    }

    @Test
    fun `only the glue's own counts are excused - the rest of its line is judged as ever`() {
        val glue = SerializationGlue.find(listOf(deserializingConstructor(mask = 0)))
        val composables = listOf("Screen" to COMPOSABLE, "Label" to COMPOSABLE)

        val alone = CoverageZero.judge(
            report(composables, listOf(Line(17, mi = 5, mb = 1))),
            mapOf("app/ui/Screen.kt" to listOf(screen)),
            glue,
        )
        assertTrue(alone.passes)
        assertEquals(glue, alone.excusedGlue)

        val more = CoverageZero.judge(
            report(composables, listOf(Line(17, mi = 7, mb = 2))),
            mapOf("app/ui/Screen.kt" to listOf(screen)),
            glue,
        )
        assertEquals(listOf(CoverageZero.Miss("app/ui/Screen.kt", 17, 2, 1, "if (x > 0) println(x)")), more.misses)
    }

    @Test
    fun `a line missing less than the recognised glue is a mismatch, not an excuse`() {
        val glue = SerializationGlue.find(listOf(deserializingConstructor(mask = 0)))
        val v = CoverageZero.judge(
            report(listOf("Screen" to COMPOSABLE, "Label" to COMPOSABLE), listOf(Line(17, mi = 3))),
            mapOf("app/ui/Screen.kt" to listOf(screen)),
            glue,
        )
        assertEquals(emptyList(), v.excusedGlue)
        assertEquals(1, v.mismatches.size, v.mismatches.toString())
        assertTrue(!v.passes)
    }

    /**
     * A class shaped like the plugin's output for `app.ui.Settings` in `Screen.kt`: a deserialization constructor (with
     * the `SerializationConstructorMarker` unless [marker] is false) opening with `[mask] & seen` on [slot], whose
     * skipped block ends in `throwMissingFieldException` unless [throws] is false — all attributed to line 17.
     */
    @Test
    fun `an elvis throwing an InvalidProgramState excuses its block and the one arm into it`() {
        assertEquals(
            listOf(
                CoverageZero.Glue("app/core/Keys.kt", 9, 6, 0, "app.core.Keys.mint", "invalid program state"),
                CoverageZero.Glue("app/core/Keys.kt", 9, 0, 1, "app.core.Keys.mint", "invalid program state's arm"),
            ),
            InvalidProgramStateGlue.find(listOf(throwing(Entry.ELVIS))),
        )
    }

    @Test
    fun `an elvis broken before its throw excuses each instruction on the line it sits on`() {
        assertEquals(
            listOf(
                CoverageZero.Glue("app/core/Keys.kt", 9, 1, 0, "app.core.Keys.mint", "invalid program state"),
                CoverageZero.Glue("app/core/Keys.kt", 10, 5, 0, "app.core.Keys.mint", "invalid program state"),
                CoverageZero.Glue("app/core/Keys.kt", 9, 0, 1, "app.core.Keys.mint", "invalid program state's arm"),
            ),
            InvalidProgramStateGlue.find(listOf(throwing(Entry.ELVIS_BROKEN))),
        )
    }

    @Test
    fun `an if throwing one excuses its block and its arm, on their own lines`() {
        assertEquals(
            listOf(
                CoverageZero.Glue("app/core/Keys.kt", 10, 5, 0, "app.core.Keys.mint", "invalid program state"),
                CoverageZero.Glue("app/core/Keys.kt", 9, 0, 1, "app.core.Keys.mint", "invalid program state's arm"),
            ),
            InvalidProgramStateGlue.find(listOf(throwing(Entry.IF))),
        )
    }

    @Test
    fun `a throw entered by a goto to the next instruction excuses that goto and the arm into it`() {
        assertEquals(
            listOf(
                CoverageZero.Glue("app/core/Keys.kt", 9, 1, 0, "app.core.Keys.mint", "invalid program state"),
                CoverageZero.Glue("app/core/Keys.kt", 9, 0, 1, "app.core.Keys.mint", "invalid program state's arm"),
            ),
            InvalidProgramStateGlue.find(listOf(throwing(Entry.HOP))),
        )
    }

    @Test
    fun `a block two arms lead into excuses its instructions only`() {
        assertEquals(
            listOf(CoverageZero.Glue("app/core/Keys.kt", 10, 5, 0, "app.core.Keys.mint", "invalid program state")),
            InvalidProgramStateGlue.find(listOf(throwing(Entry.TWO_ARMS))),
        )
    }

    @Test
    fun `nothing but an InvalidProgramState, entered only by its arm, is excused`() {
        assertEquals(
            emptyList(),
            InvalidProgramStateGlue.find(listOf(throwing(Entry.IF, type = "java/lang/IllegalStateException"))),
            "another type",
        )
        assertEquals(
            emptyList(),
            InvalidProgramStateGlue.find(listOf(throwing(Entry.FALL_THROUGH))),
            "something runs first",
        )
        assertEquals(
            emptyList(),
            InvalidProgramStateGlue.find(listOf(throwing(Entry.IF, message = false))),
            "no literal",
        )
    }

    @Test
    fun `the throw's line is judged for the rest of what it holds`() {
        // The report's one file is `app/ui/Screen.kt`: the sites are moved there.
        val glue = InvalidProgramStateGlue.find(listOf(throwing(Entry.ELVIS))).map {
            it.copy(file = "app/ui/Screen.kt")
        }
        val sources = mapOf("app/ui/Screen.kt" to listOf(List(12) { "" }))
        assertTrue(CoverageZero.judge(report(emptyList(), listOf(Line(9, 6, 1))), sources, glue).passes)
        val more = CoverageZero.judge(report(emptyList(), listOf(Line(9, 8, 1))), sources, glue)
        assertEquals(listOf(9), more.misses.map { it.line })
    }

    @Test
    fun `the integration measurement takes exactly the excused throw out of its totals`() {
        val glue = InvalidProgramStateGlue.find(listOf(throwing(Entry.ELVIS))).map {
            it.copy(file = "app/ui/Screen.kt")
        }
        val excusal = CoverageZero.unreachable(report(emptyList(), listOf(Line(9, 8, 1), Line(10, 0, 0))), glue)
        assertEquals(6L to 1L, excusal.instructions to excusal.branches)
        assertEquals(emptyList(), excusal.mismatches)
    }

    @Test
    fun `a report missing less than the throw holds contradicts it, and excuses nothing`() {
        val glue = InvalidProgramStateGlue.find(listOf(throwing(Entry.ELVIS))).map {
            it.copy(file = "app/ui/Screen.kt")
        }
        val excusal = CoverageZero.unreachable(report(emptyList(), listOf(Line(9, 3, 1))), glue)
        assertEquals(0L to 0L, excusal.instructions to excusal.branches)
        assertEquals(1, excusal.mismatches.size)
    }

    @Test
    fun `the serialization plugin's constructor and writer are generated, whatever their mask`() {
        val found = SerializationGlue.generated(listOf(deserializingConstructor(mask = 1), serializingWriter()))
        assertEquals(listOf("app.ui.Settings.<init>", "app.ui.Settings.write\$Self\$ui"), found.map { it.site })
        assertEquals(listOf(17 to 2, 17 to 2), found.map { it.line to it.branches })
        assertEquals(5, found.last().instructions)
    }

    @Test
    fun `a constructor or a writer the plugin did not write is not generated`() {
        assertEquals(
            emptyList(),
            SerializationGlue.generated(
                listOf(
                    deserializingConstructor(mask = 0, marker = false),
                    serializingWriter(encoder = "Ljava/lang/Object;"),
                    serializingWriter(access = Opcodes.ACC_PUBLIC),
                    serializingWriter(name = "write"),
                ),
            ),
        )
    }

    @Test
    fun `generated code leaves the totals covered and missed alike, its misses first`() {
        val generated = listOf(CoverageZero.Glue("app/ui/Screen.kt", 17, 10, 4, "app.ui.Settings.write"))
        assertEquals(
            GeneratedCode.Removed(7, 3, 3, 1),
            GeneratedCode.removed(report(emptyList(), listOf(Line(17, mi = 3, mb = 1, ci = 20, cb = 5))), generated),
        )
        assertEquals(
            GeneratedCode.Removed(0, 10, 0, 4),
            GeneratedCode.removed(report(emptyList(), listOf(Line(17, mi = 12, mb = 6))), generated),
            "a miss beyond what was generated stays",
        )
        assertEquals(
            GeneratedCode.Removed.NONE,
            GeneratedCode.removed(report(emptyList(), listOf(Line(18, mi = 3, mb = 1))), generated),
            "another line",
        )
    }

    @Test
    fun `a miss already excused on the line is not taken out twice`() {
        val generated = listOf(CoverageZero.Glue("app/ui/Screen.kt", 17, 10, 4, "app.ui.Settings.write"))
        val excused = listOf(CoverageZero.Glue("app/ui/Screen.kt", 17, 5, 1, "app.ui.Settings.check"))
        assertEquals(
            GeneratedCode.Removed(1, 1, 0, 1),
            GeneratedCode.removed(report(emptyList(), listOf(Line(17, mi = 6, mb = 2))), generated, excused),
        )
    }

    /** The plugin's `write$Self$ui` for `app.ui.Settings`, on line 17: one encoded field behind one test. */
    private fun serializingWriter(
        encoder: String = "Lkotlinx/serialization/encoding/CompositeEncoder;",
        access: Int = Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
        name: String = "write\$Self\$ui",
    ): ByteArray {
        val cw = ClassWriter(ClassWriter.COMPUTE_MAXS)
        cw.visit(Opcodes.V1_6, Opcodes.ACC_PUBLIC, "app/ui/Settings", null, "java/lang/Object", null)
        cw.visitSource("Screen.kt", null)
        val mv = cw.visitMethod(access, name, "(Lapp/ui/Settings;$encoder)V", null, null)
        mv.visitCode()
        val start = Label()
        mv.visitLabel(start)
        mv.visitLineNumber(17, start)
        val end = Label()
        mv.visitVarInsn(Opcodes.ALOAD, 1)
        mv.visitJumpInsn(Opcodes.IFNULL, end)
        mv.visitVarInsn(Opcodes.ALOAD, 0)
        mv.visitInsn(Opcodes.POP)
        mv.visitLabel(end)
        mv.visitInsn(Opcodes.RETURN)
        mv.visitMaxs(0, 0)
        mv.visitEnd()
        cw.visitEnd()
        return cw.toByteArray()
    }

    private enum class Entry { ELVIS, ELVIS_BROKEN, IF, HOP, TWO_ARMS, FALL_THROUGH }

    /** A method `mint` in `app/core/Keys.kt` throwing an exception of [type] the way Kotlin compiles [entry]. */
    private fun throwing(
        entry: Entry,
        type: String = "app/snapsync/domain/program/InvalidProgramState",
        message: Boolean = true,
    ): ByteArray {
        val cw = ClassWriter(ClassWriter.COMPUTE_MAXS)
        cw.visit(Opcodes.V1_6, Opcodes.ACC_PUBLIC, "app/core/Keys", null, "java/lang/Object", null)
        cw.visitSource("Keys.kt", null)
        val mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "mint", "(Ljava/lang/Object;Z)Ljava/lang/Object;", null, null)
        mv.visitCode()
        val start = Label()
        mv.visitLabel(start)
        mv.visitLineNumber(9, start)
        val ok = Label()
        val block = Label()
        when (entry) {
            Entry.ELVIS, Entry.ELVIS_BROKEN -> {
                mv.visitVarInsn(Opcodes.ALOAD, 1)
                mv.visitInsn(Opcodes.DUP)
                mv.visitJumpInsn(Opcodes.IFNONNULL, ok)
                mv.visitInsn(Opcodes.POP)
            }
            Entry.IF -> {
                mv.visitVarInsn(Opcodes.ILOAD, 2)
                mv.visitJumpInsn(Opcodes.IFEQ, ok)
            }
            Entry.HOP -> {
                mv.visitVarInsn(Opcodes.ILOAD, 2)
                mv.visitJumpInsn(Opcodes.IFNE, ok)
                mv.visitJumpInsn(Opcodes.GOTO, block)
            }
            Entry.TWO_ARMS -> {
                mv.visitVarInsn(Opcodes.ILOAD, 2)
                mv.visitJumpInsn(Opcodes.IFNE, block)
                mv.visitVarInsn(Opcodes.ALOAD, 1)
                mv.visitJumpInsn(Opcodes.IFNONNULL, ok)
            }
            Entry.FALL_THROUGH -> {
                mv.visitVarInsn(Opcodes.ILOAD, 2)
                mv.visitJumpInsn(Opcodes.IFEQ, ok)
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "app/core/Log", "warn", "()V", false)
            }
        }
        if (entry != Entry.ELVIS) {
            // ELVIS_BROKEN: `?: throw` on the line below its value, so the `pop` stays on line 9.
            mv.visitLabel(block)
            mv.visitLineNumber(10, block)
        }
        mv.visitTypeInsn(Opcodes.NEW, type)
        mv.visitInsn(Opcodes.DUP)
        if (message) mv.visitLdcInsn("the mint asks for exactly the count") else mv.visitVarInsn(Opcodes.ALOAD, 1)
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, type, "<init>", "(Ljava/lang/String;)V", false)
        mv.visitInsn(Opcodes.ATHROW)
        mv.visitLabel(ok)
        if (entry != Entry.ELVIS && entry != Entry.ELVIS_BROKEN) mv.visitVarInsn(Opcodes.ALOAD, 1)
        mv.visitInsn(Opcodes.ARETURN)
        mv.visitMaxs(0, 0)
        mv.visitEnd()
        cw.visitEnd()
        return cw.toByteArray()
    }

    private fun deserializingConstructor(mask: Int, slot: Int = 1, throws: Boolean = true, marker: Boolean = true): ByteArray {
        val cw = ClassWriter(ClassWriter.COMPUTE_MAXS)
        cw.visit(Opcodes.V1_6, Opcodes.ACC_PUBLIC, "app/ui/Settings", null, "java/lang/Object", null)
        cw.visitSource("Screen.kt", null)
        val desc = if (marker) "(IZLkotlinx/serialization/internal/SerializationConstructorMarker;)V" else "(IZ)V"
        val mv = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_SYNTHETIC, "<init>", desc, null, null)
        mv.visitCode()
        val start = Label()
        mv.visitLabel(start)
        mv.visitLineNumber(17, start)
        if (mask in 0..5) mv.visitInsn(Opcodes.ICONST_0 + mask) else mv.visitIntInsn(Opcodes.BIPUSH, mask)
        mv.visitVarInsn(Opcodes.ILOAD, slot)
        mv.visitInsn(Opcodes.IAND)
        val skip = Label()
        mv.visitJumpInsn(Opcodes.IFEQ, skip)
        mv.visitVarInsn(Opcodes.ILOAD, 1)
        mv.visitInsn(Opcodes.ICONST_0)
        mv.visitFieldInsn(
            Opcodes.GETSTATIC,
            "app/ui/Settings\$\$serializer",
            "INSTANCE",
            "Lapp/ui/Settings\$\$serializer;",
        )
        mv.visitMethodInsn(
            Opcodes.INVOKEVIRTUAL,
            "app/ui/Settings\$\$serializer",
            "getDescriptor",
            "()Ljava/lang/Object;",
            false,
        )
        val owner = if (throws) "kotlinx/serialization/internal/PluginExceptionsKt" else "app/ui/Elsewhere"
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, owner, "throwMissingFieldException", "(IILjava/lang/Object;)V", false)
        mv.visitLabel(skip)
        mv.visitVarInsn(Opcodes.ALOAD, 0)
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
        mv.visitInsn(Opcodes.RETURN)
        mv.visitMaxs(0, 0)
        mv.visitEnd()
        cw.visitEnd()
        return cw.toByteArray()
    }

    private data class Line(val nr: Int, val mi: Int = 0, val mb: Int = 0, val ci: Int = 1, val cb: Int = 0)

    private fun report(methods: List<Pair<String, String>>, lines: List<Line>): String {
        val ms = methods.joinToString("") { (n, d) -> """<method name="$n" desc="$d"/>""" }
        val ls = lines.joinToString("") {
            """<line nr="${it.nr}" mi="${it.mi}" ci="${it.ci}" mb="${it.mb}" cb="${it.cb}"/>"""
        }
        val mi = lines.sumOf { it.mi }
        val mb = lines.sumOf { it.mb }
        return """<report name="x"><package name="app/ui"><class name="app/ui/ScreenKt" sourcefilename="Screen.kt">$ms</class>""" +
            """<sourcefile name="Screen.kt">$ls</sourcefile></package>""" +
            """<counter type="BRANCH" missed="$mb" covered="${lines.sumOf { it.cb }}"/>""" +
            """<counter type="INSTRUCTION" missed="$mi" covered="${lines.sumOf { it.ci }}"/></report>"""
    }

    private companion object {
        const val COMPOSABLE = "(Ljava/lang/String;Landroidx/compose/runtime/Composer;I)V"
    }
}
