package pl.jankonkol.animevault

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.test.InstrumentationTestCase
import androidx.media3.common.C
import androidx.media3.common.Player
import kotlin.math.abs
import kotlin.random.Random

@androidx.media3.common.util.UnstableApi
class CaptionSeekTest : InstrumentationTestCase() {
    private val root = "https://storage.googleapis.com/"

    private fun await(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            var matched = false
            instrumentation.runOnMainSync { matched = condition() }
            if (matched) return
            SystemClock.sleep(40)
        }
        fail(label)
    }

    private fun Player.polishSelected() = currentTracks.groups.any { group ->
        group.type == C.TRACK_TYPE_TEXT && (0 until group.length).any {
            group.isTrackSelected(it) && group.getTrackFormat(it).language == "pl"
        }
    }

    fun testPausedCaptionSeeks() {
        val ctx = instrumentation.targetContext
        check(ctx.packageName.endsWith(".lab"))
        val order = (0..29).shuffled(Random(20261221))
        val targets = order + order.dropLast(1).takeLast(20).reversed()
        var passed = 0
        for (ext in listOf("mp4", "m3u8")) {
            val activity = instrumentation.startActivitySync(Intent(ctx, LabPlayerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("source", root + "roles." + ext)
                .putExtra("vtt-pl", root + "seek.vtt")
            ) as LabPlayerActivity
            try {
                await("$ext startup") { activity.engine?.isPlaying == true }
                instrumentation.runOnMainSync {
                    activity.engine!!.pause()
                    activity.chooseLanguages("", "pl")
                }
                await("$ext paused with Polish subtitles") {
                    val p = activity.engine ?: return@await false
                    !p.playWhenReady && p.playbackState == Player.STATE_READY && p.polishSelected()
                }
                for ((index, cue) in targets.withIndex()) {
                    val position = cue * 1000L + 500L
                    val expected = "C" + cue.toString().padStart(2, '0')
                    instrumentation.runOnMainSync {
                        val p = activity.engine!!
                        check(!p.playWhenReady)
                        p.seekTo(position)
                    }
                    await("$ext seek ${index + 1}/50 expected $expected at ${position}ms passed=$passed/100") {
                        val p = activity.engine ?: return@await false
                        !p.playWhenReady && p.playbackState == Player.STATE_READY &&
                            abs(p.currentPosition - position) <= 100L && p.polishSelected() &&
                            p.currentCues.cues.singleOrNull()?.text?.toString() == expected
                    }
                    assertEquals(0, activity.unexpected)
                    passed++
                }
            } finally {
                instrumentation.runOnMainSync { activity.finish() }
                instrumentation.waitForIdleSync()
                assertEquals(0, activity.unexpected)
            }
            instrumentation.sendStatus(2, Bundle().apply {
                putString("stream", "caption-seek $ext 50/50 total=$passed/100 foreign=0\n")
            })
        }
        assertEquals(100, passed)
    }
}
