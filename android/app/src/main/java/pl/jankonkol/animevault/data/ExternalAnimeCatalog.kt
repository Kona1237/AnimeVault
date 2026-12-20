package pl.jankonkol.animevault.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.time.LocalDate
import java.time.format.DateTimeParseException

internal const val CATALOG_LIMIT = 12
internal const val MAX_CATALOG_QUERY_LENGTH = 160
private val malPosterHost = setOf("cdn.myanimelist.net")
internal val youtubeId = Regex("[A-Za-z0-9_-]{11}")

internal fun catalogSearchUri(query: String): URI {
    val text = query.trim()
    require(text.length in 1..MAX_CATALOG_QUERY_LENGTH)
    malLinkId(text)?.let { return URI("https://api.jikan.moe/v4/anime/$it") }
    val encoded = URLEncoder.encode(text, Charsets.UTF_8.name())
    return URI("https://api.jikan.moe/v4/anime?q=$encoded&limit=$CATALOG_LIMIT&sfw=true")
}

internal suspend fun searchExternalAnime(query: String): List<LibraryEntry> =
    searchCatalog(query,
        primary = { decodeAniSearch(aniList.post(aniSearchBody(it))) },
        fallback = { decodeCatalogSearch(jikan.get(catalogSearchUri(it).toString())) },
    )

private val whitespace = Regex("\\s+")
private val whisperAlias = Regex("whisper(?:ing)? (?:me|you) a love son[gc]")

private val malLink = Regex("""https?://(?:www\.)?myanimelist\.net/anime/([1-9][0-9]*)(?:/[^/?#]*)?/?(?:[?#].*)?""", RegexOption.IGNORE_CASE)
internal fun malLinkId(text: String) = malLink.matchEntire(text)?.groupValues?.get(1)?.toIntOrNull()?.toLong()

// https://myanimelist.net/anime/55255/Alien_Stage, verified 2026-12-13.
private val alienStage = LibraryEntry(
    id = "catalog-mal-55255", malId = 55255L, title = "Alien Stage", alternateTitles = listOf("ALNST"),
    year = 2022, startDate = "2022-09-07", releaseDate = "2022-09-07", totalEpisodes = 12,
    catalogStatus = "Finished Airing", isUnreleased = false,
    coverUrl = "https://cdn.myanimelist.net/images/anime/1524/143502.jpg",
)

internal suspend fun searchCatalog(
    query: String,
    primary: suspend (String) -> List<LibraryEntry>,
    fallback: suspend (String) -> List<LibraryEntry>,
): List<LibraryEntry> {
    val text = query.trim()
    require(text.length in 1..MAX_CATALOG_QUERY_LENGTH)
    val alias = text.lowercase().replace(whitespace, " ")
    val requestedId = malLinkId(text)
    val known = alias == "alien stage" || alias == "alnst" || requestedId == alienStage.malId
    val canonical = when {
        requestedId != null -> text
        known -> alienStage.title
        whisperAlias.matches(alias) -> "Whisper Me a Love Song"
        else -> text
    }
    currentCoroutineContext().ensureActive()
    val ani = try {
        if (requestedId == null) primary(canonical) else emptyList()
    } catch (_: IOException) { emptyList() }
    currentCoroutineContext().ensureActive()
    if (known) ani.firstOrNull { it.malId == alienStage.malId }?.let { return listOf(it) }
    if (!known && ani.isNotEmpty() && ani.all { it.malId != null }) return ani
    val mal = try { fallback(canonical) } catch (error: IOException) {
        if (!known && ani.isEmpty()) throw error
        emptyList()
    }
    currentCoroutineContext().ensureActive()
    if (known) {
        val live = mal.firstOrNull { it.malId == alienStage.malId }
        return listOf(live ?: alienStage)
    }
    if (requestedId != null) return mal.filter { it.malId == requestedId }.take(1)

    // Keep independent identities. Even identical titles can describe different adaptations.
    val direct = combineCatalogResults(ani, mal)
    if (direct.isNotEmpty()) return direct

    // One bounded retry for longer queries with an extra or misspelled word.
    val words = normalizeLibraryText(text).split(whitespace).filter { it.length >= 3 }.distinct()
    if (words.size < 3) return emptyList()
    val anchor = words.maxBy { it.length }
    val candidates = try { primary(anchor) } catch (_: IOException) { return emptyList() }
    val matches = candidates.filter { entry ->
        (entry.alternateTitles + listOfNotNull(entry.title, entry.englishTitle, entry.romajiTitle)).any { name ->
            val tokens = normalizeLibraryText(name).split(whitespace)
            words.count { it in tokens } >= words.size - 1
        }
    }
    if (matches.none { it.malId == null }) return matches
    currentCoroutineContext().ensureActive()
    val extra = try { fallback(anchor) } catch (_: IOException) { emptyList() }
    currentCoroutineContext().ensureActive()
    return combineCatalogResults(matches, extra)
}

