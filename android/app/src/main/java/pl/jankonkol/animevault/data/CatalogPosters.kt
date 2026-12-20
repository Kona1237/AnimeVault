package pl.jankonkol.animevault.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlinx.serialization.json.Json

internal const val CATALOG_POSTERS = "catalog.posters.json.gzip"

private fun InputStream.boundedBytes(limit: Int): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) return result.toByteArray()
        if (count > limit - result.size()) throw IOException("Poster index too large")
        result.write(buffer, 0, count)
    }
}

// V6.71 retrieval/posters.rs. Never resolve a URL while enriching the catalog.
private val segment = Regex("[A-Za-z0-9._-]+")
private fun validPoster(url: String): Boolean {
    if (url.length > 512 || url.contains("placeholder", ignoreCase = true)) return false
    val prefix = when {
        url.startsWith("https://cdn.myanimelist.net/images/anime/") -> "https://cdn.myanimelist.net/images/anime/"
        url.startsWith("https://s4.anilist.co/file/anilistcdn/media/anime/") -> "https://s4.anilist.co/file/anilistcdn/media/anime/"
        else -> return false
    }
    val parts = url.removePrefix(prefix).split('/')
    val file = parts.last()
    return parts.all { it != "." && it != ".." && segment.matches(it) } &&
        file.lastIndexOf('.') > 0 && file.substringAfterLast('.') in listOf("jpg", "jpeg", "png", "webp")
}

internal fun catalogPosters(ids: Set<Long>, open: () -> InputStream): Map<Long, String> {
    if (ids.isEmpty()) return emptyMap()
    return try {
        val bytes = open().use { it.boundedBytes(2 shl 20) }
        val json = GZIPInputStream(bytes.inputStream()).use { it.boundedBytes(8 shl 20) }
        val index = Json.decodeFromString<Map<String, String>>(json.decodeToString(throwOnInvalidSequence = true))
        buildMap {
            for (id in ids) if (id > 0) index[id.toString()]?.takeIf(::validPoster)?.let { put(id, it) }
        }
    } catch (_: IOException) {
        emptyMap()
    } catch (_: IllegalArgumentException) {
        emptyMap()
    }
}
