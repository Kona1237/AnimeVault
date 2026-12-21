package pl.jankonkol.animevault

import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.calendarDays

class ReleasePosterRegressionTest {
    private val now = Instant.parse("2026-12-30T12:00:00Z")
    private val winter = LibraryEntry("a", "Synthetic", malId = 42, season = "Zima 2027", isUnreleased = false)

    @Test fun futureSeasonOverridesFalseWithoutChangingHistory() {
        val completed = winter.copy(status = LibraryStatus.COMPLETED)
        val original = HubBundlePayload(listOf(winter, completed.copy(id = "b")))
        val view = original.withReleaseStatuses(now, display = true)
        assertTrue(view.libraryEntries.all { it.status == LibraryStatus.UPCOMING })
        assertEquals(LibraryStatus.COMPLETED, original.withReleaseStatuses(now).libraryEntries.last().status)
        assertEquals(LibraryStatus.COMPLETED, completed.copy(episodesWatched = 1).forReleaseDisplay(now).status)
        assertEquals(LibraryStatus.COMPLETED, completed.copy(airedEpisodes = 1).forReleaseDisplay(now).status)
        assertEquals(LibraryStatus.INTERESTED, winter.copy(releaseDate = "2026-12-01").forReleaseDisplay(now).status)
    }

    @Test fun calendarAndDetailsAgreeAtPremiere() {
        val entry = winter.copy(status = LibraryStatus.COMPLETED, season = null)
        val event = AiringEntry(entry.id, entry.title, 1, now.epochSecond + 60, malId = 42)
        val bundle = HubBundlePayload(listOf(entry), airingSchedule = listOf(event))
        for (time in listOf(now, now.plusSeconds(60))) {
            val expected = if (time == now) LibraryStatus.UPCOMING else LibraryStatus.COMPLETED
            assertEquals(expected, bundle.withReleaseStatuses(time, display = true).libraryEntries.single().status)
            val days = calendarDays(bundle, time.atOffset(ZoneOffset.UTC).toLocalDate(), ZoneOffset.UTC, now = time)
            assertEquals(expected, days.values.single().single().anime.status)
        }
    }

    @Test fun coversRequireAnExactTrustedHostAndUpgradeLegacySources() {
        val path = "/art.jpg?size=large"
        for (host in listOf("cdn.myanimelist.net", "myanimelist.cdn-dena.com", "s4.anilist.co",
            "img1.ak.crunchyroll.com", "media.kitsu.io", "kitsu.io", "image.tmdb.org")) {
            val expected = "https://$host$path"
            for (prefix in listOf("https:", "http:", "")) {
                assertEquals(expected, posterUrl("$prefix//$host$path"))
            }
        }
        for (authority in listOf("untrusted.example", "localhost", "127.0.0.1", "[::1]", "s4.anilist.co.invalid",
            "extra.s4.anilist.co", "${testAuthority("s4.anilist.co", "untrusted.example")}", "${testAuthority("fixture", "s4.anilist.co")}", "s4.anilist.co:8443")) {
            for (prefix in listOf("https:", "http:", "")) {
                assertNull(authority, posterUrl("$prefix//$authority$path"))
            }
        }
        assertNull(posterUrl("file:///data/local/art.jpg"))
        assertNull(posterUrl("content://s4.anilist.co/art.jpg"))
    }

    @Test fun blockedCoverCanUseTrustedSyncedArtworkWithoutChangingSource() {
        val source = winter.copy(coverUrl = "https://untrusted.example/art.jpg")
        val cover = "https://s4.anilist.co/cover.jpg"
        val event = AiringEntry(source.id, source.title, 1, now.epochSecond, coverUrl = cover, malId = 42)
        val bundle = HubBundlePayload(listOf(source), airingSchedule = listOf(event))
        assertEquals(source.copy(coverUrl = cover), bundle.withSyncedPosters().libraryEntries.single())
        assertEquals(source, bundle.libraryEntries.single())
    }

    @Test fun imageTransportRejectsUntrustedRequestsBeforeIoAndNeverFollowsRedirects() {
        val client = posterHttpClient().newBuilder()
            .addInterceptor { throw AssertionError("Unexpected network request") }
            .build()
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        for (url in listOf("https://untrusted.example/", "http://s4.anilist.co/", "https://s4.anilist.co:8443/",
            "https://${testAuthority("fixture", "s4.anilist.co")}/")) {
            val request = Request.Builder().url(url).build()
            assertThrows(IOException::class.java) { client.newCall(request).execute().close() }
        }
    }

    @Test fun alternateRequiresExactIdAndTrustedHttps() {
        val poster = "https://cdn.myanimelist.net/images/anime/1/2.jpg"
        fun body(url: String) = """{"data":{"mal_id":42,"images":{"jpg":{"image_url":"$url"}}}}"""
        assertEquals(poster, jikanPoster(42, body(poster)))
        assertNull(jikanPoster(41, body(poster)))
        assertNull(jikanPoster(42, body(poster.replace("https:", "http:"))))
        assertNull(jikanPoster(42, body(poster.replace(".net", ".net.invalid"))))
        assertNull(jikanPoster(42, "bad"))
    }

    @Test fun cacheIncludesMissesAndSkipsInvalidIds() = runBlocking {
        for (value in listOf(null, "https://cdn.myanimelist.net/cover.jpg")) {
            var calls = 0
            var clock = 0L
            val resolver = PosterResolver(fetch = { calls++; value }, millis = { clock })
            assertNull(resolver.resolve(0))
            repeat(3) { assertEquals(value, resolver.resolve(42)) }
            assertEquals(1, calls)
            clock = if (value == null) 300_000L else 86_400_000L
            assertEquals(value, resolver.resolve(42))
            assertEquals(2, calls)
        }
    }
}
