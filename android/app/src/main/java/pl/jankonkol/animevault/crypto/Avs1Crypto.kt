package pl.jankonkol.animevault.crypto

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.security.GeneralSecurityException
import java.security.InvalidAlgorithmParameterException
import java.security.InvalidKeyException
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.NoSuchPaddingException
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

object Avs1Crypto {
    private val magic = byteArrayOf(0x41, 0x56, 0x53, 0x31)
    private val info = "AVS1-AEAD-v1".encodeToByteArray()
    private val random = SecureRandom()
    const val VERSION_V1 = 1
    const val VERSION_V2 = 2
    private const val FRAME_HEADER_SIZE = 5
    private const val PADDING_BUCKET = 4096
    private const val FLAG_ZLIB = 0x01
    private const val FLAG_PADDED = 0x02
    private const val FRAME_FLAGS = FLAG_ZLIB or FLAG_PADDED
    private const val NONCE_SIZE = 12
    private const val TAG_SIZE = 16
    private const val MAX_DEVICE_ID_BYTES = 64
    private const val FIXED_HEADER_SIZE = 40
    const val MAX_PAYLOAD_BYTES = 64 * 1024 * 1024
    const val MAX_ENVELOPE_BYTES = MAX_PAYLOAD_BYTES + FIXED_HEADER_SIZE + MAX_DEVICE_ID_BYTES + TAG_SIZE

    enum class Kind(val wire: Int) { HUB_BUNDLE(1), CLIENT_DELTA(2), KNOWLEDGE_PACK(3) }

    data class Header(val kind: Kind, val sequence: ULong, val timestamp: ULong, val deviceId: String)
    data class Opened(val header: Header, val payload: ByteArray, val version: Int)

    internal class PayloadTooLarge(message: String) : IllegalArgumentException(message)

    class InvalidEnvelope(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)
    class Rollback(val sequence: ULong, val lastSeen: ULong) :
        IllegalArgumentException("AVS1 sequence is at or below the accepted sequence")

    fun seal(
        masterKey: ByteArray,
        header: Header,
        payload: ByteArray,
        nonce: ByteArray = ByteArray(NONCE_SIZE).also(random::nextBytes),
        version: Int = VERSION_V2,
    ): ByteArray = when (version) {
        VERSION_V1 -> sealWirePayload(masterKey, header, nonce, version, payload)
        VERSION_V2 -> sealV2(masterKey, header, payload, nonce, ::deflateIfSmaller)
        else -> throw InvalidEnvelope("Unsupported AVS1 version")
    }

    // The specification's exact-byte fixture uses a different zlib encoder.
    internal fun sealV2(
        masterKey: ByteArray, header: Header, payload: ByteArray, nonce: ByteArray,
        compress: (ByteArray) -> ByteArray?,
    ): ByteArray {
        if (payload.size > MAX_PAYLOAD_BYTES) throw PayloadTooLarge("AVS1 payload exceeds limit")
        val compressed = compress(payload)?.takeIf { it.size < payload.size }
        val body = compressed ?: payload
        val frameSize = bucketSize(body.size)
        if (frameSize > MAX_PAYLOAD_BYTES) throw PayloadTooLarge("AVS1 ciphertext exceeds limit")
        val flags = if (compressed == null) FLAG_PADDED else FRAME_FLAGS
        val frame = ByteBuffer.allocate(frameSize).order(ByteOrder.LITTLE_ENDIAN)
            .put(flags.toByte()).putInt(body.size).put(body).array()
        return sealWirePayload(masterKey, header, nonce, VERSION_V2, frame)
    }

