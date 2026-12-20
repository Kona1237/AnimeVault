package pl.jankonkol.animevault

import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.*

class AniListTest {
    private val url = "https://s4.anilist.co/file/1.jpg"
    private val row = """{"idMal":1,"title":{"romaji":"Cowboy Bebop"},"status":"FINISHED",
        "episodes":26,"startDate":{"year":1998,"month":4,"day":3},"coverImage":{"large":"$url"}}"""

    @Test fun variablesOnly() {
        val text = "Żółć \" } query {"
        val body = vaultJson.parseToJsonElement(aniSearchBody(text)).jsonObject
        assertFalse(body.getValue("query").jsonPrimitive.content.contains(text))
        assertEquals(buildJsonObject { put("q", text) }, body["variables"])
        assertEquals(buildJsonObject { put("id", 1) },
            vaultJson.parseToJsonElement(aniPosterBody(1)).jsonObject["variables"])
    }

    @Test fun searchAndCover() {
        val entry = decodeAniSearch("""{"data":{"Page":{"media":[{},$row,$row]}}}""").single()
        assertEquals("catalog-mal-1", entry.id)
        assertEquals("Cowboy Bebop", entry.title)
        assertEquals("1998-04-03", entry.startDate)
        assertEquals(26, entry.totalEpisodes)
        assertEquals(false, entry.isUnreleased)
        val body = """{"data":{"Media":$row}}"""
        assertEquals(url, aniPoster(1, body))
        assertNull(aniPoster(2, body))
        assertNull(aniPoster(1, body.replace(".co/", ".co.invalid/")))
        assertNull(aniPoster(1, body.replace("https:", "http:")))
    }

    @Test fun failureOnlyFallback() = runBlocking {
        var calls = 0
        suspend fun fallback() = listOf(++calls)
        assertEquals(emptyList<Int>(), withJikanFallback({ emptyList<Int>() }, ::fallback))
        assertEquals(listOf(1), withJikanFallback({ throw IOException() }, ::fallback))
        assertEquals(listOf(2), withJikanFallback({ null }, ::fallback))
        assertThrows(IOException::class.java) { decodeAniSearch("""{"errors":[{}],"data":{"Page":{"media":[]}}}""") }
        val job = launch { withJikanFallback({ cancel(); throw IOException() }, ::fallback) }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(2, calls)
    }
}
