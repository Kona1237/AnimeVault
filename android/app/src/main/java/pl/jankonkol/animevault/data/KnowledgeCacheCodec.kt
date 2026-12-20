package pl.jankonkol.animevault.data

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/** Local only. AKZ1 + big-endian UTF-8 length + one checksummed zlib stream. */
internal object KnowledgeCacheCodec {
    private const val MAGIC = 0x414B5A31
    private const val HEADER = 8
    // Allow room for the local receipt around a 64 MiB Hub payload.
    private const val LIMIT = 65 * 1024 * 1024

    fun encode(json: String, limit: Int = LIMIT): ByteArray {
        val raw = json.encodeToByteArray()
        if (raw.size > limit) throw IOException("Knowledge cache exceeds limit")
        if (raw.size < 4096) return raw
        val bytes = ByteArrayOutputStream()
        val header = DataOutputStream(bytes)
        header.writeInt(MAGIC)
        header.writeInt(raw.size)
        val compressor = Deflater(Deflater.BEST_SPEED)
        try {
            compressor.setInput(raw)
            compressor.finish()
            val block = ByteArray(16384)
            while (!compressor.finished()) {
                val count = compressor.deflate(block)
                if (count == 0 || bytes.size() + count >= raw.size) return raw
                bytes.write(block, 0, count)
            }
            return bytes.toByteArray()
        } finally {
            compressor.end()
        }
    }

    fun read(file: File, limit: Int = LIMIT): String = file.inputStream().use { input ->
        val size = input.channel.size()
        if (size > limit) throw IOException("Knowledge cache exceeds limit")
        val bytes = ByteArray(size.toInt())
        DataInputStream(input).readFully(bytes)
        val frame = ByteBuffer.wrap(bytes)
        if (size < HEADER || frame.int != MAGIC) {
            return@use bytes.decodeToString(throwOnInvalidSequence = true)
        }
        val length = frame.int
        if (length !in 1..limit) throw IOException("Invalid knowledge cache length")
        val inflater = Inflater()
        try {
            inflater.setInput(bytes, HEADER, bytes.size - HEADER)
            val raw = ByteArray(length)
            var offset = 0
            while (offset < length) {
                val count = inflater.inflate(raw, offset, length - offset)
                if (count == 0) throw IOException("Incomplete knowledge cache")
                offset += count
            }
            if (inflater.inflate(ByteArray(1)) != 0 || !inflater.finished() || inflater.remaining != 0) {
                throw IOException("Invalid knowledge cache boundary")
            }
            raw.decodeToString(throwOnInvalidSequence = true)
        } catch (error: DataFormatException) {
            throw IOException("Corrupt knowledge cache", error)
        } finally {
            inflater.end()
        }
    }
}
