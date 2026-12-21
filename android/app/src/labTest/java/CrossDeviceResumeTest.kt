package pl.jankonkol.animevault

import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.test.InstrumentationTestCase
import androidx.media3.common.Player
import java.io.DataInputStream
import java.io.File
import java.util.Base64
import kotlin.math.abs
import pl.jankonkol.animevault.data.EncryptedPortable

@androidx.media3.common.util.UnstableApi
class CrossDeviceResumeTest : InstrumentationTestCase() {
    private val context by lazy { instrumentation.targetContext }
    private val peer by lazy {
        when (context.packageName) {
            "pl.jankonkol.animevault.lab" -> false
            "pl.jankonkol.animevault.lab.peer" -> true
            else -> error("Lab only")
        }
    }
    private val runId by lazy {
        context.filesDir.resolve("resume32.run").readText().trim().also { check(ResumeNative.valid(it)) }
    }
    private val wire by lazy { context.filesDir.resolve("resume32.avpos") }
    private val marker by lazy { context.filesDir.resolve("resume32.pid") }
    private val store by lazy { context.getSharedPreferences(ResumeTransfer.STORE, 0) }
    private val password = "Synthetic-32-only-fixture-78".toCharArray()
    private fun id(n: Int) = runId.dropLast(4) + n.toString(16).padStart(4, '0')
    private fun grant(n: Int) = checkNotNull(ResumeTransfer.authorized(context, id(n), true))
    private val media by lazy { ResumeMedia(instrumentation, runId) }
    private fun ext(n: Int) = media.ext(n)
    private fun target(n: Int) = media.target(n)
    private fun play(n: Int, expected: Long?) = media.play(n, expected)
    private fun ResumeTransfer.restore(password: CharArray, open: () -> java.io.InputStream) =
        preview(password, open).approve()
    private fun cases(sender: Boolean) = if (peer == sender) 20..39 else 0..19
    private fun conflicts(sender: Boolean) = if (peer == sender) 150..199 else 100..149
    private fun status(line: String) {
        instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\n$line\n") })
    }

    private fun privateData(value: String): Boolean {
        val forbidden = listOf("private32", "http:", "https:", "storage.googleapis.com", "tracks.",
            runId.dropLast(4), password.concatToString(), "AVPOS01")
        return forbidden.any { value.contains(it, ignoreCase = true) }
    }

    private fun inspect(n: Int): Long {
        val bytes = Base64.getDecoder().decode(checkNotNull(store.getString(id(n), null)))
        check(bytes.size == 88 && !bytes.decodeToString().contains(id(n)))
        return grant(n).position()
    }

    private fun measure(phase: String, event: String, count: Int, block: () -> Unit) {
        val dir = File(context.cacheDir, "resume32-$runId-$phase")
        check(dir.mkdir())
        val events = LocalEvents(dir)
        Telemetry.installForTest(events)
        try {
            block()
        } finally {
            Telemetry.stop()
            check(events.await())
        }
        val rows = dir.resolve("telemetry").listFiles()!!.filter { it.extension == "jsonl" }.flatMap { it.readLines() }
        check(rows.isNotEmpty() && rows.all { !privateData(it) && "\"dropped\":0," in it })
        check(rows.count { "\"event\":\"$event\"" in it && "\"status\":\"OK\"" in it } >= count)
        if (phase == "send") check(rows.count { "\"event\":\"EXPORT\"" in it } == 70)
        if (phase == "import") check(rows.count { "\"event\":\"IMPORT\"" in it } == 79)
        if (phase == "send") check(rows.count { "\"event\":\"PLAYBACK\"" in it && "\"status\":\"OK\"" in it } >= 20)
        if (phase == "deny") check(rows.none { "\"event\":\"EXPORT\"" in it || "\"event\":\"IMPORT\"" in it })
        status("phase=$phase privacy=OK")
    }

