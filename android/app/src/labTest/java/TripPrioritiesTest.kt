package pl.jankonkol.animevault

import android.os.Bundle
import android.provider.Settings
import android.test.InstrumentationTestCase
import coil3.decode.DataSource
import coil3.request.CachePolicy
import coil3.request.SuccessResult
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.*

class TripPrioritiesTest : InstrumentationTestCase() {
    private val ctx get() = instrumentation.targetContext.also {
        check(it.packageName == "pl.jankonkol.animevault.lab")
    }
    private val kept = setOf(LibraryStatus.WATCHING, LibraryStatus.ON_HOLD)
    private fun url(i: Int) = "https://cdn.myanimelist.net/worker/$i.png"
    private val rows = List(1000) { i ->
        val list = when {
            i < 200 -> LibraryStatus.WATCHING
            i < 300 -> LibraryStatus.ON_HOLD
            else -> LibraryStatus.DROPPED
        }
        LibraryEntry("trip31-$i", "Synthetic ${20000 + i}", 9300000L + i, totalEpisodes = 12,
            status = list, coverUrl = url(i))
    }

    private fun verify(file: File, edits: Int): List<LibraryEntry> {
        val view = LocalVaultRepository(file).views.value
        val entries = view.bundle.libraryEntries
        check(entries.size == 1000 && entries.map { it.id }.toSet().size == 1000)
        check(view.pendingDeltaCount == 1000 + edits && view.quarantinedDeltaCount == 0)
        val byMal = entries.associateBy { it.malId }
        rows.forEachIndexed { i, expected ->
            val entry = byMal.getValue(expected.malId)
            check(entry.status == expected.status && entry.coverUrl == expected.coverUrl)
            check(entry.episodesWatched == if (i < edits) 1 else 0)
        }
        return entries
    }

    fun testPrepare() = phase(0)
    fun testResume() = phase(1)
    fun testFinish() = phase(2)