    private fun sealWirePayload(
        masterKey: ByteArray, header: Header, nonce: ByteArray, version: Int, wirePayload: ByteArray,
    ): ByteArray {
        require(masterKey.size == 32 && nonce.size == NONCE_SIZE)
        require(header.sequence > 0uL)
        require(wirePayload.size <= MAX_PAYLOAD_BYTES) { "AVS1 ciphertext exceeds limit" }
        val device = header.deviceId.encodeToByteArray(throwOnInvalidSequence = true)
        require(device.size <= MAX_DEVICE_ID_BYTES)
        val aad = ByteBuffer.allocate(FIXED_HEADER_SIZE + device.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(magic).putShort(version.toShort()).put(header.kind.wire.toByte())
            .putLong(header.sequence.toLong()).putLong(header.timestamp.toLong())
            .put(device.size.toByte()).put(device).put(nonce).putInt(wirePayload.size).array()
        val key = hkdf(masterKey, nonce + device, info, 32)
        return try {
            aad + aead(true, key, nonce, aad, wirePayload)
        } finally {
            key.fill(0)
        }
    }

    fun open(
        masterKey: ByteArray,
        envelope: ByteArray,
        expectedKind: Kind,
        lastSeenSequence: ULong = 0u,
    ): Opened {
        require(masterKey.size == 32)
        val parsed = parse(envelope)
        val header = parsed.header
        if (header.kind != expectedKind) throw InvalidEnvelope("Unexpected AVS1 kind")
        if (header.sequence <= lastSeenSequence) throw Rollback(header.sequence, lastSeenSequence)
        val key = hkdf(masterKey, parsed.nonce + parsed.device, info, 32)
        val wirePayload = try {
            aead(
                false, key, parsed.nonce, envelope.copyOf(parsed.headerSize),
                envelope, parsed.headerSize,
            )
        } catch (error: GeneralSecurityException) {
            throw InvalidEnvelope("AVS1 authentication failed", error)
        } catch (error: InvalidCipherTextException) {
            throw InvalidEnvelope("AVS1 authentication failed", error)
        } finally {
            key.fill(0)
        }
        val payload = if (parsed.version == VERSION_V2) openFrame(wirePayload) else wirePayload
        return Opened(header, payload, parsed.version)
    }

    private fun openFrame(frame: ByteArray): ByteArray {
        if (frame.size < FRAME_HEADER_SIZE) throw InvalidEnvelope("Incomplete AVS1 v2 frame")
        val buffer = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
        val flags = buffer.get().toUByte().toInt()
        if ((flags and FRAME_FLAGS.inv()) != 0 || (flags and FLAG_PADDED) == 0) {
            throw InvalidEnvelope("Invalid AVS1 v2 flags")
        }
        val bodySize = buffer.int
        if (bodySize !in 0..buffer.remaining() || frame.size != bucketSize(bodySize)) {
            throw InvalidEnvelope("Invalid AVS1 v2 body or bucket length")
        }
        val bodyEnd = FRAME_HEADER_SIZE + bodySize
        for (index in bodyEnd until frame.size) {
            if (frame[index] != 0.toByte()) throw InvalidEnvelope("Non-zero AVS1 v2 padding")
        }
        if ((flags and FLAG_ZLIB) != 0) return inflate(frame, FRAME_HEADER_SIZE, bodySize)
        return frame.copyOfRange(FRAME_HEADER_SIZE, bodyEnd)
    }

    private fun bucketSize(bodySize: Int): Int =
        (FRAME_HEADER_SIZE + bodySize + PADDING_BUCKET - 1) / PADDING_BUCKET * PADDING_BUCKET

    /** Header fields are untrusted until open authenticates the envelope. */
    fun inspect(envelope: ByteArray): Header = parse(envelope).header

    private data class Parsed(
        val header: Header, val device: ByteArray, val nonce: ByteArray, val headerSize: Int, val version: Int,
    )

    private fun parse(envelope: ByteArray): Parsed {
        if (envelope.size !in (FIXED_HEADER_SIZE + TAG_SIZE)..MAX_ENVELOPE_BYTES) {
            throw InvalidEnvelope("Invalid AVS1 envelope length")
        }
        val buffer = ByteBuffer.wrap(envelope).order(ByteOrder.LITTLE_ENDIAN)
        val actualMagic = ByteArray(magic.size).also { buffer.get(it) }
        val version = buffer.short.toInt()
        if (!actualMagic.contentEquals(magic) || version !in VERSION_V1..VERSION_V2) {
            throw InvalidEnvelope("Unsupported AVS1 magic or version")
        }
        val kindByte = buffer.get().toUByte().toInt()
        val kind = Kind.entries.firstOrNull { it.wire == kindByte }
            ?: throw InvalidEnvelope("Unsupported AVS1 kind")
        val sequence = buffer.long.toULong()
        val timestamp = buffer.long.toULong()
        val deviceSize = buffer.get().toUByte().toInt()
        if (deviceSize > MAX_DEVICE_ID_BYTES || envelope.size < FIXED_HEADER_SIZE + deviceSize + TAG_SIZE) {
            throw InvalidEnvelope("Invalid AVS1 device ID length")
        }
        val device = ByteArray(deviceSize).also { buffer.get(it) }
        val deviceId = try {
            device.decodeToString(throwOnInvalidSequence = true)
        } catch (error: CharacterCodingException) {
            throw InvalidEnvelope("Invalid AVS1 device ID encoding", error)
        }
        val nonce = ByteArray(NONCE_SIZE).also { buffer.get(it) }
        val length = buffer.int.toUInt()
        if (length > MAX_PAYLOAD_BYTES.toUInt() || buffer.remaining() != length.toInt() + TAG_SIZE) {
            throw InvalidEnvelope("Invalid AVS1 ciphertext length")
        }
        return Parsed(Header(kind, sequence, timestamp, deviceId), device, nonce, buffer.position(), version)
    }

    internal fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, size: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        require(size in 0..(255 * mac.macLength))
        mac.init(SecretKeySpec(salt.ifEmptySalt(mac.macLength), "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        return try {
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            val output = ByteArray(size)
            var previous = ByteArray(0)
            var offset = 0
            var counter = 1
            while (offset < size) {
                mac.update(previous)
                mac.update(info)
                mac.update(counter.toByte())
                previous.fill(0)
                previous = mac.doFinal()
                val count = minOf(previous.size, size - offset)
                previous.copyInto(output, offset, endIndex = count)
                offset += count
                counter++
            }
            previous.fill(0)
            output
        } finally {
            prk.fill(0)
        }
    }

    private fun ByteArray.ifEmptySalt(size: Int) = if (isEmpty()) ByteArray(size) else this

    internal fun aead(
        encrypt: Boolean,
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        input: ByteArray,
        offset: Int = 0,
    ): ByteArray {
        // Both JCA and the API 26/27 fallback verify the tag in constant time.
        val cipher = try {
            Cipher.getInstance("ChaCha20-Poly1305")
        } catch (_: NoSuchAlgorithmException) {
            return portableAead(encrypt, key, nonce, aad, input, offset)
        } catch (_: NoSuchPaddingException) {
            return portableAead(encrypt, key, nonce, aad, input, offset)
        }
        try {
            cipher.init(
                if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce),
            )
        } catch (_: InvalidAlgorithmParameterException) {
            return portableAead(encrypt, key, nonce, aad, input, offset)
        } catch (_: InvalidKeyException) {
            return portableAead(encrypt, key, nonce, aad, input, offset)
        }
        cipher.updateAAD(aad)
        return cipher.doFinal(input, offset, input.size - offset)
    }

