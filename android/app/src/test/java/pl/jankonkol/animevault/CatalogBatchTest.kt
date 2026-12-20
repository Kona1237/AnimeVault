package pl.jankonkol.animevault

import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.*

class CatalogBatchTest {
    @Test fun splitWithOptInCommas() {
        assertEquals(listOf("A, B","C","D"), catalogTitles(" A, B ; C\r\nD\na, b;", false))
        assertEquals(listOf("A","B","C"), catalogTitles("A,B;C", true))
    }

    @Test fun partialOutage() = runBlocking {
        val groups = mutableListOf<CatalogGroup>()
        val queries = listOf("Whispering me a love sonc","__missing__","Alien Stage","Cowboy Bebop")
        searchBatch(queries, { q ->
            File("src/main/assets/catalog.tsv").useLines { offlineTitles(it,q) }
        }, { q ->
            if (q=="Cowboy Bebop") listOf(LibraryEntry("one",q,1))
            else throw IOException()
        }, { groups.add(it) })
        assertEquals(queries, groups.map { it.query })
        assertEquals(listOf(54233L,null,55255L,1L), groups.map { it.rows.singleOrNull()?.malId })
        assertFalse(groups.last().offline)
    }

    @Test fun tooManyTitlesNeverSendRequests() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { searchBatch(List(11) { "Title $it" }, { error("local") }, { error("network") }, {}) }
        }
    }
}
