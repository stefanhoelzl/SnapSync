package app.snapsync.buildlogic.detekt

import io.gitlab.arturbosch.detekt.test.lint
import kotlin.test.Test
import kotlin.test.assertEquals

class HardCodedTextTest {

    private fun ui(code: String) = HardCodedUiText().lint(code).map { it.message }
    private fun system(code: String) = HardCodedSystemText().lint(code).map { it.message }

    @Test
    fun `words in a UI module are findings wherever they are written`() {
        val findings = ui(
            """
            fun Text(text: String) {}
            fun AppNotice(title: String, body: String) {}
            fun label(n: Int) = "${'$'}n photos"
            fun screen() {
                Text("In sync")
                AppNotice(title = "Leave?", body = "Photos stay.")
            }
            """.trimIndent(),
        )
        assertEquals(4, findings.size, findings.toString())
    }

    @Test
    fun `punctuation, annotations, developer messages, tags, animation labels and skeletons are not words`() {
        val findings = ui(
            """
            fun Text(text: String) {}
            fun testTag(tag: String) {}
            fun animateFloat(label: String) {}
            fun rememberInfiniteTransition(label: String) {}
            class Dates { fun format(skeleton: String) = skeleton }
            @Suppress("MagicNumber")
            fun screen(range: String, phrase: String, dates: Dates) {
                Text("${'$'}range · ${'$'}phrase")
                Text("--")
                error("a loaded phase always resolves a range")
                require(true) { "never" }
                testTag("join-button")
                animateFloat(label = "pulse-alpha")
                rememberInfiniteTransition(label = "pulse")
                dates.format("yMMMd")
            }
            """.trimIndent(),
        )
        assertEquals(emptyList(), findings)
    }

    @Test
    fun `what a log is given is not words, and a call of the same name elsewhere is`() {
        val code = """
            class Log(tag: String) {
                val unlabelled = this
                fun i(event: String, vararg fields: Any) = Unit
            }
            infix fun String.of(value: Any) = this
            class Italic { fun i(text: String) = text }
            fun say(words: String) = words
            class Gate(private val italic: Italic) {
                private val log = Log("JoinGate")
                fun repeated() {
                    log.i("repeated invite ignored", "because" of 1)
                    log.unlabelled.i("details load did not succeed")
                    italic.i("Join the event")
                    log.i(say("Not a log's own argument"))
                }
            }
        """.trimIndent()
        assertEquals(2, ui(code).size, ui(code).toString())
    }

    @Test
    fun `a suppressed diagnostic label passes`() {
        val findings = ui(
            """
            @Suppress("HardCodedUiText")
            fun screenLabel(joined: Boolean) = if (joined) "Joined" else "CreateEvent"
            """.trimIndent(),
        )
        assertEquals(emptyList(), findings)
    }

    @Test
    fun `system text is a finding only where the OS shows it`() {
        val findings = system(
            """
            class NotificationChannel(id: String, name: String, importance: Int)
            class Builder { fun setContentTitle(t: String) = this; fun setTitle(t: String) = this }
            fun notify(name: String) {
                NotificationChannel("snapsync.sharing", "Sharing photos", 1)
                NotificationChannel("snapsync.sharing", name, 1)
                Builder().setContentTitle("Sharing photos").setTitle("restarts:")
                println("not shown to anyone")
            }
            """.trimIndent(),
        )
        assertEquals(2, findings.size, findings.toString())
    }
}
