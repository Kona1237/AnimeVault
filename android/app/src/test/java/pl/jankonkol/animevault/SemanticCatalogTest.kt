package pl.jankonkol.animevault

import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.*

class SemanticCatalogTest {
    @Test fun allExactHitsStayFirstAndNoFilterEscape() {
        val rows = (1..100).map { LibraryEntry("id$it","Title $it", score = if(it%2 == 0) 7 else 5) }
        val allowed = LibrarySearchEngine(rows).search("", LibraryFilters(selectedRatings=setOf(7))).entries
        assertEquals(50,allowed.size)
        val hits = allowed.take(20)
        val result = hits + semanticExtras(hits,allowed).take(10)
        assertEquals(hits,result.take(20))
        assertEquals(30,result.distinctBy { it.id }.size)
        assertTrue(result.all { it.score == 7 })
    }
    @Test fun boundedStorageAndMissingVectors() {
        assertFalse(canInstallGranite(123159770))
        assertTrue(canInstallGranite(160000000))
        assertTrue(DiscoveryNative.top(floatArrayOf(Float.NaN)).isEmpty())
    }
    @Test fun cosineAcrossNativeBoundary() {
        DiscoveryNative.tokens("","")
        val a = FloatArray(384) { 1f }
        assertEquals(1f,DiscoveryNative.cachedScore(a,"positive",a),0.00001f)
        assertEquals(1f,DiscoveryNative.cachedScore(a,"positive",null),0.00001f)
        assertEquals(-1f,DiscoveryNative.cachedScore(a,"zero",FloatArray(384)),0f)
    }
}
