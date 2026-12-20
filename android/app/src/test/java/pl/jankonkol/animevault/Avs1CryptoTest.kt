package pl.jankonkol.animevault

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.crypto.Avs1Crypto
import pl.jankonkol.animevault.data.vaultJson
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.Random
import java.util.zip.DeflaterOutputStream

class Avs1CryptoTest {
    private val master = ByteArray(32) { it.toByte() }
    private val nonce = ByteArray(12) { (it + 52).toByte() }
    private val header = Avs1Crypto.Header(Avs1Crypto.Kind.HUB_BUNDLE, 42u, 1_700_000_000u, "test-łódź")

    @Test
    fun rfc8439AeadMatchesJcaAndApi26Fallback() {
        val key = hex("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f")
        val iv = hex("070000004041424344454647")
        val aad = hex("50515253c0c1c2c3c4c5c6c7")
        val plain = ("Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, " +
            "sunscreen would be it.").encodeToByteArray()
        val sealed = hex("""
            d31a8d34648e60db7b86afbc53ef7ec2
            a4aded51296e08fea9e2b5a736ee62d6
            3dbea45e8ca9671282fafb69da92728b
            1a71de0a9e060b2905d6a5b67ecd3b36
            92ddbd7f2d778b8c9803aee328091b58
            fab324e4fad675945585808b4831d7bc
            3ff4def08e4b7a9de576d26586cec64b
            61161ae10b594f09e26a7e902ecbd0600691
        """.trimIndent())
        assertArrayEquals(sealed, Avs1Crypto.aead(true, key, iv, aad, plain))
        assertArrayEquals(plain, Avs1Crypto.aead(false, key, iv, aad, sealed))
        assertArrayEquals(sealed, Avs1Crypto.portableAead(true, key, iv, aad, plain))
        assertArrayEquals(plain, Avs1Crypto.portableAead(false, key, iv, aad, sealed))
        sealed[sealed.lastIndex] = (sealed.last().toInt() xor 1).toByte()
        assertThrows(org.bouncycastle.crypto.InvalidCipherTextException::class.java) {
            Avs1Crypto.portableAead(false, key, iv, aad, sealed)
        }
    }

    @Test
    fun rfc5869HkdfMatchesMultiBlockAndEmptySaltVectors() {
        val ikm = ByteArray(22) { 0x0b }
        assertArrayEquals(
            hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"),
            Avs1Crypto.hkdf(ikm, hex("000102030405060708090a0b0c"), hex("f0f1f2f3f4f5f6f7f8f9"), 42),
        )
        assertArrayEquals(
            hex("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8"),
            Avs1Crypto.hkdf(ikm, byteArrayOf(), byteArrayOf(), 42),
        )
    }

    @Test
    fun rustV1ReferenceVectorOpensAndResealsByteForByte() {
        verifyVector("/AVS1-test-vector.json", Avs1Crypto.VERSION_V1)
    }

    @Test
    fun rustV2ReferenceVectorOpensAndResealsByteForByte() {
        verifyVector("/AVS1-v2-test-vector.json", Avs1Crypto.VERSION_V2)
    }

    private fun verifyVector(resource: String, version: Int) {
        val vector = javaClass.getResourceAsStream(resource)!!.use {
            vaultJson.decodeFromString<RustVector>(it.reader().readText())
        }
        val payload = vector.payloadUtf8.encodeToByteArray()
        val key = hex(vector.masterKeyHex)
        val expected = Base64.getDecoder().decode(vector.envelopeBase64)
        val kind = Avs1Crypto.Kind.entries.single { it.wire == vector.kind }
        val reference = Avs1Crypto.Header(kind, vector.sequence, vector.timestamp, vector.deviceId)
        val opened = Avs1Crypto.open(key, expected, kind)
        assertEquals(reference, opened.header)
        assertEquals(version, opened.version)
        assertArrayEquals(payload, opened.payload)
        val vectorNonce = hex(vector.nonceHex)
        val resealed = if (version == Avs1Crypto.VERSION_V1) {
            Avs1Crypto.seal(key, reference, payload, vectorNonce, version)
        } else {
            Avs1Crypto.sealV2(key, reference, payload, vectorNonce) { hex(requireNotNull(vector.zlibBodyHex)) }
        }
        assertArrayEquals(expected, resealed)
    }

