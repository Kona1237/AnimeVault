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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.*

class TripRecoveryTest : InstrumentationTestCase() {
    private val ctx get() = instrumentation.targetContext.also {
        check(it.packageName == "pl.jankonkol.animevault.lab")
    }
    private val selected = LibraryStatus.WATCHING
    private fun url(i: Int) = "https://cdn.myanimelist.net/worker/$i.png"
    private val rows = List(501) { i ->
        LibraryEntry("trip-$i", "Synthetic ${10000 + i}", 9200000L + i, totalEpisodes = 12,
            status = if (i == 500) LibraryStatus.COMPLETED else selected, coverUrl = url(i))
    }

    private fun verifyVault(file: File, edits: Int): List<LibraryEntry> {
        val view = LocalVaultRepository(file).views.value
        val entries = view.bundle.libraryEntries
        check(entries.size == rows.size && entries.map { it.id }.toSet().size == rows.size)
        check(view.pendingDeltaCount == rows.size + edits && view.quarantinedDeltaCount == 0)
        val byMal = entries.associateBy { it.malId }
        rows.forEachIndexed { i, expected ->
            val item = byMal.getValue(expected.malId)
            check(item.status == expected.status && item.coverUrl == expected.coverUrl)
            check(item.episodesWatched == if (i < edits) 1 else 0)
        }
        return entries
    }

    private fun digest(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes())

    fun testPrepare() = phase(0)
    fun testResume() = phase(1)
    fun testFinish() = phase(2)

    private fun phase(index: Int) {
        val root = ctx.filesDir.resolve("trip-recovery")
        val active = root.resolve("active")
        val run = if (index == 0) UUID.randomUUID() else UUID.fromString(active.readText())
        val dir = root.resolve(run.toString())
        val boot = Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT)
        val file = dir.resolve("vault")
        val seal = dir.resolve("vault.digest")
        val journal = dir.resolve("requests")
        val checkpoint = dir.resolve("checkpoint")
        val beforeLosses = listOf(0, 3, 7)[index]
        val losses = listOf(3, 4, 3)[index]
        val mib = listOf(16, 32, 64)[index]
        val cap = mib * 1024L * 1024
        val edited = listOf(0, 50, 100)[index]
        if (index == 0) {
            check(dir.mkdirs() && journal.createNewFile())
            check(LocalVaultRepository(file).addCatalogEntries(rows) == rows.size)
            seal.writeBytes(digest(file))
        } else {
            val state = checkpoint.readText().split(" ").map { it.toInt() }
            check(state[0] == index && boot == state[1] + 1 && state[2] == beforeLosses)
            check(journal.readLines().size == state[3])
        }
        fun intact() = check(seal.readBytes().contentEquals(digest(file)))
        intact()
        var entries = verifyVault(file, edited)
        val wifi = AtomicBoolean(true)
        val calls = AtomicInteger(journal.readLines().size)
        val loseAt = AtomicInteger(-1)
        val mode = VaultCoverCache.offline(ctx)
        val previous = mode.value
        val loader = LabCoverTransport.recoveryLoader(ctx, run) { id ->
            val route = if (wifi.get()) "wifi" else "cell"
            journal.appendText("$id $route\n")
            if (calls.incrementAndGet() == loseAt.get()) wifi.set(false)
        }
        val disk = checkNotNull(loader.diskCache)
        fun retained(): Set<Int> {
            val requests = journal.readLines()
            check(requests.size == calls.get() && requests.all { it.endsWith(" wifi") })
            val ids = requests.map { it.substringBefore(' ').toInt() }.toSet()
            check(ids.size == requests.size && ids.all { it in 0 until 500 })
            check(disk.size in 0L..cap)
            for (i in rows.indices) {
                val hit = disk.openSnapshot(url(i))?.use { true } ?: false
                check(hit == (i in ids))
            }
            return ids
        }
        var available = Long.MAX_VALUE
        suspend fun batch(expected: CoverOutcome) {
            var progress = -1
            val result = prefetchCovers(ctx, loader, entries, selected, cap, allowed = {
                val wireless = wifi.get()
                coverWifiAllowed(wireless, cellular = !wireless, internet = true, validated = true)
            }, usableBytes = { available }) { done, total ->
                check(total == 500 && done in 0..500)
                progress = done
            }
            check(result == expected) { "Expected $expected, got $result" }
            check(progress == calls.get())
            intact()
        }
        try {
            mode.value = false
            runBlocking {
                withTimeout(240_000L) {
                    val initial = retained()
                    check(initial.size == calls.get())
                    val snapshot = inspectTrip(ctx, loader, entries, selected)
                    check(snapshot.saved == initial.size && snapshot.planned == 500 && snapshot.unavailable == 0)
                    val wanted = (0 until 500).filterNot { it in initial }
                    check(snapshot.missing.size == wanted.size)
                    check(snapshot.missing.map { it.url }.toSet() == wanted.map(::url).toSet())
                    check(snapshot.missing.map { it.title }.toSet() == wanted.map { rows[it].title }.toSet())
                    repeat(losses) {
                        val target = calls.get() + 13
                        loseAt.set(target)
                        batch(CoverOutcome.PAUSED)
                        check(!wifi.get() && retained().size == target)
                        batch(CoverOutcome.PAUSED)
                        check(calls.get() == target)
                        wifi.set(true)
                    }
                    val paused = retained()
                    available = 0L
                    batch(CoverOutcome.SPACE)
                    check(retained() == paused)
                    if (index < 2) {
                        val repo = LocalVaultRepository(file)
                        val byMal = entries.associateBy { it.malId }
                        for (i in edited until edited + 50) {
                            check(repo.incrementEpisode(byMal.getValue(rows[i].malId).id))
                        }
                        entries = verifyVault(file, edited + 50)
                        seal.writeBytes(digest(file))
                    }
                    available = Long.MAX_VALUE
                    if (index < 2) {
                        batch(CoverOutcome.BUDGET)
                        val saved = retained()
                        check(saved.size in (paused.size + 1)..499 && cap - disk.size < 128L * 1024)
                        batch(CoverOutcome.BUDGET)
                        check(retained() == saved)
                    } else {
                        batch(CoverOutcome.COMPLETE)
                        batch(CoverOutcome.COMPLETE)
                        check(retained().size == 500)
                        mode.value = true
                        batch(CoverOutcome.PAUSED)
                        val result = inspectTrip(ctx, loader, entries, selected)
                        check(result.saved == 500 && result.planned == 500 && result.missing.isEmpty())
                        for (i in 0 until 500) {
                            val request = VaultCoverCache.request(ctx, url(i), true).newBuilder()
                                .memoryCachePolicy(CachePolicy.DISABLED).size(192, 288).build()
                            val hit = loader.execute(request)
                            check(hit is SuccessResult && hit.dataSource == DataSource.DISK)
                        }
                        check(retained().size == 500)
                    }
                }
            }
            intact()
            val changes = if (index == 0) 50 else 100
            verifyVault(file, changes)
            val cumulative = beforeLosses + losses
            checkpoint.writeText("${index + 1} $boot $cumulative ${calls.get()}")
            if (index == 0) active.writeText(run.toString())
            instrumentation.sendStatus(2, Bundle().apply {
                putString("stream", "trip28 run=$run phase=${index + 1} boot=$boot budget=$mib " +
                    "bytes=${disk.size} saved=${calls.get()} losses=$cumulative edits=$changes " +
                    "cellular=0 repeats=0 space=PASS offlineHits=${if (index == 2) 500 else 0}\n")
            })
        } finally {
            mode.value = previous
            loader.shutdown()
        }
    }
}
