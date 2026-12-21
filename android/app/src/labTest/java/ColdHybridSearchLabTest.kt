package pl.jankonkol.animevault

import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.test.InstrumentationTestCase
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import pl.jankonkol.animevault.data.*

class ColdHybridSearchLabTest : InstrumentationTestCase() {
    private val filters = LibraryFilters(setOf(LibraryStatus.WATCHING), setOf(9))

    private fun phrase(group: Int) = when (group % 3) {
        0 -> "Łódź na rzece"
        1 -> "Boat on river"
        else -> "川の小舟"
    } + " " + (1000 + group)

    // Interleave groups. Exact title / English title / alias is deliberately
    // last in chronological order. Newer interior fragments must rank lower.
    private fun fixture(batch: Int) = List(30_000) { row ->
        val group = row % 300
        val slot = row / 300
        val text = phrase(group)
        val name = when (slot) {
            0 -> text
            in 1..69 -> "$text $slot"
            else -> "z$text $slot"
        }
        LibraryEntry(
            id = "$batch-$group-$slot",
            title = if (group % 3 == 0) name else "Unit $slot",
            englishTitle = if (group % 3 == 1) name else null,
            alternateTitles = if (group % 3 == 2) listOf(name) else emptyList(),
            status = if (slot % 3 == 1) LibraryStatus.DROPPED else LibraryStatus.WATCHING,
            score = if (slot % 2 == 0) 9 else 7,
            lastModified = row.toDouble(),
        )
    }

    private fun checkFilters(result: LibrarySearchResult) {
        check(result.entries.isNotEmpty())
        check(result.entries.all { it.score == 9 && it.status == LibraryStatus.WATCHING })
    }

    private fun checkTop(result: LibrarySearchResult, batch: Int, group: Int) {
        check(!result.provisional)
        checkFilters(result)
        check(result.entries.all { it.id.startsWith("$batch-$group-") })
        // Independent oracle from fixture slots, without the production search or FTS.
        val expected = listOf(0) + (69 downTo 1).filter { it % 2 == 0 && it % 3 != 1 }.take(9)
        check(result.entries.take(10).map { it.id } == expected.map { "$batch-$group-$it" }) { "top10 $group" }
        check(result.reasons["$batch-$group-0"] == MatchReason.EXACT)
        check(result.reasons["$batch-$group-68"] == MatchReason.PREFIX)
        check(result.reasons["$batch-$group-98"] == MatchReason.FRAGMENT)
    }

    // Force an earlier generation to return after the current hybrid result.
    private suspend fun SearchProbe.replaceBlocked(next: SearchInput): SearchFrame {
        val entered = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val gate = CountDownLatch(1)
        val oldRow = LibraryEntry("old", next.lookup.query, status = LibraryStatus.WATCHING, score = 9)
        return LibrarySearchEngine(listOf(oldRow)).use { old ->
            val blocked = lazy {
                entered.complete(Unit)
                check(gate.await(15, TimeUnit.SECONDS))
                released.complete(Unit)
                old
            }
            try {
                change(next.copy(lookup = next.lookup.copy(engine = blocked)))
                entered.await()
                change(next)
                val frame = result()
                gate.countDown()
                released.await()
                frame
            } finally {
                gate.countDown()
            }
        }
    }

    private suspend fun opening(batch: Int, run: String): Long {
        val rows = fixture(batch)
        val firstGroup = batch * 10
        val firstChar = phrase(firstGroup).take(1)
        val start = SystemClock.elapsedRealtimeNanos()
        return LibrarySearchSnapshot(rows).use { snapshot ->
            fun input(query: String) = SearchInput(
                LibraryLookup(snapshot, query, TitleLanguage.ENGLISH, true), filters,
            )
            check(!snapshot.isInitialized())
            var firstNs = 0L
            val finals = LongArray(10)
            observeSearch(input(firstChar)) {
                val first = result()
                firstNs = first.at - start
                val preview = checkNotNull(first.result)
                check(preview.provisional && preview.entries.size <= 24)
                checkFilters(preview)
                check(preview.entries.all { it.id.split("-")[1].toInt() % 3 == firstGroup % 3 })
                // Let the debounced first-letter request enter construction. Replace
                // it while cold. Neither its text nor its FTS order may leak through.
                delay(150)
                repeat(10) { offset ->
                    val group = firstGroup + offset
                    val text = phrase(group)
                    val final = input(text)
                    if (offset > 0) {
                        change(input(text.dropLast(2)))
                        change(input(text.dropLast(1)))
                    }
                    val edited = SystemClock.elapsedRealtimeNanos()
                    var frame = when (offset % 4) {
                        1 -> {
                            change(final.copy(filters = LibraryFilters()))
                            change(final)
                            result()
                        }
                        2 -> {
                            change(final.copy(lookup = final.lookup.copy(hybrid = false)))
                            change(final)
                            result()
                        }
                        3 -> replaceBlocked(final)
                        else -> {
                            change(final)
                            result()
                        }
                    }
                    val partial = checkNotNull(frame.result)
                    if (partial.provisional) {
                        check(offset == 0)
                        checkFilters(partial)
                        check(partial.entries.all { it.id.startsWith("$batch-$group-") })
                        frame = result()
                    }
                    finals[offset] = frame.at - edited
                    checkTop(checkNotNull(frame.result), batch, group)
                    check(!snapshot.cold(true))
                }
            }
            publish("coldSample run=$run batch=$batch firstNs=$firstNs finalNs=" + finals.joinToString(","))
            firstNs
        }
    }

    private fun publish(line: String) {
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "$line\n") })
    }

    fun testColdHybrid() = runBlocking {
        check(Build.VERSION.SDK_INT == 37)
        check(instrumentation.targetContext.packageName == "pl.jankonkol.animevault.lab")
        val run = UUID.randomUUID().toString()
        val samples = LongArray(30)
        withTimeout(1_200_000L) {
            for (batch in samples.indices) samples[batch] = opening(batch, run)
        }
        val p95 = samples.sortedArray()[28]
        check(p95 <= 500_000_000L) { "p95Ns=$p95" }
        publish("coldHybrid=PASS run=$run api=37 records=30000 starts=30 pl=100 en=100 ja=100 " +
            "mode=fts stale=0 top10=300/300 p95Ns=$p95")
    }
}