    @Test
    fun zlibRoundTripPreservesAllKindsAndUnsignedHeaderFields() {
        val plain = "zążółć ✓".repeat(4096).encodeToByteArray()
        for (kind in Avs1Crypto.Kind.entries) {
            val unsigned = header.copy(kind = kind, sequence = ULong.MAX_VALUE, timestamp = ULong.MAX_VALUE)
            val sealed = Avs1Crypto.seal(master, unsigned, plain)
            assertTrue(sealed.size < plain.size)
            val opened = Avs1Crypto.open(master, sealed, kind, lastSeenSequence = Long.MAX_VALUE.toULong())
            assertEquals(unsigned, opened.header)
            assertEquals(Avs1Crypto.VERSION_V2, opened.version)
            assertArrayEquals(plain, opened.payload)
        }
        val empty = Avs1Crypto.seal(master, header, byteArrayOf())
        assertArrayEquals(byteArrayOf(), Avs1Crypto.open(master, empty, header.kind).payload)
    }

    @Test
    fun incompressibleV2FallsBackToRawAcrossBucketBoundary() {
        val random = Random(23)
        val overhead = 56 + header.deviceId.encodeToByteArray().size
        for ((size, bucket) in listOf(4091 to 4096, 4092 to 8192)) {
            val payload = ByteArray(size).also(random::nextBytes)
            val sealed = Avs1Crypto.seal(master, header, payload)
            assertEquals(overhead + bucket, sealed.size)
            assertArrayEquals(payload, Avs1Crypto.open(master, sealed, header.kind).payload)
        }
    }

    @Test
    fun tamperingWithAnyHeaderCiphertextOrTagByteIsRejected() {
        val sealed = Avs1Crypto.seal(master, header, "Synthetic fixture".encodeToByteArray(), nonce)
        for (index in sealed.indices) {
            val corrupt = sealed.copyOf()
            corrupt[index] = (corrupt[index].toInt() xor 1).toByte()
            assertThrows("Expected rejection at byte $index", IllegalArgumentException::class.java) {
                Avs1Crypto.open(master, corrupt, header.kind)
            }
        }
        assertThrows(Avs1Crypto.InvalidEnvelope::class.java) {
            Avs1Crypto.open(ByteArray(32) { 0x42 }, sealed, header.kind)
        }
        assertThrows(Avs1Crypto.InvalidEnvelope::class.java) {
            Avs1Crypto.open(master, sealed, Avs1Crypto.Kind.CLIENT_DELTA)
        }
        assertThrows(Avs1Crypto.InvalidEnvelope::class.java) {
            Avs1Crypto.open(master, sealed + byteArrayOf(0), header.kind)
        }
    }

    @Test
    fun opensOnlySequencesStrictlyAboveLastSeen() {
        val sealed = Avs1Crypto.seal(master, header, byteArrayOf(0), nonce)
        assertEquals(header, Avs1Crypto.open(master, sealed, header.kind, 41u).header)
        for (lastSeen in listOf(42uL, 43uL)) {
            val error = assertThrows(Avs1Crypto.Rollback::class.java) { Avs1Crypto.open(master, sealed, header.kind, lastSeen) }
            assertEquals(42uL, error.sequence)
            assertEquals(lastSeen, error.lastSeen)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Avs1Crypto.seal(master, header.copy(sequence = 0u), byteArrayOf(0), nonce)
        }
    }

