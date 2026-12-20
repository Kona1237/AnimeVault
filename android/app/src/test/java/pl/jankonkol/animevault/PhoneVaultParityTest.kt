package pl.jankonkol.animevault

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.crypto.Avs1Crypto
import pl.jankonkol.animevault.data.AiringEntry
import pl.jankonkol.animevault.data.DEFAULT_RATING_SORT
import pl.jankonkol.animevault.data.FeedbackReason
import pl.jankonkol.animevault.data.FeedbackSentiment
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.LibraryStatus
import pl.jankonkol.animevault.data.LocalVaultRepository
import pl.jankonkol.animevault.data.RatingSort
import pl.jankonkol.animevault.data.TitleLanguage
import pl.jankonkol.animevault.data.displayTitle
import pl.jankonkol.animevault.data.ratingEntries
import pl.jankonkol.animevault.data.vaultJson
import pl.jankonkol.animevault.ui.VaultTab
import pl.jankonkol.animevault.ui.calendarDays
import java.time.LocalDate
import java.time.ZoneId

class PhoneVaultParityTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun swipeAndNavigationShareFiveOrderedDestinations() {
        assertEquals(
            listOf("Biblioteka", "Oceny", "Dla Ciebie", "Kalendarz", "Sezony"),
            VaultTab.entries.map(VaultTab::label),
        )
    }

    @Test
    fun ratingsDefaultToUnratedInDisplayedTitleOrder() {
        val entries = listOf(
            rated("first", "Alfa", null).copy(englishTitle = "Zulu", lastModified = 1200.0),
            rated("rated", "Feniks", 7),
            rated("zero", "Beta", 0).copy(englishTitle = "Alfa", lastModified = 1100.0),
            rated("third", "Cień", null),
        )
        assertEquals(RatingSort.TITLE, DEFAULT_RATING_SORT)
        val visible = ratingEntries(entries) { it.displayTitle(TitleLanguage.ENGLISH) }
        assertEquals(listOf("zero", "third", "first"), visible.map(LibraryEntry::id))
    }

    @Test
    fun ratingsUseMacScoreOrderIncludingUnratedAndLocaleTitleTies() {
        val entries = listOf(
            rated("z", "Zamek", 7).copy(year = 2024), rated("l", "Łowca", 7).copy(year = 2024),
            rated("b", "Bal", null).copy(lastModified = 1200.0),
            rated("a", "Amulet", 10).copy(year = 2000, lastModified = 1100.0),
            rated("c", "Cień", 0), rated("d", "Droga", 1).copy(year = 2010),
        )
        fun ids(score: Int?, sort: RatingSort) = ratingEntries(entries, score, sort).map(LibraryEntry::id)
        assertEquals(listOf("a", "l", "z", "d", "b", "c"), ids(null, RatingSort.HIGH_FIRST))
        assertEquals(listOf("b", "c", "d", "l", "z", "a"), ids(null, RatingSort.LOW_FIRST))
        assertEquals(listOf("a", "b", "c", "d", "l", "z"), ids(null, RatingSort.TITLE))
        assertEquals(listOf("b", "c"), ids(0, RatingSort.HIGH_FIRST))
        assertEquals(listOf("l", "z"), ids(7, RatingSort.HIGH_FIRST))
        assertEquals(listOf("b", "a", "c", "d", "l", "z"), ids(null, RatingSort.UPDATED))
        assertEquals(listOf("l", "z", "d", "a", "b", "c"), ids(null, RatingSort.YEAR_DESCENDING))
        assertEquals(listOf("a", "d", "l", "z", "b", "c"), ids(null, RatingSort.YEAR_ASCENDING))
        assertTrue(ids(4, RatingSort.LOW_FIRST).isEmpty())
    }

    @Test
    fun coalescesUnsentProgressAroundOtherEditsWithoutChangingInFlightBytes() {
        val file = folder.root.resolve("vault")
        val repo = LocalVaultRepository(file)
        repo.mergeBundle(testKey, sealedBundle(1u, fixtureBundle.copy(
            libraryEntries = fixtureBundle.libraryEntries.map { it.copy(totalEpisodes = 30) },
        )))
        repo.incrementEpisode("fixture-a")
        val inFlight = repo.prepareDelta(testKey)!!
        repeat(5) {
            repo.incrementEpisode("fixture-a")
            repo.setScore("fixture-b", it + 1)
        }

        val reopened = LocalVaultRepository(file)
        assertEquals(3, reopened.views.value.pendingDeltaCount)
        assertArrayEquals(inFlight.envelope(), reopened.prepareDelta(testKey)!!.envelope())
        reopened.acknowledge(inFlight.sequence)
        assertEquals(2, reopened.views.value.pendingDeltaCount)
        val delta = openDelta(reopened.prepareDelta(testKey)!!.envelope())
        assertEquals(7, delta.libraryMutations.first().episodesWatched)
        assertEquals(5, delta.libraryMutations.last().score)
    }

    @Test
    fun correctionBelowPreviousProgressPersistsUntilReflected() {
        val repo = LocalVaultRepository(folder.root.resolve("vault"))
        repo.mergeBundle(testKey, sealedBundle(1u))
        assertTrue(repo.decrementEpisode("fixture-a"))
        assertFalse(repo.decrementEpisode("fixture-a"))
        val flight = repo.prepareDelta(testKey)!!
        assertEquals(0, openDelta(flight.envelope()).libraryMutations.single().episodesWatched)
        repo.acknowledge(flight.sequence)
        repo.mergeBundle(testKey, sealedBundle(2u))
        assertEquals(0, repo.search("dawn").single().episodesWatched)
        val reflected = fixtureBundle.copy(libraryEntries = fixtureBundle.libraryEntries.map {
            if (it.id == "fixture-a") it.copy(episodesWatched = 0) else it
        })
        repo.mergeBundle(testKey, sealedBundle(3u, reflected))
        repo.mergeBundle(testKey, sealedBundle(4u))
        assertEquals(1, repo.search("dawn").single().episodesWatched)
    }

    @Test
    fun calendarUsesSevenLocalDatesAndJoinsLibraryCovers() {
        val zone = ZoneId.of("Europe/Warsaw")
        val today = LocalDate.of(2026, 3, 23)
        val cover = "https://example.test/cover.jpg"
        fun event(day: Long, hour: Int) = AiringEntry(
            "fixture-a", "Fixture Dawn", (day + 2).toInt(),
            today.plusDays(day).atTime(hour, 5).atZone(zone).toEpochSecond(),
        )
        val bundle = fixtureBundle.copy(
            libraryEntries = fixtureBundle.libraryEntries.map { it.copy(coverUrl = cover) },
            airingSchedule = listOf(event(6, 15), event(0, 19), event(0, 11), event(-1, 23), event(7, 0)),
        )
        val days = calendarDays(bundle, today, zone)
        assertEquals(listOf(today, today.plusDays(6)), days.keys.toList())
        assertEquals(listOf("11:05", "19:05"), days.getValue(today).map { it.time })
        assertEquals(cover, days.getValue(today).first().anime.coverUrl)
        assertEquals("15:05", days.getValue(today.plusDays(6)).single().time)
    }

    @Test
    fun readsMacPublisherAndEmitsMacDeltaWithMetadataAndUpcomingRecords() {
        val file = folder.root.resolve("vault")
        val clock = java.time.Clock.fixed(java.time.Instant.ofEpochSecond(1300), java.time.ZoneOffset.UTC)
        val repo = LocalVaultRepository(file, clock)
        val id = "13B2D953-733A-4C92-9D91-714B08AD78BE"
        val macJson = """
            {"schemaVersion":1,"publishedAt":1200,"hubDeviceID":"mac-hub",
             "library":[{"uuid":"$id","title":"Shiro","englishTitle":"White","studio":"Studio Test",
               "malID":29,"watchedEpisodes":4,"totalEpisodes":12,"score":8,"year":2024,
               "status":"Watching","genres":"Fantasy|Drama","coverImageURL":"https://example.test/cover.jpg",
               "createdAt":900,"lastModified":950}],
             "recommendations":[{"malID":30,"title":"Blue","matchPercentage":91.6,"year":2025,
               "reason":"Fantasy","genres":["Fantasy"],"coverImageURL":"https://example.test/blue.jpg"}],
             "translationsPL":{"29":"Polski opis.","30":"Nowa seria."},"feedback":[]}
        """.trimIndent()
        val envelope = Avs1Crypto.seal(
            testKey, Avs1Crypto.Header(Avs1Crypto.Kind.HUB_BUNDLE, 1u, 1200u, "mac-hub"),
            macJson.encodeToByteArray(),
        )
        assertTrue(repo.mergeBundle(testKey, envelope))
        val view = repo.views.value
        assertTrue(view.macPayload)
        assertEquals(listOf("Fantasy", "Drama"), view.bundle.libraryEntries.single().genres)
        assertEquals("Polski opis.", view.bundle.libraryEntries.single().synopsisPl)
        val recommendation = view.bundle.recommendations.single()
        assertEquals(92, recommendation.matchPercent)
        assertEquals("Nowa seria.", recommendation.summaryPl)
        assertTrue(repo.addUpcoming(recommendation))
        assertFalse(repo.addUpcoming(recommendation))
        assertTrue(repo.decrementEpisode(id))
        assertTrue(repo.recordOpinion(recommendation, FeedbackSentiment.DISLIKE, FeedbackReason.VISUAL_STYLE))
        val flight = repo.prepareDelta(testKey)!!
        val opened = Avs1Crypto.open(testKey, flight.envelope(), Avs1Crypto.Kind.CLIENT_DELTA)
        val delta = vaultJson.parseToJsonElement(opened.payload.decodeToString()).jsonObject
        assertEquals(opened.header.deviceId, delta.getValue("clientDeviceID").jsonPrimitive.content)
        val records = delta.getValue("libraryMutations").jsonArray.map { it.jsonObject }
        val original = records.single { it.getValue("uuid").jsonPrimitive.content == id }
        assertEquals("3", original.getValue("watchedEpisodes").jsonPrimitive.content)
        assertEquals("Studio Test", original.getValue("studio").jsonPrimitive.content)
        val newEntry = records.single { it.getValue("title").jsonPrimitive.content == "Blue" }
        assertEquals("Plan to Watch", newEntry.getValue("status").jsonPrimitive.content)
        assertEquals("30", newEntry.getValue("malID").jsonPrimitive.content)
        val opinion = delta.getValue("feedbackSignals").jsonArray.single().jsonObject
        assertEquals("visualStyle", opinion.getValue("reason").jsonPrimitive.content)

        repo.acknowledge(flight.sequence)
        val reopened = LocalVaultRepository(file, clock)
        assertTrue(reopened.setScore(id, 9))
        val next = Avs1Crypto.open(testKey, reopened.prepareDelta(testKey)!!.envelope(), Avs1Crypto.Kind.CLIENT_DELTA)
        val nextRecord = vaultJson.parseToJsonElement(next.payload.decodeToString()).jsonObject
            .getValue("libraryMutations").jsonArray.single().jsonObject
        assertEquals("3", nextRecord.getValue("watchedEpisodes").jsonPrimitive.content)
        assertEquals("1300", nextRecord.getValue("lastModified").jsonPrimitive.content)
        assertEquals("1300", original.getValue("lastModified").jsonPrimitive.content)
    }

    private fun rated(id: String, title: String, score: Int?) =
        LibraryEntry(id, title, status = LibraryStatus.WATCHING, score = score)
}
