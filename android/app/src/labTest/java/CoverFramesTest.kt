package pl.jankonkol.animevault

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.test.InstrumentationTestCase
import android.view.FrameMetrics
import android.view.Window
import java.util.concurrent.TimeUnit
import pl.jankonkol.animevault.ui.VaultCoverCache

class CoverFramesTest : InstrumentationTestCase() {
    fun testScroll() {
        val ctx = instrumentation.targetContext
        check(ctx.packageName.endsWith(".lab"))
        val dir = ctx.cacheDir.resolve("test-covers")
        check(dir.isDirectory && !dir.listFiles().isNullOrEmpty()) { "Run OfflineCoversTest#testSeed first" }
        instrumentation.runOnMainSync {
            VaultCoverCache.useForLab(ctx, dir)
            check(VaultCoverCache.offline(ctx).value)
        }
        val activity = instrumentation.startActivitySync(
            Intent(ctx, LabCoverFramesActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as LabCoverFramesActivity
        val frames = mutableListOf<Pair<Long, Long>>()
        var dropped = 0
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, lost ->
            dropped += lost
            frames.add(metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP) to
                metrics.getMetric(FrameMetrics.TOTAL_DURATION))
        }
        try {
            instrumentation.runOnMainSync {
                activity.window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
                activity.startBenchmark = true
            }
            check(activity.finished.await(45, TimeUnit.SECONDS)) { "Scroll timeout" }
            activity.failure?.let { throw it }
        } finally {
            instrumentation.runOnMainSync {
                activity.window.removeOnFrameMetricsAvailableListener(listener)
                activity.finish()
            }
        }
        check(activity.intervals.size == 2)
        val samples = activity.intervals.flatMap { interval ->
            frames.filter { (timestamp, duration) -> timestamp in interval && duration > 0 }
                .map { it.second }.also { check(it.isNotEmpty()) { "Missing scroll frames" } }
        }.sorted()
        val p95 = samples[(95 * samples.size - 1) / 100]
        instrumentation.sendStatus(2, Bundle().apply {
            putString("stream", "p95_ns=$p95 samples=${samples.size} dropped_callbacks=$dropped\n")
        })
    }
}
