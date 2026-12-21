package pl.jankonkol.animevault

import android.content.Context
import android.net.ConnectivityManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.awaitCancellation
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.*

class LabBatchWorker(ctx: Context, params: WorkerParameters) : CoverWorker(ctx,params) {
    private val controls = ctx.getSharedPreferences("lab-batch",0)
    override fun images() = LabCoverTransport.loader(applicationContext)
    override fun online(network: ConnectivityManager) = controls.getBoolean("wifi",false)
    override fun rows(): List<LibraryEntry> {
        val removed = if (controls.getBoolean("change",false)) 499 else 500
        return List(501) { i ->
            LibraryEntry("worker$i","Synthetic $i",
                status=if(i==removed) LibraryStatus.COMPLETED else LibraryStatus.WATCHING,
                coverUrl="https://cdn.myanimelist.net/worker/$i.png")
        }
    }

    override suspend fun checkpointed(count: Int) {
        if (count != controls.getInt("at",-1)) return
        val mode = controls.getString("mode","")
        val edit = controls.edit().putInt("reached",count).putInt("at",-1)
        if (mode == "loss") edit.putBoolean("wifi",false)
        check(edit.commit())
        if (mode != "loss") awaitCancellation()
    }
}