    @Test
    fun rejectsAuthenticatedZipBombAfter64MiBAndMalformedZlib() {
        val buffer = ByteArray(8192)
        val compressed = ByteArrayOutputStream().also { out ->
            DeflaterOutputStream(out).use { writer ->
                repeat(Avs1Crypto.MAX_PAYLOAD_BYTES / buffer.size) { writer.write(buffer) }
                writer.write(0)
            }
        }.toByteArray()
        val oversized = sealPrecompressed(compressed)
        val error = assertThrows(Avs1Crypto.InvalidEnvelope::class.java) { Avs1Crypto.open(master, oversized, header.kind) }
        assertTrue(error.message!!.contains("exceeds limit"))
        assertThrows(Avs1Crypto.InvalidEnvelope::class.java) {
            Avs1Crypto.open(master, sealPrecompressed(compressed.copyOf(4)), header.kind)
        }
        val otherwiseValid = ByteArrayOutputStream().also { out ->
            DeflaterOutputStream(out).use { it.write(1) }
        }.toByteArray()
        assertThrows(Avs1Crypto.InvalidEnvelope::class.java) {
            Avs1Crypto.open(master, sealPrecompressed(otherwiseValid + byteArrayOf(0)), header.kind)
        }
    }

    @Test
    fun rejectsAuthenticatedInvalidV2Flags() {
        for (flags in listOf(0x07, 0x01)) {
            assertFrameRejected(v2Frame(byteArrayOf(), flags), "flags")
        }
    }

    @Test
    fun rejectsAuthenticatedNonzeroPaddingAndInvalidBucket() {
        assertFrameRejected(v2Frame(byteArrayOf()).apply { this[lastIndex] = 1 }, "padding")
        assertFrameRejected(v2Frame(byteArrayOf()).copyOf(8192), "bucket length")
        assertFrameRejected(v2Frame(byteArrayOf()).apply { this[4] = -1 }, "body")
    }

    @Test
    fun invalidTagIsRejectedBeforeV2FrameParsing() {
        val envelope = sealFrame(v2Frame(byteArrayOf(), flags = 0xff))
        envelope[envelope.lastIndex] = (envelope.last().toInt() xor 1).toByte()
        val error = assertThrows(Avs1Crypto.InvalidEnvelope::class.java) {
            Avs1Crypto.open(master, envelope, header.kind)
        }
        assertTrue(error.message!!.contains("authentication"))
    }

    private fun assertFrameRejected(frame: ByteArray, expectedReason: String) {
        val error = assertThrows(Avs1Crypto.InvalidEnvelope::class.java) {
            Avs1Crypto.open(master, sealFrame(frame), header.kind)
        }
        assertTrue(error.message!!.contains(expectedReason))
    }

    private fun v2Frame(body: ByteArray, flags: Int = 0x02): ByteArray =
        ByteBuffer.allocate((5 + body.size + 4095) / 4096 * 4096).order(ByteOrder.LITTLE_ENDIAN)
            .put(flags.toByte()).putInt(body.size).put(body).array()

    private fun sealPrecompressed(compressed: ByteArray): ByteArray = sealFrame(v2Frame(compressed, flags = 0x03))

    private fun sealFrame(frame: ByteArray): ByteArray {
        val device = header.deviceId.encodeToByteArray()
        val aad = ByteBuffer.allocate(40 + device.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("AVS1".encodeToByteArray()).putShort(2).put(header.kind.wire.toByte())
            .putLong(header.sequence.toLong()).putLong(header.timestamp.toLong())
            .put(device.size.toByte()).put(device).put(nonce).putInt(frame.size).array()
        val key = Avs1Crypto.hkdf(master, nonce + device, "AVS1-AEAD-v1".encodeToByteArray(), 32)
        return aad + Avs1Crypto.aead(true, key, nonce, aad, frame)
    }

    @Serializable
    private data class RustVector(
        val masterKeyHex: String,
        val kind: Int,
        val sequence: ULong,
        val timestamp: ULong,
        @SerialName("deviceID") val deviceId: String,
        val nonceHex: String,
        val payloadUtf8: String,
        val envelopeBase64: String,
        val zlibBodyHex: String? = null,
    )
}

internal fun hex(value: String): ByteArray =
    value.filterNot(Char::isWhitespace).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
