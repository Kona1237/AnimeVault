package pl.jankonkol.animevault

import android.content.SharedPreferences
import android.os.Bundle
import android.os.Process
import android.test.InstrumentationTestCase
import androidx.media3.common.*
import java.io.DataInputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import pl.jankonkol.animevault.data.EncryptedPortable

@androidx.media3.common.util.UnstableApi
class ResumeAccessibilityTest : InstrumentationTestCase() {
    private val context by lazy { instrumentation.targetContext }
    private val peer by lazy {
        when (context.packageName) {
            "pl.jankonkol.animevault.lab" -> false
            "pl.jankonkol.animevault.lab.peer" -> true
            else -> error("Lab only")
        }
    }
    private val runFile by lazy { context.filesDir.resolve("resume38.run") }
    private val run by lazy { runFile.readText().trim().also { check(ResumeNative.valid(it)) } }
    private val media by lazy { ResumeMedia(instrumentation, run) }
    private val wire by lazy { context.filesDir.resolve("resume38-$run.avpos") }
    private val marker by lazy { context.filesDir.resolve("resume38-$run.pid") }
    private val store by lazy { context.getSharedPreferences(ResumeTransfer.STORE, 0) }
    private val password = "Synthetic-only-38-fixture".toCharArray()
    private fun id(n: Int) = run.dropLast(4) + n.toString(16).padStart(4, '0')
    private fun grant(n: Int, mask: Int = 7) =
        checkNotNull(ResumeTransfer.authorized(context, id(n), true, mask))
    private fun cases(sender: Boolean): List<Int> = if (peer == sender)
        (20..39) + (50..59) + (65..69) else (0..19) + (40..49) + (60..64)
    private fun status(line: String) {
        instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\n$line\n") })
    }

    private fun privateData(s: String) = listOf(run.dropLast(4), password.concatToString(),
        "private32", "http:", "https:", "storage.googleapis.com", "tracks.", "roles.", ".vtt",
        "AVPOS01", "AVPOS03").any { s.contains(it, ignoreCase = true) }

    private fun measure(phase: String, event: Event, min: Int, action: () -> Unit) {
        val dir = context.cacheDir.resolve("resume38-$run-$phase")
        check(dir.mkdir())
        val events = LocalEvents(dir)
        Telemetry.installForTest(events)
        try { action() } finally { Telemetry.stop(); check(events.await()) }
        val rows = dir.resolve("telemetry").listFiles()!!.filter { it.extension == "jsonl" }.flatMap { it.readLines() }
        check(rows.isNotEmpty() && rows.all { !privateData(it) && "\"dropped\":0," in it })
        check(rows.count { "\"event\":\"$event\"" in it && "\"status\":\"OK\"" in it } >= min)
        if (phase == "import") check(rows.count { "\"event\":\"SAVE\"" in it } == 35)
        status("phase=$phase privacy=OK")
    }

