package pl.jankonkol.animevault

import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.test.InstrumentationTestCase
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.request.CachePolicy
import coil3.request.SuccessResult
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import okio.Path.Companion.toOkioPath
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.*

class TripIntegrityTest : InstrumentationTestCase() {
    private fun url(id: Int) = "https://cdn.myanimelist.net/worker/$id.png"
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    fun testMigrationAndRepair() {
        val ctx = instrumentation.targetContext
        val api = Build.VERSION.SDK_INT
        check(ctx.packageName == "pl.jankonkol.animevault.lab" && api in setOf(26, 37))
        val run = UUID.randomUUID()
        val name = "trip-integrity-$run"
        val file = ctx.filesDir.resolve(name)
        val cache = ctx.cacheDir.resolve(name)
        val policy = CoverPolicy(16, setOf(LibraryStatus.WATCHING))
        val prefs = ctx.getSharedPreferences(name, 0)
        check(!file.exists() && !cache.exists() && prefs.all.isEmpty())
        check(prefs.edit().putBoolean("tripBudget", true).putInt("budgetMiB", policy.mib)
            .putStringSet("keptLists", setOf(LibraryStatus.WATCHING.name)).commit())
        val rows = List(1000) { i ->
            LibraryEntry("trip37-$i", "Synthetic $i", 9700000L + i, totalEpisodes = 12,
                status = LibraryStatus.WATCHING, coverUrl = url(i))
        }
        val repo = LocalVaultRepository(file)
        check(repo.addCatalogEntries(rows) == rows.size)
        check(repo.incrementEpisode(repo.views.value.bundle.libraryEntries.first().id))
        val before = hash(file.readBytes())
        val original = repo.views.value.bundle.libraryEntries
        fun intact() {
            check(before.contentEquals(hash(file.readBytes())))
            val reopened = LocalVaultRepository(file).views.value
            check(reopened.bundle.libraryEntries == original && reopened.pendingDeltaCount == 1001)
            check(reopened.quarantinedDeltaCount == 0 && before.contentEquals(hash(file.readBytes())))
        }
        intact()

        // Pre-upgrade Coil cache, written without the new editor wrapper.
        val legacy = DiskCache.Builder().directory(cache.toOkioPath()).maxSizeBytes(64 * COVER_MIB).build()
        val reference = mutableListOf<ByteArray>()
        val metadata = mutableListOf<File>()
        try {
            for (id in rows.indices) {
                val png = LabCoverTransport.integrityImage(id)
                reference.add(hash(png))
                val editor = checkNotNull(legacy.openEditor(url(id)))
                editor.data.toFile().writeBytes(png)
                editor.metadata.toFile().writeText("200\n100\n101\n1\ncontent-type: image/png\n")
                checkNotNull(editor.commitAndOpenSnapshot()).use { metadata.add(it.metadata.toFile()) }
                check(legacy.size <= policy.cap)
            }
        } finally {
            legacy.shutdown()
        }
        check(reference.map { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }.toSet().size == 1000)
        for (i in 0 until 40) check(metadata[i].delete())
        for (i in 40 until 80) metadata[i].writeBytes(byteArrayOf())

        val truncated = (0 until 100).toSet()
        val swapped = (100 until 150).toSet()
        val damaged = truncated + swapped
        val requests = CopyOnWriteArrayList<Int>()
        val offline = VaultCoverCache.offline(ctx)
        val previous = offline.value
        var interruptions = 0
        var offlineHits = 0
        var peak = 0L
        var checks = 0
        val loader = LabCoverTransport.integrityLoader(ctx, run) { requests.add(it) }
        val disk = loader.diskCache as TripCoverDisk
        fun budget() {
            val used = disk.size
            check(used in 0L..policy.cap)
            peak = maxOf(peak, used)
            checks++
        }
        fun verifyStored() {
            var bytes = 0L
            for (id in rows.indices) {
                checkNotNull(disk.openSnapshot(url(id))).use {
                    val data = it.data.toFile().readBytes()
                    check(hash(data).contentEquals(reference[id]))
                    val digest = MessageDigest.getInstance("SHA-256")
                    digest.update("av-cover-v1\u0000".toByteArray())
                    digest.update(hash(url(id).toByteArray()))
                    val encoded = android.util.Base64.encodeToString(digest.digest(data), android.util.Base64.NO_WRAP)
                    val record = it.metadata.toFile().readText()
                    // Pre-upgrade files lack an original checksum. Only a
                    // fresh repair can give them a verified download seal.
                    val header = if (id in requests) "x-av37" else "x-av40"
                    check(record == "200\n0\n0\n1\n$header: $encoded\n")
                    bytes += data.size + record.length
                }
                budget()
            }
            check(bytes + requests.size * CoverManifest.BYTES == disk.size && disk.rejected == 0L)
            intact()
        }
        suspend fun inspect(expected: Set<Int>) {
            val start = requests.size
            val state = inspectTrip(ctx, loader, original, null)
            check(state.planned == 1000 && state.saved == 1000 - expected.size)
            check(state.verified == requests.size && state.unverified.size == state.saved - requests.size)
            check(state.missing.isEmpty() && state.unavailable == 0)
            check(state.corrupt.size == expected.size && state.corrupt.map { it.url }.toSet() == expected.map(::url).toSet())
            check(requests.size == start)
            budget()
            intact()
        }
        suspend fun readOffline(id: Int) = loader.execute(VaultCoverCache.request(ctx, url(id), true)
            .newBuilder().memoryCachePolicy(CachePolicy.DISABLED).size(192, 288).build())

        suspend fun repair(stop: Int?) {
            var checkpoint = -1
            var low = false
            val result = prefetchCovers(ctx, loader, original, null, policy.cap, { true }, {
                budget()
                if (stop != null && requests.size >= stop) {
                    low = true
                    8 * COVER_MIB
                } else 64 * COVER_MIB
            }) { done, total ->
                check(total == 1000)
                checkpoint = done
                budget()
            }
            if (stop != null) {
                check(low && result == CoverOutcome.SPACE && requests.size == stop)
                interruptions++
            } else check(!low && result == CoverOutcome.COMPLETE && requests.size == 150)
            val fixed = requests.toSet()
            check(fixed.size == requests.size && damaged.containsAll(fixed))
            check(checkpoint == 850 + fixed.size)
            inspect(damaged - fixed)
        }

        try {
            runBlocking(Dispatchers.IO) {
                withTimeout(300_000L) {
                    offline.value = true
                    inspect(emptySet())
                    verifyStored()
                    for (id in truncated) {
                        checkNotNull(disk.openSnapshot(url(id))).use {
                            RandomAccessFile(it.data.toFile(), "rw").use { f ->
                                f.setLength(if (id % 2 == 0) f.length() - 1 else f.length() / 2)
                            }
                        }
                    }
                    for (id in swapped) {
                        checkNotNull(disk.openSnapshot(url(id))).use { target ->
                            checkNotNull(disk.openSnapshot(url(id + 500))).use { source ->
                                val replacement = source.data.toFile().readBytes()
                                check(!hash(replacement).contentEquals(reference[id]))
                                checkNotNull(BitmapFactory.decodeByteArray(replacement, 0, replacement.size)).recycle()
                                target.data.toFile().writeBytes(replacement)
                                // Even a complete foreign record must fail for this key.
                                if (id % 2 == 0) target.metadata.toFile().writeBytes(source.metadata.toFile().readBytes())
                            }
                        }
                    }
                    inspect(damaged)
                    for (id in damaged) check(readOffline(id) !is SuccessResult)
                    check(requests.isEmpty())
                    offline.value = false
                    for (stop in listOf(37, 75, 112)) repair(stop)
                    repair(null)
                    repair(null)
                    check(interruptions == 3 && requests.toSet() == damaged)
                    verifyStored()
                    offline.value = true
                    for (id in rows.indices) {
                        val hit = readOffline(id)
                        check(hit is SuccessResult && hit.dataSource == DataSource.DISK)
                        offlineHits++
                    }
                    check(offlineHits == 1000 && requests.size == 150 && peak > 0 && checks >= 2000)
                    // Exercise the same editor before a bad download can become a baseline.
                    val key = url(1000)
                    val png = LabCoverTransport.integrityImage(1000)
                    val used = disk.size
                    val partial = checkNotNull(disk.openEditor(key))
                    partial.data.toFile().writeBytes(png.copyOf(png.size - 1))
                    try {
                        partial.commit()
                        error("Partial image was published")
                    } catch (_: java.io.IOException) {
                        check(disk.openSnapshot(key) == null && disk.size == used)
                    }
                    // A payload that fits exactly still has to pay for its metadata.
                    disk.beginBatch(used + png.size)
                    try {
                        val editor = checkNotNull(disk.openEditor(key))
                        editor.data.toFile().writeBytes(png)
                        editor.commit()
                        check(disk.rejected == 1L && disk.size == used && disk.openSnapshot(key) == null)
                    } finally {
                        disk.endBatch()
                    }
                    check(requests.size == 150)
                    intact()
                }
            }
        } finally {
            offline.value = previous
            loader.shutdown()
            disk.shutdown()
        }
        instrumentation.sendStatus(2, Bundle().apply {
            putString("stream", "trip37 run=$run api=$api rows=1000 migrated=1000 lostMetadata=80 " +
                "truncated=100 substitutions=50 detected=150 spaceStops=$interruptions repaired=${requests.size} " +
                "healthyDownloads=0 libraryChanges=0 budgetViolations=0 cap=${policy.cap} peak=$peak " +
                "checks=$checks offlineHits=$offlineHits\n")
        })
    }
}
