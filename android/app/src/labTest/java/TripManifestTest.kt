package pl.jankonkol.animevault

import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.test.InstrumentationTestCase
import coil3.decode.DataSource
import coil3.request.CachePolicy
import coil3.request.SuccessResult
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import okio.ByteString.Companion.toByteString
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.*

class TripManifestTest : InstrumentationTestCase() {
    fun testSeed() = phase(1)
    fun testResume() = phase(2)
    fun testFinish() = phase(3)

    private fun url(id: Int) = "https://cdn.myanimelist.net/worker/$id.png"
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun key(id: Int) = hash(url(id).toByteArray()).toByteString().hex()

    private fun phase(index: Int) {
        val ctx = instrumentation.targetContext
        val api = Build.VERSION.SDK_INT
        check(ctx.packageName == "pl.jankonkol.animevault.lab" && api in setOf(26, 37))
        val active = ctx.filesDir.resolve("trip40-active")
        val run = if (index == 1) UUID.randomUUID() else UUID.fromString(active.readText())
        val name = "trip-manifest-$run"
        val dir = ctx.filesDir.resolve(name)
        val seed = ctx.cacheDir.resolve("$name-original")
        val moved = ctx.cacheDir.resolve("$name-moved")
        val cache = if (index == 1) seed else moved
        val manifest = ctx.noBackupFilesDir.resolve("cover-manifest-v1").resolve(name)
        val prefs = ctx.getSharedPreferences(name, 0)
        val policy = CoverPolicy(16, setOf(LibraryStatus.WATCHING))
        val checkpoint = dir.resolve("processes")
        val log = dir.resolve("requests")
        val file = dir.resolve("library")
        val seal = dir.resolve("library-sha")
        val ids = 0 until 1000
        val changed = (0 until 50).toSet()
        val pid = Process.myPid()
        if (index == 1) {
            check(dir.mkdir() && !seed.exists() && !moved.exists() && !manifest.exists())
            check(checkpoint.createNewFile() && log.createNewFile() && prefs.all.isEmpty())
            check(prefs.edit().putBoolean("tripBudget", true).putInt("budgetMiB", policy.mib)
                .putStringSet("keptLists", setOf(LibraryStatus.WATCHING.name)).commit())
            val rows = ids.map { id ->
                LibraryEntry("trip40-$id", "Synthetic $id", 9800000L + id, totalEpisodes = 12,
                    status = LibraryStatus.WATCHING, coverUrl = url(id))
            }
            check(LocalVaultRepository(file).addCatalogEntries(rows) == 1000)
            seal.writeBytes(hash(file.readBytes()))
        }
        val previous = checkpoint.readLines().map { it.toInt() }
        check(previous.size == index - 1 && previous.distinct().size == previous.size && pid !in previous)
        check(prefs.getBoolean("tripBudget", false) && prefs.coverPolicy() == policy)
        val entries = LocalVaultRepository(file).views.value.bundle.libraryEntries
        check(entries.size == 1000 && entries.map { it.coverUrl }.toSet() == ids.map(::url).toSet())
        fun intact() = check(hash(file.readBytes()).contentEquals(seal.readBytes()))
        intact()
        fun data(id: Int) = cache.resolve("${key(id)}.1")
        fun meta(id: Int) = cache.resolve("${key(id)}.0")
        fun records() = checkNotNull(manifest.listFiles())
        fun payloads() = checkNotNull(cache.listFiles()).filter { it.extension in setOf("0", "1") }
        var peak = 0L
        var checks = 0
        fun budget(bytes: Long) {
            check(bytes in 0L..policy.cap)
            peak = maxOf(peak, bytes)
            checks++
        }
        fun physical() = budget(payloads().sumOf { it.length() } + records().sumOf { it.length() })
        // Recompute the exact binary schema independently of the production reader.
        fun verifyManifest() {
            check(records().size == 1000)
            for (id in ids) {
                val digest = hash("av-cover-v1\u0000".toByteArray() + hash(url(id).toByteArray()) +
                    LabCoverTransport.integrityImage(id))
                val filename = key(id)
                val bytes = manifest.resolve(filename).readBytes()
                check(bytes.contentEquals(digest + hash(filename.toByteArray() + digest)))
            }
            physical()
        }
        fun loseMetadata() {
            check(payloads().size == 2000)
            for (id in ids) check(meta(id).length() > 0 && meta(id).delete())
            check(payloads().size == 1000 && ids.all { data(it).isFile && !meta(it).exists() })
        }
        val requests = CopyOnWriteArrayList(log.readLines().map { it.toInt() })
        fun repaired(n: Int): Set<Int> {
            check(requests.size == n && requests.toSet().size == n && changed.containsAll(requests))
            check(log.readLines().map { it.toInt() } == requests)
            return requests.toSet()
        }
        val start = if (index == 3) 20 else 0
        repaired(start)
        if (index > 1) {
            check(cache.isDirectory && !seed.exists())
            verifyManifest()
            if (index == 2) {
                check(payloads().size == 1000 && ids.all { data(it).isFile && !meta(it).exists() })
                for (id in ids) {
                    val source = if (id in changed) id + 500 else id
                    check(data(id).readBytes().contentEquals(LabCoverTransport.integrityImage(source)))
                }
            }
        }
        val mode = VaultCoverCache.offline(ctx)
        val oldMode = mode.value
        var unknown = 0
        var hits = 0
        var detected = 0
        suspend fun session(dualLoss: Boolean = false) {
            val loader = LabCoverTransport.manifestLoader(ctx, run, cache) { id ->
                log.appendText("$id\n")
                requests.add(id)
            }
            val disk = loader.diskCache as TripCoverDisk
            fun sample() {
                budget(disk.size)
                check(disk.rejected == 0L)
            }
            suspend fun inspect(bad: Set<Int>, unverified: Int) {
                val before = requests.size
                val result = inspectTrip(ctx, loader, entries, null)
                check(result.planned == 1000 && result.saved == 1000 - bad.size)
                check(result.missing.isEmpty() && result.unavailable == 0)
                check(result.corrupt.map { it.url }.toSet() == bad.map(::url).toSet())
                check(result.unverified.size == unverified && result.verified == result.saved - unverified)
                check(requests.size == before)
                intact()
                sample()
                physical()
            }
            suspend fun batch(stop: Int, expected: CoverOutcome) {
                var checkpointCount = -1
                mode.value = false
                val outcome = prefetchCovers(ctx, loader, entries, null, policy.cap,
                    { expected != CoverOutcome.PAUSED || requests.size < stop },
                    { sample(); 64 * COVER_MIB }) { saved, count ->
                    check(count == 1000)
                    checkpointCount = saved
                    sample()
                }
                mode.value = true
                check(outcome == expected && checkpointCount == 950 + stop)
                repaired(stop)
            }
            try {
                mode.value = true
                when {
                    dualLoss -> {
                        inspect(emptySet(), 1000)
                        batch(50, CoverOutcome.COMPLETE)
                        inspect(emptySet(), 1000)
                        check(records().isEmpty())
                        unknown = 1000
                    }
                    index == 1 -> {
                        for (id in ids) {
                            val editor = checkNotNull(disk.openEditor(url(id)))
                            editor.data.toFile().writeBytes(LabCoverTransport.integrityImage(id))
                            editor.commit()
                            sample()
                        }
                        inspect(emptySet(), 0)
                        verifyManifest()
                        repaired(0)
                        // The data and Coil seal fit, the independent record is one byte over.
                        val used = disk.size
                        val png = LabCoverTransport.integrityImage(1000)
                        disk.beginBatch(used + png.size + meta(0).length() + 63L)
                        try {
                            val extra = checkNotNull(disk.openEditor(url(1000)))
                            extra.data.toFile().writeBytes(png)
                            extra.commit()
                            check(disk.rejected == 1L && disk.size == used)
                            check(disk.openSnapshot(url(1000)) == null && records().size == 1000)
                        } finally {
                            disk.endBatch()
                        }
                    }
                    else -> {
                        val bad = changed - repaired(start)
                        inspect(bad, 0)
                        for (id in ids) {
                            val health = if (id in bad) CoverHealth.CORRUPT else CoverHealth.READY
                            check(disk.health(url(id)) == health)
                            if (id in bad) {
                                check(disk.openSnapshot(url(id)) == null)
                                detected++
                            } else check(meta(id).length() > 0)
                            sample()
                        }
                        check(detected == 50 - start)
                        if (index == 2) {
                            batch(20, CoverOutcome.PAUSED)
                            inspect(changed - repaired(20), 0)
                        } else {
                            batch(50, CoverOutcome.COMPLETE)
                            batch(50, CoverOutcome.COMPLETE)
                            inspect(emptySet(), 0)
                            verifyManifest()
                            for (id in ids) {
                                check(data(id).readBytes().contentEquals(LabCoverTransport.integrityImage(id)))
                                val hit = loader.execute(VaultCoverCache.request(ctx, url(id), true)
                                    .newBuilder().memoryCachePolicy(CachePolicy.DISABLED).size(192, 288).build())
                                check(hit is SuccessResult && hit.dataSource == DataSource.DISK)
                                hits++
                                sample()
                            }
                            check(hits == 1000 && repaired(50) == changed)
                        }
                    }
                }
            } finally {
                loader.shutdown()
                disk.shutdown()
            }
        }
        try {
            runBlocking(Dispatchers.IO) {
                withTimeout(300_000L) {
                    session()
                    if (index == 1) {
                        loseMetadata()
                        for (id in changed) {
                            val replacement = data(id + 500).readBytes()
                            check(!data(id).readBytes().contentEquals(replacement))
                            checkNotNull(BitmapFactory.decodeByteArray(replacement, 0, replacement.size)).recycle()
                            data(id).writeBytes(replacement)
                            physical()
                        }
                        check(seed.renameTo(moved) && !seed.exists() && moved.isDirectory)
                    } else if (index == 3) {
                        // Only the independent source is lost. Coil must backfill it.
                        for (entry in records()) check(entry.delete())
                        check(records().isEmpty())
                        val loader = LabCoverTransport.manifestLoader(ctx, run, cache) { error("Unexpected request") }
                        val disk = loader.diskCache as TripCoverDisk
                        try {
                            for (id in ids) {
                                check(disk.health(url(id)) == CoverHealth.READY)
                                budget(disk.size)
                            }
                            verifyManifest()
                        } finally {
                            loader.shutdown()
                            disk.shutdown()
                        }
                        loseMetadata()
                        for (entry in records()) check(entry.delete())
                        check(records().isEmpty())
                        data(0).writeBytes(data(500).readBytes())
                        session(dualLoss = true)
                        session(dualLoss = true)
                        check(repaired(50) == changed && unknown == 1000)
                    }
                }
            }
        } finally {
            mode.value = oldMode
        }
        intact()
        check(checks >= 1000 && peak > 0)
        checkpoint.appendText("$pid\n")
        if (index == 1) active.writeText(run.toString())
        instrumentation.sendStatus(2, Bundle().apply {
            putString("stream", "trip40 run=$run api=$api phase=$index pid=$pid rows=1000 " +
                "lostMetadata=1000 substitutions=50 detected=$detected repaired=${requests.size} " +
                "healthyDownloads=0 budgetViolations=0 libraryChanges=0 cap=${policy.cap} " +
                "peak=$peak checks=$checks offlineHits=$hits unknown=$unknown\n")
        })
    }
}