    fun testDenied() {
        check(context.packageName.endsWith(if (peer) ".lab.peer" else ".lab"))
        val before = store.all.toMap()
        var sent = 0
        var reads = 0
        measure("deny", "SAMPLE", 1) {
            val denied = ResumeTransfer.authorized(context, id(99), false)
            denied?.checkpoint(3000)
            denied?.export(password)?.let { sent++ }
            denied?.restore(password) { reads++; ByteArray(0).inputStream() }
            check(denied == null && sent == 0 && reads == 0)
            check(ResumeTransfer.authorized(context, null, true) == null)
            check(ResumeTransfer.authorized(context, "https://example.invalid", true) == null)
            check(store.all == before)
            Telemetry.flush()
        }
        status("unauthorized=0 reads=0 writes=0")
    }

    private fun conflict(n: Int, sender: Boolean): Long {
        val local = grant(n)
        val more = if (sender) n % 4 == 0 else n % 4 == 1
        val far = if (sender) n % 4 == 2 || n % 4 == 1 else n % 4 == 3 || n % 4 == 0
        local.checkpoint(if (far) 5000L + n else 3000L + n)
        if (more) local.checkpoint(0)
        return if (n % 4 < 2) 0L else 5000L + n
    }

    fun testSend() {
        measure("send", "EXPORT", 70) {
            wire.outputStream().buffered().use { out ->
                fun write(n: Int) {
                    // Even an existing valid point cannot be exported or updated without a grant.
                    val before = store.getString(id(n), null)
                    val denied = ResumeTransfer.authorized(context, id(n), false)
                    denied?.checkpoint(1L)
                    check(denied?.export(password) == null && before == store.getString(id(n), null))
                    val packet = grant(n).export(password)
                    check(packet.size == EncryptedPortable.RESUME_WIRE_SIZE)
                    check(packet.decodeToString(0, 8) == "AVPOS02\n" && !privateData(packet.decodeToString()))
                    out.write(packet)
                }
                for (n in cases(true)) {
                    check(!store.contains(id(n)))
                    val observed = play(n, null)
                    check(inspect(n) == observed)
                    write(n)
                }
                for (n in conflicts(true)) {
                    check(!store.contains(id(n)))
                    conflict(n, true)
                    inspect(n)
                    write(n)
                }
            }
            check(wire.length() == 70L * EncryptedPortable.RESUME_WIRE_SIZE)
        }
    }

    fun testImport() {
        measure("import", "IMPORT", 70) {
            DataInputStream(wire.inputStream().buffered()).use { input ->
                fun read() = ByteArray(EncryptedPortable.RESUME_WIRE_SIZE).also { input.readFully(it) }
                for (n in cases(false)) {
                    val packet = read()
                    check(!store.contains(id(n)))
                    val local = grant(n)
                    var opened = false
                    val denied = ResumeTransfer.authorized(context, id(n), false)
                    denied?.restore(password) { opened = true; packet.inputStream() }
                    check(!opened && !store.contains(id(n)))
                    if (n == cases(false).first) {
                        val before = store.all.toMap()
                        fun reject(to: ResumeTransfer, bytes: ByteArray, pass: CharArray = password) {
                            val failure = runCatching { to.restore(pass) { bytes.inputStream() } }.exceptionOrNull()
                            check(failure is IllegalArgumentException && before == store.all)
                        }
                        reject(grant(99), packet)
                        reject(local, packet.clone().also { it[111]++ })
                        reject(local, packet.copyOf(111))
                        reject(local, packet.copyOf(113))
                        reject(local, packet, "another-test-fixture-32".toCharArray())
                    }
                    check(local.restore(password) { packet.inputStream() })
                    check(inspect(n) in target(n)..(target(n) + 1000))
                }
                for (n in conflicts(false)) {
                    check(!store.contains(id(n)))
                    val packet = read()
                    val expected = conflict(n, false)
                    val won = grant(n).restore(password) { packet.inputStream() }
                    check(won == (n % 2 == 0) && inspect(n) == expected)
                    if (n < conflicts(false).first + 4) {
                        check(!grant(n).restore(password) { packet.inputStream() } && inspect(n) == expected)
                    }
                }
                check(input.read() == -1)
            }
            marker.writeText(Process.myPid().toString())
            check(wire.delete())
        }
        status("conflicts=50 replay=4 negative=5")
    }

