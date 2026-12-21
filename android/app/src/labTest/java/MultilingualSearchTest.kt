package pl.jankonkol.animevault

import android.os.Bundle
import android.test.InstrumentationTestCase
import kotlinx.coroutines.runBlocking
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.*

class MultilingualSearchTest : InstrumentationTestCase() {
    private val subjects="archivist clerk manager trainee librarian courier editor accountant publisher assistant lawyer secretary auditor guide notary registrar director typist planner intern receptionist caretaker merchant teacher student sailor musician pilot medic farmer baker guard".split(" ")
    private val objects="invoices records drawings contracts maps photos journals letters regulations articles stamps files manuscripts reports ledgers newspapers licenses calendars applications essays notes books instructions posters catalogs brochures recipes diagrams sketches certificates postcards folders".split(" ")
    private val places="attic basement cottage hotel library office store studio warehouse garage station school farm cafe lobby factory museum park stadium workshop garden kitchen lighthouse tower theater cabin castle laboratory market airport courthouse harbor".split(" ")
    private fun background(index: Int) = "A ${subjects[index%32]} sorts ${objects[index/32%32]} in the ${places[index/1024]}."
    private fun alias(i: Int) = "ガラスの城$i"
    private fun report(msg: String) = instrumentation.sendStatus(2,Bundle().apply { putString("stream",msg+"\n") })

    fun testMultilingual() {
        val ctx=instrumentation.targetContext
        check(ctx.packageName.endsWith(".lab"))
        val cases=polishCases+englishCases+japaneseCases
        check(cases.size==300 && cases.flatMap { listOf(it.first,it.second) }.distinct().size==600)
        check(cases.none { (doc,q) -> doc.contains(q,true) })
        val docs=List(30000) { i -> cases.getOrNull(i)?.first ?: background(i-300) }
        check(docs.distinct().size==30000)
        val rows=docs.mapIndexed { i,d ->
            LibraryEntry("id$i","Story",synopsisPl=d.takeIf { i<100 },englishSynopsis=d.takeIf { i>=100 },
                alternateTitles=when(i) {
                    in 300..1299 -> listOf(alias(i))
                    in 1300..2299 -> listOf(alias(i-1000))
                    else -> emptyList()
                },status=if(i in 1300..2299) LibraryStatus.DROPPED else LibraryStatus.WATCHING)
        }
        val filters=LibraryFilters(selectedStatuses=setOf(LibraryStatus.WATCHING))
        val engine=LibrarySearchEngine(rows)
        runBlocking {
            if (Granite.installed(ctx) && !Granite.e5(ctx)) Granite.release(ctx,true)
            if (!Granite.installed(ctx))
                Granite.install(ctx,listOf({ctx.assets.open("model_quantized.onnx")},{ctx.assets.open("tokenizer.json")}))
            try {
                check(engine.ftsReady)
                val start=System.nanoTime()
                Granite.backgroundIndex(ctx,rows) { done,_ ->
                    if (done%4096==0 || done==30000) report("indexed=$done ms=${(System.nanoTime()-start)/1000000}")
                }
                suspend fun run(q: String,times: MutableList<Long>): LibrarySearchResult {
                    val t=System.nanoTime()
                    val r=Granite.fuse(ctx,q,engine.hybrid(q,filters),rows) { engine.semanticPool(filters) }
                    times.add(System.nanoTime()-t)
                    check(r.entries.all { it.status==LibraryStatus.WATCHING })
                    check(r.entries.distinctBy { it.id }.size==r.entries.size)
                    return r
                }
                repeat(6) { run("a distant world",mutableListOf()) }
                val aliases=mutableListOf<Long>()
                repeat(1000) { i ->
                    val id=i+300
                    val result=run(alias(id).replace("ガ","ｶﾞ"),aliases)
                    check(result.entries.first().id=="id$id" && result.reasons["id$id"]==MatchReason.EXACT)
                }
                val exactTime=aliases.sorted()[949]/1e6
                report("aliases=1000/1000 p95Ms=$exactTime")
                var passed=exactTime<=200
                for ((k,lang) in listOf("PL","EN","JA").withIndex()) {
                    val times=mutableListOf<Long>()
                    val hits=(k*100 until (k+1)*100).count { i ->
                        val result=run(cases[i].second,times)
                        result.entries.take(10).any { it.id=="id$i" }
                    }
                    val ms=times.sorted()[94]/1e6
                    report("lang=$lang recall=$hits/100 p95Ms=$ms outside=0")
                    if (ms>200 || hits<90) passed=false
                }
                check(passed)
            } finally { Granite.release(ctx,false); engine.close() }
        }
    }
}
