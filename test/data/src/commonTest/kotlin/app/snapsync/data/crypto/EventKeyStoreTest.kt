package app.snapsync.data.crypto

import app.snapsync.data.RecordingSecureStore
import app.snapsync.domain.event.KeyMaterial
import app.snapsync.domain.event.KeyRead
import app.snapsync.domain.event.KeyToKeep
import app.snapsync.domain.membership.ConfirmedNotJoined
import app.snapsync.domain.membership.LeftMembership
import app.snapsync.domain.membership.MintsConfirmedNotJoined
import app.snapsync.domain.membership.MintsLeftMembership
import app.snapsync.domain.program.InvalidProgramState
import app.snapsync.format.EventKeyText
import app.snapsync.inbound.CompositionOnly
import app.snapsync.inbound.Log
import app.snapsync.inbound.LogLevel
import app.snapsync.inbound.LogLine
import app.snapsync.inbound.LogWriter
import app.snapsync.mock.BuildInfoMock
import app.snapsync.mock.BuildNewEvents
import app.snapsync.mock.fakeCrypto
import app.snapsync.ports.Crypto
import app.snapsync.ports.EncryptionSlots
import app.snapsync.ports.NewEvents
import app.snapsync.ports.SecureStoreRead
import app.snapsync.ports.StoredProtection
import app.snapsync.testids.testEventId
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

private val SLOT = EncryptionSlots.EVENT_KEY
private const val EVENT = "11111111-1111-4111-8111-111111111111"

/**
 * The joined event's key on this device (capabilities `invite-link`, `sync-status`): kept in the one shared slot, read
 * again at every entry, and what it holds told apart — a key, nothing, something that is no key, or a store that does
 * not answer. A locked phone is never "no key", and the slot's content is never logged.
 */
@OptIn(CompositionOnly::class, KeyMaterial::class)
class EventKeyStoreTest {

    private val lines = mutableListOf<LogLine>()

    @BeforeTest
    fun record() {
        Log.install(
            listOf(object : LogWriter {
                override fun write(line: LogLine) {
                    lines += line
                }
            }),
        )
    }

    @AfterTest
    fun stop() {
        Log.install(emptyList())
    }

    private fun warnings() = lines.filter { it.tag == "EventKeyStore" && it.level == LogLevel.WARN }

    private val ids = EventKeyIds(fakeCrypto())
    private val secure = RecordingSecureStore()
    private val keys = EventKeyStore(secure, ids)

    private fun found(text: String) = SecureStoreRead.Found(text, StoredProtection.BACKGROUND_READABLE)

    @Test
    fun `a kept key reads back with its id, and nothing kept reads as none`() {
        assertEquals(KeyRead.Absent, keys.state.value, "seeded at the first read")
        val key = ids.mint()
        secure.answers[SLOT] = found(EventKeyText.encode(key.key))
        val kept = assertIs<KeyRead.Kept>(keys.reload())
        assertEquals(key.key, kept.key.key)
        assertEquals(key.id, kept.key.id)
        assertSame(kept, keys.state.value)
    }

    @Test
    fun `a locked phone is unreadable, never no key`() {
        secure.answers[SLOT] = SecureStoreRead.Unavailable("OSStatus -25308")
        assertEquals(KeyRead.Unreadable, keys.state.value)
        assertEquals(KeyRead.Unreadable, keys.reload())
    }

    @Test
    fun `a slot holding no key is invalid, said once and naming nothing of it`() {
        secure.answers[SLOT] = found("not-a-key")
        assertEquals(KeyRead.Invalid, keys.state.value)
        assertEquals(KeyRead.Invalid, keys.reload())
        assertEquals(1, warnings().size, "once, when the slot turns to it")
        assertTrue(warnings().none { line -> "not-a-key" in line.toString() })

        secure.answers.remove(SLOT)
        keys.reload()
        secure.answers[SLOT] = found("still-not-a-key")
        assertEquals(KeyRead.Invalid, keys.reload())
        assertEquals(2, warnings().size, "again when it turns to it again, from none kept")

        secure.answers[SLOT] = found(EventKeyText.encode(ids.mint().key))
        keys.reload()
        secure.answers[SLOT] = found("not-a-key")
        keys.reload()
        secure.answers[SLOT] = SecureStoreRead.Unavailable("locked")
        keys.reload()
        secure.answers[SLOT] = found("not-a-key")
        keys.reload()
        assertEquals(4, warnings().size, "from a key, and from a locked store")
    }

