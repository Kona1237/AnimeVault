package pl.jankonkol.animevault.data

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal fun catalogTitles(input: String, commas: Boolean): List<String> =
    input.split(if (commas) Regex("[;\\r\\n,]+") else Regex("[;\\r\\n]+"))
        .map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }

internal data class CatalogGroup(val query: String, val rows: List<LibraryEntry>, val offline: Boolean)

internal suspend fun searchBatch(
    queries: List<String>,
    local: (List<String>) -> Map<String, List<LibraryEntry>>,
    search: suspend (String) -> List<LibraryEntry> = ::searchExternalAnime,
    emit: (CatalogGroup) -> Unit,
) {
    require(queries.size in 1..10 && queries.all { it.length in 1..MAX_CATALOG_QUERY_LENGTH })
    val backup by lazy { local(queries) }
    for (q in queries) {
        currentCoroutineContext().ensureActive()
        val remote = try { search(q) } catch (_: IOException) { null }
        currentCoroutineContext().ensureActive()
        val cached = if (remote.isNullOrEmpty() || remote.none { it.malId != null }) backup[q].orEmpty() else emptyList()
        currentCoroutineContext().ensureActive()
        emit(CatalogGroup(q, cached.ifEmpty { remote.orEmpty() }, remote == null || cached.isNotEmpty()))
    }
}

internal fun catalogKey(q: String): String {
    val title = q.trim().replace(Regex("\\s+"), " ")
    return when {
        Regex("whisper(?:ing)? (?:me|you) a love son[gc]", RegexOption.IGNORE_CASE).matches(title) -> "whisper me a love song"
        else -> title.lowercase()
    }
}

internal fun catalogEntry(parts: List<String>): LibraryEntry? {
    val id = parts.first().toLongOrNull() ?: return null
    val title = parts.getOrNull(3) ?: return null
    return LibraryEntry("catalog-mal-$id", title, id, alternateTitles = parts.drop(4),
        year = parts[1].toIntOrNull()?.takeIf { it > 0 },
        totalEpisodes = parts[2].toIntOrNull()?.takeIf { it > 0 })
}

internal fun offlineTitles(lines: Sequence<String>, queries: List<String>): Map<String, List<LibraryEntry>> {
    val ids = queries.groupBy { malLinkId(it) }
    val keys = queries.groupBy(::catalogKey)
    val out = mutableMapOf<String, MutableList<LibraryEntry>>()
    for (line in lines) {
        if (line.startsWith("#")) continue
        val parts = line.split('\t')
        val id = parts.first().toLongOrNull() ?: continue
        val names = parts.drop(3)
        val hits = (ids[id].orEmpty() + names.flatMap { keys[it.lowercase()].orEmpty() }).distinct()
        for (q in hits) {
            val result = out.getOrPut(q) { mutableListOf() }
            if (result.size < CATALOG_LIMIT) catalogEntry(parts)?.let(result::add)
        }
    }
    return out.mapValues { (query, rows) ->
        // An alias may also identify a different adaptation with its own primary title.
        rows.filter { it.title.equals(query, ignoreCase = true) }.ifEmpty { rows }
    }
}

internal fun Map<String, List<LibraryEntry>>.withCatalogPosters(
    open: () -> java.io.InputStream,
): Map<String, List<LibraryEntry>> {
    val ids = values.asSequence().flatten().filter { it.coverUrl.isNullOrBlank() }
        .mapNotNull { it.malId }.filter { it > 0 }.toSet()
    val posters = catalogPosters(ids, open)
    if (posters.isEmpty()) return this
    return mapValues { (_, rows) ->
        rows.map { row ->
            val url = posters[row.malId]
            if (url != null && row.coverUrl.isNullOrBlank()) row.copy(coverUrl = url) else row
        }
    }
}
