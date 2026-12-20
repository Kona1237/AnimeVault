package pl.jankonkol.animevault

import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.*

class CatalogPostersTest {
    private val mal = "https://cdn.myanimelist.net/images/anime/1/2.jpg"
    private val ani = "https://s4.anilist.co/file/anilistcdn/media/anime/cover/a.webp"
    private fun gzip(text: String): ByteArray = ByteArrayOutputStream().also { out ->
        GZIPOutputStream(out).use { it.write(text.toByteArray()) }
    }.toByteArray()

    @Test fun onlyMissingAfterRanking() {
        val ranked = offlineTitles(sequenceOf("8\t2020\t1\tOther\tA", "3\t2021\t1\tA", "2\t2022\t1\tA"), listOf("A"))
        val kept = LibraryEntry("kept", "A", 3, coverUrl = "existing")
        val input = ranked + ("B" to listOf(kept, LibraryEntry("none", "B")))
        val result = input.withCatalogPosters { gzip("""{"2":"$ani","3":"$mal","8":"$ani"}""").inputStream() }
        assertEquals(listOf(3L, 2L), result.getValue("A").map { it.malId })
        assertEquals(listOf(mal, ani), result.getValue("A").map { it.coverUrl })
        assertEquals(input["B"], result["B"])
        assertSame(result, result.withCatalogPosters { error("unexpected read") })
    }

    @Test fun rejectInvalidEntries() {
        for (bad in listOf(mal.replace("https", "http"), "$mal?q", mal.replace("/1/", "/../"),
            mal.replace("2.jpg", "Placeholder.png"), "https://example.org/a.jpg", ani + "x")) {
            assertEquals(mapOf(3L to mal), catalogPosters(setOf(1L, 2L, 3L)) {
                gzip("""{"1":"$bad","02":"$ani","3":"$mal"}""").inputStream()
            })
        }
    }

    @Test fun missingCorruptOrOversize() {
        val input = mapOf("A" to listOf(LibraryEntry("a", "A", 1)))
        assertSame(input, input.withCatalogPosters { throw FileNotFoundException() })
        val valid = gzip("""{"1":"$mal"}""")
        for (bytes in listOf(valid.dropLast(1).toByteArray(), gzip("{"), gzip("""{"1":"$mal","2":3}"""),
            valid.copyOf((2 shl 20) + 1), gzip(" ".repeat(8 shl 20) + """{"1":"$mal"}"""))) {
            assertSame(input, input.withCatalogPosters { bytes.inputStream() })
        }
    }
}
