package pl.jankonkol.animevault

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.*

class ColdHybridSearchTest {
    @Test fun previewUsesCurrentFiltersAndNeverInitializesEitherIndex() {
        val hit = LibraryEntry("0", "Łódź", englishTitle = "Boat", alternateTitles = listOf("舟"),
            genres = listOf("Dramat"), romanceDynamic = "single_couple", score = 9)
        val rows = listOf(hit.copy(id = "a", score = 7), hit.copy(id = "b", genres = emptyList()),
            hit.copy(id = "c", romanceDynamic = null), hit.copy(id = "d", status = LibraryStatus.DROPPED), hit)
        val filters = LibraryFilters(setOf(hit.status), setOf(9), facets = setOf(
            LibraryFacet(LibraryFacetKind.GENRE, "dramat"),
            LibraryFacet(LibraryFacetKind.ROMANCE, "single_couple"),
        ))
        LibrarySearchSnapshot(rows).use { snapshot ->
            for (term in listOf("łodz", "BOAT", "舟")) {
                val lookup = LibraryLookup(snapshot, term, TitleLanguage.ENGLISH, true)
                val result = checkNotNull(lookup.preview(filters, Job()))
                assertTrue(result.provisional)
                assertEquals(listOf(hit), result.entries)
                assertTrue(result.tiles.isEmpty())
                assertFalse(snapshot.isInitialized())
                assertTrue(snapshot.cold(true))
            }
        }
    }

    @Test fun boundedPreviewDoesNotTruncateFinalResultsOrReappearOnWarmText() {
        val rows = List(50) { LibraryEntry("$it", "Boat $it", lastModified = it.toDouble()) }
        LibrarySearchSnapshot(rows).use { snapshot ->
            val lookup = LibraryLookup(snapshot, "boat", TitleLanguage.ENGLISH, false)
            val filters = LibraryFilters()
            val preview = checkNotNull(lookup.preview(filters, Job()))
            assertTrue(preview.entries.size in 1..24)
            assertFalse(snapshot.isInitialized())
            val final = lookup.resolve(filters, Job())
            assertFalse(final.provisional)
            assertEquals(rows.reversed(), final.entries)
            assertNull(lookup.preview(filters, Job()))
            assertTrue(snapshot.cold(true))
            assertTrue(lookup.copy(hybrid = true).preview(filters, Job())!!.provisional)
        }
    }

    @Test fun noFalseEmptyPreviewAndNoWorkAfterCancellation() {
        LibrarySearchSnapshot(listOf(LibraryEntry("1", "Boat"))).use { snapshot ->
            val lookup = LibraryLookup(snapshot, "川", TitleLanguage.ENGLISH, true)
            assertNull(lookup.preview(LibraryFilters(), Job()))
            assertThrows(CancellationException::class.java) {
                lookup.preview(LibraryFilters(), Job().apply { cancel() })
            }
            assertFalse(snapshot.isInitialized())
            snapshot.retire()
            assertThrows(CancellationException::class.java) { lookup.resolve(LibraryFilters(), Job()) }
        }
    }
}
