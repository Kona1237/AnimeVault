package pl.jankonkol.animevault

import android.os.Build
import android.os.Bundle
import android.test.InstrumentationTestCase
import coil3.decode.DataSource
import coil3.request.CachePolicy
import coil3.request.SuccessResult
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.ByteString.Companion.toByteString
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.*

class TripRevalidationTest : InstrumentationTestCase() {
    fun testRevalidateSelected() = withLabEvents(instrumentation.targetContext, Event.COVER_CACHE) { exercise() }

    private fun exercise() {
        val ctx = instrumentation.targetContext
        val api = Build.VERSION.SDK_INT
        check(ctx.packageName == "pl.jankonkol.animevault.lab" && api in setOf(26, 37))
        val run = UUID.randomUUID()
        val name = "trip-manifest-$run"
        val dir = ctx.cacheDir.resolve(name)
        val records = ctx.noBackupFilesDir.resolve("cover-manifest-v1").resolve(name)
        val prefs = ctx.getSharedPreferences(name, 0)
        check(!dir.exists() && !records.exists() && prefs.all.isEmpty())
        check(prefs.edit().putBoolean("tripBudget", true).putInt("budgetMiB", 16).commit())
        val policy = CoverPolicy(16, setOf(LibraryStatus.WATCHING, LibraryStatus.PLANNED))
        val ids = 0 until 1000
        val selected = (0 until 120).toSet()
        val untouched = (120 until 200).toSet()
        fun url(id: Int) = "https://cdn.myanimelist.net/worker/$id.png"
        fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        fun key(id: Int) = hash(url(id).toByteArray()).toByteString().hex()
        fun data(id: Int) = dir.resolve("${key(id)}.1")
        fun meta(id: Int) = dir.resolve("${key(id)}.0")
        fun record(id: Int) = records.resolve(key(id))
        fun original(id: Int) = LabCoverTransport.integrityImage(id)
        fun replacement(id: Int) = original(id + 1000)
        val rows = ids.map { id ->
            LibraryEntry("trip43-$id", "Synthetic $id", 9900000L + id, status = when (id) {
                in 0..59 -> LibraryStatus.WATCHING
                in 60..119 -> LibraryStatus.PLANNED
                in 120..199 -> LibraryStatus.COMPLETED
                else -> LibraryStatus.WATCHING
            }, coverUrl = url(id))
        }
        var checks = 0
        var peak = 0L
        fun budget(n: Long) {
            check(n in 0L..policy.cap)
            checks++
            peak = maxOf(peak, n)
        }
        fun physical() {
            budget(checkNotNull(dir.listFiles()).filter { it.extension in setOf("0", "1", "tmp") }
                .sumOf { it.length() } + checkNotNull(records.listFiles()).sumOf { it.length() })
        }
        val wifi = AtomicBoolean(true)
        val changes = AtomicInteger()
        val cellular = AtomicInteger()
        val requests = CopyOnWriteArrayList<Int>()
        val byUrl = ids.associateBy(::url)
        fun allowed() = coverWifiAllowed(wifi.get(), !wifi.get(), true, true)
        fun switch(toWifi: Boolean) {
            check(wifi.getAndSet(toWifi) != toWifi)
            changes.incrementAndGet()
        }
        val client = posterHttpClient().newBuilder().addInterceptor { chain ->
            val request = chain.request()
            val id = byUrl.getValue(request.url.toString())
            if (!wifi.get()) cellular.incrementAndGet()
            requests.add(id)
            check(request.cacheControl.noCache && id in selected && allowed())
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(replacement(id).toResponseBody("image/png".toMediaType())).build()
        }.build()
        val unexpected = AtomicInteger()
        suspend fun session(block: suspend (TripCoverDisk, coil3.ImageLoader) -> Unit) {
            val loader = LabCoverTransport.manifestLoader(ctx, run, dir) {
                unexpected.incrementAndGet()
                throw IOException("Unexpected fetch")
            }
            val disk = loader.diskCache as TripCoverDisk
            try {
                block(disk, loader)
                budget(disk.size)
                physical()
            } finally {
                loader.shutdown()
                disk.shutdown()
            }
        }
        val free = 64 * COVER_MIB
        var hits = 0
        var confirmed = 0
        var remaining = 0
        var cancelled = 0
        runBlocking(Dispatchers.IO) {
            withTimeout(300_000L) {
                session { disk, _ ->
                    for (id in ids) {
                        val editor = checkNotNull(disk.openEditor(url(id)))
                        editor.data.toFile().writeBytes(original(id))
                        editor.commit()
                        check(record(id).length() == 64L && meta(id).length() > 0)
                        budget(disk.size)
                    }
                }
                for (id in 0 until 200) check(meta(id).delete() && record(id).delete())
                check(checkNotNull(records.listFiles()).size == 800)
                lateinit var consent: RevalidationPlan
                session { disk, loader ->
                    val before = inspectTrip(ctx, loader, rows, null)
                    check(before.saved == 1000 && before.verified == 800)
                    check(before.unverified.map { it.url }.toSet() == (0 until 200).map(::url).toSet())
                    consent = revalidationPlan(rows, policy.mask, disk::unverifiedBytes)
                    check(consent.keys.size == 120 && consent.keys.toSet() == selected.map(::url).toSet())
                    check(consent.estimate == selected.sumOf { data(it).length() })
                    fun unchanged() {
                        check(data(0).readBytes().contentEquals(original(0)))
                        check(!record(0).exists() && disk.health(url(0)) == CoverHealth.UNVERIFIED)
                        budget(disk.size)
                        physical()
                    }
                    val image = replacement(0)
                    disk.beginBatch(disk.size + image.size + meta(0).length() + 63L)
                    try {
                        check(disk.confirmCover(url(0), image, free, ::allowed) == CoverOutcome.BUDGET)
                    } finally { disk.endBatch() }
                    unchanged()
                    disk.beginBatch(policy.cap)
                    try {
                        try {
                            disk.confirmCover(url(0), image.copyOf(image.size - 1), free, ::allowed)
                            error("Truncated image accepted")
                        } catch (_: IOException) { }
                    } finally { disk.endBatch() }
                    unchanged()
                    check(revalidateCovers(disk, consent, policy.cap, client, ::allowed, { 0L }) {} == CoverOutcome.SPACE)
                    unchanged()
                    check(requests.isEmpty())
                    val first = revalidateCovers(disk, consent, policy.cap, client, ::allowed, { free }) {
                        budget(disk.size)
                        if (it == 35) switch(false)
                    }
                    check(first == CoverOutcome.PAUSED && requests.size == 35)
                    check(revalidateCovers(disk, consent, policy.cap, client, ::allowed, { free }) {} == CoverOutcome.PAUSED)
                    check(requests.size == 35 && cellular.get() == 0)
                    switch(true)
                    val checkpoint = CompletableDeferred<Unit>()
                    val job = launch {
                        revalidateCovers(disk, consent, policy.cap, client, ::allowed, { free }) {
                            budget(disk.size)
                            if (it == 75) {
                                checkpoint.complete(Unit)
                                awaitCancellation()
                            }
                        }
                    }
                    selectCheckpoint(job, checkpoint)
                    job.cancelAndJoin()
                    check(job.isCancelled && requests.size == 75)
                    cancelled++
                    check(selected.count { disk.health(url(it)) == CoverHealth.READY } == 75)
                }
                session { disk, _ ->
                    val pending = revalidationPlan(rows, policy.mask, disk::unverifiedBytes)
                    check(pending.keys == consent.keys.drop(75))
                    check(revalidateCovers(disk, pending, policy.cap, client, ::allowed, { free }) {
                        budget(disk.size)
                    } == CoverOutcome.COMPLETE)
                    check(requests.size == 120 && requests.toSet() == selected)
                    check(revalidateCovers(disk, consent, policy.cap, client, ::allowed, { free }) {
                        budget(disk.size)
                    } == CoverOutcome.COMPLETE)
                }
                session { disk, loader ->
                    val after = inspectTrip(ctx, loader, rows, null)
                    check(after.saved == 1000 && after.verified == 920)
                    check(after.unverified.map { it.url }.toSet() == untouched.map(::url).toSet())
                    for (id in ids) {
                        val bytes = if (id in selected) replacement(id) else original(id)
                        check(data(id).readBytes().contentEquals(bytes))
                        if (id in untouched) {
                            check(!record(id).exists() && disk.health(url(id)) == CoverHealth.UNVERIFIED)
                            remaining++
                        } else {
                            val digest = hash("av-cover-v1\u0000".toByteArray() + hash(url(id).toByteArray()) + bytes)
                            check(record(id).readBytes().contentEquals(digest + hash(key(id).toByteArray() + digest)))
                            check(disk.health(url(id)) == CoverHealth.READY)
                            if (id in selected) confirmed++
                        }
                        val hit = loader.execute(VaultCoverCache.request(ctx, url(id), true)
                            .newBuilder().memoryCachePolicy(CachePolicy.DISABLED).size(192, 288).build())
                        check(hit is SuccessResult && hit.dataSource == DataSource.DISK)
                        hits++
                        budget(disk.size)
                    }
                    check(checkNotNull(records.listFiles()).size == 920)
                }
            }
        }
        val healthy = requests.count { it >= 200 }
        check(unexpected.get() == 0 && requests.size == 120 && requests.toSet() == selected)
        check(confirmed == 120 && remaining == 80 && changes.get() == 2 && cancelled == 1)
        check(healthy == 0 && cellular.get() == 0 && hits == 1000 && checks >= 2000)
        instrumentation.sendStatus(2, Bundle().apply {
            putString("stream", "trip43 run=$run api=$api rows=1000 initialUnknown=200 selected=${selected.size} " +
                "changes=${changes.get()} cancelled=$cancelled downloads=${requests.size} confirmed=$confirmed " +
                "unverified=$remaining healthyDownloads=$healthy cellularDownloads=${cellular.get()} " +
                "budgetViolations=0 protectedFailures=3 offlineHits=$hits cap=${policy.cap} peak=$peak checks=$checks\n")
        })
    }

    private suspend fun selectCheckpoint(job: Job, checkpoint: Deferred<Unit>) {
        kotlinx.coroutines.selects.select<Unit> {
            job.onJoin { error("Batch ended before cancellation") }
            checkpoint.onAwait { }
        }
    }
}
