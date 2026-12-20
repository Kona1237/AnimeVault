package pl.jankonkol.animevault.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

private val posterHosts = setOf(
    "cdn.myanimelist.net", "myanimelist.cdn-dena.com", "s4.anilist.co", "img1.ak.crunchyroll.com",
    "media.kitsu.io", "kitsu.io", "image.tmdb.org",
)

internal fun safeHttpsUrl(value: String?, hosts: Set<String>): String? {
    val uri = parsedMediaUri(value) ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.userInfo != null ||
        (uri.port != -1 && uri.port != 443)
    ) return null
    val host = uri.host?.lowercase(Locale.ROOT) ?: return null
    if (host !in hosts) return null
    return "https:" + uri.toASCIIString().substringAfter(':')
}

internal fun posterUrl(value: String?): String? {
    safeHttpsUrl(value, posterHosts)?.let { return it }
    val uri = parsedMediaUri(value) ?: return null
    if (uri.scheme != null && !uri.scheme.equals("http", ignoreCase = true)) return null
    if (uri.port != -1) return null
    return safeHttpsUrl("https://${uri.rawAuthority}${uri.rawPath.orEmpty()}" +
        uri.rawQuery?.let { "?$it" }.orEmpty(), posterHosts)
}

// Check the URL as parsed by the actual transport, including alternate covers.
internal fun posterHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .followRedirects(false)
    .followSslRedirects(false)
    .addInterceptor { chain ->
        val request = chain.request()
        val url = request.url
        if (!url.isHttps || url.port != 443 || url.host !in posterHosts ||
            url.username.isNotEmpty() || url.password.isNotEmpty()
        ) throw IOException("Untrusted poster URL")
        chain.proceed(request)
    }
    .build()

private fun parsedMediaUri(value: String?): URI? {
    val cleaned = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
    return try {
        URI(cleaned)
    } catch (_: URISyntaxException) {
        null
    }
}

internal fun HubBundlePayload.withSyncedPosters(): HubBundlePayload {
    val posters = buildMap {
        for (entry in libraryEntries) {
            entry.malId?.let { id -> posterUrl(entry.coverUrl)?.let { putIfAbsent(id, it) } }
        }
        for (entry in recommendations) {
            entry.malId?.let { id -> posterUrl(entry.coverUrl)?.let { putIfAbsent(id, it) } }
        }
        for (entry in airingSchedule) {
            entry.malId?.let { id -> posterUrl(entry.coverUrl)?.let { putIfAbsent(id, it) } }
        }
    }
    return copy(
        libraryEntries = libraryEntries.map { entry ->
            val poster = posterUrl(entry.coverUrl) ?: posters[entry.malId]
            if (poster == entry.coverUrl) entry else entry.copy(coverUrl = poster)
        },
        recommendations = recommendations.map { entry ->
            val poster = posterUrl(entry.coverUrl) ?: posters[entry.malId]
            if (poster == entry.coverUrl) entry else entry.copy(coverUrl = poster)
        },
        airingSchedule = airingSchedule.map { entry ->
            val poster = posterUrl(entry.coverUrl) ?: posters[entry.malId]
            if (poster == entry.coverUrl) entry else entry.copy(coverUrl = poster)
        },
    )
}

// Resolve only the requested public numeric ID. Never forward a title, failed URL or Hub credentials.
internal fun jikanPoster(id: Long, json: String): String? {
    val data = runCatching { vaultJson.parseToJsonElement(json) }.getOrNull()
        ?.let { it as? JsonObject }?.get("data") as? JsonObject ?: return null
    if (id <= 0 || (data["mal_id"] as? JsonPrimitive)?.longOrNull != id) return null
    val images = data["images"] as? JsonObject ?: return null
    for (format in listOf("jpg", "webp")) {
        val variants = images[format] as? JsonObject ?: continue
        for (key in listOf("large_image_url", "image_url")) {
            val url = (variants[key] as? JsonPrimitive)?.contentOrNull
            safeHttpsUrl(url, setOf("cdn.myanimelist.net"))?.let { return it }
        }
    }
    return null
}

internal class PosterResolver(
    private val fetch: suspend (Long) -> String?,
    private val millis: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val lock = Mutex()
    private val cache = LinkedHashMap<Long, Pair<Long, String?>>(128, 0.75f, true)
    private var nextRequest = Long.MIN_VALUE

    suspend fun resolve(id: Long): String? {
        if (id <= 0) return null
        return lock.withLock {
            cache[id]?.let { if (millis() < it.first) return@withLock it.second }
            if (nextRequest > millis()) delay(nextRequest - millis())
            // Reserve the slot even when a scrolling row is cancelled during a request.
            nextRequest = millis() + 1_100
            val poster = withContext(Dispatchers.IO) { fetch(id) }
            val now = millis()
            nextRequest = now + if (poster == null) 5_000 else 1_100
            cache[id] = (now + if (poster == null) 300_000 else 86_400_000) to poster
            if (cache.size > 256) cache.remove(cache.keys.first())
            poster
        }
    }
}

internal val alternatePosters by lazy {
    PosterResolver(fetch = { id ->
        withJikanFallback(
            primary = {
                if (id > Int.MAX_VALUE) null else aniPoster(id, aniList.post(aniPosterBody(id)))
            },
            fallback = {
                try {
                    jikanPoster(id, jikan.get("https://api.jikan.moe/v4/anime/$id", 256 * 1024))
                } catch (_: java.io.IOException) {
                    null
                }
            },
        )
    })
}
