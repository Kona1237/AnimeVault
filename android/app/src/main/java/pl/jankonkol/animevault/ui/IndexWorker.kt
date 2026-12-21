package pl.jankonkol.animevault.ui

import android.content.Context
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import pl.jankonkol.animevault.AnimeVaultApp
import pl.jankonkol.animevault.Telemetry

// The timer only submits work. Both manual and scheduled runs share one unique queue.
class IndexTimer(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        IndexWorker.onTimer(applicationContext)
        return Result.success()
    }
}

class IndexWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object {
        const val WORK_NAME = "animevault-granite-index"
        private const val TIMER = "$WORK_NAME-timer"
        internal const val AUTOMATIC = "$WORK_NAME-charging"
        private const val PAUSED = "paused"
        private const val SCHEDULED = "scheduled"
        private val charging = Constraints.Builder().setRequiresCharging(true).build()

        private fun prefs(ctx: Context) = ctx.getSharedPreferences(WORK_NAME, Context.MODE_PRIVATE)
        fun paused(ctx: Context) = prefs(ctx).getBoolean(PAUSED, false)
        fun scheduled(ctx: Context) = prefs(ctx).getBoolean(SCHEDULED, false)

        @Synchronized
        fun schedule(ctx: Context, enabled: Boolean) {
            val manager = WorkManager.getInstance(ctx)
            prefs(ctx).edit { putBoolean(SCHEDULED, enabled) }
            if (enabled) {
                val timer = PeriodicWorkRequestBuilder<IndexTimer>(1, TimeUnit.DAYS)
                    .setConstraints(charging).build()
                manager.enqueueUniquePeriodicWork(TIMER, ExistingPeriodicWorkPolicy.KEEP, timer)
            } else {
                manager.cancelUniqueWork(TIMER)
                manager.cancelAllWorkByTag(AUTOMATIC)
            }
        }

        @Synchronized
        internal fun onTimer(ctx: Context) {
            if (!scheduled(ctx) || paused(ctx) || !Granite.installed(ctx)) return
            val request = OneTimeWorkRequestBuilder<IndexWorker>()
                .addTag(AUTOMATIC).setConstraints(charging).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }

        @Synchronized
        fun startNow(ctx: Context): UUID {
            prefs(ctx).edit { putBoolean(PAUSED, false) }
            val request = OneTimeWorkRequestBuilder<IndexWorker>().build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
            return request.id
        }

        @Synchronized
        fun pause(ctx: Context) {
            prefs(ctx).edit { putBoolean(PAUSED, true) }
            WorkManager.getInstance(ctx).cancelUniqueWork(WORK_NAME)
        }

        fun resume(ctx: Context) = startNow(ctx)

        @Synchronized
        fun cancel(ctx: Context) {
            prefs(ctx).edit { putBoolean(PAUSED, false) }
            WorkManager.getInstance(ctx).cancelUniqueWork(WORK_NAME)
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        Telemetry.start(ctx.filesDir)
        var done = 0
        var total = 0
        fun counts() = workDataOf("done" to done, "total" to total)
        fun failure(reason: String) = Result.failure(
            workDataOf("error" to reason, "done" to done, "total" to total)
        )
        try {
            if (!Granite.installed(ctx)) return@withContext failure("model")
            val views = (ctx as AnimeVaultApp).vault.repository.views
            // A second pass catches a concurrent sync. Back off if snapshots keep changing.
            repeat(2) {
                ensureActive()
                val library = views.value.bundle.libraryEntries
                done = 0
                total = library.size
                setProgress(counts())
                Granite.backgroundIndex(ctx, library) { current, size ->
                    ensureActive()
                    done = current
                    total = size
                    setProgress(counts())
                }
                ensureActive()
                if (!Granite.installed(ctx)) return@withContext failure("model")
                if (views.value.bundle.libraryEntries === library) {
                    done = library.size
                    total = done
                    return@withContext Result.success(counts())
                }
            }
            Result.retry()
        } catch (e: CancellationException) {
            throw e
        } catch (_: IndexSpaceException) {
            failure("space")
        } catch (_: Exception) {
            failure(if (Granite.installed(ctx)) "failed" else "model")
        } catch (_: LinkageError) {
            failure("failed")
        }
    }
}
