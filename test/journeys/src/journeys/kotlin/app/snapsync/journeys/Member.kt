package app.snapsync.journeys

import app.snapsync.contracts.attest.DeviceTokens
import app.snapsync.contracts.attest.SoftwareKeyAttestation
import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.asset.FileBinding
import app.snapsync.domain.asset.ResourceRole
import app.snapsync.domain.device.DeviceId
import app.snapsync.domain.event.EventId
import app.snapsync.domain.event.EventKey
import app.snapsync.domain.event.KeyMaterial
import app.snapsync.format.EncryptedFileFormat
import app.snapsync.format.FileHead
import app.snapsync.format.Hmac
import app.snapsync.format.ResourceRoleText
import app.snapsync.format.SealedMetaFormat
import app.snapsync.http.KtorHttpTransport
import app.snapsync.wire.api.Limits
import app.snapsync.wire.models.Manifest
import app.snapsync.wire.models.ManifestAsset
import app.snapsync.wire.models.ManifestResource
import app.snapsync.wire.models.Role
import app.snapsync.wire.runtime.WireJson
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The journeys' second member (`docs/testing.md`, "Journeys: the contracts' safety net"):
 * a device the backend cannot tell from a real one, played over the backend's public HTTP surface ONLY.
 *
 * It joins, uploads and publishes exactly as a device's uploader addresses those routes, with real JPEG bytes — sealed
 * under the event's key when the event is encrypted, as every member's upload is — so the app's download of its photos
 * ends in a real PhotoKit import. The payloads are built from `:core:wire`'s types, so a change to the wire breaks
 * this compile rather than drifting from what the app sends.
 *
 * It attests as a device does — a challenge, a software Android key's chain over it, the backend's mint — which the
 * local backend's `any` trust accepts, and carries its token on every request it makes for itself.
 */
class Member(private val http: HttpClient, backend: String) {
    private val backend = backend.trimEnd('/')
    val deviceId: String = UUID.randomUUID().toString()
    private val tokens =
        DeviceTokens(KtorHttpTransport(http), this.backend, ::SoftwareKeyAttestation, { SERVED_VERSION })

    /** The joined event's key, as its invite carried it — `null` for a plain event. */
    private var eventKey: ByteArray? = null

    /** Joins [eventId], keeping [key] — the key its invite carries — to seal every upload with, as a device does. */
    @OptIn(KeyMaterial::class)
    suspend fun join(eventId: String, key: EventKey?) {
        eventKey = key?.bytes()
        val token = token()
        checked("join $deviceId", http.put("$backend/events/$eventId/devices/$deviceId") { served(token) })
    }

    /** Uploads [count] real photos captured at [creationDate] and publishes them; answers their asset ids. */
    suspend fun share(eventId: String, count: Int, creationDate: String): Set<AssetId> =
        share(
            eventId,
            List(count) { listOf(Part(ResourceRole.PRIMARY, "image/jpeg", FILENAME, JPEG)) },
            creationDate,
        ).toSet()

    /**
     * Uploads [photos] — each the parts ONE photo is made of, as a device uploads it: a still, a Live Photo's still and
     * movie, a motion photo's single file — captured at [creationDate], and publishes them; answers their asset ids in
     * order.
     */
    suspend fun share(eventId: String, photos: List<List<Part>>, creationDate: String): List<AssetId> {
        val ids = photos.map { parts ->
            // The canonical id an iOS device mints for a PhotoKit local identifier.
            val assetId = AssetId.parse("${UUID.randomUUID().toString().uppercase()}_L0_001")!!
            parts.forEach { upload(eventId, assetId, it) }
            assetId to parts
        }
        val assets = ids.map { (assetId, parts) ->
            ManifestAsset(assetId.value, creationDate, parts.map { it.resource() })
        }
        // The backend refuses a manifest without a version; 0 is always admitted (equal is, and a join clears it).
        val manifest = Manifest(requireNotNull(DeviceId.parse(deviceId)).value, assets, version = 0, `final` = false)
        val token = token()
        checked(
            "publish manifest",
            http.put("$backend/events/$eventId/devices/$deviceId/manifest") {
                served(token)
                contentType(ContentType.Application.Json)
                setBody(WireJson.encodeToString(Manifest.serializer(), manifest))
            },
        )
        return ids.map { it.first }
    }

    /** One file of a photo, as a device uploads it: its [role], [contentType], camera [filename] and [bytes]. */
    class Part(val role: ResourceRole, val contentType: String, val filename: String, val bytes: ByteArray) {
        fun resource() =
            ManifestResource(
                role = Role.fromValue(ResourceRoleText.of(role)) ?: error("no described role for $role"),
                contentType = contentType,
            )
    }

