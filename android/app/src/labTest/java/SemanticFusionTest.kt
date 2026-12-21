package pl.jankonkol.animevault

import android.test.InstrumentationTestCase
import android.os.Bundle
import kotlinx.coroutines.runBlocking
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.*

class SemanticFusionTest : InstrumentationTestCase() {
    fun testFusion() = withLabEvents(instrumentation.targetContext, Event.SEMANTIC) { exercise() }

    private fun exercise() {
        val ctx = instrumentation.targetContext
        check(ctx.packageName.endsWith(".lab"))
        check(fusionCorpus.size == 100)
        val rows = List(30000) { i ->
            val t = when {
                i < 100 -> fusionCorpus[i].first
                i < 1100 -> if (i%2==0) "exact$i" else "alternate$i"
                i < 2100 -> "exact${i-1000} chronicles"
                i < 2200 -> fusionCorpus[i-2100].first
                else -> "Volume ${i%100} of the annual office accounting reports"
            }
            LibraryEntry("id$i",t,alternateTitles=if(i in 100..1099 && i%2==1) listOf("exact$i") else emptyList(),
                status=if(i in 2100..2199) LibraryStatus.DROPPED else LibraryStatus.WATCHING)
        }
        val filters = LibraryFilters(selectedStatuses=setOf(LibraryStatus.WATCHING))
        val engine = LibrarySearchEngine(rows)
        fun report(message: String) = instrumentation.sendStatus(2,Bundle().apply { putString("stream",message+"\n") })
        runBlocking {
            Granite.release(ctx,true)
            fun candidates() = engine.semanticPool(filters)
            val plain=engine.hybrid("exact",filters)
            check(Granite.fuse(ctx,"exact",plain,rows,::candidates) === plain)
            Granite.install(ctx,listOf({ctx.assets.open("model.onnx")},{ctx.assets.open("tokenizer.json")}))
            try {
                check(engine.ftsReady)
                Granite.backgroundIndex(ctx,rows) { done,_ -> if (done == 30000) report("indexed=$done") }
                val exact = mutableListOf<Long>()
                val semantic = mutableListOf<Long>()
                suspend fun run(q: String, times: MutableList<Long>): LibrarySearchResult {
                    val start = System.nanoTime()
                    val r = Granite.fuse(ctx,q,engine.hybrid(q,filters),rows,::candidates)
                    times.add(System.nanoTime()-start)
                    check(r.entries.all { it.status==LibraryStatus.WATCHING })
                    check(r.entries.distinctBy { it.id }.size==r.entries.size)
                    return r
                }
                repeat(5) { run("industrial weather",mutableListOf()) }
                val mixed = run("exact",mutableListOf())
                check(mixed.reasons.values.containsAll(listOf(MatchReason.PREFIX,MatchReason.SEMANTIC)))
                repeat(1000) {
                    val id = it+100
                    val result=run("exact$id",exact)
                    check(result.entries.first().id=="id$id" && result.reasons["id$id"]==MatchReason.EXACT)
                }
                val hits = fusionCorpus.indices.count { i ->
                    val r=run(fusionCorpus[i].second,semantic)
                    r.entries.take(10).any { it.id=="id$i" && r.reasons[it.id]==MatchReason.SEMANTIC }
                }
                val a=exact.sorted()[949]/1e6
                val b=semantic.sorted()[94]/1e6
                report("exact=1000 hits=$hits exactP95Ms=$a semanticP95Ms=$b outside=0")
                check(hits>=90 && a<=200 && b<=200)
                Granite.release(ctx,false)
                ctx.noBackupFilesDir.resolve("granite-r2/model.onnx").writeBytes(byteArrayOf(1))
                check(Granite.fuse(ctx,"exact",plain,rows,::candidates) === plain)
            } finally { Granite.release(ctx,true); engine.close() }
        }
    }
}
