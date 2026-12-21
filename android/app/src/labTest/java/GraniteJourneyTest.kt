package pl.jankonkol.animevault

import android.test.InstrumentationTestCase
import kotlinx.coroutines.runBlocking
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.*

class GraniteJourneyTest : InstrumentationTestCase() {
    fun testRecall() {
        val ctx = instrumentation.targetContext
        check(ctx.packageName.endsWith(".lab"))
        fun lines(file: String) = ctx.assets.open(file).bufferedReader().use { it.readLines() }
        val cases = lines("queries.tsv").map { it.split('\t') }
        val docs = (cases.map { it.first() } + lines("others.txt")).mapIndexed { i,text ->
            LibraryEntry("row-$i","Fixture-${100+i}",synopsisPl=text)
        }
        check(docs.size == 100 && cases.size == 30 && cases.all { it.size == 4 })
        val index = LibrarySearchEngine(docs)
        runBlocking {
            Granite.release(ctx,true)
            check(runCatching { Granite.install(ctx,listOf({ ctx.assets.open("queries.tsv") },
                { ctx.assets.open("others.txt") })) }.isFailure)
            check(!Granite.installed(ctx))
            Granite.install(ctx,listOf({ ctx.assets.open("tokenizer.json") },{ ctx.assets.open("model.onnx") }))
            try {
                val start = System.nanoTime()
                val warm = Granite.search(ctx,"test",emptyList(),docs)
                val cold = (System.nanoTime()-start)/1000000
                assertEquals(10,warm.size)
                val beforeClose = warm.map { it.id }
                Granite.release(ctx,false)
                val reopened = Granite.search(ctx,"test",emptyList(),docs)
                assertEquals(beforeClose,reopened.map { it.id })
                val subset = docs.filterIndexed { i,_ -> i%2==0 }
                val limited = Granite.search(ctx,"test",emptyList(),subset,docs)
                assertTrue(limited.size == 10 && limited.all { it in subset })
                val probe = DiscoveryNative.tokens(ctx.noBackupFilesDir.resolve("granite-r2/tokenizer.json").path,"Walka o świat 空")
                check(probe!!.contentEquals(longArrayOf(179934,54,46421,253,120827,145451,179938)))
                val hits = IntArray(3)
                val overlap = IntArray(3)
                val chunks = Regex("[\\p{L}\\p{N}]+")
                fun words(s: String) = chunks.findAll(s.lowercase()).map { it.value }.toSet()
                val bags = docs.map { words(it.synopsisPl!!) }
                val baseline = IntArray(3)
                val times = mutableListOf<Long>()
                for ((i,group) in cases.withIndex()) for (lang in 0..2) {
                    val query = group[lang+1]
                    val terms = words(query)
                    val byWord = bags.indices.map { it to bags[it].intersect(terms).size }
                        .filter { it.second > 0 }.sortedByDescending { it.second }.take(10)
                    if (byWord.any { it.first == i }) overlap[lang]++
                    val t = System.nanoTime()
                    val exact = index.search(query).entries
                    val result = Granite.search(ctx,query,exact,index.search("").entries)
                    times += (System.nanoTime()-t)/1000
                    if (docs[i] in exact.take(10)) baseline[lang]++
                    if (docs[i] in result.take(10)) hits[lang]++
                }
                var retained = 0
                for (row in docs) {
                    val exact = index.search(row.title).entries
                    if (row in exact && Granite.search(ctx,row.title,exact,docs).take(exact.size)==exact) retained++
                }
                val p95 = times.sorted()[85]
                val metrics = "hits=${hits.toList()} overlap=${overlap.toList()} lexical=${baseline.toList()} exact=$retained cold_ms=$cold p95_us=$p95"
                instrumentation.sendStatus(2,android.os.Bundle().apply { putString("stream",metrics+"\n") })
                assertEquals(100,retained)
                assertTrue(hits.sum()-baseline.sum() >= 5)
                assertTrue(hits.sum()-overlap.sum() >= 5)
                assertTrue(p95 <= 200000)
            } finally { Granite.release(ctx,true) }
            val exact = index.search(docs.first().title).entries
            assertEquals(exact,Granite.search(ctx,"test",exact,docs))
        }
    }
}
