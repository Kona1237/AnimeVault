package pl.jankonkol.animevault

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.SystemClock
import android.test.InstrumentationTestCase
import androidx.media3.common.Player

@androidx.media3.common.util.UnstableApi
class PlayerFlowTest : InstrumentationTestCase() {
    private fun start(name: String): LabPlayerActivity {
        val context = instrumentation.targetContext
        check(context.packageName.endsWith(".lab"))
        return instrumentation.startActivitySync(Intent(context, LabPlayerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("source", "https://storage.googleapis.com/$name?fresh=${java.util.UUID.randomUUID()}")) as LabPlayerActivity
    }

    private fun awaitState(label: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 12000
        while (SystemClock.elapsedRealtime() < end) {
            var ready = false
            instrumentation.runOnMainSync { ready = condition() }
            if (ready) return
            SystemClock.sleep(50)
        }
        fail(label)
    }

    private fun close(activity: LabPlayerActivity) {
        instrumentation.runOnMainSync { activity.finish() }
        instrumentation.waitForIdleSync()
    }

    fun testTwentyStarts() {
        for (extension in listOf("mp4", "m3u8")) for (i in 0..9) {
            val activity = start("$i.$extension")
            try {
                awaitState("start $i $extension") {
                    val p = activity.engine
                    p != null && p.isPlaying && p.currentPosition > 100 && (p.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
                }
            } finally { close(activity) }
        }
    }

    fun testBlockedSegment() {
        val activity = start("blocked.m3u8")
        try {
            awaitState("error") { activity.engine?.playerError != null }
            assertEquals(0, activity.unexpected)
            instrumentation.runOnMainSync { assertTrue(generateSequence<Throwable>(activity.engine!!.playerError!!) { it.cause }.any { it.message == "Blocked media origin" }) }
        } finally { close(activity) }
    }

    fun testRotatePausedAndResume() {
        var activity = start("2.mp4")
        try {
            awaitState("playing") { (activity.engine?.currentPosition ?: 0) > 500 }
            val monitor = instrumentation.addMonitor(LabPlayerActivity::class.java.name, null, false)
            instrumentation.runOnMainSync {
                activity.engine!!.pause()
                activity.engine!!.seekTo(2200)
            }
            awaitState("seek") { activity.engine?.playbackState == Player.STATE_READY && activity.engine!!.currentPosition in 2100..2300 }
            instrumentation.runOnMainSync {
                activity.requestedOrientation = if (activity.resources.configuration.orientation == 1)
                    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            val next = instrumentation.waitForMonitorWithTimeout(monitor, 8000)
            instrumentation.removeMonitor(monitor)
            assertNotNull(next)
            assertNotSame(activity, next)
            activity = next as LabPlayerActivity
            awaitState("restored") {
                val p = activity.engine
                p != null && p.playbackState == Player.STATE_READY && !p.playWhenReady && p.currentPosition in 2100..2300
            }
            instrumentation.runOnMainSync { activity.engine!!.play() }
            awaitState("resumed") { (activity.engine?.currentPosition ?: 0) > 2500 }
        } finally { close(activity) }
    }
}