    private fun noWrites(action: () -> Unit) {
        instrumentation.waitForIdleSync()
        fun aliases() = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            .aliases().toList().toSet()
        val keys = aliases()
        val before = store.all.toMap()
        val count = AtomicInteger()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> count.incrementAndGet() }
        store.registerOnSharedPreferenceChangeListener(listener)
        try {
            action()
            instrumentation.waitForIdleSync()
            check(before == store.all && count.get() == 0 && keys == aliases())
        } finally { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private fun legacy(n: Int) = n in 40..59
    private fun missing(n: Int) = when (n) {
        60, 65, 68 -> "audio"
        61, 63, 67, 69 -> "description"
        62, 64, 66 -> "captions"
        else -> null
    }
    private fun ad(n: Int) = n < 40 && n % 4 == 1 || missing(n) == "description"
    private fun selected(n: Int) = ResumeOptions(
        if (ad(n) || (n < 40 && n % 4 == 2)) "pl" else "en",
        when {
            missing(n) == "captions" -> "en"
            n < 40 && n % 5 == 0 -> "off"
            n < 40 && n % 4 == 2 -> "en"
            else -> "pl"
        }, ad(n))
    private fun received(n: Int): ResumeOptions = when (missing(n)) {
        "audio" -> selected(n).copy(audio = "pl")
        "description" -> selected(n).copy(described = false)
        "captions" -> selected(n).copy(captions = "off")
        else -> selected(n)
    }
    private fun mask(n: Int) = if (legacy(n)) 0 else ResumeOptions.ALL

    private fun matches(p: Player, want: ResumeOptions): Boolean {
        val tracks = p.currentTracks
        val sound = tracks.sounds().singleOrNull { it.selected } ?: return false
        if (sound.language != want.audio || sound.described != want.described) return false
        val text = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        if (want.captions == "off") return text.none { it.isSelected } && p.currentCues.cues.isEmpty()
        return text.any { group -> (0 until group.length).any {
            group.isTrackSelected(it) && group.getTrackFormat(it).language == want.captions
        } } && p.currentCues.cues.any { it.text.toString() == want.captions?.uppercase() }
    }

    private fun send(n: Int): Long {
        if (legacy(n)) return media.play(n, null)
        val want = selected(n)
        return media.play(n, null, if (ad(n)) "roles" else "tracks", mask(n), listOf("pl", "en"),
            beforePlayback = { a ->
                media.await { a.engine?.isPlaying == true }
                instrumentation.runOnMainSync {
                    a.chooseLanguages(checkNotNull(want.audio), checkNotNull(want.captions))
                    val p = a.engine!!
                    val sound = p.currentTracks.sounds().first {
                        it.language == want.audio && it.described == want.described
                    }
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setOverrideForType(TrackSelectionOverride(sound.group.mediaTrackGroup, sound.index)).build()
                }
                media.await { matches(a.engine!!, want) }
            },
            verifyPlayback = { a -> media.await { matches(a.engine!!, want) } })
    }

    fun testSend() = measure("send", Event.EXPORT, 35) {
        check(!wire.exists())
        wire.outputStream().buffered().use { out ->
            for (n in cases(true)) {
                check(!store.contains(id(n)))
                val observed = send(n)
                val options = if (legacy(n)) ResumeOptions() else selected(n)
                check(grant(n).snapshot() == (observed to options))
                val packet = grant(n, mask(n)).export(password)
                check(packet.size == if (legacy(n)) EncryptedPortable.RESUME_WIRE_SIZE else EncryptedPortable.ACCESSIBLE_WIRE_SIZE)
                check(packet.decodeToString(0, 8) == if (legacy(n)) "AVPOS02\n" else "AVPOS03\n")
                check(!privateData(packet.decodeToString(8)))
                out.write(packet)
            }
        }
        check(wire.length() == 25L * 137 + 10L * 112)
    }

    fun testImport() = measure("import", Event.IMPORT, 35) {
        check(!marker.exists())
        DataInputStream(wire.inputStream().buffered()).use { input ->
            for (n in cases(false)) {
                check(!store.contains(id(n)))
                val bytes = ByteArray(if (legacy(n)) 112 else 137).also { input.readFully(it) }
                val local = grant(n)
                if (n == cases(false).first()) {
                    noWrites {
                        val denied = ResumeTransfer.authorized(context, id(n), false, 7)
                        denied?.checkpoint(1L, selected(n))
                        denied?.preview(password) { error("Denied read") }
                        check(denied == null)
                        val review = local.preview(password) { bytes.inputStream() }
                        review.reject()
                        check(runCatching { review.approve() }.exceptionOrNull() is IllegalStateException)
                        val revoked = grant(n)
                        val pending = revoked.preview(password) { bytes.inputStream() }
                        revoked.revoke()
                        check(runCatching { pending.approve() }.exceptionOrNull() is IllegalStateException)
                    }
                    status("denied=3 writes=0")
                }
                check(local.preview(password) { bytes.inputStream() }.approve())
                val (ms, options) = local.snapshot()
                check(ms in media.target(n)..(media.target(n) + 1000))
                check(options == if (legacy(n)) ResumeOptions() else selected(n))
                check(grant(n, 0).snapshot().second == ResumeOptions())
            }
            check(input.read() == -1)
        }
        marker.writeText(Process.myPid().toString())
        check(wire.delete())
    }

    private fun reopen(n: Int, ms: Long, cancel: Boolean): Long {
        val absent = missing(n)
        val asset = if (absent == "audio" || (ad(n) && absent == null)) "roles" else "tracks"
        val subs = if (absent == "captions") listOf("pl") else listOf("pl", "en")
        return media.play(n, ms, asset, mask(n), subs, beforePlayback = { a ->
            if (absent != null) {
                media.await { a.fallback != null && a.engine!!.playbackState == Player.STATE_READY }
                instrumentation.runOnMainSync {
                    val message = checkNotNull(a.fallback)
                    check(!a.engine!!.playWhenReady && !a.engine!!.isPlaying)
                    check(when (absent) {
                        "description" -> "z audiodeskrypcją" in message
                        "audio" -> "Brak audio EN" in message
                        else -> "Brak napisów EN" in message
                    })
                    if (!cancel) a.acceptFallback()
                }
                if (cancel) throw Cancelled()
            }
        }, verifyPlayback = { a ->
            if (!legacy(n)) media.await { a.fallback == null && matches(a.engine!!, received(n)) }
        })
    }

    private class Cancelled : Exception()

    fun testReopen() = measure("reopen", Event.PLAYBACK, 35) {
        check(marker.readText().toInt() != Process.myPid())
        for (n in cases(false)) {
            val (ms, options) = grant(n).snapshot()
            check(ms in media.target(n)..(media.target(n) + 1000))
            check(options == if (legacy(n)) ResumeOptions() else selected(n))
            if (missing(n) != null) noWrites {
                check(runCatching { reopen(n, ms, true) }.exceptionOrNull() is Cancelled)
            }
            val delta = abs(reopen(n, ms, false) - ms)
            check(delta <= 1000)
            val kind = missing(n) ?: if (legacy(n)) "legacy" else "resume"
            status("case=$n kind=$kind ext=" + media.ext(n) + " deltaMs=$delta foreign=0")
        }
        check(marker.delete())
        status("processChanged=1 cancelled=5 writes=0")
    }

    fun testClean() {
        val edit = store.edit()
        for (n in cases(true) + cases(false)) edit.remove(id(n))
        check(edit.commit() && !marker.exists())
        if (wire.exists()) check(wire.delete())
        check(runFile.delete())
    }
}
