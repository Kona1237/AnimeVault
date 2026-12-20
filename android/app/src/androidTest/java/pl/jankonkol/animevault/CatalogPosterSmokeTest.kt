package pl.jankonkol.animevault

import android.test.InstrumentationTestCase
import android.util.Log
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.json.Json
import pl.jankonkol.animevault.data.*

class CatalogPosterSmokeTest : InstrumentationTestCase() {
    fun testPackagedPosterIndex() {
        val assets = instrumentation.targetContext.assets
        val ids = assets.open("catalog.tsv").bufferedReader().useLines { lines ->
            lines.drop(1).map { it.substringBefore('\t').toLong() }.toSet()
        }
        val posters = catalogPosters(ids) { assets.open(CATALOG_POSTERS) }
        assertTrue(posters.isNotEmpty())
        val packaged = assets.open(CATALOG_POSTERS).use { stream ->
            GZIPInputStream(stream).bufferedReader().use {
                Json.decodeFromString<Map<String, String>>(it.readText())
            }
        }
        assertEquals(packaged.size, posters.size)
        assertTrue(posters.all { (id, url) -> packaged[id.toString()] == url })
        Log.i("AVCatalogPoster", "PASS packaged ids=${ids.size} posters=${posters.size}")
    }

    fun testSyntheticOfflineIndex() {
        val url = "https://cdn.myanimelist.net/images/anime/1/2.jpg"
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { it.write("""{"9":"$url","2":"$url"}""".toByteArray()) }
        val ranked = offlineTitles(sequenceOf("9\t2020\t12\tDemo", "2\t2021\t1\tDemo"), listOf("Demo"))
        val rows = ranked.getValue("Demo")
        val kept = rows.last().copy(coverUrl = "existing")
        val input = mapOf("Demo" to listOf(rows.first(), kept))
        val result = input.withCatalogPosters { bytes.toByteArray().inputStream() }
        assertEquals(listOf(9L, 2L), result.getValue("Demo").map { it.malId })
        assertEquals(listOf(url, "existing"), result.getValue("Demo").map { it.coverUrl })
        assertSame(input, input.withCatalogPosters { byteArrayOf(1).inputStream() })
        Log.i("AVCatalogPoster", "PASS synthetic rows=2 filled=1 preserved=1 order=true corruptFallback=true")
    }
}
