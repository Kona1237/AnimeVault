package pl.jankonkol.animevault

import android.os.Process
import android.test.InstrumentationTestCase
import androidx.work.*
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import pl.jankonkol.animevault.ui.*
import pl.jankonkol.animevault.data.LibraryStatus

class CoverWorkerTest : InstrumentationTestCase() {
    private val ctx by lazy { instrumentation.targetContext.applicationContext.also { check(it.packageName.endsWith(".lab")) } }
    private val wm by lazy { WorkManager.getInstance(ctx) }
    private val controls by lazy { ctx.getSharedPreferences("lab-batch",0) }
    private fun state(id: UUID) = wm.getWorkInfoById(id).get(5,TimeUnit.SECONDS)
    private fun begin(): UUID {
        val request = OneTimeWorkRequestBuilder<LabBatchWorker>()
            .setBackoffCriteria(BackoffPolicy.LINEAR,10,TimeUnit.SECONDS).build()
        CoverWorker.enqueue(ctx,LibraryStatus.WATCHING,16,request)
        return request.id
    }
    private fun arm(at: Int, mode: String) {
        check(controls.edit().putBoolean("wifi",true).putInt("at",at).putString("mode",mode).commit())
    }
    private suspend fun hit(at: Int) {
        withTimeout(45000) {
            while (controls.getInt("reached",-1)!=at) delay(50)
        }
        check(CoverWorker.checkpoint(ctx) == (at to 500))
        check(LabCoverTransport.counts(ctx).size == at)
    }
    fun testInterruptions() = runBlocking {
        CoverWorker.stop(ctx,false).result.get()
        LabCoverTransport.reset(ctx)
        VaultCoverCache.offline(ctx).value=false
        check(ctx.getSharedPreferences("covers",0).edit().putBoolean("offline",false).commit())
        check(controls.edit().clear().putInt("pid",Process.myPid()).commit())
        arm(71,"pause")
        var id = begin()
        for ((at,next) in listOf(71 to 151,231 to 311)) {
            hit(at)
            CoverWorker.stop(ctx,true).result.get()
            check(state(id)?.state == WorkInfo.State.CANCELLED && CoverWorker.paused(ctx))
            delay(400)
            hit(at)
            check(controls.edit().putBoolean("change",true).commit())
            arm(next,"loss")
            id=begin()
            hit(next)
            withTimeout(5000) { while(state(id)?.state!=WorkInfo.State.ENQUEUED) delay(40) }
            delay(400)
            hit(next)
            arm(if (next==151) 231 else 401, "pause")
        }
        hit(401)
        check(state(id)?.state == WorkInfo.State.RUNNING)
        check(controls.edit().putString("work",id.toString()).commit())
        Unit
    }

    fun testRecovery() = runBlocking {
        check(controls.getInt("pid",0) != Process.myPid())
        val id=UUID.fromString(controls.getString("work",null))
        withTimeout(90000) {
            while (state(id)?.state?.isFinished != true) delay(100)
        }
        val info=checkNotNull(state(id))
        check(info.state==WorkInfo.State.SUCCEEDED)
        check(info.outputData.getInt("done",-1)==500 && info.outputData.getInt("total",-1)==500)
        check(CoverWorker.checkpoint(ctx)==(500 to 500))
        val counts=LabCoverTransport.counts(ctx)
        check(counts.size==500 && 499 !in counts && 500 in counts)
        check(counts.values.all { it==1 })
        val disk=checkNotNull(LabCoverTransport.loader(ctx).diskCache)
        for (i in counts.keys) checkNotNull(disk.openSnapshot("https://cdn.myanimelist.net/worker/$i.png")).close()
        instrumentation.sendStatus(2,android.os.Bundle().apply {
            putString("stream","covers=500 unique=500 pause=2 loss=2 process=1 changed=1 unexpected=0\n")
        })
    }
}
