package pl.jankonkol.animevault

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.data.AiringEntry
import pl.jankonkol.animevault.data.HubBundlePayload
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.LibraryStatus
import pl.jankonkol.animevault.data.LocalVaultRepository
import pl.jankonkol.animevault.data.TitleLanguage
import pl.jankonkol.animevault.data.decodeHubPayload
import pl.jankonkol.animevault.data.displayTitle
import pl.jankonkol.animevault.data.vaultJson
import pl.jankonkol.animevault.data.withReleaseStatus
import pl.jankonkol.animevault.data.withReleaseStatuses
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class LibraryReleaseStatusTest {
    @get:Rule val folder = TemporaryFolder()

    private val now = Instant.parse("2026-07-01T10:00:00Z")
    private val legacy = LibraryEntry("anime", "Anime", status = LibraryStatus.PLANNED)

    @Test
    fun unreleasedEntriesUseFlagDateOrFutureSeasonWithNoAiredEpisodes() {
        val upcoming = listOf(
            legacy.copy(isUnreleased = true),
            legacy.copy(releaseDate = "2026-07-04"),
            legacy.copy(releaseDate = "2026-07-01T11:00:00Z"),
            legacy.copy(year = 2027, airedEpisodes = 0),
            legacy.copy(year = 2026, season = "fall", airedEpisodes = 0),
            legacy.copy(releaseDate = "2026-09-00"),
        )
        for (entry in upcoming) {
            assertEquals(LibraryStatus.UPCOMING, entry.withReleaseStatus(now).status)
        }
    }

    @Test
    fun releasedEntriesWithoutManualStatusBecomeInterested() {
        val released = listOf(
            legacy,
            legacy.copy(status = LibraryStatus.UPCOMING, releaseDate = "2026-06-30", isUnreleased = true),
            legacy.copy(year = 2027, airedEpisodes = 1),
            legacy.copy(year = 2027, episodesWatched = 1),
            legacy.copy(year = 2026, season = "spring"),
        )
        for (entry in released) {
            assertEquals(LibraryStatus.INTERESTED, entry.withReleaseStatus(now).status)
        }
    }

    @Test
    fun allFourManualStatusesSurviveBeforeAndAfterPremiere() {
        for (manual in listOf(LibraryStatus.WATCHING, LibraryStatus.COMPLETED, LibraryStatus.ON_HOLD, LibraryStatus.DROPPED)) {
            assertEquals(manual, legacy.copy(status = manual, isUnreleased = true).withReleaseStatus(now).status)
            assertEquals(manual, legacy.copy(status = manual, year = 2024).withReleaseStatus(now).status)
        }
    }

    @Test
    fun onlyEpisodeOneControlsPremiereAndReevaluationUsesTheCurrentClock() {
        val premiere = AiringEntry(legacy.id, legacy.title, 1, now.epochSecond + 60)
        val bundle = HubBundlePayload(listOf(legacy), airingSchedule = listOf(premiere))
        assertEquals(LibraryStatus.UPCOMING, bundle.withReleaseStatuses(now).libraryEntries.single().status)
        assertEquals(LibraryStatus.INTERESTED, bundle.withReleaseStatuses(now.plusSeconds(60)).libraryEntries.single().status)
        val nextEpisode = bundle.copy(airingSchedule = listOf(premiere.copy(episode = 2)))
        assertEquals(LibraryStatus.INTERESTED, nextEpisode.withReleaseStatuses(now).libraryEntries.single().status)
    }

    @Test
    fun nativeSnapshotAcceptsMissingLegacyAndFirstClassStatuses() {
        val file = folder.newFile()
        file.writeText("""
            {"bundle":{"libraryEntries":[
                {"id":"a","title":"A","status":"planned","releaseDate":"2027-01-01"},
                {"id":"b","title":"B","status":"upcoming","isUnreleased":true},
                {"id":"c","title":"C","year":2024}
            ],"recommendations":[]}}
        """.trimIndent())
        val repo = LocalVaultRepository(file, Clock.fixed(now, ZoneOffset.UTC))
        assertEquals(listOf("a", "b"), repo.search("", LibraryStatus.UPCOMING).map { it.id })
        assertEquals(listOf("c"), repo.search("", LibraryStatus.INTERESTED).map { it.id })
        assertEquals("\"upcoming\"", vaultJson.encodeToString(LibraryStatus.serializer(), LibraryStatus.UPCOMING))
    }

    @Test
    fun macProjectionReadsReleaseMetadataExplicitDroppedAndBothTitleVariants() {
        val bundle = decodeHubPayload("""
            {"schemaVersion":1,"hubDeviceID":"hub","library":[
                {"uuid":"00000000-0000-0000-0000-000000000001","title":"A","englishTitle":"English",
                 "romajiTitle":"Romaji","status":"Plan to Watch","releaseDate":"2027-01-01"},
                {"uuid":"00000000-0000-0000-0000-000000000002","title":"B","status":"Dropped",
                 "isUnreleased":true},
                {"uuid":"00000000-0000-0000-0000-000000000003","title":"C","status":"Interested",
                 "startDate":"2028-01-01"},
                {"uuid":"00000000-0000-0000-0000-000000000004","title":"D","status":"Plan to Watch",
                 "catalogStatus":"Not yet aired"}
            ],"recommendations":[{"malID":914,"title":"Rec","matchPercentage":91,"totalEpisodes":12,
                 "englishTitle":"English rec","romajiTitle":"Romaji rec","releaseDate":"2027-04-04",
                 "season":"spring","reason":"Powód","score":8.44}],"tastePatternsSummary":"Gust"}
        """.trimIndent(), "hub").payload.withReleaseStatuses(now)
        val (upcoming, dropped, interested, unaired) = bundle.libraryEntries
        assertEquals(LibraryStatus.UPCOMING, upcoming.status)
        assertEquals(LibraryStatus.DROPPED, dropped.status)
        assertEquals("English", upcoming.displayTitle(TitleLanguage.ENGLISH))
        assertEquals("Romaji", upcoming.displayTitle(TitleLanguage.ROMAJI))
        assertEquals("B", dropped.displayTitle(TitleLanguage.ROMAJI))
        assertEquals(LibraryStatus.INTERESTED, interested.status)
        assertEquals(LibraryStatus.UPCOMING, unaired.status)
        assertEquals(true, unaired.isUnreleased)
        val recommendation = bundle.recommendations.single()
        assertEquals(12, recommendation.totalEpisodes)
        assertEquals("English rec", recommendation.englishTitle)
        assertEquals("Romaji rec", recommendation.romajiTitle)
        assertEquals("2027-04-04", recommendation.releaseDate)
        assertEquals("spring", recommendation.season)
        assertEquals("Powód", recommendation.reason)
        assertEquals(8.44, recommendation.score)
        assertEquals("Gust", bundle.tastePatternsSummary)
    }
}
