package app.snapsync.data.process

import app.snapsync.contracts.inboundOf
import app.snapsync.domain.process.ProcessMetricRules
import app.snapsync.inbound.CompositionOnly
import app.snapsync.levers.MetricReportKind
import app.snapsync.mock.ProcessMetricsMock
import app.snapsync.ports.MetricHandlers
import app.snapsync.ports.ProcessMetricPayload
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The process-metric reports the mock's operator plays: each crosses on exactly what its kind says, under the app's rule. */
@OptIn(CompositionOnly::class)
class PlayedMetricReportsTest {
    @Test
    fun `each played report crosses on exactly what its kind says`() = runTest {
        assertEquals(emptyList(), reasons(MetricReportKind.QUIET))
        assertEquals(
            listOf("foregroundExitData.cumulativeMemoryResourceLimitExitCount"),
            reasons(MetricReportKind.ENDED_ABNORMALLY),
        )
        assertEquals(listOf("appHangAtOrAbove1000ms"), reasons(MetricReportKind.FROZE))
    }

    private suspend fun reasons(kind: MetricReportKind): List<String> {
        val mock = ProcessMetricsMock()
        val heard = mutableListOf<ProcessMetricPayload>()
        mock.port().inbound(MetricHandlers(onReport = inboundOf { heard += it }))
        mock.operator.deliver(kind)
        return ProcessMetricRules.account(MetricPayloadReading().read(heard.single()).report).crossings.map { it.key }
    }
}
