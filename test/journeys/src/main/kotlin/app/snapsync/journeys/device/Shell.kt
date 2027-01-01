package app.snapsync.journeys.device

import java.io.File
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.measureTimedValue

/** What a command answered: its exit code and what it printed. */
data class Answer(val exit: Int, val out: String, val err: String) {
    val ok: Boolean get() = exit == 0
}

/**
 * Runs a command line — the one way the device drivers reach `adb`, `xcrun simctl` and the rest: an argument list,
 * never a shell string, each call bounded. Tests replace it with a recording fake, so a driver's exact command lines
 * and the parsing of their output are tested on any machine.
 */
interface Shell {
    /**
     * Runs [command] to its end or [within], with [env] added to this process's environment, answering what it printed;
     * a command still running then is killed.
     */
    fun run(command: List<String>, within: Duration, env: Map<String, String> = emptyMap()): Answer

    /** [run], its standard output written to [into] as it is — bytes, not text — rather than answered. */
    fun runInto(command: List<String>, into: File, within: Duration): Answer

    /** [run], failing — naming the command and what it printed — unless it exited 0. */
    fun ok(command: List<String>, within: Duration, env: Map<String, String> = emptyMap()): String {
        val answer = run(command, within, env)
        if (!answer.ok) throw CommandFailed(command, answer)
        return answer.out
    }
}

/** A command that did not exit 0, as it was given and with what it printed. */
class CommandFailed(command: List<String>, answer: Answer) :
    Exception(
        "`${command.joinToString(" ")}` exited ${answer.exit}: ${(answer.err + answer.out).trim().take(MAX_SHOWN)}",
    )

/**
 * [shell], with a line in [log] per command: when it started, how long it took, how it exited, and the command — then
 * what it complained of, if it failed. A command whose failure its caller tolerates is otherwise lost, and a run's
 * minutes cannot be told apart.
 */
class RecordedShell(private val shell: Shell, private val log: File) : Shell {
    override fun run(command: List<String>, within: Duration, env: Map<String, String>): Answer =
        recorded(command) { shell.run(command, within, env) }

    override fun runInto(command: List<String>, into: File, within: Duration): Answer =
        recorded(command) { shell.runInto(command, into, within) }

    private fun recorded(command: List<String>, run: () -> Answer): Answer {
        val at = LocalTime.now(ZoneOffset.UTC).format(CLOCK)
        val (answer, took) = measureTimedValue(run)
        val complaint = if (answer.ok) "" else " — ${answer.err.trim().replace('\n', ' ').take(MAX_SHOWN)}"
        val outcome = "${took.inWholeMilliseconds} ms, exit ${answer.exit}"
        log.appendText("[$at] $outcome: ${command.joinToString(" ")}$complaint\n")
        return answer
    }

    private companion object {
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    }
}

/** The machine's own processes. */
object ProcessShell : Shell {
    override fun run(command: List<String>, within: Duration, env: Map<String, String>): Answer {
        val out = File.createTempFile("journeys", ".out").apply { deleteOnExit() }
        return start(command, out, within, env).let { it.copy(out = out.readText()) }.also { out.delete() }
    }

    override fun runInto(command: List<String>, into: File, within: Duration): Answer =
        start(command, into, within, emptyMap())

    private fun start(command: List<String>, into: File, within: Duration, env: Map<String, String>): Answer {
        val err = File.createTempFile("journeys", ".err").apply { deleteOnExit() }
        val builder = ProcessBuilder(command).redirectOutput(into).redirectError(err)
        builder.environment().putAll(env)
        val process = builder.start()
        val ended = process.waitFor(within.inWholeMilliseconds, TimeUnit.MILLISECONDS)
        if (!ended) {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly().waitFor()
        }
        val exit = if (ended) process.exitValue() else TIMED_OUT
        return Answer(exit, "", err.readText() + if (ended) "" else "\n(killed: still running after $within)")
            .also { err.delete() }
    }

    /** The exit a command killed at its bound answers: 124, as `timeout(1)`'s. */
    const val TIMED_OUT = 124
}

private const val MAX_SHOWN = 2000
