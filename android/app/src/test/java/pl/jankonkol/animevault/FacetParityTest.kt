package pl.jankonkol.animevault

import org.junit.Assert.assertEquals
import org.junit.Test
import pl.jankonkol.animevault.data.*

class FacetParityTest {
    @Test
    fun repeatedQueriesCountEachNormalizedFacetOnceAndKeepUnknownSelections() {
        val rows = List(12) { i ->
            LibraryEntry("$i", "Item $i", status = LibraryStatus.WATCHING,
                genres = listOf("Łódź", "lodz"), tags = listOf(AnimeTag("Lodz", 59 + i)))
        }
        val engine = LibrarySearchEngine(rows)
        val genre = LibraryFacet(LibraryFacetKind.GENRE, "lodz")
        val tag = LibraryFacet(LibraryFacetKind.TAG, "lodz")
        val missing = LibraryFacet(LibraryFacetKind.TAG, "missing")
        val filters = LibraryFilters(facets = setOf(genre, missing))
        for (query in listOf("", "item 1", "absent", "")) {
            val counts = engine.search(query, filters).tiles.associate { it.facet to it.count }
            val matched = rows.filter { it.title.contains(query, ignoreCase = true) }
            assertEquals(matched.size, counts[genre])
            assertEquals(matched.count { it.tags.single().rank >= 60 }, counts[tag])
            assertEquals(0, counts[missing])
        }
    }
}