    private fun phase(index: Int) {
        val root = ctx.filesDir.resolve("trip-priorities")
        val active = root.resolve("active")
        val run = if (index == 0) UUID.randomUUID() else UUID.fromString(active.readText())
        val dir = root.resolve(run.toString())
        val boot = Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT)
        val checkpoint = dir.resolve("checkpoint")
        val inventory = dir.resolve("retained")
        val file = dir.resolve("vault")
        val seal = dir.resolve("digest")
        fun digest() = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
        val prefs = ctx.getSharedPreferences("trip-priorities-$run", 0)
        var changes = index * 2
        var edits = index * 50
        var writeChecks = 0
        if (index == 0) {
            check(dir.mkdirs() && prefs.all.isEmpty())
            check(LocalVaultRepository(file).addCatalogEntries(rows) == 1000)
            seal.writeBytes(digest())
        } else {
            val state = checkpoint.readText().split(" ").map { it.toInt() }
            check(state == listOf(index, boot - 1, changes, edits, if (index == 2) 2 else 0))
            writeChecks = state.last()
            check(prefs.getBoolean("tripBudget", false) && prefs.coverPolicy() == CoverPolicy(32, kept))
        }
        fun intact() = check(seal.readBytes().contentEquals(digest()))
        intact()
        var entries = verify(file, edits)
        val offline = VaultCoverCache.offline(ctx)
        val previous = offline.value
        val oversized = AtomicBoolean(false)
        val calls = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val loader = LabCoverTransport.priorityLoader(ctx, run, oversized::get) { calls.add(it) }
        val disk = loader.diskCache as TripCoverDisk
        val pinned = (0 until 300).toSet()
        val all = rows.indices.toSet()
        fun hits() = all.filterTo(mutableSetOf()) { disk.openSnapshot(url(it))?.use { true } == true }
        fun verifyPins(found: Set<Int>) = check(found.containsAll(pinned))
        fun edit() {
            val repo = LocalVaultRepository(file)
            val byMal = entries.associateBy { it.malId }
            repeat(50) {
                check(repo.incrementEpisode(byMal.getValue(rows[edits].malId).id))
                edits++
            }
            entries = verify(file, edits)
            seal.writeBytes(digest())
        }
        suspend fun change(mib: Int, release: Boolean = false) {
            val before = hits()
            val old = prefs.coverPolicy()
            val policy = CoverPolicy(mib, kept)
            val plan = disk.preview(entries, policy, release)
            check(old.mib != mib && plan.reason == 0 && plan.total == 1000 && plan.pinned == 300)
            check(plan.protectedMissing == (pinned - before).size)
            check(hits() == before && prefs.coverPolicy() == old && disk.size == plan.used)
            val victims = plan.victims.toSet()
            val wanted = before.filterNot { url(it) in victims }.toSet()
            check(wanted.size == 1000 - plan.missing && wanted.containsAll(before.intersect(pinned)))
            disk.applyPreview(entries, plan)
            changes++
            val after = hits()
            check(after == wanted && disk.size == plan.used - plan.bytes && disk.size <= policy.cap)
            check(prefs.coverPolicy() == policy)
            if (release) check(after == pinned)
            if (changes > 1) verifyPins(after)
            intact()
        }
        suspend fun fill(expected: CoverOutcome) {
            val before = hits()
            val start = calls.size
            var saved = -1
            val result = prefetchCovers(ctx, loader, entries, null, prefs.coverPolicy().cap, { true }) { n, total ->
                check(total == 1000)
                saved = n
            }
            val after = hits()
            val fetched = calls.drop(start)
            check(result == expected && saved == after.size && after.containsAll(before))
            check(fetched.size == fetched.toSet().size && fetched.toSet() == after - before)
            if (before.isEmpty()) check(fetched.take(300).toSet() == pinned)
            if (expected == CoverOutcome.COMPLETE) check(after == all)
            verifyPins(after)
            check(disk.size <= prefs.coverPolicy().cap)
            intact()
        }
        suspend fun blocked() {
            val before = hits()
            val old = prefs.coverPolicy()
            val impossible = disk.preview(entries, CoverPolicy(16, rows.map { it.status }.toSet()))
            check(impossible.reason == 1 && !impossible.warning.isNullOrBlank() && impossible.victims.isEmpty())
            val denied = try {
                disk.applyPreview(entries, impossible)
                false
            } catch (_: IllegalStateException) { true }
            check(denied)
            check(hits() == before && old == prefs.coverPolicy())
        }
        suspend fun request(i: Int, onlyDisk: Boolean) = loader.execute(
            VaultCoverCache.request(ctx, url(i), onlyDisk).newBuilder()
                .memoryCachePolicy(CachePolicy.DISABLED).size(192, 288).build())
        var offlineHits = 0
        try {
            offline.value = false
            runBlocking(Dispatchers.IO) {
                withTimeout(300_000L) {
                    if (index == 0) {
                        check(hits().isEmpty())
                        change(64)
                        val stale = disk.preview(entries, CoverPolicy(32, kept))
                        fill(CoverOutcome.COMPLETE)
                        val denied = try {
                            disk.applyPreview(entries, stale)
                            false
                        } catch (_: IllegalStateException) { true }
                        check(denied && hits() == all && prefs.coverPolicy().mib == 64)
                        blocked()
                        edit()
                        change(32)
                        check(hits().size in 301..999)
                    } else {
                        val retained = inventory.readLines().map { it.toInt() }.toSet()
                        check(hits() == retained && disk.size <= 32 * COVER_MIB)
                        verifyPins(retained)
                        blocked()
                        if (index == 1) {
                            val key = url((all - retained).first())
                            val stale = checkNotNull(disk.openEditor(key))
                            stale.data.toFile().writeBytes(ByteArray(4096))
                            change(16)
                            stale.commit()
                            check(disk.rejected == 1L && disk.openSnapshot(key) == null)
                            writeChecks++
                            val before = hits()
                            check(before.size in 300 until retained.size)
                            val missing = (all - before).first()
                            oversized.set(true)
                            request(missing, false)
                            oversized.set(false)
                            check(calls.toList() == listOf(missing) && disk.rejected == 2L) { "attempts=${calls.size} rejected=${disk.rejected} used=${disk.size}" }
                            check(before == hits() && disk.size <= 16 * COVER_MIB)
                            writeChecks++
                            edit()
                            change(32, release = true)
                            fill(CoverOutcome.BUDGET)
                            check(hits().size in 301..999)
                        } else {
                            change(64)
                            fill(CoverOutcome.COMPLETE)
                            val count = calls.size
                            offline.value = true
                            for (i in all) {
                                val hit = request(i, true)
                                check(hit is SuccessResult && hit.dataSource == DataSource.DISK)
                                offlineHits++
                            }
                            check(calls.size == count && hits() == all)
                        }
                    }
                }
            }
            intact()
            verify(file, edits)
            val retained = hits()
            verifyPins(retained)
            check(changes == listOf(2, 4, 5)[index] && edits == listOf(50, 100, 100)[index])
            inventory.writeText(retained.joinToString("\n"))
            checkpoint.writeText("${index + 1} $boot $changes $edits $writeChecks")
            if (index == 0) active.writeText(run.toString())
            instrumentation.sendStatus(2, Bundle().apply {
                putString("stream", "trip31 run=$run phase=${index + 1} boot=$boot bytes=${disk.size} " +
                    "lists=3 protectedLost=0 preview=PASS changes=$changes edits=$edits saved=${retained.size} " +
                    "offlineHits=$offlineHits warnings=PASS writes=${if (writeChecks == 2) "PASS" else "NOT_RUN"}\n")
            })
        } finally {
            offline.value = previous
            loader.shutdown()
        }
    }

    fun testRepairPrepare() = repair(0)
    fun testRepairResume() = repair(1)
    fun testRepairFinish() = repair(2)

    private fun repair(index: Int) {
        val root = ctx.filesDir.resolve("trip-repair")
        val active = root.resolve("active")
        val run = if (index == 0) UUID.randomUUID() else UUID.fromString(active.readText())
        val dir = root.resolve(run.toString())
        val boot = Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT)
        val checkpoint = dir.resolve("checkpoint")
        val journal = dir.resolve("requests")
        val file = dir.resolve("vault")
        val seal = dir.resolve("digest")
        fun digest() = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
        val prefs = ctx.getSharedPreferences("trip-priorities-$run", 0)
        val policy = CoverPolicy(64, kept)
        val missing = (0 until 40).toSet() + (300 until 360)
        val corrupt = (200 until 220).toSet() + (700 until 730)
        val damaged = missing + corrupt
        val pinned = damaged.filterTo(mutableSetOf()) { rows[it].status in kept }
        check(missing.size == 100 && corrupt.size == 50 && damaged.size == 150 && pinned.size == 60)
        val start = index * 60
        var changes = index * 4
        if (index == 0) {
            check(dir.mkdirs() && journal.createNewFile() && prefs.all.isEmpty())
            val repo = LocalVaultRepository(file)
            check(repo.addCatalogEntries(rows) == 1000)
            val first = verify(file, 0).single { it.malId == rows.first().malId }
            check(repo.incrementEpisode(first.id))
            seal.writeBytes(digest())
        } else {
            check(checkpoint.readText() == "$index ${boot - 1} $changes $start")
            check(prefs.getBoolean("tripBudget", false) && prefs.coverPolicy() == policy)
        }
        fun intact() = check(seal.readBytes().contentEquals(digest()))
        intact()
        // Put unprotected rows first to make accidental FIFO fail.
        val entries = verify(file, 1).sortedBy { it.status in kept }
        val mode = VaultCoverCache.offline(ctx)
        val previous = mode.value
        val wifi = AtomicBoolean(false)
        val seeding = AtomicBoolean(index == 0)
        val seeds = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val count = java.util.concurrent.atomic.AtomicInteger(journal.readLines().size)
        val stopAt = java.util.concurrent.atomic.AtomicInteger(-1)
        val loader = LabCoverTransport.priorityLoader(ctx, run, { false }) { id ->
            if (seeding.get()) {
                seeds.add(id)
            } else {
                val route = if (wifi.get()) "wifi" else "cell"
                journal.appendText("$id $route\n")
                if (count.incrementAndGet() == stopAt.get()) wifi.set(false)
            }
        }
        val disk = loader.diskCache as TripCoverDisk
        fun restored(expected: Int): Set<Int> {
            val requests = journal.readLines()
            check(requests.size == expected && count.get() == expected)
            check(requests.all { it.endsWith(" wifi") })
            val ids = requests.map { it.substringBefore(' ').toInt() }
            check(ids.toSet().size == expected && damaged.containsAll(ids))
            check(ids.take(pinned.size).all { it in pinned })
            check(disk.size <= policy.cap)
            intact()
            return ids.toSet()
        }
        suspend fun inspect(expected: Int) {
            val fixed = restored(expected)
            val state = inspectTrip(ctx, loader, entries, null)
            check(state.saved == 850 + expected && state.planned == 1000 && state.unavailable == 0)
            check(state.missing.map { it.url }.toSet() == (missing - fixed).map(::url).toSet())
            check(state.corrupt.map { it.url }.toSet() == (corrupt - fixed).map(::url).toSet())
            check(restored(expected) == fixed)
        }
        suspend fun batch(expected: CoverOutcome) {
            var progress = -1
            val result = prefetchCovers(ctx, loader, entries, null, policy.cap, {
                val connected = wifi.get()
                coverWifiAllowed(connected, !connected, internet = true, validated = true)
            }) { done, total ->
                check(total == 1000)
                progress = done
            }
            check(result == expected && progress == 850 + count.get())
            intact()
        }
        var offlineHits = 0
        try {
            mode.value = false
            runBlocking(Dispatchers.IO) {
                withTimeout(300_000L) {
                    if (index == 0) {
                        disk.applyPreview(entries, disk.preview(entries, policy))
                        val seed = prefetchCovers(ctx, loader, entries, null, policy.cap, { true }) { _, _ -> }
                        check(seed == CoverOutcome.COMPLETE && seeds.size == 1000 && seeds.toSet() == rows.indices.toSet())
                        seeding.set(false)
                        // Simulate external eviction, bypassing the managed removal guard.
                        for (id in damaged) {
                            checkNotNull(disk.openSnapshot(url(id))).use {
                                val data = it.data.toFile()
                                if (id in missing) check(data.delete())
                                else {
                                    if (id % 2 == 0) data.writeBytes(ByteArray(32))
                                    else java.io.RandomAccessFile(data, "rw").use { f -> f.setLength(64L) }
                                    check(!disk.discardCorrupt(url(id)))
                                }
                            }
                        }
                        check(disk.discardCorrupt(url(99)) && disk.coverHealth(url(99)) == CoverHealth.READY)
                    }
                    inspect(start)
                    batch(CoverOutcome.PAUSED)
                    inspect(start)
                    // Five Wi-Fi windows, with a mobile-only interval after each.
                    repeat(if (index == 2) 1 else 2) {
                        val target = count.get() + 30
                        stopAt.set(if (target < 150) target else -1)
                        check(!wifi.getAndSet(true))
                        changes++
                        batch(if (target < 150) CoverOutcome.PAUSED else CoverOutcome.COMPLETE)
                        if (target == 150) {
                            // A second pass against a complete package must do no work.
                            batch(CoverOutcome.COMPLETE)
                            check(wifi.getAndSet(false))
                        }
                        check(!wifi.get())
                        changes++
                        batch(CoverOutcome.PAUSED)
                        inspect(target)
                    }
                    if (index == 2) {
                        mode.value = true
                        for (id in rows.indices) {
                            val hit = loader.execute(VaultCoverCache.request(ctx, url(id), true).newBuilder()
                                .memoryCachePolicy(CachePolicy.DISABLED).size(192, 288).build())
                            check(hit is SuccessResult && hit.dataSource == DataSource.DISK)
                            offlineHits++
                        }
                        check(offlineHits == 1000 && restored(150) == damaged)
                    }
                }
            }
            val total = listOf(60, 120, 150)[index]
            check(changes == listOf(4, 8, 10)[index])
            check(restored(total).containsAll(pinned))
            verify(file, 1)
            intact()
            checkpoint.writeText("${index + 1} $boot $changes $total")
            if (index == 0) active.writeText(run.toString())
            instrumentation.sendStatus(2, Bundle().apply {
                putString("stream", "trip34 run=$run phase=${index + 1} boot=$boot rows=1000 missing=100 corrupt=50 " +
                    "changes=$changes repaired=$total protectedFirst=60 cellular=0 repeats=0 progressChanges=0 " +
                    "offlineHits=$offlineHits\n")
            })
        } finally {
            mode.value = previous
            loader.shutdown()
        }
    }
}