    @Test
    fun `a join keeps its event's key, and its evidence names the event`() {
        val key = ids.mint()
        val kept = assertIs<KeepWrite.Kept>(keys.keep(KeyToKeep.Key(key), testEventId(EVENT)))
        assertEquals(testEventId(EVENT), kept.evidence.event)
        assertEquals(listOf(EventKeyText.encode(key.key)), secure.writesTo(SLOT))
        assertEquals(key.id, assertIs<KeyRead.Kept>(keys.state.value).key.id)
    }

    @Test
    fun `a key the store refuses fails the join, and the slot is read again`() {
        secure.refuseWrites = true
        val refused = assertIs<KeepWrite.Refused>(keys.keep(KeyToKeep.Key(ids.mint()), testEventId(EVENT)))
        assertEquals("OSStatus -25308", refused.detail)
        assertEquals(KeyRead.Absent, keys.state.value)
    }

    @Test
    fun `a plain event's join clears the slot, and a refused clear does not fail it`() {
        secure.answers[SLOT] = found(EventKeyText.encode(ids.mint().key))
        assertIs<KeepWrite.Kept>(keys.keep(KeyToKeep.None, testEventId(EVENT)))
        assertEquals(KeyRead.Absent, keys.state.value)

        secure.answers[SLOT] = found(EventKeyText.encode(ids.mint().key))
        secure.refuseDeletes = true
        assertIs<KeepWrite.Kept>(keys.keep(KeyToKeep.None, testEventId(EVENT)))
        assertIs<KeyRead.Kept>(keys.state.value, "what the slot still holds — inert: no membership names it")
    }

    @OptIn(MintsLeftMembership::class, MintsConfirmedNotJoined::class)
    @Test
    fun `a leave and a sweep each forget the key`() {
        for (forget in listOf<() -> KeyRead>(
            { keys.forget(LeftMembership(testEventId(EVENT))) },
            { keys.forget(ConfirmedNotJoined()) },
        )) {
            secure.answers[SLOT] = found(EventKeyText.encode(ids.mint().key))
            keys.reload()
            assertEquals(KeyRead.Absent, forget())
            assertEquals(KeyRead.Absent, keys.state.value)
        }
        assertEquals(2, secure.deletes.count { it == SLOT })
    }

    @Test
    fun `a key's id is its derivation's, and a mint is a fresh key`() {
        val one = ids.mint()
        val other = ids.mint()
        assertNotEquals(one.key, other.key)
        assertEquals(one.id, ids.identify(one.key).id)
        assertEquals(16, one.id.value.length, "the format's 8-byte id, in hex")
        assertContentEquals(one.key.bytes(), EventKeyText.decode(EventKeyText.encode(one.key))?.bytes())
        val short = EventKeyIds(object : Crypto by fakeCrypto() {
            override fun randomBytes(count: Int): ByteArray = ByteArray(count - 1)
        })
        assertFailsWith<InvalidProgramState> { short.mint() }
    }

    @Test
    fun `a new event is encrypted under a fresh key unless the build creates plain ones`() {
        fun keys(created: NewEvents) = NewEventKeys(ids, BuildInfoMock(newEvents = BuildNewEvents(created)).port())
        assertIs<NewEventKey.Encrypted>(keys(NewEvents.ENCRYPTED).forNewEvent())
        assertEquals(NewEventKey.Plain, keys(NewEvents.PLAIN).forNewEvent())
    }
}
