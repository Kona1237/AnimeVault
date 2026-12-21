package pl.jankonkol.animevault

import android.test.InstrumentationTestCase
import kotlinx.coroutines.runBlocking
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.Granite

class CrossLanguageTest : InstrumentationTestCase() {
    private fun report(msg: String) = instrumentation.sendStatus(2,android.os.Bundle().apply {
        putString("stream",msg+"\n")
    })

    fun testCross() {
        val ctx = instrumentation.targetContext
        check(ctx.packageName.endsWith(".lab"))
        val quantized = "model_quantized.onnx" in ctx.assets.list("").orEmpty()
        val mini = quantized && ctx.assets.open("model_quantized.onnx").use { it.available()==118308126 }
        val e5 = quantized && !mini
        val name = if (mini) "MiniLM" else if (e5) "E5" else "Granite"
        val rows = List(30000) { i ->
            val doc = if (i<300) CrossCorpus.phrase(i,(i/100+1)%3) else CrossCorpus.background(i-300)
            LibraryEntry("cross$i","Story",englishSynopsis=doc)
        }
        check(rows.distinctBy { it.englishSynopsis }.size==30000)
        val file=ctx.cacheDir.resolve(java.util.UUID.randomUUID().toString())
        val repo=LocalVaultRepository(file)
        repeat(100) { repo.addCatalogEntry(LibraryEntry("c$it","Case $it",englishSynopsis=CrossCorpus.tag(it))) }
        check(repo.views.value.bundle.libraryEntries.size==100)
        val before=file.readBytes()
        runBlocking {
            if (Granite.installed(ctx) && (Granite.e5(ctx)!=e5 || Granite.mini(ctx)!=mini)) Granite.release(ctx,true)
            if (!Granite.installed(ctx)) Granite.install(ctx,listOf({ ctx.assets.open("tokenizer.json") },
                { ctx.assets.open(if(quantized) "model_quantized.onnx" else "model.onnx") }))
            try {
                val tp=IntArray(5)
                val fp=IntArray(5)
                repeat(100) { i ->
                    val gold=i%10/2
                    val tags=Granite.proposals(ctx,CrossCorpus.tag(i))
                    tags.forEach { if (it.ordinal==gold) tp[gold]++ else fp[it.ordinal]++ }
                }
                check(before.contentEquals(file.readBytes()))
                val f1=tp.indices.map { 2.0*tp[it]/(20+tp[it]+fp[it]) }.average()
                report("$name macroF1=$f1 tp=${tp.toList()} fp=${fp.toList()} writes=0")
                var ok=f1>=0.80
                LibrarySearchEngine(rows).use { engine ->
                    check(engine.ftsReady)
                    Granite.backgroundIndex(ctx,rows) { n,_ -> if(n%10000==0) report("$name indexed=$n") }
                    suspend fun find(q:String) = Granite.fuse(ctx,q,engine.hybrid(q),rows) { rows }
                    repeat(5) { find("a green mountain") }
                    for ((k,direction) in listOf("PL-EN","EN-JA","JA-PL").withIndex()) {
                        val times=mutableListOf<Long>()
                        val hits=(k*100 until (k+1)*100).count { i ->
                            val q=CrossCorpus.phrase(i,k)
                            val start=System.nanoTime()
                            val result=find(q)
                            times.add(System.nanoTime()-start)
                            result.entries.take(10).any { it.id==rows[i].id }
                        }
                        val ms=times.sorted()[94]/1e6
                        report("$name $direction recall=$hits/100 p95Ms=$ms")
                        ok=ok && hits>=90 && ms<=200
                    }
                }
                if (mini) check(ok)
            } finally { Granite.release(ctx,false) }
        }
    }
}
