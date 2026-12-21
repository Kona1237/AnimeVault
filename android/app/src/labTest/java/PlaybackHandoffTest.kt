package pl.jankonkol.animevault

import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.test.InstrumentationTestCase
import androidx.media3.common.C
import androidx.media3.common.Player
import java.io.File
import java.util.UUID
import kotlin.math.abs

@androidx.media3.common.util.UnstableApi
class PlaybackHandoffTest : InstrumentationTestCase() {
    private val context by lazy {
        instrumentation.targetContext.also { check(it.packageName == "pl.jankonkol.animevault.lab") }
    }
    private val marker by lazy { context.filesDir.resolve("handoff-seed") }
    private val root = "https://storage.googleapis.com/"

    private fun await(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12000
        while (SystemClock.elapsedRealtime() < deadline) {
            var ready = false
            instrumentation.runOnMainSync { ready = condition() }
            if (ready) return
            SystemClock.sleep(25)
        }
        fail(label)
    }

    private fun Player.selected(type: Int, code: String) = currentTracks.groups.any { group ->
        group.type == type && (0 until group.length).any {
            group.isTrackSelected(it) && group.getTrackFormat(it).language == code
        }
    }

    private fun Player.matches(audio: String, text: String): Boolean {
        if (!selected(C.TRACK_TYPE_AUDIO, audio)) return false
        if (text == "off") return !currentTracks.isTypeSelected(C.TRACK_TYPE_TEXT) && currentCues.cues.isEmpty()
        return selected(C.TRACK_TYPE_TEXT, text) && currentCues.cues.any { it.text.toString() == text.uppercase() }
    }

    private fun scenario(run: String, index: Int, expected: Long?): Long {
        val ext = if (index % 2 == 0) "mp4" else "m3u8"
        val audio = if (index % 4 < 2) "en" else "pl"
        val text = when (index % 6) {
            0, 1 -> "pl"
            2, 3 -> "en"
            else -> "off"
        }
        val suffix = "?private-handoff=$run-$index"
        val activity = instrumentation.startActivitySync(Intent(context, LabPlayerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("source", root + "tracks.$ext" + suffix)
            .putExtra("vtt-pl", root + "pl.vtt" + suffix)
            .putExtra("vtt-en", root + "en.vtt" + suffix)) as LabPlayerActivity
        var observed = -1L
        try {
            if (expected == null) {
                val target = 2000L + (index * 7 % 20) * 200L
                await("initial $index") { activity.engine?.isPlaying == true }
                instrumentation.runOnMainSync {
                    val p = activity.engine!!
                    activity.chooseLanguages(audio, text)
                    p.seekTo(target)
                }
                await("seed $index") {
                    val p = activity.engine!!
                    p.isPlaying && p.currentPosition >= target + 100 && p.matches(audio, text)
                }
                instrumentation.runOnMainSync {
                    val p = activity.engine!!
                    p.pause()
                    observed = p.currentPosition
                }
                check(observed in target..(target + 1000))
            } else {
                // Capture first ready position before waiting for cues. Never seek or select on reopen.
                await("first ready $index") {
                    val p = activity.engine!!
                    if (p.playbackState != Player.STATE_READY) false else {
                        observed = p.currentPosition
                        true
                    }
                }
                val delta = abs(expected - observed)
                check(delta <= 1000L) { "case=$index deltaMs=$delta" }
                await("restored playback $index") {
                    val p = activity.engine!!
                    p.isPlaying && p.currentPosition >= observed + 100 && p.matches(audio, text) &&
                        (p.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
                }
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            await("release $index") { activity.engine == null }
            check(activity.unexpected == 0 && activity.opens > 0)
        }
        if (expected != null) {
            instrumentation.sendStatus(2, Bundle().apply {
                putString("stream", "\nhandoff=${index + 1} ext=$ext deltaMs=${abs(expected - observed)} tracks=OK foreign=0\n")
            })
        }
        return observed
    }

    private fun measured(run: String, phase: String, block: () -> Unit) {
        val dir = File(context.cacheDir, "handoff-$run-$phase")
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
        check(rows.count { "\"event\":\"PLAYBACK\"" in it && "\"status\":\"OK\"" in it } >= 20)
        val forbidden = listOf(run, "private-handoff", "https:", "storage.googleapis.com", "tracks.", ".vtt")
        check(rows.none { row -> forbidden.any { it in row } })
        val prefs = context.getSharedPreferences("media-languages", 0).all
        check(prefs.none { (key, value) -> forbidden.any { it in key || it in value.toString() } })
    }

    fun testSeed() {
        val run = UUID.randomUUID().toString()
        val observed = mutableListOf<Long>()
        measured(run, "seed") {
            repeat(20) { observed.add(scenario(run, it, null)) }
        }
        marker.writeText(listOf(run, Process.myPid().toString(), observed.joinToString(",")).joinToString("\n"))
    }

    fun testReopen() {
        val (run, pid, positions) = marker.readLines()
        check(UUID.fromString(run).toString() == run && pid.toInt() != Process.myPid())
        val expected = positions.split(",").map { it.toLong() }
        check(expected.size == 20 && expected.all { it in 2000L..6800L })
        check(marker.delete())
        measured(run, "reopen") {
            expected.forEachIndexed { index, saved -> scenario(run, index, saved) }
        }
        instrumentation.sendStatus(2, Bundle().apply {
            putString("stream", "\nprocessChanged=1 privacy=OK resumed=20\n")
        })
    }
}
