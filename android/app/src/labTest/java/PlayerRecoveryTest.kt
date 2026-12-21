package pl.jankonkol.animevault

import android.content.Intent
import android.os.SystemClock
import android.test.InstrumentationTestCase
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.ParserException
import java.net.UnknownHostException
import kotlin.math.abs

@androidx.media3.common.util.UnstableApi
class PlayerRecoveryTest : InstrumentationTestCase() {
    private fun scenario(name: String, test: (LabPlayerActivity) -> Unit) {
        val context = instrumentation.targetContext
        check(context.packageName.endsWith(".lab"))
        val activity = instrumentation.startActivitySync(Intent(context, LabPlayerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("source", "https://storage.googleapis.com/$name?fresh=${java.util.UUID.randomUUID()}")) as LabPlayerActivity
        try {
            test(activity)
            assertEquals("$name foreign opens", 0, activity.unexpected)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    private fun await(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12000
        while (SystemClock.elapsedRealtime() < deadline) {
            var done = false
            instrumentation.runOnMainSync { done = condition() }
            if (done) return
            SystemClock.sleep(40)
        }
        fail(label)
    }

    private fun PlaybackException.causes() = generateSequence<Throwable>(this) { it.cause }

    private fun interruptPlayback(name: String, permanent: Boolean = false) = scenario(name) { activity ->
        await("$name initial playback") {
            val p = activity.engine
            p != null && p.isPlaying && p.currentPosition >= 2400 &&
                (p.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
        }
        var saved = 0L
        var resumed: Long? = null
        var opensBefore = 0
        val errors = mutableListOf<PlaybackException>()
        instrumentation.runOnMainSync {
            val engine = activity.engine!!
            saved = engine.currentPosition
            engine.stop()
            engine.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    errors.add(error)
                    if (!permanent) activity.offline = false
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying && errors.isNotEmpty() && resumed == null) {
                        resumed = engine.currentPosition
                    }
                }
            })
            opensBefore = activity.opens
            activity.offline = true
            engine.prepare()
        }
        assertTrue("$name interruption at $saved ms", saved in 2400L..3000L)
        if (permanent) {
            await("$name three failures") { errors.size >= 3 }
            SystemClock.sleep(1800)
            instrumentation.runOnMainSync {
                assertEquals(3, errors.size)
                assertEquals(3, activity.opens - opensBefore)
                assertEquals(3, activity.offlineOpens)
                assertNull(resumed)
                assertNotNull(activity.engine!!.playerError)
            }
        } else {
            await("$name automatic playback and frames after failure") {
                val p = activity.engine!!
                val first = resumed
                first != null && p.isPlaying && p.playerError == null &&
                    p.currentPosition >= first + 200 &&
                    (p.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
            }
            instrumentation.runOnMainSync {
                assertEquals("$name errors", 1, errors.size)
                assertEquals("$name offline opens", 1, activity.offlineOpens)
                assertTrue("$name saved=$saved resumed=$resumed", abs(resumed!! - saved) <= 2000)
            }
        }
        instrumentation.runOnMainSync {
            assertTrue("$name expected network failures", errors.all { error ->
                error.causes().any { it is UnknownHostException }
            })
        }
    }

    fun testTenMp4Recoveries() {
        for (i in 0..9) interruptPlayback("$i.mp4")
    }

    fun testTenHlsRecoveries() {
        for (i in 0..9) interruptPlayback("$i.m3u8")
    }

    fun testPersistentOutage() {
        interruptPlayback("0.mp4", permanent = true)
    }

    private fun terminalFailure(name: String, expected: (Throwable) -> Boolean) = scenario(name) { activity ->
        var first: PlaybackException? = null
        await("$name error") {
            first = activity.engine?.playerError
            first != null
        }
        assertTrue("$name error cause", first!!.causes().any(expected))
        // Observe beyond both production delays (300 + 800 ms).
        SystemClock.sleep(1800)
        instrumentation.runOnMainSync {
            assertSame("$name repeated failure", first, activity.engine!!.playerError)
            assertEquals("$name manifest opens", 1, activity.opens)
            assertFalse(activity.engine!!.isPlaying)
        }
    }

    fun testBrokenManifest() {
        terminalFailure("broken.m3u8") { it is ParserException }
    }

    fun testBlockedSegment() {
        terminalFailure("blocked.m3u8") { it.message == "Blocked media origin" }
    }
}
