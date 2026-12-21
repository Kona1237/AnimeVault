package pl.jankonkol.animevault.data

import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.CRC32

// Scoped to the open sheet. The TSV remains authoritative for every returned row.
internal class OfflineCatalog(private val source: ByteArray, index: () -> ByteArray) {
    private val records = try {
        validate(index())
    } catch (_: IOException) {
        null
    }
    val indexed get() = records != null

    private fun validate(bytes: ByteArray): ByteBuffer? {
        if (bytes.size <= HEADER || (bytes.size - HEADER) % RECORD != 0) return null
        val data = ByteBuffer.wrap(bytes)
        if (data.int != 0x41564331 || data.int != CRC32().apply { update(source) }.value.toInt()) return null
        val checksum = CRC32().apply { update(bytes, HEADER, bytes.size - HEADER) }
        if (data.int != checksum.value.toInt()) return null
        var last = 0
        for (i in HEADER until bytes.size step RECORD) {
            val start = data.getInt(i)
            val end = data.getInt(i + 4)
            if (start < last || end <= start || end > source.size) return null
            last = end
        }
        return data
    }

    private fun candidates(key: String): Sequence<String> = sequence {
        val data = records
        if (data == null) {
            yieldAll(source.decodeToString().lineSequence())
            return@sequence
        }
        val mask = catalogMask(key)
        for (i in HEADER until data.limit() step RECORD) {
            if (!matchesMask(data, i, mask)) continue
            yield(source.decodeToString(data.getInt(i), data.getInt(i + 4)).trimEnd('\n', '\r'))
        }
    }

    fun search(queries: List<String>): Map<String, List<LibraryEntry>> = buildMap {
        for (query in queries) {
            val id = malLinkId(query)
            val key = catalogKey(query)
            if (key.isEmpty()) continue
            val partial = id == null && key.codePointCount(0, key.length) >= 3 && !key.contains("://")
            val ranked = List(4) { mutableListOf<LibraryEntry>() }
            for (line in candidates(if (id == null) key else "")) {
                if (line.startsWith("#")) continue
                if (id != null && line.substringBefore('\t').toLongOrNull() != id) continue
                val fields = line.split('\t')
                val title = fields.getOrNull(3)?.lowercase() ?: continue
                var rank = when {
                    id != null || title == key -> 0
                    partial && key in title -> 2
                    else -> 4
                }
                if (rank != 0) {
                    for (i in 4 until fields.size) {
                        val alias = fields[i].lowercase()
                        if (alias == key) {
                            rank = 1
                            break
                        }
                        if (rank == 4 && partial && key in alias) rank = 3
                    }
                }
                if (rank == 4 || ranked[rank].size == CATALOG_LIMIT) continue
                catalogEntry(fields)?.let(ranked[rank]::add)
                if (ranked[0].size == CATALOG_LIMIT) break
            }
            val results = ranked[0].ifEmpty { ranked[1] }.ifEmpty {
                (ranked[2] + ranked[3]).take(CATALOG_LIMIT)
            }
            if (results.isNotEmpty()) put(query, results)
        }
    }

    internal fun catalogMask(key: String): LongArray {
        val mask = LongArray(4)
        for (i in 2 until key.length) {
            val a = key[i - 2].code
            val b = key[i - 1].code
            val c = key[i].code
            if (!supported(a) || !supported(b) || !supported(c)) continue
            val h = ((a * 31 + b) * 31 + c) and 255
            mask[h / 64] = mask[h / 64] or (1L shl (h % 64))
        }
        return mask
    }

    private fun matchesMask(data: ByteBuffer, i: Int, mask: LongArray): Boolean {
        for (j in mask.indices) {
            if (data.getLong(i + 8 + j * 8) and mask[j] != mask[j]) return false
        }
        return true
    }

    // Keep this alphabet in sync with Rust. Other scripts use full text verification.
    private fun supported(c: Int) = c < 128 || c in 0x3040..0x30ff || c in 0x4e00..0x9fff

    private companion object {
        const val HEADER = 12
        const val RECORD = 40
    }
}
