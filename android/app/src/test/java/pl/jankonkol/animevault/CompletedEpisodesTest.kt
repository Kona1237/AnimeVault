package pl.jankonkol.animevault

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.crypto.Avs1Crypto
import pl.jankonkol.animevault.data.*

class CompletedEpisodesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun markingCompletedFillsKnownTotalImmediatelyAndQueuesOneDurableDelta() {
        val frieren = anime(LibraryStatus.WATCHING, watched = 12, total = 28)
        val state = folder.newFolder().resolve("vault")
        val repo = LocalVaultRepository(state, fixedClock)
        repo.mergeBundle(testKey, sealedBundle(1u, fixtureBundle.copy(libraryEntries = listOf(frieren))))

        assertTrue(repo.setStatus(frieren.id, LibraryStatus.COMPLETED))
        assertFalse(repo.editDetails(frieren, status = LibraryStatus.COMPLETED))
        assertEquals(frieren.copy(status = LibraryStatus.COMPLETED, episodesWatched = 28, lastModified = 1900000000.0), repo.entry())
        val reopened = LocalVaultRepository(state, fixedClock)
        assertEquals(repo.entry(), reopened.entry())
        assertEquals(1, reopened.views.value.pendingDeltaCount)
        assertEquals(
            LibraryMutation(frieren.id, status = LibraryStatus.COMPLETED, episodesWatched = 28),
            openDelta(reopened.prepareDelta(testKey)!!.envelope()).libraryMutations.single(),
        )
    }

    @Test
    fun finalIncrementCompletesEligibleStatusesFromLibraryAndDetail() {
        val statusPairs = listOf(
            LibraryStatus.WATCHING to LibraryStatus.WATCHING,
            LibraryStatus.PLANNED to LibraryStatus.INTERESTED,
            LibraryStatus.UPCOMING to LibraryStatus.INTERESTED,
            LibraryStatus.INTERESTED to LibraryStatus.INTERESTED,
            LibraryStatus.ON_HOLD to LibraryStatus.ON_HOLD,
        )
        for ((status, visible) in statusPairs) {
            val anime = anime(status, watched = 1, total = 3)
            val repo = repository(anime)
            assertTrue(repo.incrementEpisode(anime.id))
            assertEquals(visible, repo.entry().status)
            assertTrue(repo.editDetails(anime, episodeChange = 1))
            assertFalse(repo.incrementEpisode(anime.id))
            assertEquals(LibraryStatus.COMPLETED, repo.entry().status)
            assertEquals(3, repo.entry().episodesWatched)
            assertEquals(
                LibraryMutation(anime.id, status = LibraryStatus.COMPLETED, episodesWatched = 3),
                openDelta(repo.prepareDelta(testKey)!!.envelope()).libraryMutations.single(),
            )
        }
    }

    @Test
    fun unknownTotalsKeepProgressAndAllowOrdinaryIncrements() {
        for (total in listOf(null, 0, -1)) {
            val anime = anime(LibraryStatus.WATCHING, watched = 3, total = total)
            val repo = repository(anime)
            assertTrue(repo.incrementEpisode(anime.id))
            assertEquals(LibraryStatus.WATCHING, repo.entry().status)
            assertEquals(4, repo.entry().episodesWatched)
            assertTrue(repo.editDetails(anime, status = LibraryStatus.COMPLETED))
            assertEquals(4, repo.entry().episodesWatched)
            assertEquals(LibraryStatus.COMPLETED, repo.entry().status)
        }
    }

    @Test
    fun droppedStatusSurvivesFinalIncrementAndCompletingOvercountCorrectsIt() {
        val dropped = anime(LibraryStatus.DROPPED, watched = 11, total = 12)
        val droppedRepo = repository(dropped)
        assertTrue(droppedRepo.incrementEpisode(dropped.id))
        assertEquals(dropped.copy(episodesWatched = 12, lastModified = 1900000000.0), droppedRepo.entry())

        val overcounted = anime(LibraryStatus.ON_HOLD, watched = 13, total = 12)
        val repo = repository(overcounted)
        assertTrue(repo.editDetails(overcounted, status = LibraryStatus.COMPLETED))
        assertEquals(12, repo.entry().episodesWatched)
        assertTrue(openDelta(repo.prepareDelta(testKey)!!.envelope()).libraryMutations.single().allowEpisodeDecrease)
    }

    @Test
    fun detailCompletionWritesNativeMacStatusAndAbsoluteProgressTogether() {
        val id = "13B2D953-733A-4C92-9D91-714B08AD78BE"
        val bundle = """
            {"schemaVersion":1,"hubDeviceID":"mac-hub","library":[
                {"uuid":"$id","title":"Frieren","status":"Watching","watchedEpisodes":12,"totalEpisodes":28,
                 "tags":"MAL legacy tag","anilistTags":[{"name":"Podróż","rank":96}]}],"recommendations":[]}
        """.trimIndent()
        val envelope = Avs1Crypto.seal(
            testKey, Avs1Crypto.Header(Avs1Crypto.Kind.HUB_BUNDLE, 1u, 1200u, "mac-hub"),
            bundle.encodeToByteArray(),
        )
        val repo = LocalVaultRepository(folder.newFolder().resolve("vault"))
        assertTrue(repo.mergeBundle(testKey, envelope))
        assertTrue(repo.editDetails(repo.entry(), status = LibraryStatus.COMPLETED))
        val payload = Avs1Crypto.open(testKey, repo.prepareDelta(testKey)!!.envelope(), Avs1Crypto.Kind.CLIENT_DELTA)
        val delta = vaultJson.parseToJsonElement(payload.payload.decodeToString()).jsonObject
            .getValue("libraryMutations").jsonArray.single().jsonObject
        assertEquals("Completed", delta.getValue("status").jsonPrimitive.content)
        assertEquals("28", delta.getValue("watchedEpisodes").jsonPrimitive.content)
        assertEquals("MAL legacy tag", delta.getValue("tags").jsonPrimitive.content)
        assertFalse("anilistTags" in delta)
        assertEquals(1, repo.entry().tags.size)
    }

    private val fixedClock = java.time.Clock.fixed(java.time.Instant.ofEpochSecond(1900000000), java.time.ZoneOffset.UTC)

    private fun LocalVaultRepository.entry() = views.value.bundle.libraryEntries.single()

    private fun anime(status: LibraryStatus, watched: Int, total: Int?) =
        LibraryEntry("frieren", "Frieren", status = status, episodesWatched = watched, totalEpisodes = total)

    private fun repository(anime: LibraryEntry) = LocalVaultRepository(folder.newFolder().resolve("vault"), fixedClock).apply {
        mergeBundle(testKey, sealedBundle(1u, fixtureBundle.copy(libraryEntries = listOf(anime))))
    }
}
