package pl.jankonkol.animevault.ui

import android.content.Context
import android.net.ConnectivityManager
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import pl.jankonkol.animevault.Event
import pl.jankonkol.animevault.Telemetry
import pl.jankonkol.animevault.data.LibraryEntry

internal data class RevalidationPlan(val keys: List<String>, val estimate: Long)

internal suspend fun revalidationPlan(
    rows: List<LibraryEntry>, selection: Int, unverifiedBytes: (String) -> Long?,
): RevalidationPlan = withContext(Dispatchers.IO) {
    Telemetry.trace(Event.COVER_CACHE) {
        val keys = mutableListOf<String>()
        var bytes = 0L
        for (cover in plannedCovers(rows, null, selection = selection)) {
            ensureActive()
            val length = unverifiedBytes(cover.url) ?: continue
            check(length > 0)
            bytes = Math.addExact(bytes, length)
            keys.add(cover.url)
        }
        RevalidationPlan(keys, bytes)
    }
}

// Bypass Coil's memory and disk reads. Keep one bounded response in memory
// until it is complete, before acquiring the disk editor.
internal const val MAX_REVALIDATION_BYTES = 4L * COVER_MIB

internal suspend fun freshCover(client: Call.Factory, key: String): ByteArray =
    suspendCancellableCoroutine { continuation ->
        val call = client.newCall(Request.Builder().url(key).cacheControl(CacheControl.FORCE_NETWORK).build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                try {
                    val bytes = response.use {
                        val body = it.body ?: throw IOException("Missing image")
                        val length = body.contentLength()
                        if (it.code != 200 || length > MAX_REVALIDATION_BYTES ||
                            body.source().request(MAX_REVALIDATION_BYTES + 1)
                        ) throw IOException("Invalid response")
                        body.bytes().also { data ->
                            if (data.isEmpty()) throw IOException("Empty image")
                        }
                    }
                    continuation.resume(bytes)
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                }
            }
        })
    }

internal suspend fun revalidateCovers(
    disk: TripCoverDisk, plan: RevalidationPlan, cap: Long, client: Call.Factory,
    wifi: () -> Boolean, usable: () -> Long, progress: suspend (Int) -> Unit,
): CoverOutcome = withContext(Dispatchers.IO) {
    CoverWorker.cacheLock.withLock {
        val owner = currentCoroutineContext().job
        fun allowed() = owner.isActive && wifi()
        disk.beginBatch(cap)
        try {
            Telemetry.trace(Event.COVER_CACHE) {
                var done = 0
                for (key in plan.keys) {
                    ensureActive()
                    if (!allowed()) return@trace CoverOutcome.PAUSED
                    when (disk.health(key)) {
                        CoverHealth.READY -> Unit // resume, or completed by another owner
                        CoverHealth.UNVERIFIED -> {
                            when (CoverAdmission.checkSpace(disk.size, cap, usable())) {
                                1 -> return@trace CoverOutcome.BUDGET
                                2 -> return@trace CoverOutcome.SPACE
                            }
                            if (!allowed()) return@trace CoverOutcome.PAUSED
                            val bytes = freshCover(client, key)
                            ensureActive()
                            if (!allowed()) return@trace CoverOutcome.PAUSED
                            val outcome = disk.confirmCover(key, bytes, usable(), ::allowed)
                            if (outcome != CoverOutcome.COMPLETE) return@trace outcome
                        }
                        else -> return@trace CoverOutcome.FAILED
                    }
                    done++
                    progress(done)
                }
                CoverOutcome.COMPLETE
            }
        } catch (_: CoverMigrationFull) {
            CoverOutcome.BUDGET
        } catch (e: IOException) {
            when {
                e.outOfSpace() -> CoverOutcome.SPACE
                !allowed() -> CoverOutcome.PAUSED
                else -> CoverOutcome.FAILED
            }
        } finally {
            disk.endBatch()
        }
    }
}

internal suspend fun revalidateOnWifi(
    ctx: Context, plan: RevalidationPlan, cap: Long, progress: suspend (Int) -> Unit,
): CoverOutcome = withContext(Dispatchers.IO) {
    val manager = ctx.getSystemService(ConnectivityManager::class.java) ?: return@withContext CoverOutcome.PAUSED
    val network = manager.activeNetwork ?: return@withContext CoverOutcome.PAUSED
    val owner = currentCoroutineContext().job
    fun wifi() = owner.isActive && !CoverWorker.clearing && !VaultCoverCache.offline(ctx).value &&
        manager.activeNetwork == network && manager.getNetworkCapabilities(network)?.validatedWifi() == true
    if (!wifi()) return@withContext CoverOutcome.PAUSED
    val client = posterWifiClient(network) {
        if (!wifi()) throw IOException("Wi-Fi unavailable")
    }.newBuilder().retryOnConnectionFailure(false).callTimeout(30, TimeUnit.SECONDS).build()
    val loader = VaultCoverCache.loader(ctx)
    manager.untilWifiLost {
        revalidateCovers(loader.diskCache as TripCoverDisk, plan, cap, client, ::wifi,
            { android.os.StatFs(ctx.cacheDir.path).availableBytes }) {
            loader.memoryCache?.remove(coil3.memory.MemoryCache.Key(plan.keys[it - 1]))
            progress(it)
        }
    }
}
