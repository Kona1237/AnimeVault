package pl.jankonkol.animevault

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.SystemClock
import android.test.InstrumentationTestCase
import androidx.media3.common.*
import kotlin.math.abs

@androidx.media3.common.util.UnstableApi
class PlayerTracksTest : InstrumentationTestCase() {
    private val root = "https://storage.googleapis.com/"
    private fun start(ext: String, foreign: Boolean = false): LabPlayerActivity {
        val ctx = instrumentation.targetContext
        check(ctx.packageName.endsWith(".lab"))
        return instrumentation.startActivitySync(Intent(ctx, LabPlayerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("source", root + "tracks." + ext)
            .putExtra("vtt-pl", if (foreign) "https://test-streams.mux.dev/pl.vtt" else root + "pl.vtt")
            .putExtra("vtt-en", if (foreign) "https://foreign.invalid/en.vtt" else root + "en.vtt")
        ) as LabPlayerActivity
    }
    private fun await(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10000
        while (SystemClock.elapsedRealtime() < deadline) {
            var ok = false
            instrumentation.runOnMainSync { ok = condition() }
            if (ok) return
            SystemClock.sleep(40)
        }
        fail(label)
    }
    private fun close(activity: LabPlayerActivity) {
        instrumentation.runOnMainSync { activity.finish() }
        instrumentation.waitForIdleSync()
        assertEquals(0, activity.unexpected)
    }
    private fun Player.selected(type: Int, code: String) = currentTracks.groups.any { group ->
        group.type == type && (0 until group.length).any {
            group.isTrackSelected(it) && group.getTrackFormat(it).language == code
        }
    }

    fun testBlockedCaptions() {
        for (ext in listOf("mp4","m3u8")) {
            val a = start(ext,true)
            try {
                await("clean video $ext") { a.engine?.isPlaying == true }
                instrumentation.runOnMainSync {
                    check(a.engine!!.currentMediaItem!!.localConfiguration!!.subtitleConfigurations.isEmpty())
                }
            } finally { close(a) }
        }
    }

    fun testTwentyRotations() {
        var worst = 0L
        repeat(20) { i ->
            val ext = if (i%2 == 0) "mp4" else "m3u8"
            val sound = if (i%4 < 2) "en" else "pl"
            val sub = if (sound == "en") "pl" else "en"
            val position = 3100L + i * 70
            var a = start(ext)
            try {
                await("initial $i") { a.engine?.isPlaying == true }
                instrumentation.runOnMainSync {
                    val p = a.engine!!
                    check(p.currentTracks.languages(C.TRACK_TYPE_AUDIO).containsAll(listOf("pl","en")))
                    check(p.currentTracks.languages(C.TRACK_TYPE_TEXT).containsAll(listOf("pl","en")))
                    a.chooseLanguages(sound,sub)
                    p.seekTo(position)
                }
                var reported = false
                fun matching(): Boolean {
                    val p = a.engine ?: return false
                    if (i==0 && !reported && p.isPlaying && p.currentPosition > position+400) {
                        reported=true
                        instrumentation.sendStatus(2,android.os.Bundle().apply {
                            putString("stream","audioMatch=${p.selected(C.TRACK_TYPE_AUDIO,sound)} textMatch=${p.selected(C.TRACK_TYPE_TEXT,sub)} cues=${p.currentCues.cues.size}\n")
                        })
                    }
                    return p.playbackState == Player.STATE_READY && p.selected(C.TRACK_TYPE_AUDIO,sound) &&
                        p.selected(C.TRACK_TYPE_TEXT,sub) && p.currentCues.cues.any { it.text.toString() == sub.uppercase() }
                }
                await("languages before $i") { matching() && a.engine!!.currentPosition >= position }
                var saved = 0L
                val monitor = instrumentation.addMonitor(LabPlayerActivity::class.java.name,null,false)
                instrumentation.runOnMainSync {
                    a.engine!!.pause()
                    saved = a.engine!!.currentPosition
                    a.requestedOrientation = if (a.resources.configuration.orientation == 1)
                        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
                val next = instrumentation.waitForMonitorWithTimeout(monitor,8000)
                instrumentation.removeMonitor(monitor)
                assertEquals(0,a.unexpected)
                assertNotSame(a,next)
                a = next as LabPlayerActivity
                await("restored $i") { a.engine?.playbackState == Player.STATE_READY }
                instrumentation.runOnMainSync {
                    val p = a.engine!!
                    check(!p.playWhenReady)
                    worst = maxOf(worst,abs(saved-p.currentPosition))
                    check(worst <= 2000)
                    p.play()
                }
                await("resume $i") { matching() && a.engine!!.isPlaying && a.engine!!.currentPosition > saved + 80 }
                instrumentation.runOnMainSync { a.chooseLanguages(sound,"off") }
                await("off $i") { !a.engine!!.currentTracks.isTypeSelected(C.TRACK_TYPE_TEXT) }
            } finally { close(a) }
            instrumentation.sendStatus(2,android.os.Bundle().apply {
                putString("stream","rotation=${i+1} ext=$ext maxDeltaMs=$worst foreign=0\n")
            })
        }
    }
}