    internal fun portableAead(
        encrypt: Boolean,
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        input: ByteArray,
        offset: Int = 0,
    ): ByteArray {
        val cipher = ChaCha20Poly1305()
        cipher.init(encrypt, AEADParameters(KeyParameter(key), TAG_SIZE * 8, nonce, aad))
        val length = input.size - offset
        val output = ByteArray(cipher.getOutputSize(length))
        val processed = cipher.processBytes(input, offset, length, output, 0)
        cipher.doFinal(output, processed)
        return output
    }

    private fun deflateIfSmaller(payload: ByteArray): ByteArray? {
        val compressor = Deflater(6)
        try {
            compressor.setInput(payload)
            compressor.finish()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (!compressor.finished()) {
                val count = compressor.deflate(buffer)
                if (count >= payload.size - out.size()) return null
                out.write(buffer, 0, count)
            }
            return out.toByteArray()
        } finally {
            compressor.end()
        }
    }

    internal fun inflate(compressed: ByteArray, offset: Int = 0, length: Int = compressed.size): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(compressed, offset, length)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count > MAX_PAYLOAD_BYTES - out.size()) {
                    throw InvalidEnvelope("AVS1 decompressed payload exceeds limit")
                }
                if (count == 0 && !inflater.finished()) {
                    throw InvalidEnvelope("Incomplete AVS1 zlib stream")
                }
                out.write(buffer, 0, count)
            }
            if (inflater.remaining != 0) throw InvalidEnvelope("Trailing bytes after AVS1 zlib stream")
            return out.toByteArray()
        } catch (error: DataFormatException) {
            throw InvalidEnvelope("Invalid AVS1 zlib stream", error)
        } finally {
            inflater.end()
        }
    }
}
