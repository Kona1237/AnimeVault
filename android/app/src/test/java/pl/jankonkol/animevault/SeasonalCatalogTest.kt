package pl.jankonkol.animevault

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.crypto.Avs1Crypto
import pl.jankonkol.animevault.data.*

class SeasonalCatalogTest {
    @get:Rule val folder = TemporaryFolder()
    private val december = LocalDate.of(2026, 12, 31)

    @Test fun macOrderIsIndependentOfLibraryAndSurvivesOfflineRestart() {
        val json = """{
            "schemaVersion":2,"hubDeviceID":"test-hub","recommendations":[],
            "library":[{"uuid":"00000000-0000-0000-0000-000000000001","title":"Zulu","year":2001}],
            "seasonalCatalogs":[
                {"year":2027,"season":"winter","anime":[]},
                {"year":2026,"season":"fall","anime":[
                    {"title":"Zulu","matchPercentage":0,"reason":"","polishSummary":"Opis"},
                    {"title":"Alpha","malID":77,"matchPercentage":0,"reason":""},
                    {"title":"Alpha","malID":78,"matchPercentage":0,"reason":""}
                ]}
            ]
        }"""
        val envelope = Avs1Crypto.seal(
            testKey, Avs1Crypto.Header(Avs1Crypto.Kind.HUB_BUNDLE, 1u, 1_700_000_000u, "test-hub"),
            json.encodeToByteArray(), version = Avs1Crypto.VERSION_V2,
        )
        val file = folder.root.resolve("vault")
        assertTrue(LocalVaultRepository(file).mergeBundle(testKey, envelope))
        val repo = LocalVaultRepository(file)
        val bundle = repo.views.value.bundle
        assertTrue(bundle.recommendations.isEmpty())
        assertEquals(2001, bundle.libraryEntries.single().year)
        val rows = bundle.upcomingSeasons(december).first().entries
        assertEquals(listOf("Zulu", "Alpha", "Alpha"), rows.map { it.title })
        assertEquals(3, rows.map { it.id }.distinct().size)
        assertEquals("Opis", rows.first().synopsisPl)
        assertNull(bundle.detailMatch(rows.first()))
        assertEquals(0, repo.views.value.pendingDeltaCount)
        assertTrue(repo.addCatalogEntry(rows.first()))
        assertFalse(repo.addCatalogEntry(rows.first()))
        val reopened = LocalVaultRepository(file)
        val added = reopened.views.value.bundle.detailMatch(rows.first())!!
        assertNull(added.malId)
        assertEquals(2026, added.year)
        assertEquals("fall", added.season)
        java.util.UUID.fromString(added.id)
        assertTrue(reopened.editDetails(rows.first(), score = 8))
        val entries = reopened.views.value.bundle.libraryEntries
        assertEquals(2, entries.size)
        assertNull(entries.single { it.year == 2001 }.score)
        assertEquals(8, entries.single { it.year == 2026 }.score)
    }

    @Test fun selectionUsesExactQuarterAndRollsOverWithoutRevivingAnOldYear() {
        val bundle = HubBundlePayload()
        val groups = bundle.upcomingSeasons(december)
        assertEquals(listOf("Jesień 2026", "Zima 2027", "Wiosna 2027"), groups.map { it.period.label })
        val spring = groups.last().period
        assertEquals("Zima 2027", groups.selectedSeason(SeasonPeriod(2027)).period.label)
        val january = bundle.upcomingSeasons(december.plusDays(1))
        assertEquals(spring, january.selectedSeason(spring).period)
        for (invalid in listOf(null, SeasonPeriod(2027), spring.copy(year = 2020), groups.first().period)) {
            assertEquals("Zima 2027", january.selectedSeason(invalid).period.label)
        }
        assertEquals("Lato 2027", january.last().period.label)
    }

    @Test fun onlyLegacySnapshotsFallBackToLibrary() {
        val old = HubBundlePayload(libraryEntries = listOf(
            LibraryEntry("one", "Old", releaseDate = "2001-12"),
            LibraryEntry("two", "Current", releaseDate = "2026-12"),
        ))
        assertEquals("two", old.upcomingSeasons(december).flatMap { it.entries }.single().id)
        assertTrue(old.copy(seasonalCatalogs = emptyList()).upcomingSeasons(december).all { it.entries.isEmpty() })
    }

    @Test fun seasonalRowsNeverMatchAnUnrelatedIdOrConflictingMal() {
        val item = LibraryEntry("seasonal:2026:AUTUMN:0", "Same", malId = 42, year = 2026)
        val other = item.copy(malId = 99)
        val match = item.copy(id = "right", title = "Translated")
        assertNull(HubBundlePayload(listOf(other)).detailMatch(item))
        assertEquals(match, HubBundlePayload(listOf(other, match)).detailMatch(item))
        assertNull(HubBundlePayload(listOf(other, other.copy(id = "other"))).detailMatch(item.copy(malId = null)))
    }
}
