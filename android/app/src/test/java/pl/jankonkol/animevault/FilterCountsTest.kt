package pl.jankonkol.animevault

import org.junit.Assert.assertEquals
import org.junit.Test
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.LibraryStatus
import pl.jankonkol.animevault.data.RatingSort
import pl.jankonkol.animevault.data.ratingEntries
import pl.jankonkol.animevault.data.ratingFilterCounts

class FilterCountsTest {
    @Test
    fun scoreCountsMatchRatingFiltersIncludingBothUnratedValues() {
        val scores = listOf(null, 0, 8, 8, 10)
        val entries = scores.mapIndexed { index, score ->
            LibraryEntry(index.toString(), "Anime $index", status = LibraryStatus.COMPLETED, score = score)
        }

        val counts = ratingFilterCounts(entries)
        assertEquals(mapOf(0 to 2, 8 to 2, 10 to 1), counts)
        for (score in 0..10) {
            assertEquals(counts[score] ?: 0, ratingEntries(entries, score, RatingSort.HIGH_FIRST).size)
        }
    }
}
