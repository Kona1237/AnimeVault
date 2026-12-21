package pl.jankonkol.animevault
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.DiscoveryNative

class HybridFallbackTest {
    @Test fun closedIndexFallsBackWithoutLosingFragmentsOrFilters() {
        val engine=LibrarySearchEngine(listOf(LibraryEntry("1","Orbit"),LibraryEntry("2","Orbits"),LibraryEntry("3","Orbit",score=7)))
        engine.close()
        val filters=LibraryFilters(selectedRatings=setOf(7))
        for (q in listOf("rbi","OR *", "Orbit", " ")) {
            assertEquals(engine.search(q),engine.hybrid(q))
            assertEquals(engine.search(q,filters),engine.hybrid(q,filters))
        }
        assertFalse(engine.ftsReady)
        assertArrayEquals(intArrayOf(2,1,0),DiscoveryNative.hybridOrder(intArrayOf(0,1,2)))
        assertNull(DiscoveryNative.hybridOrder(intArrayOf(7)))
    }

    @Test fun fusionKeepsTextOnFailureAndPlacesSuggestionsBeforeInteriorFragments() {
        val rows=listOf("prefix","fragment","meaning").map { LibraryEntry(it,it) }
        val text=LibrarySearchResult(rows.take(2),emptyMap(),3,emptyMap(),3,emptyMap(),emptyList(),
            mapOf("prefix" to MatchReason.PREFIX,"fragment" to MatchReason.FRAGMENT))
        assertSame(text,pl.jankonkol.animevault.ui.mergeFusion(text,text.entries))
        val combined=pl.jankonkol.animevault.ui.mergeFusion(text,rows)
        assertEquals(listOf("prefix","meaning","fragment"),combined.entries.map { it.id })
        assertEquals(MatchReason.SEMANTIC,combined.reasons["meaning"])
        assertEquals(text.scoreCounts,combined.scoreCounts)
    }

    @Test fun changingFiltersReplacesTheCandidatePool() {
        val engine=LibrarySearchEngine(listOf(LibraryEntry("1","One",score=7),LibraryEntry("2","Two",score=8)))
        val seven=LibraryFilters(selectedRatings=setOf(7))
        val first=engine.semanticPool(seven)
        assertSame(first,engine.semanticPool(seven.copy()))
        assertEquals("1",first.single().id)
        assertEquals("2",engine.semanticPool(LibraryFilters(selectedRatings=setOf(8))).single().id)
        assertEquals(first,engine.semanticPool(seven))
        engine.close()
    }
}
