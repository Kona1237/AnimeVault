package pl.jankonkol.animevault

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.PosterResolver

class CoverResolverTest {
    @Test fun simultaneousRowsShareOneFetchAndRetryOnlyAtExpiry() = runBlocking {
        var clock = 0L
        var calls = 0
        val resolver = PosterResolver(fetch = { if (++calls == 1) null else "cover" }, millis = { clock })
        suspend fun batch() = List(16) { async { resolver.resolve(42) } }.awaitAll()
        assertEquals(List<String?>(16) { null }, batch())
        clock = 299_999
        assertNull(resolver.resolve(42))
        assertEquals(1, calls)
        clock++
        assertEquals(List(16) { "cover" }, batch())
        assertEquals(2, calls)
    }

    @Test fun scrollingKeepsRecentlyRevisitedCover() = runBlocking {
        var clock = 0L
        val fetched = mutableListOf<Long>()
        val resolver = PosterResolver(fetch = { fetched.add(it); it.toString() }, millis = { clock })
        suspend fun visit(id: Long) {
            clock += 2_000
            assertEquals(id.toString(), resolver.resolve(id))
        }
        for (id in 1L..256L) visit(id)
        visit(1)
        visit(257)
        visit(1)
        assertEquals(257, fetched.size)
        visit(2)
        assertEquals(258, fetched.size)
        assertEquals(2L, fetched.last())
    }
}
