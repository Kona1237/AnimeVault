package pl.jankonkol.animevault

import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.test.InstrumentationTestCase
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.LibraryFilters
import pl.jankonkol.animevault.data.LibrarySearchEngine
import pl.jankonkol.animevault.data.LibrarySearchResult
import pl.jankonkol.animevault.data.LibraryStatus

class HybridSearchTest : InstrumentationTestCase() {
    private val filters = LibraryFilters(
        selectedStatuses = setOf(LibraryStatus.WATCHING),
        selectedRatings = setOf(9),
    )

    private fun token(group: Int) = "synthetic${10000 + group}end"

    private fun fixture(): List<LibraryEntry> = List(30_000) { row ->
        val group = row / 5
        val slot = row % 5
        val key = token(group)
        val text = when (slot) {
            0 -> "$key extra"
            1 -> "prefix $key"
            else -> key
        }
        val alias = group % 2 == 1
        LibraryEntry(
            row.toString(),
            if (alias) "label$row" else text,
            alternateTitles = if (alias) listOf(text) else emptyList(),
            status = if (slot == 2) LibraryStatus.DROPPED else LibraryStatus.WATCHING,
            score = if (slot == 3) 5 else 9,
            lastModified = (5 - slot).toDouble(),
        )
    }

    private fun verify(result: LibrarySearchResult, group: Int, exact: Boolean) {
        val first = group * 5
        val entries = result.entries
        assertEquals(3, entries.size)
        assertEquals(setOf("$first", "${first + 1}", "${first + 4}"), entries.map { it.id }.toSet())
        assertTrue(entries.all { it.status == LibraryStatus.WATCHING && it.score == 9 })
        if (exact) assertEquals("${first + 4}", entries.first().id)
    }

    private fun p95(samples: LongArray): Double {
        samples.sort()
        return samples[(samples.size * 95 + 99) / 100 - 1] / 1_000_000.0
    }

    fun testHybrid() {
        assertTrue(instrumentation.targetContext.packageName.endsWith(".lab"))
        assertEquals(37, Build.VERSION.SDK_INT)
        LibrarySearchEngine(listOf(
            LibraryEntry("fragment","undersea", lastModified=3.0),
            LibraryEntry("token","sea breeze", lastModified=1.0),
        )).use { small ->
            assertEquals("fragment",small.search("sea").entries.first().id)
            assertEquals("token",small.hybrid("sea").entries.first().id)
            assertTrue(small.ftsReady)
        }
        val baseline = LongArray(1_000)
        val hybrid = LongArray(baseline.size)
        val engine = LibrarySearchEngine(fixture())
        try {
            assertTrue(engine.ftsReady)
            val fragment = token(5999).drop(3).dropLast(2)
            verify(engine.search(fragment, filters), 5999, false)
            verify(engine.hybrid(fragment, filters), 5999, false)

            fun runPair(group: Int, sample: Int) {
                val query = token(group)
                // Reverse every two pairs so both fields see both execution orders.
                repeat(2) { turn ->
                    val useHybrid = turn == (group / 2) % 2
                    val start = SystemClock.elapsedRealtimeNanos()
                    val result = if (useHybrid) engine.hybrid(query, filters) else engine.search(query, filters)
                    val elapsed = SystemClock.elapsedRealtimeNanos() - start
                    if (sample >= 0) {
                        val times = if (useHybrid) hybrid else baseline
                        times[sample] = elapsed
                    }
                    verify(result, group, useHybrid)
                }
            }

            repeat(40) { runPair(5000 + it, -1) }
            // Coprime stride covers distinct groups while alternating title and alias.
            repeat(baseline.size) { runPair(it * 137 % 5000, it) }
            assertTrue(engine.ftsReady)
        } finally {
            engine.close()
        }

        val baselineMs = p95(baseline)
        val hybridMs = p95(hybrid)
        assertTrue("hybrid p95 = $hybridMs ms", hybridMs < 200.0)
        instrumentation.sendStatus(0, Bundle().apply {
            putString(
                "stream",
                "hybrid=PASS records=30000 queries=1000 title=500 alternateTitles=500 warmup=40 " +
                    "baselineP95Ms=$baselineMs hybridP95Ms=$hybridMs exactTop1=1000/1000 " +
                    "baselineComplete=1000 hybridComplete=1000 outsideFilters=0 fragment=PASS ftsReady=true\n",
            )
        })
    }
}
