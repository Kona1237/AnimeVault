package pl.jankonkol.animevault.ui

import android.content.Context
import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.Keep
import coil3.ImageLoader
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import pl.jankonkol.animevault.Event
import pl.jankonkol.animevault.Telemetry
import pl.jankonkol.animevault.data.*

internal enum class CoverOutcome { COMPLETE, PAUSED, BUDGET, SPACE, FAILED }

@Keep
internal object CoverAdmission {
    init { System.loadLibrary("vault_discovery") }
    @JvmStatic external fun digest(key: String, path: String): ByteArray?
    @JvmStatic external fun coverTrust(actual: ByteArray, manifest: ByteArray, coil: Int): Int
    @JvmStatic external fun revalidationQueue(rows: String, selection: Int): IntArray?
    @JvmStatic external fun priorityQueue(rows: String, pins: Int): IntArray?
    @JvmStatic external fun retentionPlan(rows: String, pins: Int, used: Long, cap: Long, release: Boolean): IntArray?
    @JvmStatic external fun fitsWrite(used: Long, incoming: Long, cap: Long): Boolean
    @JvmStatic external fun checkSpace(used: Long, cap: Long, usable: Long): Int
}

internal data class PlannedCover(val url: String, val title: String)

internal fun plannedCovers(rows: List<LibraryEntry>, status: LibraryStatus?, pins: Int = 0,
    selection: Int? = null): List<PlannedCover> {
    val urls = rows.map { posterUrl(it.coverUrl).orEmpty() }
    val input = buildJsonArray {
        rows.forEachIndexed { i, row -> addJsonArray { add(row.status.ordinal); add(urls[i]) } }
    }
    val indices = if (selection != null) CoverAdmission.revalidationQueue(input.toString(), selection)
        else if (status == null && pins != 0) CoverAdmission.priorityQueue(input.toString(), pins)
        else DiscoveryNative.coverPlan(input.toString(), status?.ordinal ?: -1)
    return checkNotNull(indices)
        .map { PlannedCover(urls[it], rows[it].title) }
}

internal fun coverQueue(rows: List<LibraryEntry>, status: LibraryStatus?) =
    plannedCovers(rows, status).map { it.url }

internal fun Throwable.outOfSpace() = generateSequence(this) { it.cause }.take(12).any {
    (it is ErrnoException && it.errno == OsConstants.ENOSPC) || it.message?.contains("ENOSPC") == true
}

internal suspend fun prefetchCovers(ctx: Context, loader: ImageLoader, rows: List<LibraryEntry>,
    status: LibraryStatus?, budget: Long, allowed: () -> Boolean,
    usableBytes: () -> Long = { android.os.StatFs(ctx.cacheDir.path).availableBytes },
    progress: suspend (Int, Int) -> Unit): CoverOutcome = withContext(Dispatchers.IO) {
    val disk = checkNotNull(loader.diskCache)
    val cap = budget.coerceAtMost(disk.maxSize)
    val trip = disk as? TripCoverDisk
    trip?.beginBatch(cap)
    try {
        runBatch(ctx, loader, rows, status, cap, allowed, usableBytes, progress)
    } catch (_: CoverMigrationFull) {
        CoverOutcome.BUDGET
    } catch (e: java.io.IOException) {
        if (e.outOfSpace()) CoverOutcome.SPACE else CoverOutcome.FAILED
    } finally {
        trip?.endBatch()
    }
}

private suspend fun CoroutineScope.runBatch(ctx: Context, loader: ImageLoader, rows: List<LibraryEntry>,
    status: LibraryStatus?, cap: Long, allowed: () -> Boolean, usableBytes: () -> Long,
    progress: suspend (Int, Int) -> Unit): CoverOutcome =
    Telemetry.trace(Event.COVER_CACHE) {
        val disk = checkNotNull(loader.diskCache)
        val plan = plannedCovers(rows, status, (disk as? TripCoverDisk)?.pinMask() ?: 0)
        val faults = repairFaults(plan, disk::coverHealth)
        var stored = plan.size - faults.size
        fun online() = !VaultCoverCache.offline(ctx).value && allowed()
        suspend fun finish(reason: CoverOutcome): CoverOutcome {
            val actual = plan.size - repairFaults(plan, disk::coverHealth).size
            progress(actual, plan.size)
            return if (reason == CoverOutcome.COMPLETE && actual < plan.size) CoverOutcome.BUDGET else reason
        }
        progress(stored, plan.size)
        if (!online()) return@trace CoverOutcome.PAUSED
        for ((cover, _) in faults) {
            ensureActive()
            if (!online()) return@trace finish(CoverOutcome.PAUSED)
            val url = cover.url
            var health = disk.coverHealth(url)
            if (health == CoverHealth.CORRUPT) {
                if (!online()) return@trace finish(CoverOutcome.PAUSED)
                if (CoverAdmission.checkSpace(disk.size, cap, usableBytes()) == 2) {
                    return@trace finish(CoverOutcome.SPACE)
                }
                val cleared = if (disk is TripCoverDisk) disk.discardCorrupt(url) else disk.remove(url)
                if (!cleared) return@trace finish(CoverOutcome.PAUSED)
                health = disk.coverHealth(url)
                if (health == CoverHealth.CORRUPT) return@trace finish(CoverOutcome.PAUSED)
            }
            if (health == CoverHealth.MISSING) {
                when (CoverAdmission.checkSpace(disk.size, cap, usableBytes())) {
                    0 -> Unit
                    1 -> return@trace finish(CoverOutcome.BUDGET)
                    else -> return@trace finish(CoverOutcome.SPACE)
                }
                val request = VaultCoverCache.request(ctx, url, false).newBuilder()
                    .memoryCachePolicy(CachePolicy.DISABLED).size(192, 288).build()
                if (!online()) return@trace finish(CoverOutcome.PAUSED)
                val rejected = (disk as? TripCoverDisk)?.rejected
                val response = loader.execute(request)
                val saved = disk.coverHealth(url) == CoverHealth.READY
                if (disk is TripCoverDisk && rejected != disk.rejected && !saved) {
                    return@trace finish(CoverOutcome.BUDGET)
                }
                if (disk.size > cap) {
                    disk.remove(url)
                    return@trace finish(CoverOutcome.BUDGET)
                }
                if (!online()) return@trace finish(CoverOutcome.PAUSED)
                if (response !is SuccessResult || !saved) {
                    if ((response is ErrorResult && response.throwable.outOfSpace()) ||
                        CoverAdmission.checkSpace(disk.size, cap, usableBytes()) == 2
                    ) return@trace finish(CoverOutcome.SPACE)
                    continue
                }
            }
            stored++
            if ((stored - 1) % 10 == 0) progress(stored, plan.size)
        }
        finish(if (stored == plan.size) CoverOutcome.COMPLETE else CoverOutcome.FAILED)
    }
