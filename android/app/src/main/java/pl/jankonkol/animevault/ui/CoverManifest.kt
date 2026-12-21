package pl.jankonkol.animevault.ui

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString

// One owner under TripCoverDisk's monitor. Only hashed keys and fixed-size
// records live outside the evictable Coil directory. The second hash detects
// torn or misplaced records before treating them as evidence against an image.
internal class CoverManifest(private val root: File) {
    companion object {
        const val BYTES = 64L
        private val namePattern = Regex("[0-9a-f]{64}")
    }

    private val pending get() = root.resolve("pending")
    private fun entry(key: String) = root.resolve(key.encodeUtf8().sha256().hex())
    private fun record(file: File, digest: ByteArray): ByteArray {
        require(digest.size == 32)
        return digest + (file.name.toByteArray() + digest).toByteString().sha256().toByteArray()
    }

    private val lengths by lazy {
        Files.createDirectories(root.toPath())
        Files.deleteIfExists(pending.toPath())
        val files = root.listFiles() ?: throw IOException("Manifest unavailable")
        files.filter { namePattern.matches(it.name) }.associate { it.name to it.length() }.toMutableMap()
    }
    private var total: Long? = null
    val size: Long get() = total ?: lengths.values.sum().also { total = it }
    fun bytes(key: String): Long = lengths[entry(key).name] ?: 0L

    fun read(key: String): ByteArray {
        val file = entry(key)
        val bytes = try {
            Files.newInputStream(file.toPath()).use { input ->
                val data = ByteArray(BYTES.toInt())
                var offset = 0
                while (offset < data.size) {
                    val n = input.read(data, offset, data.size - offset)
                    if (n < 0) return byteArrayOf()
                    offset += n
                }
                if (input.read() != -1) return byteArrayOf()
                data
            }
        } catch (_: NoSuchFileException) {
            return byteArrayOf()
        }
        val digest = bytes.copyOf(32)
        return if (record(file, digest).contentEquals(bytes)) digest else byteArrayOf()
    }

    fun put(key: String, digest: ByteArray) {
        val file = entry(key)
        val next = size - bytes(key) + BYTES
        Files.createDirectories(root.toPath())
        FileOutputStream(pending).use {
            it.write(record(file, digest))
            it.fd.sync()
        }
        Files.move(pending.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        lengths[file.name] = BYTES
        total = next
    }

    fun remove(key: String) = removeFile(entry(key))

    private fun removeFile(file: File) {
        val old = size
        Files.deleteIfExists(file.toPath())
        total = old - (lengths.remove(file.name) ?: 0L)
    }

    fun clear() {
        for (name in lengths.keys.toList()) removeFile(root.resolve(name))
        Files.deleteIfExists(pending.toPath())
    }
}