    fun testReopen() {
        check(marker.readText().toInt() != Process.myPid())
        measure("reopen", "PLAYBACK", 20) {
            for (n in cases(false)) {
                val expected = inspect(n)
                check(expected in target(n)..(target(n) + 1000))
                val observed = play(n, expected)
                status("resume=" + (n + 1) + " ext=" + ext(n) + " deltaMs=" + abs(observed - expected) + " foreign=0")
            }
            for (n in conflicts(false)) check(inspect(n) == if (n % 4 < 2) 0L else 5000L + n)
        }
        check(marker.delete())
        status("processChanged=1 resumed=20")
    }

    fun testClean() {
        val editor = store.edit()
        for (n in cases(true) + cases(false) + conflicts(true) + conflicts(false)) editor.remove(id(n))
        check(editor.commit())
        if (wire.exists()) check(wire.delete())
        check(context.filesDir.resolve("resume32.run").delete())
    }
}

@androidx.media3.common.util.UnstableApi
internal class ResumeMedia(private val instrumentation: android.app.Instrumentation, private val runId: String) {
    private val context get() = instrumentation.targetContext
    private fun id(n: Int) = runId.dropLast(4) + n.toString(16).padStart(4, '0')
    fun ext(n: Int) = if (n % 2 == 0) "mp4" else "m3u8"
    fun target(n: Int) = 2200L + (n * 7 % 20) * 170L
    fun await(condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12000
        while (SystemClock.elapsedRealtime() < deadline) {
            var ready = false
            instrumentation.runOnMainSync { ready = condition() }
            if (ready) return
            SystemClock.sleep(25)
        }
        error("Media3 timeout")
    }

    fun play(
        n: Int, expected: Long?, asset: String = "tracks", mask: Int = 0,
        subtitles: List<String> = emptyList(),
        beforePlayback: (LabPlayerActivity) -> Unit = {},
        verifyPlayback: (LabPlayerActivity) -> Unit = {},
    ): Long {
        val phase = if (expected == null) "old" else "new"
        val url = "https://storage.googleapis.com/$phase/$asset." + ext(n) + "?private32=$phase-$runId-$n"
        val activity = instrumentation.startActivitySync(Intent(context, LabPlayerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("source", url)
            .putExtra(ResumeTransfer.EXTRA_OPTIONS, mask)
            .apply {
                for (lang in subtitles) putExtra("vtt-$lang", "https://storage.googleapis.com/$phase/$lang.vtt")
            }
            .putExtra(ResumeTransfer.EXTRA_ID, id(n))
            .putExtra(ResumeTransfer.EXTRA_CONSENT, true)) as LabPlayerActivity
        var observed = -1L
        try {
            beforePlayback(activity)
            if (expected == null) {
                val at = target(n)
                await { activity.engine?.isPlaying == true }
                instrumentation.runOnMainSync { activity.engine!!.seekTo(at) }
                await {
                    val p = activity.engine!!
                    p.isPlaying && p.currentPosition >= at + 100 &&
                        (p.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
                }
                // Read the settled timeline only after the playback thread processes pause.
                val paused = java.util.concurrent.CountDownLatch(1)
                instrumentation.runOnMainSync {
                    val p = activity.engine!!
                    p.pause()
                    p.createMessage { _, _ -> paused.countDown() }.send()
                }
                check(paused.await(5, java.util.concurrent.TimeUnit.SECONDS))
                instrumentation.waitForIdleSync()
                instrumentation.runOnMainSync { observed = activity.engine!!.currentPosition }
                check(observed in at..(at + 1000))
            } else {
                // No seek on the receiver. Sample the first ready frame before testing forward progress.
                await {
                    val p = activity.engine!!
                    if (p.playbackState != Player.STATE_READY) false else {
                        observed = p.currentPosition
                        true
                    }
                }
                check(abs(observed - expected) <= 1000)
                await {
                    val p = activity.engine!!
                    p.isPlaying && p.currentPosition >= observed + 100 &&
                        (p.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
                }
            }
            verifyPlayback(activity)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            await { activity.engine == null }
            check(activity.unexpected == 0 && activity.opens > 0)
        }
        return observed
    }
}