    private suspend fun upload(eventId: String, assetId: AssetId, part: Part) {
        val token = token()
        checked(
            "upload $assetId ${ResourceRoleText.of(part.role)}",
            http.put(
                "$backend/events/$eventId/files/devices/$deviceId/$assetId/${ResourceRoleText.of(
                    part.role,
                )}?filename=${eventKey?.let { sealedName(it, eventId, assetId, part) } ?: part.filename}",
            ) {
                served(token)
                contentType(ContentType.parse(part.contentType))
                setBody(eventKey?.let { sealed(it, eventId, assetId, part) } ?: part.bytes)
            },
        )
    }

    /**
     * [part]'s name sealed for that one photo (decision record `changes/seal-file-names`), as a member's device sends it
     * into an encrypted event: the sealed metadata format's envelope under the photo's own derived key.
     */
    private fun sealedName(key: ByteArray, eventId: String, assetId: AssetId, part: Part): String {
        val hmac = jdkHmac()
        val binding = FileBinding(EventId.parse(eventId)!!, DeviceId.parse(deviceId)!!, assetId, part.role)
        val nonce = ByteArray(SealedMetaFormat.NONCE_LENGTH).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(SealedMetaFormat.fileNameKeyOf(key, binding, hmac), "AES"),
            GCMParameterSpec(SealedMetaFormat.TAG_LENGTH * Byte.SIZE_BITS, nonce),
        )
        val plaintext = SealedMetaFormat.plaintextOf(SealedMetaFormat.recordNamed(part.filename))
        return SealedMetaFormat.encode(nonce, cipher.doFinal(plaintext))
    }

    private fun jdkHmac() = object : Hmac {
        override fun mac(key: ByteArray, message: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(message)
    }

    /**
     * [part]'s bytes in the encrypted file format (`docs/storage.md`, "The encrypted file format"), as a member's
     * device seals it: the format's own derivations from `:core:format`, over the JDK's HMAC-SHA256 and AES-256-GCM —
     * the primitives the JVM's `Crypto` binds.
     */
    private fun sealed(key: ByteArray, eventId: String, assetId: AssetId, part: Part): ByteArray {
        val plain = part.bytes
        val hmac = jdkHmac()
        val random = SecureRandom()
        val head = FileHead.of(
            keyId = EncryptedFileFormat.keyIdOf(key, hmac),
            salt = ByteArray(EncryptedFileFormat.SALT_LENGTH).also(random::nextBytes),
            noncePrefix = ByteArray(EncryptedFileFormat.NONCE_PREFIX_LENGTH).also(random::nextBytes),
        )!!
        val associated = EncryptedFileFormat.associatedData(
            FileBinding(EventId.parse(eventId)!!, DeviceId.parse(deviceId)!!, assetId, part.role),
        )
        val fileKey = SecretKeySpec(EncryptedFileFormat.fileKeyOf(key, head.salt, associated, hmac), "AES")
        var file = EncryptedFileFormat.encodeHead(head)
        var offset = 0
        var segment = 0
        do {
            val end = minOf(plain.size, offset + EncryptedFileFormat.plaintextSegmentLength(segment))
            val last = end == plain.size
            val nonce = EncryptedFileFormat.segmentNonce(head.noncePrefix, segment, last)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                fileKey,
                GCMParameterSpec(EncryptedFileFormat.TAG_LENGTH * Byte.SIZE_BITS, nonce),
            )
            file += cipher.doFinal(plain, offset, end - offset)
            offset = end
            segment++
        } while (!last)
        return file
    }

    /** This member's token, minted once. */
    private suspend fun token(): String = tokens.tokenFor(deviceId)

    /** The version every request declares, and this member's [token]. */
    private fun HttpRequestBuilder.served(token: String) {
        header(Limits.VERSION_HEADER, SERVED_VERSION)
        header("Authorization", "Bearer $token")
    }

    private suspend fun checked(step: String, response: HttpResponse): HttpResponse {
        check(response.status.isSuccess()) {
            "the member's '$step' was refused by the backend: HTTP ${response.status.value} ${response.bodyAsText()}"
        }
        return response
    }

    private companion object {
        const val FILENAME = "IMG_0001.JPG"
        const val SERVED_VERSION = "99.0"

        /** A real 16×16 JPEG — the smallest ordinary photo a library accepts, so the app's import is a real one. */
        val JPEG: ByteArray = checkNotNull(Member::class.java.getResourceAsStream("/member.jpg")) {
            "member.jpg is missing from the journeys' resources"
        }.use { it.readBytes() }
    }
}
