package pl.jankonkol.animevault.data

import java.io.IOException
import java.time.DateTimeException
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

private const val SEARCH = """query Search(${'$'}q: String!) {
  Page(page: 1, perPage: $CATALOG_LIMIT) {
    media(type: ANIME, isAdult: false, search: ${'$'}q, sort: SEARCH_MATCH) {
      id idMal title { english romaji } episodes season seasonYear status startDate { year month day }
      coverImage { extraLarge large medium } trailer { site id } description(asHtml: false)
      genres studios(isMain: true) { nodes { name } }
    }
  }
}"""
private const val COVER = """query Cover(${'$'}id: Int!) {
  Media(type: ANIME, idMal: ${'$'}id) { idMal coverImage { extraLarge large medium } }
}"""

private fun payload(document: String, variables: JsonObject) = buildJsonObject {
    put("query", document)
    put("variables", variables)
}.toString()

internal fun aniSearchBody(text: String) = payload(SEARCH, buildJsonObject { put("q", text) })
internal fun aniPosterBody(id: Long) = payload(COVER, buildJsonObject { put("id", id) })

internal suspend fun <T : Any> withJikanFallback(primary: suspend () -> T?, fallback: suspend () -> T?): T? {
    currentCoroutineContext().ensureActive()
    val result = try { primary() } catch (_: IOException) { null }
    currentCoroutineContext().ensureActive()
    return result ?: fallback()
}

private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
    .retryOnConnectionFailure(false).callTimeout(5, TimeUnit.SECONDS).build()

// Serialize search and poster traffic per provider. Do not queue behind a server cooldown.
internal val aniList = CatalogProvider(2_100L)
internal val jikan = CatalogProvider(1_100L)

internal class CatalogProvider(private val spacing: Long) {
    private val lock = Mutex()
    private var next = Long.MIN_VALUE
    @Volatile private var cooldown = Long.MIN_VALUE
    private fun now() = System.nanoTime() / 1_000_000

    suspend fun post(body: String) = request(Request.Builder().url("https://graphql.anilist.co")
        .post(body.toRequestBody("application/json".toMediaType())), 512 * 1024)

    suspend fun get(url: String, limit: Int = 512 * 1024): String {
        require(url.startsWith("https://api.jikan.moe/v4/anime"))
        return request(Request.Builder().url(url), limit)
    }

    private suspend fun request(builder: Request.Builder, limit: Int): String = lock.withLock {
        if (now() < cooldown) throw IOException("Catalog rate limited")
        if (next > now()) delay(next - now())
        currentCoroutineContext().ensureActive()
        next = now() + spacing
        val call = http.newCall(builder.header("Accept", "application/json").build())
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val text = response.use {
                            if (it.code == 429 || it.header("X-RateLimit-Remaining") == "0") {
                                val seconds = it.header("Retry-After")?.toLongOrNull() ?: 60L
                                cooldown = now() + seconds.coerceIn(1, 86400) * 1000
                            }
                            if (it.code != 200) throw IOException("Catalog request failed")
                            val source = it.body?.source() ?: throw IOException("Missing response")
                            if (source.request(limit + 1L)) throw IOException("Oversized response")
                            source.readUtf8()
                        }
                        continuation.resume(text)
                    } catch (e: IOException) {
                        continuation.resumeWithException(e)
                    }
                }
            })
        }
    }
}

private fun data(body: String): JsonObject {
    val root = try { vaultJson.parseToJsonElement(body) as? JsonObject }
        catch (_: SerializationException) { null }
    if (root == null || "errors" in root) throw IOException("Invalid AniList response")
    return root["data"] as? JsonObject ?: throw IOException("Missing AniList data")
}

private fun JsonObject.cover(): String? {
    val image = get("coverImage") as? JsonObject ?: return null
    return listOf("extraLarge", "large", "medium").firstNotNullOfOrNull {
        safeHttpsUrl(image.string(it), setOf("s4.anilist.co"))
    }
}

internal fun aniPoster(id: Long, body: String): String? {
    val media = data(body)["Media"] as? JsonObject ?: return null
    return media.takeIf { id > 0 && it.long("idMal") == id }?.cover()
}

internal fun decodeAniSearch(body: String): List<LibraryEntry> {
    val page = data(body)["Page"] as? JsonObject
    val rows = page?.get("media") as? JsonArray ?: throw IOException("Missing AniList results")
    return rows.asSequence().mapNotNull { (it as? JsonObject)?.entry() }
        .distinctBy { it.id }.take(CATALOG_LIMIT).toList()
}

private fun JsonObject.entry(): LibraryEntry? {
    val malId = long("idMal")?.takeIf { it in 1..Int.MAX_VALUE.toLong() }
    val aniId = long("id")?.takeIf { it in 1..Int.MAX_VALUE.toLong() }
    val key = when {
        malId != null -> "catalog-mal-$malId"
        aniId != null -> "catalog-anilist-$aniId"
        else -> return null
    }
    val titles = get("title") as? JsonObject ?: return null
    val english = titles.string("english")?.trim()?.take(300)
    val romaji = titles.string("romaji")?.trim()?.take(300)
    val start = get("startDate") as? JsonObject
    val year = (start?.number("year") ?: number("seasonYear"))?.takeIf { it in 1900..2200 }
    val date = start?.let {
        try {
            LocalDate.of(it.number("year")?.takeIf { y -> y in 1900..2200 } ?: return@let null,
                it.number("month") ?: return@let null, it.number("day") ?: return@let null).toString()
        } catch (_: DateTimeException) { null }
    }
    val status = when (string("status")) {
        "NOT_YET_RELEASED" -> "Not yet aired"
        "RELEASING" -> "Currently Airing"
        "FINISHED" -> "Finished Airing"
        else -> null
    }
    val trailer = (get("trailer") as? JsonObject)?.takeIf { it.string("site") == "youtube" }
        ?.string("id")?.takeIf(youtubeId::matches)
    val studios = (get("studios") as? JsonObject)?.get("nodes") as? JsonArray
    return LibraryEntry(
        id = key, malId = malId, title = english ?: romaji ?: return null,
        englishTitle = english, romajiTitle = romaji, totalEpisodes = number("episodes")?.takeIf { it > 0 },
        year = year, startDate = date, releaseDate = date, catalogStatus = status,
        isUnreleased = status?.equals("Not yet aired"), coverUrl = cover(),
        season = string("season")?.lowercase()?.takeIf { it in setOf("winter", "spring", "summer", "fall") },
        trailerUrl = trailer?.let { "https://www.youtube.com/watch?v=$it" },
        englishSynopsis = string("description")?.trim()?.take(4000),
        genres = strings("genres").map { it.take(100) }.distinct().take(12),
        studio = (studios?.firstOrNull() as? JsonObject)?.string("name")?.take(100),
    )
}
