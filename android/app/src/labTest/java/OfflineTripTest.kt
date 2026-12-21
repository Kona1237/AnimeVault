package pl.jankonkol.animevault

import android.os.Bundle
import android.provider.Settings
import android.test.InstrumentationTestCase
import coil3.decode.DataSource
import coil3.request.SuccessResult
import java.util.UUID
import kotlinx.coroutines.runBlocking
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.*

class OfflineTripTest : InstrumentationTestCase() {
    private val ctx get() = instrumentation.targetContext.also { check(it.packageName.endsWith(".lab")) }
    private val root get() = ctx.filesDir.resolve("offline-trip")
    private val boot get() = Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT)
    private val budget = 16L * 1024 * 1024
    private val rows = List(500) { i ->
        LibraryEntry("trip-$i", "Trip ${1000 + i}sample", 9000000L + i,
            status = LibraryStatus.WATCHING, totalEpisodes = 12,
            coverUrl = "https://cdn.myanimelist.net/worker/$i.png")
    }
    private val expectedCalls = rows.indices.associateWith { 1 }
    private val fixture = VaultJourneyTest()

    private fun hub() = fixture.Transport().apply {
        snapshot = HubBundlePayload(libraryEntries = rows)
    }

    private fun verify(entries: List<LibraryEntry>, edited: Int) {
        val byId = entries.associateBy { it.id }
        check(entries.size == rows.size && byId.size == rows.size)
        rows.forEachIndexed { i, expected ->
            val entry = byId.getValue(expected.id)
            check(entry.malId == expected.malId && entry.coverUrl == expected.coverUrl)
            check(entry.episodesWatched == if (i < edited) 1 else 0)
        }
    }

    fun testPrepare() {
        val dir = root.resolve(UUID.randomUUID().toString())
        check(dir.mkdirs())
        val repo = LocalVaultRepository(dir.resolve("vault"))
        val source = hub().apply { online = true }
        source.client(repo).sync(fixture.credentials)
        dir.resolve("bundle.avs").writeBytes(source.envelopes.getValue(source.revision))
        val entries = repo.views.value.bundle.libraryEntries
        verify(entries, 0)
        check(repo.views.value.pendingDeltaCount == 0)
        val mode = VaultCoverCache.offline(ctx)
        val previous = mode.value
        try {
            mode.value = false
            LabCoverTransport.reset(ctx)
            val loader = LabCoverTransport.loader(ctx)
            val outcome = runBlocking {
                prefetchCovers(ctx, loader, entries, LibraryStatus.WATCHING, budget, { true }) { _, _ -> }
            }
            check(outcome == CoverOutcome.COMPLETE)
            check(LabCoverTransport.counts(ctx) == expectedCalls)
            if (Granite.installed(ctx)) runBlocking { Granite.backgroundIndex(ctx,entries) { _,_ -> } }
            val disk = checkNotNull(loader.diskCache)
            entries.forEach { checkNotNull(disk.openSnapshot(checkNotNull(it.coverUrl))).close() }
            check(disk.size in 1L..budget)
            dir.resolve("boot").writeText(boot.toString())
            root.resolve("active").writeText(dir.name)
            instrumentation.sendStatus(2, Bundle().apply {
                putString("stream","covers=500 bytes=${disk.size} boot=$boot model=${Granite.installed(ctx)}\n")
                putLong("bytes", disk.size)
            })
        } finally {
            mode.value = previous
        }
    }

    fun testResume() {
        val dir = root.resolve(UUID.fromString(root.resolve("active").readText()).toString())
        check(boot > dir.resolve("boot").readText().toInt())
        val file = dir.resolve("vault")
        val repo = LocalVaultRepository(file)
        val entries = repo.views.value.bundle.libraryEntries
        verify(entries, 0)
        val transport = hub().apply {
            envelopes[revision] = dir.resolve("bundle.avs").readBytes()
        }
        val mode = VaultCoverCache.offline(ctx)
        val previous = mode.value
        var hits = 0
        var searches = 0
        val edits = 100
        try {
            mode.value = true
            val loader = LabCoverTransport.loader(ctx)
            check(LabCoverTransport.counts(ctx) == expectedCalls)
            runBlocking {
                val snapshot = inspectTrip(ctx,loader,entries,LibraryStatus.WATCHING)
                check(snapshot.textReady && snapshot.saved == 500 && snapshot.planned == 500)
                if (Granite.installed(ctx)) check(snapshot.vectors == entries.size)
                for (entry in entries) {
                    val request = VaultCoverCache.request(ctx, checkNotNull(entry.coverUrl), true)
                        .newBuilder().size(8, 8).build()
                    val result = loader.execute(request)
                    check(result is SuccessResult && result.dataSource == DataSource.DISK)
                    hits++
                }
            }
            check(checkNotNull(loader.diskCache).size in 1L..budget)
            LibrarySearchEngine(entries).use { engine ->
                check(engine.ftsReady)
                repeat(edits) { i ->
                    val result = engine.hybrid("${1000 + i}sam")
                    val id = result.entries.single().id
                    check(id == rows[i].id && result.reasons[id] == MatchReason.PREFIX)
                    searches++
                    check(repo.incrementEpisode(id))
                }
            }
            val saved = LocalVaultRepository(file).views.value
            check(saved.pendingDeltaCount > 0)
            verify(saved.bundle.libraryEntries, edits)
            check(LabCoverTransport.counts(ctx) == expectedCalls)
            check(transport.uploads == 0)
        } finally {
            mode.value = previous
        }

        transport.online = true
        val rounds = 3
        repeat(rounds) { round ->
            val result = transport.client(LocalVaultRepository(file)).sync(fixture.credentials)
            check(result.uploadedBatches == if (round == 0) 1 else 0)
            check(transport.uploads == 1)
            val saved = LocalVaultRepository(file).views.value
            check(saved.pendingDeltaCount == 0)
            verify(saved.bundle.libraryEntries, edits)
            verify(transport.snapshot.libraryEntries, edits)
        }
        val requests = LabCoverTransport.counts(ctx).values.sum() - expectedCalls.size
        check(requests == 0 && hits == 500 && searches == 100)
        instrumentation.sendStatus(2, Bundle().apply {
            putString("stream","boot=$boot disk=$hits requests=$requests fts=$searches edits=$edits syncs=$rounds uploads=${transport.uploads}\n")
            putInt("coverRequests", requests)
            putInt("fts", searches)
            putInt("edits", edits)
            putInt("syncs", rounds)
            putInt("uploads", transport.uploads)
        })
    }
}
