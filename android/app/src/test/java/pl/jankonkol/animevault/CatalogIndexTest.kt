package pl.jankonkol.animevault

import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.CatalogRequest

class CatalogIndexTest {
    private val source = File("src/main/assets/catalog.tsv").readBytes()
    private val index = File("src/main/assets/catalog.avc").readBytes()

    @Test fun exactAndFragmentRankingSurvivesInvalidIndex() {
        val data = listOf(
            "1\t2020\t1\tFirst\tOrion rising",
            "2\t2021\t2\tNew Orion\tOrion",
            "3\t2022\t3\tOrion",
            "4\t2023\t4\t星の旅人",
        ).joinToString("\n").toByteArray()
        for (reader in listOf<() -> ByteArray>({ throw IOException() }, { byteArrayOf(1) }, { index })) {
            val catalog = OfflineCatalog(data, reader)
            assertFalse(catalog.indexed)
            val hits = catalog.search(listOf("Orion", "RiO", "星の旅", "Or", "  ", "https://myanimelist.net/anime/1"))
            assertEquals(3L, hits["Orion"]!!.single().malId)
            assertEquals(listOf(2L, 3L, 1L), hits["RiO"]!!.map { it.malId })
            assertEquals(4L, hits["星の旅"]!!.single().malId)
            assertNull(hits["Or"])
            assertNull(hits["  "])
            assertEquals(1L, hits["https://myanimelist.net/anime/1"]!!.single().malId)
        }
    }

    @Test fun corruptHeaderPayloadOrVersionFallsBack() {
        for (offset in listOf(0, 3, 5, 11, index.lastIndex)) {
            val damaged = index.clone()
            damaged[offset] = (damaged[offset].toInt() xor 1).toByte()
            val catalog = OfflineCatalog(source) { damaged }
            assertFalse(catalog.indexed)
            assertEquals(55255L, catalog.search(listOf("Alien Stage"))["Alien Stage"]!!.single().malId)
        }
    }

    @Test fun indexedOfflineAndNetworkFallback() = runBlocking {
        val catalog = OfflineCatalog(source) { index }
        assertTrue(catalog.indexed)
        for (offline in listOf(true, false)) {
            var calls = 0
            val groups = mutableListOf<CatalogGroup>()
            val queries = listOf("lien Stag", "https://myanimelist.net/anime/55255", "__absent__")
            CatalogRequest(queries, offline, 1).load(catalog::search, {
                calls++
                throw IOException()
            }, { groups.add(it) })
            assertEquals(if (offline) 0 else 3, calls)
            assertEquals(queries, groups.map { it.query })
            assertTrue(groups.all { it.offline })
            assertTrue(groups[0].rows.any { it.malId == 55255L })
            assertEquals(55255L, groups[1].rows.single().malId)
            assertTrue(groups.last().rows.isEmpty())
        }
    }

    @Test fun everyTitleAndAliasPassesItsRowMask() {
        val catalog = OfflineCatalog(source) { index }
        val data = java.nio.ByteBuffer.wrap(index)
        assertTrue(catalog.indexed)
        data.position(12)
        var names = 0
        var rows = 0
        source.decodeToString().lineSequence().filterNot { it.startsWith("#") || it.isBlank() }.forEach { line ->
            assertEquals(line, source.decodeToString(data.int, data.int).trimEnd('\n', '\r'))
            val stored = LongArray(4) { data.long }
            for (name in line.split('\t').drop(3)) {
                val mask = catalog.catalogMask(name.lowercase())
                for (i in mask.indices) assertEquals(mask[i], stored[i] and mask[i])
                names++
            }
            rows++
        }
        assertFalse(data.hasRemaining())
        println("AVC1 rows=$rows names=$names")
    }

    @Test fun benchmarkFullAsset() {
        val catalog = OfflineCatalog(source) { index }
        assertTrue(catalog.indexed)
        val lines = source.decodeToString().lineSequence().filterNot { it.startsWith("#") }.filter { it.isNotBlank() }.toList()
        val rows = lines.map { it.split('\t') }
        val exact = rows.shuffled(kotlin.random.Random(42)).mapIndexed { i, row ->
            if (i % 2 == 0) row[3] else row.last()
        }.distinct().take(100)
        val baseline = offlineTitles(lines.asSequence(), exact)
        assertEquals(100, baseline.size)
        assertEquals(baseline, catalog.search(exact))
        val latin = rows.shuffled(kotlin.random.Random(17)).map { it[3] }
            .filter { it.length >= 8 && it.all { c -> c.code in 32..126 } }
            .map { it.substring(1, 7).trim().lowercase() }
            .filter { it.length >= 3 && it !in exact }.distinct().take(75)
        val japaneseRun = Regex("[ぁ-ヿ一-鿿]{4}")
        val japanese = rows.asSequence().flatMap { it.drop(3).asSequence() }
            .mapNotNull { japaneseRun.find(it)?.value }.distinct().take(25).toList()
        val queries = latin + japanese
        assertEquals(100, queries.size)
        val expected = queries.associateWith { key ->
            val matches = rows.filter { row -> row.drop(3).any { key in it.lowercase() } }
            val exactRows = matches.filter { row -> row.drop(3).any { it.lowercase() == key } }.take(CATALOG_LIMIT)
            val best = exactRows.filter { it[3].equals(key, true) }.ifEmpty { exactRows }
            best.ifEmpty { matches.sortedByDescending { key in it[3].lowercase() } }
                .take(CATALOG_LIMIT).map { it.first().toLong() }
        }
        queries.take(10).forEach { catalog.search(listOf(it)) }
        val times = queries.map { query ->
            val start = System.nanoTime()
            val result = catalog.search(listOf(query))[query].orEmpty()
            val elapsed = System.nanoTime() - start
            assertTrue(result.isNotEmpty())
            assertEquals(expected[query], result.map { it.malId })
            elapsed
        }.sorted()
        println("AVC1 rows=${rows.size} exact=100 fragments=100 p50_us=${times[49]/1000} p95_us=${times[94]/1000}")
        assertTrue(times[94] < 200_000_000L)
    }
}
