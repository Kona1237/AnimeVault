package pl.jankonkol.animevault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.LibraryStatus
import pl.jankonkol.animevault.data.LocalVaultRepository
import pl.jankonkol.animevault.data.decodeHubPayload
import pl.jankonkol.animevault.data.seasonGroups

class SeasonsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun blankSeasonFallsBackToReleaseMonthAndIgnoresUserStartDate() {
        val entries = listOf(
            LibraryEntry("spring", "A", releaseDate = "2026-04-00", season = " "),
            LibraryEntry("winter", "B", releaseDate = "2026-03-15", startDate = "2026-10-10"),
            LibraryEntry("summer", "C", releaseDate = "2026-08"),
            LibraryEntry("autumn", "D", releaseDate = "2026-10-10"),
            LibraryEntry("manual", "E", releaseDate = "2026-10-10", season = "winter"),
            LibraryEntry("unknown", "F", startDate = "2026-08-03"),
        )
        val groups = seasonGroups(entries)
        assertEquals(
            listOf("Jesień 2026", "Lato 2026", "Wiosna 2026", "Zima 2026", "Bez przypisanego sezonu"),
            groups.map { it.period.label },
        )
        assertEquals(setOf("winter", "manual"), groups[3].entries.map { it.id }.toSet())
    }

    @Test
    fun groupsByMostRecentSeasonThenYearWithUnassignedTitlesLast() {
        val groups = seasonGroups(listOf(
            entry("Winter", 2025, "Winter"),
            entry("Unknown", null, "Spring"),
            entry("Zeta", 2025, "FaLL"),
            entry("Year only", 2025, "N/A"),
            entry("Alpha", 2025, "Jesień"),
            entry("Spring", null, "2026 spring"),
            entry("Summer", null, "Lato 2025"),
            entry("Older", 2024),
        ))
        assertEquals(
            listOf("Wiosna 2026", "Jesień 2025", "Lato 2025", "Zima 2025", "Rok 2025", "Rok 2024", "Bez przypisanego sezonu"),
            groups.map { it.period.label },
        )
        assertEquals(listOf("Alpha", "Zeta"), groups[1].entries.map(LibraryEntry::title))
        assertTrue(seasonGroups(emptyList()).isEmpty())
    }

    @Test
    fun readsSeasonFromMacBundleAndFromAnExistingCachedMacRecord() {
        val id = "3e505e35-777b-4ee7-81e6-74e64b561dbc"
        val macRecord = """{"uuid":"$id","title":"Anime","year":2025,"season":"Summer"}"""
        val decoded = decodeHubPayload(
            """{"schemaVersion":1,"hubDeviceID":"mac","library":[$macRecord],"recommendations":[]}""",
            "mac",
        )
        assertEquals("Lato 2025", seasonGroups(decoded.payload.libraryEntries).single().period.label)

        val cached = folder.newFile().apply {
            writeText("""
                {
                  "bundle": {
                    "libraryEntries": [{"id":"$id","title":"Anime","status":"planned","year":2025}],
                    "recommendations": []
                  },
                  "macRecords": {"$id": $macRecord}
                }
            """.trimIndent())
        }
        val restored = LocalVaultRepository(cached).views.value.bundle.libraryEntries
        assertEquals("Lato 2025", seasonGroups(restored).single().period.label)
    }

    private fun entry(title: String, year: Int?, season: String? = null) =
        LibraryEntry(title, title, status = LibraryStatus.PLANNED, year = year, season = season)
}
