package pl.jankonkol.animevault

import android.content.Intent
import android.test.InstrumentationTestCase
import android.util.Log
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import pl.jankonkol.animevault.ui.AnimeVaultTheme
import pl.jankonkol.animevault.ui.CalendarScreen

@Suppress("DEPRECATION")
@OptIn(ExperimentalComposeUiApi::class)
class CalendarSundaySmokeTest : InstrumentationTestCase() {
    fun testEmptySundayStartsAtToday() {
        val intent = Intent(instrumentation.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        try {
            val laidOut = CountDownLatch(1)
            lateinit var root: RootForTest
            instrumentation.runOnMainSync {
                activity.setContent {
                    val view = LocalView.current
                    AnimeVaultTheme {
                        Box(Modifier.fillMaxSize().onGloballyPositioned {
                            root = view as RootForTest
                            laidOut.countDown()
                        }) {
                            CalendarScreen(emptyMap(), LocalDate.of(2026, 3, 29)) {}
                        }
                    }
                }
            }
            assertTrue("Calendar layout timed out", laidOut.await(10, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            val visible = mutableListOf<Pair<Float, String>>()
            instrumentation.runOnMainSync {
                fun collect(node: SemanticsNode) {
                    val bounds = node.boundsInRoot
                    if (!bounds.isEmpty) {
                        node.config.getOrNull(SemanticsProperties.Text)?.forEach {
                            visible.add(bounds.top to it.text)
                        }
                    }
                    node.children.forEach(::collect)
                }
                collect(root.semanticsOwner.unmergedRootSemanticsNode)
            }
            val rows = visible.sortedBy { it.first }
            assertEquals("Dzisiaj · Niedziela, 29 marca", rows.firstOrNull()?.second)
            assertEquals("Brak zaplanowanych emisji", rows.getOrNull(1)?.second)
            assertFalse("Previous Saturday visible", rows.any { it.second == "Sobota, 28 marca" })
            Log.i("AVCalendarSunday", "PASS first=Dzisiaj topPx=${rows.first().first} previousSaturday=false")
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
