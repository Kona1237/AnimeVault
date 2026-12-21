package pl.jankonkol.animevault

import android.test.InstrumentationTestCase
import kotlinx.coroutines.runBlocking
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.Granite

class GraniteMultiTest : InstrumentationTestCase() {
    fun testMulti() {
        val ctx=instrumentation.targetContext
        check(ctx.packageName.endsWith(".lab"))
        val file=ctx.cacheDir.resolve(java.util.UUID.randomUUID().toString())
        val repo=LocalVaultRepository(file)
        repo.addCatalogEntry(LibraryEntry("a","A",tags=listOf(AnimeTag("manual",80))))
        val before=file.readBytes()
        val cases=ctx.assets.open("multi.tsv").bufferedReader().use { it.readLines() }.map { it.split('\t') }
        check(cases.size==400 && cases.map { it.last() }.distinct().size==400)
        val tp=IntArray(5)
        val fp=IntArray(5)
        val fn=IntArray(5)
        var outside=0
        var falseHits=0
        var accepted=emptyList<SuggestedTag>()
        runBlocking {
            Granite.release(ctx,true)
            Granite.install(ctx,listOf({ ctx.assets.open("tokenizer.json") },{ ctx.assets.open("model.onnx") }))
            try {
                for ((_,labels,text) in cases) {
                    val gold=if(labels=="-") emptySet() else labels.split(',').map(String::toInt).toSet()
                    val candidates=Granite.proposals(ctx,text)
                    val predicted=candidates.map { it.ordinal }.toSet()
                    check(predicted.size==candidates.size && predicted.size<=3)
                    if(gold.isEmpty()) {
                        outside++
                        if (predicted.isNotEmpty()) falseHits++
                    } else {
                        check(gold.size in 2..3 && gold.all { it in 0..4 })
                        if (accepted.size<candidates.size) accepted=candidates
                    }
                    (predicted intersect gold).forEach { tp[it]++ }
                    (predicted-gold).forEach { fp[it]++ }
                    (gold-predicted).forEach { fn[it]++ }
                }
                check(before.contentEquals(file.readBytes()) && outside==100)
                check(accepted.size>=2)
                val entry=repo.views.value.bundle.libraryEntries.single()
                repo.approveTag(entry.id,accepted.first())
                check(LocalVaultRepository(file).views.value.bundle.libraryEntries.single().tags.map { it.name } ==
                    listOf("manual",accepted.first().label))
            } finally { Granite.release(ctx,true) }
        }
        val f1=tp.indices.map { 2.0*tp[it]/(2*tp[it]+fp[it]+fn[it]) }.average()
        instrumentation.sendStatus(2,android.os.Bundle().apply {
            putString("stream","macroF1=$f1 n=300 outside=$falseHits/100 tp=${tp.toList()} fp=${fp.toList()} fn=${fn.toList()}\n")
        })
        check(f1>=0.78 && falseHits<=5)
    }
}
