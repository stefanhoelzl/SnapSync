@file:OptIn(ExperimentalForeignApi::class)

package app.snapsync.ios.upload

import app.snapsync.inbound.Log
import app.snapsync.ports.EndedUploadJob
import app.snapsync.ports.GalleryResourceHandle
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSURLRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Which ended job landed its bytes: only one the OS calls succeeded. The device recording holds a success and a failure;
 * the other states are ones no host presents on request, answered here by a fake at the adapter's own seam.
 */
class EndedJobStatesTest {

    @Test
    fun `a job the OS presents as ended landed only when it succeeded`() = runBlocking {
        val ended = IosPhotoKitUploadPlatform(Log("test"), Presenting(UploadJobState.entries)).terminals()

        assertEquals(UploadJobState.entries.map { it.name }, ended.map { it.destinationUrl })
        ended.forEach { job ->
            if (job.destinationUrl == UploadJobState.SUCCEEDED.name) {
                assertIs<EndedUploadJob.Landed>(job)
            } else {
                assertIs<EndedUploadJob.NotLanded>(job, job.destinationUrl)
            }
        }
    }
}

/** A queue presenting one job in each of [states], its destination the state's name. */
private class Presenting(private val states: List<UploadJobState>) : UploadJobApi {
    override fun fetch(set: JobSet): List<UploadJobFacts> = states.map { state ->
        UploadJobFacts(
            handle = state,
            destinationUrl = state.name,
            contentTypeHeader = null,
            state = state,
            resource = null,
            resourceType = null,
        )
    }

    override fun acknowledge(job: UploadJobFacts) = error("only fetched")

    override fun retry(job: UploadJobFacts, destination: NSURLRequest) = error("only fetched")

    override fun create(destination: NSURLRequest, resource: GalleryResourceHandle) = error("only fetched")
}
