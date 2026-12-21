package pl.jankonkol.animevault

import android.test.InstrumentationTestCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.LibrarySearchEngine
import pl.jankonkol.animevault.data.MatchReason
import pl.jankonkol.animevault.data.TitleFts

class ColdFtsRecoveryTest : InstrumentationTestCase() {
    fun testInterruptedBuildDoesNotPoisonNextLookup() = withLabEvents(instrumentation.targetContext, Event.SEARCH) { exercise() }

    private fun exercise() {
        check(instrumentation.targetContext.packageName.endsWith(".lab"))
        val job = Job()
        val rows = List(512) { i ->
            LibraryEntry("fixture-$i", if (i == 511) "Łódź 森" else "River $i")
        }
        // Cancel during the first SQLite transaction, after at least 129 inserts.
        var interrupt = true
        val source = object : AbstractList<LibraryEntry>() {
            override val size get() = rows.size
            override fun get(index: Int): LibraryEntry {
                if (interrupt && index == 129) {
                    interrupt = false
                    job.cancel()
                }
                return rows[index]
            }
        }
        val index = TitleFts(source)
        LibrarySearchEngine(rows, index).use { engine ->
            try {
                index.ready(job)
                fail("Cancelled index did not abort")
            } catch (_: CancellationException) {
                check(!interrupt)
            }
            check(engine.ftsReady)
            val result = engine.hybrid("lodz 森")
            assertEquals(rows.last(), result.entries.single())
            assertEquals(MatchReason.EXACT, result.reasons[rows.last().id])
            assertEquals(511, engine.hybrid("river").entries.size)
        }
    }
}
