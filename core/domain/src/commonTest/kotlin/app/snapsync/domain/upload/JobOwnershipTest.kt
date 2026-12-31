package app.snapsync.domain.upload

import kotlin.test.Test
import kotlin.test.assertEquals

class JobOwnershipTest {

    @Test
    fun `an ownerless job on the byte route is a withdrawn row's, on any other an unmappable outcome`() {
        assertEquals(JobRoute.UPLOAD, JobRoute.of(matches = true))
        assertEquals(JobRoute.OTHER, JobRoute.of(matches = false))
        assertEquals(Ownerless.WITHDRAWN, JobRoute.UPLOAD.ownerless())
        assertEquals(Ownerless.UNMAPPABLE, JobRoute.OTHER.ownerless())
    }
}
