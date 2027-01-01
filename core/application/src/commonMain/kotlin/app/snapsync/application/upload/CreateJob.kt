package app.snapsync.application.upload

import app.snapsync.application.EntryPointCall
import app.snapsync.data.upload.CreateAnswer
import app.snapsync.data.upload.UploadTier
import app.snapsync.domain.upload.Contributor
import app.snapsync.domain.upload.UploadPass
import app.snapsync.domain.upload.UploadRow
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log

private val log = Log("CreateJob")

/** What one creation says about the ones after it. */
sealed interface JobOutcome {
    /** The next row's turn, whether or not this one got its job. */
    data object GoesOn : JobOutcome

    /**
     * No later row is tried, and the pass came to [pass]: the platform took no more — work remains — or this phone
     * holds no proof, so every later row would wait for the same reason (change `withhold-unverified-uploads`).
     */
    class EndsPass(val pass: UploadPass) : JobOutcome

    companion object {
        /** What [answer] says. */
        internal fun of(answer: CreateAnswer): JobOutcome = when (answer) {
            CreateAnswer.Full -> EndsPass(UploadPass.WORK_LEFT)
            is CreateAnswer.Unverified -> EndsPass(UploadPass.UNVERIFIED)
            else -> GoesOn
        }
    }
}

/**
 * **Create one upload's job**, and record it: one step the tier makes non-cancellable. The platform's refusal is the
 * one signal that work remains; it alone knows how many jobs it takes, and on the app's tier that same limit bounds the
 * staged files on disk.
 */
class CreateJob(private val tier: UploadTier) {
    @EntryPointCall
    suspend operator fun invoke(contributor: Contributor, located: Located.Ready): JobOutcome {
        val answer = tier.create(contributor, located.row, located.from)
        logged(located.row, answer)
        return JobOutcome.of(answer)
    }

    private suspend fun logged(row: UploadRow.Discovered, answer: CreateAnswer) = when (answer) {
        CreateAnswer.Full -> log.w("job limit reached — deferring the rest", "key" of row.key)
        is CreateAnswer.Unverified -> log.w("no proof is held — nothing is sent until verified", "key" of row.key)
        else -> log.i("job create answered", "key" of row.key, "answer" of answer)
    }
}
