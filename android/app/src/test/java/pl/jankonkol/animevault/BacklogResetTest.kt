package pl.jankonkol.animevault

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.crypto.Avs1Crypto
import pl.jankonkol.animevault.data.*

class BacklogResetTest {
    @get:Rule val folder = TemporaryFolder()
    private val entries = (1..61).map { LibraryEntry("id-$it", "Title $it", malId = it.toLong()) }
    private val ranking = entries.take(60).map { BacklogRecommendation(animeId = it.id) }
    private val bundle = HubBundlePayload(
        libraryEntries = entries.reversed(),
        backlogRecommendations = ranking.take(20),
        backlogReserve = ranking.drop(20),
    )

    @Test
    fun offlineWindowsUseHubOrderAndStopBeforeUnrankedEntries() {
        val pages = bundle.backlogPages()
        assertEquals(entries.take(20), pages.items(0))
        assertEquals(entries.subList(20, 40), pages.items(pages.next(0)!!))
        assertEquals(entries.subList(40, 60), pages.items(pages.next(1)!!))
        assertNull(pages.next(2))
        assertNull(bundle.copy(backlogReserve = emptyList()).backlogPages().next(0))
        assertEquals(20, bundle.copy(backlogReserve = null).backlogPages().items(0).size)
    }

    @Test
    fun filteredWindowIsSkippedAndCurrentProgressComesFromLibrary() {
        val updated = entries.mapIndexed { index, entry ->
            when (index) {
                in 20..39 -> entry.copy(status = LibraryStatus.WATCHING)
                40 -> entry.copy(status = LibraryStatus.ON_HOLD, episodesWatched = 4)
                41 -> entry.copy(episodesWatched = 5, totalEpisodes = 5)
                else -> entry
            }
        }
        val pages = bundle.copy(
            libraryEntries = updated,
            feedbackSignals = listOf(FeedbackSignal(43, "Title 43", suppressed = true)),
            backlogReserve = ranking.drop(20).dropLast(2) + listOf(
                BacklogRecommendation(malId = 1), BacklogRecommendation(animeId = "missing"),
            ),
        ).backlogPages()
        assertEquals(2, pages.next(0))
        assertEquals(listOf(updated[40]) + updated.subList(43, 58), pages.items(2))
    }

    @Test
    fun macReserveResolvesUuidAndRejectsOversizedWindows() {
        val id = "3e505e35-777b-4ee7-81e6-74e64b561dbc"
        val mac = decodeHubPayload(
            """{"schemaVersion":1,"hubDeviceID":"hub","recommendations":[],
                "library":[{"uuid":"$id","title":"A"}],"backlogReserve":[{"uuid":"$id"}]}""",
            "hub",
        ).payload
        assertEquals(mac.libraryEntries, mac.backlogPages().items(1))
        assertThrows(Avs1Crypto.InvalidEnvelope::class.java) {
            bundle.copy(backlogReserve = ranking.take(41)).validated()
        }
        assertThrows(Avs1Crypto.InvalidEnvelope::class.java) {
            bundle.copy(backlogRecommendations = ranking.take(21)).validated()
        }
    }

    @Test
    fun oldCacheRecoversIgnoredReserveOnlyFromAcceptedEnvelope() {
        val file = folder.root.resolve("vault")
        val cache = LocalVaultRepository.BundleCache("https://hub.example.test", "\"fixture\"", 1234)
        val wire = sealedBundle(1u, bundle)
        val repo = LocalVaultRepository(file)
        assertTrue(repo.mergeBundle(testKey, wire, cache))
        val before = vaultJson.parseToJsonElement(file.readText()).jsonObject
        val old = JsonObject(before.getValue("bundle").jsonObject - "backlogReserve")
        file.writeText(JsonObject((before - "hasBacklogPages") + ("bundle" to old)).toString())
        val reopened = LocalVaultRepository(file)
        assertNull(reopened.bundleCache(cache.url))
        assertTrue(reopened.mergeBundle(testKey, wire, cache))
        assertEquals(cache, reopened.bundleCache(cache.url))
        assertEquals(entries.subList(20, 40), reopened.views.value.bundle.backlogPages().items(1))
    }
}