private fun combineCatalogResults(ani: List<LibraryEntry>, mal: List<LibraryEntry>): List<LibraryEntry> {
    if (ani.isEmpty()) return mal.take(CATALOG_LIMIT)
    val missing = ani.filter { it.malId == null }
    val titles = missing.flatMap { it.catalogTitles() }.toSet()
    val relevant = mal.filter { entry -> entry.catalogTitles().any { it in titles } }
    return (ani.filter { it.malId != null } + relevant + missing)
        .distinctBy { it.malId?.let { id -> "mal:$id" } ?: "entry:${it.id}" }.take(CATALOG_LIMIT)
}

private fun LibraryEntry.catalogTitles() =
    (listOfNotNull(title, englishTitle, romajiTitle) + alternateTitles)
        .map(::normalizeLibraryText).filter(String::isNotEmpty)

internal fun decodeCatalogSearch(body: String): List<LibraryEntry> {
    val records = try {
        when (val data = (vaultJson.parseToJsonElement(body) as? JsonObject)?.get("data")) {
            is JsonArray -> data
            is JsonObject -> listOf(data)
            else -> throw IOException("Missing catalog results")
        }
    } catch (error: SerializationException) {
        throw IOException("Invalid catalog response", error)
    }
    return records.asSequence().mapNotNull { (it as? JsonObject)?.catalogEntry() }
        .distinctBy(LibraryEntry::malId).take(CATALOG_LIMIT).toList()
}

private fun JsonObject.catalogEntry(): LibraryEntry? {
    val id = long("mal_id")?.takeIf { it > 0 } ?: return null
    val romaji = string("title")?.trim()?.take(300)
    val english = string("title_english")?.trim()?.take(300)
    val title = english ?: romaji ?: return null
    val aired = get("aired") as? JsonObject
    val date = aired?.string("from")?.take(10)?.let {
        try {
            LocalDate.parse(it)
        } catch (_: DateTimeParseException) {
            null
        }
    }
    val images = get("images") as? JsonObject
    val cover = sequenceOf("webp", "jpg").mapNotNull { images?.get(it) as? JsonObject }
        .flatMap { image -> sequenceOf("large_image_url", "image_url").map { image.string(it) } }
        .mapNotNull { safeHttpsUrl(it, malPosterHost) }.firstOrNull()
    val trailer = (get("trailer") as? JsonObject)?.string("youtube_id")?.takeIf(youtubeId::matches)
    val catalogStatus = string("status")?.takeIf { it in setOf("Not yet aired", "Currently Airing", "Finished Airing") }
    return LibraryEntry(
        id = "catalog-mal-$id",
        title = title,
        malId = id,
        englishTitle = english,
        romajiTitle = romaji,
        totalEpisodes = number("episodes")?.takeIf { it > 0 },
        year = number("year")?.takeIf { it in 1900..2200 } ?: date?.year,
        startDate = date?.toString(),
        releaseDate = date?.toString(),
        season = string("season")?.takeIf { it in setOf("winter", "spring", "summer", "fall") },
        catalogStatus = catalogStatus,
        isUnreleased = catalogStatus?.equals("Not yet aired"),
        coverUrl = cover,
        trailerUrl = trailer?.let { "https://www.youtube.com/watch?v=$it" },
        englishSynopsis = string("synopsis")?.trim()?.take(4_000),
        genres = names("genres") + names("themes"),
        studio = names("studios").firstOrNull(),
    )
}

private fun JsonObject.names(key: String): List<String> =
    (get(key) as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.string("name")?.trim()?.take(100) }
        .distinct().take(12)
