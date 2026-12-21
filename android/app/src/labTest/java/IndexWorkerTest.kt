package pl.jankonkol.animevault
import android.test.InstrumentationTestCase
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.*

class IndexWorkerTest : InstrumentationTestCase() {
    fun testBackground() {
        val ctx=instrumentation.targetContext.applicationContext as AnimeVaultApp
        check(ctx.packageName.endsWith(".lab"))
        val repo=ctx.vault.repository
        val wm=WorkManager.getInstance(ctx)
        val rows=List(384) { LibraryEntry("worker-$it","WorkerFixture $it",malId=9000000L+it,
            synopsisPl="Music and sports. A team travels to a tournament. Chapter $it") }
        repo.addCatalogEntries(rows)
        val snapshot=repo.views.value.bundle.libraryEntries
        check(snapshot.size>=384)
        runBlocking {
            Granite.release(ctx,true)
            Granite.install(ctx,listOf({ ctx.assets.open("tokenizer.json") },{ ctx.assets.open("model.onnx") }))
            try {
                var id=IndexWorker.startNow(ctx)
                var paused=false
                var searched=false
                var observed=0
                withTimeout(120000) {
                    while(true) {
                        val info=wm.getWorkInfoById(id).get(5,TimeUnit.SECONDS)
                        if (info?.state==WorkInfo.State.RUNNING) {
                            observed=maxOf(observed,info.progress.getInt("done",0))
                            if (!searched) {
                                check(LibrarySearchEngine(snapshot).search("WorkerFixture 81").entries.any { it.malId==9000081L })
                                searched=true
                            }
                        }
                        if (!paused && observed in 1 until snapshot.size) {
                            IndexWorker.pause(ctx)
                            check(IndexWorker.paused(ctx))
                            withTimeout(10000) {
                                while(wm.getWorkInfoById(id).get()?.state!=WorkInfo.State.CANCELLED) delay(50)
                            }
                            IndexWorker.schedule(ctx,true)
                            check(IndexWorker.scheduled(ctx))
                            IndexWorker.schedule(ctx,false)
                            Granite.release(ctx,false)
                            id=IndexWorker.resume(ctx)
                            paused=true
                            continue
                        }
                        if (info!=null && info.state.isFinished) {
                            check(info.state==WorkInfo.State.SUCCEEDED)
                            check(info.outputData.getInt("done",-1)==snapshot.size)
                            check(info.outputData.getInt("total",-1)==snapshot.size)
                            break
                        }
                        delay(50)
                    }
                }
                check(searched && paused && !IndexWorker.paused(ctx))
                Granite.release(ctx,false)
                val matches=Granite.search(ctx,"team",emptyList(),snapshot)
                check(matches.size==10)
                instrumentation.sendStatus(2,android.os.Bundle().apply {
                    putString("stream","worker=PASS rows=${snapshot.size} intermediate=$observed text=true paused=true reopen=true\n")
                })
            } finally { IndexWorker.schedule(ctx,false); IndexWorker.cancel(ctx); Granite.release(ctx,true) }
        }
    }
}
