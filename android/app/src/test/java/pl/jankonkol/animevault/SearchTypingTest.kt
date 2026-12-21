package pl.jankonkol.animevault

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.*

class SearchTypingTest {
    @Test fun lookupUsesCurrentSnapshotAndPreservesOrderedMatches() {
        val rows = List(48) { n ->
            LibraryEntry("$n", "Łódź $n", alternateTitles = listOf("舟$n", "Boat $n"),
                score = 7 + n % 2, lastModified = n.toDouble())
        }
        val filters = LibraryFilters(selectedRatings = setOf(7))
        LibrarySearchEngine(rows).use { first ->
            LibrarySearchEngine(rows.dropLast(2)).use { next ->
                val request = LibraryLookup(lazyOf(first), "łodz", TitleLanguage.ENGLISH, false)
                for (text in listOf("łodz", "boat", "舟")) {
                    val lookup = request.copy(query = text)
                    val unfiltered = lookup.resolve(LibraryFilters(), Job())
                    val filtered = lookup.resolve(filters, Job())
                    val changed = lookup.copy(engine = lazyOf(next)).resolve(filters, Job())
                    assertEquals(first.search(text), unfiltered)
                    assertEquals(first.search(text, filters), filtered)
                    assertEquals(next.search(text, filters), changed)
                    assertEquals(listOf("47", "46", "44"),
                        listOf(unfiltered, filtered, changed).map { it.entries.first().id })
                }
            }
        }
    }

    @Test fun cancellationBeforeLookupDoesNotBuildTheIndex() {
        val index = lazy<LibrarySearchEngine> { error("cancelled lookup initialized the index") }
        val request = LibraryLookup(index, "舟", TitleLanguage.ENGLISH, false)
        val job = Job()
        job.cancel()
        assertThrows(CancellationException::class.java) { request.resolve(LibraryFilters(), job) }
        assertFalse(index.isInitialized())
    }

    @Test fun cancellationDuringSortStopsWorkAndLeavesTheIndexUsable() {
        val rows = List(256) { LibraryEntry("$it", "Boat $it") }
        LibrarySearchEngine(rows).use { engine ->
            val job = Job()
            var calls = 0
            assertThrows(CancellationException::class.java) {
                engine.search("boat", LibraryFilters(sort = RatingSort.TITLE), job) {
                    if (++calls == 5) job.cancel()
                    it.title
                }
            }
            assertEquals(5, calls)
            assertEquals(rows.size, engine.search("boat").entries.size)
        }
    }
}
