package pl.jankonkol.animevault

import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.test.InstrumentationTestCase
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.AndroidUiDispatcher
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.LIBRARY_DEBOUNCE_MS
import pl.jankonkol.animevault.ui.currentSearchResult

class SearchTypingLabTest : InstrumentationTestCase() {
    private val filters = LibraryFilters(
        selectedStatuses = setOf(LibraryStatus.WATCHING), selectedRatings = setOf(9),
    )

    private fun query(group: Int): String {
        val phrase = when (group % 3) {
            0 -> "Łódź na rzece"
            1 -> "River boat"
            else -> "川の小舟"
        }
        return "$phrase ${1000 + group}"
    }

    private fun fixture(): List<LibraryEntry> = List(30_000) { row ->
        val group = row / 100
        val slot = row % 100
        val text = query(group)
        LibraryEntry(
            id = "$row",
            title = if (group % 3 == 0) "$text część $slot" else "Series $slot",
            englishTitle = if (group % 3 == 1) "$text part $slot" else null,
            alternateTitles = if (group % 3 == 2) listOf("$text 第$slot") else emptyList(),
            status = if (slot % 3 == 1) LibraryStatus.DROPPED else LibraryStatus.WATCHING,
            score = if (slot % 2 == 0) 9 else 7,
            lastModified = slot.toDouble(),
        )
    }

    private suspend fun delayedGeneration(first: LibrarySearchEngine, replacement: SearchInput) {
        val entered = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val gate = CountDownLatch(1)
        val blocked = lazy {
            entered.complete(Unit)
            check(gate.await(10, TimeUnit.SECONDS))
            released.complete(Unit)
            first
        }
        try {
            observeSearch(replacement.copy(lookup = replacement.lookup.copy(engine = blocked))) {
                entered.await()
                change(replacement)
                check(result().result!!.entries.first().id == "0")
                gate.countDown()
                released.await()
            }
        } finally {
            gate.countDown()
        }
    }

    private fun publish(line: String) {
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "$line\n") })
    }

    fun testTyping() = runBlocking {
        check(Build.VERSION.SDK_INT == 37)
        check(instrumentation.targetContext.packageName == "pl.jankonkol.animevault.lab")
        val run = UUID.randomUUID().toString()
        val rows = fixture()
        // Promote a matching row in every group, changing every reference top ten.
        val revised = rows.mapIndexed { i, row -> if (i % 100 == 0) row.copy(lastModified = 101.0) else row }
        val samples = LongArray(300)
        LibrarySearchEngine(rows).use { first ->
            LibrarySearchEngine(revised).use { second ->
                val indexes = listOf(lazyOf(first), lazyOf(second))
                fun input(group: Int, generation: Int) = SearchInput(
                    LibraryLookup(indexes[generation], query(group), TitleLanguage.ENGLISH, false), filters,
                )
                val expected = List(samples.size) { group ->
                    val text = query(group)
                    val orders = indexes.map { index ->
                        val hits = index.value.search(text, filters).entries
                        check(hits.size > 10 && hits.all { it.score == 9 && it.status == LibraryStatus.WATCHING })
                        hits.take(10).map { it.id }.also { check(it.distinct().size == 10) }
                    }
                    check(orders[0] != orders[1])
                    orders
                }
                withTimeout(180_000L) {
                    delayedGeneration(first, input(0, 1))
                    observeSearch(input(0, 0)) {
                        result()
                        repeat(12) { i ->
                            change(input(i + 1, i % 2))
                            result()
                        }
                        repeat(samples.size) { n ->
                            val group = n * 137 % samples.size
                            val generation = n % 2
                            val final = input(group, generation)
                            val text = final.lookup.query
                            val before = when ((n + n / 3) % 3) {
                                0 -> final
                                1 -> final.copy(filters = LibraryFilters())
                                else -> input(group, 1 - generation)
                            }
                            for (cut in 2 downTo 1) {
                                change(before.copy(lookup = before.lookup.copy(query = text.dropLast(cut))))
                            }
                            // The clock starts before the last edit, even if a filter or
                            // generation invalidates that edit on the following frame.
                            val start = change(before)
                            if (before != final) change(final)
                            val frame = result()
                            val hits = frame.result!!.entries
                            check(hits.take(10).map { it.id } == expected[group][generation]) { "top ten $n" }
                            check(hits.all { it.score == 9 && it.status == LibraryStatus.WATCHING })
                            samples[n] = frame.at - start
                            check(samples[n] >= LIBRARY_DEBOUNCE_MS * 1_000_000L)
                        }
                    }
                }
            }
        }
        val p95 = samples.sortedArray()[284]
        samples.toList().chunked(25).forEachIndexed { batch, times ->
            publish("typingSamples run=$run batch=$batch ns=${times.joinToString(",")}")
        }
        check(p95 <= 250_000_000L) { "p95Ns=$p95" }
        publish("typing=PASS run=$run api=37 records=30000 pl=100 en=100 ja=100 filters=100 " +
            "generations=100 stale=0 top10=300/300 debounceMs=$LIBRARY_DEBOUNCE_MS p95Ns=$p95")
    }
}

internal data class SearchInput(val lookup: LibraryLookup, val filters: LibraryFilters)
internal data class SearchFrame(val input: SearchInput, val result: LibrarySearchResult?, val at: Long)

// Drive the production composable on the Android frame clock. Observe every
// applied result, including the pending state between two equal queries.
internal class SearchProbe(initial: SearchInput) {
    private var input by mutableStateOf(initial)
    private val frames = Channel<SearchFrame>(Channel.UNLIMITED)

    private var previous: SearchFrame? = null

    @Composable fun Content() {
        val current = input
        val result = currentSearchResult(current.lookup, current.filters)
        SideEffect {
            // Initial recomposer attachment can reapply the same composition.
            // Count state transitions, not repetitions of the same result object.
            val last = previous
            if (last == null || last.input != current || last.result !== result) {
                val frame = SearchFrame(current, result, SystemClock.elapsedRealtimeNanos())
                previous = frame
                check(frames.trySend(frame).isSuccess)
            }
        }
    }

    suspend fun pending() {
        val frame = frames.receive()
        check(frame.input == input && frame.result == null) { "stale frame" }
    }

    suspend fun change(next: SearchInput): Long {
        check(input != next)
        val start = SystemClock.elapsedRealtimeNanos()
        input = next
        Snapshot.sendApplyNotifications()
        pending()
        return start
    }

    suspend fun result(): SearchFrame {
        val frame = frames.receive()
        check(frame.input == input && frame.result != null) { "unexpected publication" }
        return frame
    }

    fun checkQuiet() = check(frames.tryReceive().isFailure) { "late replacement" }
}

internal suspend fun observeSearch(initial: SearchInput, exercise: suspend SearchProbe.() -> Unit) =
    withContext(AndroidUiDispatcher.Main) {
        val applier = object : AbstractApplier<Unit>(Unit) {
            override fun insertBottomUp(index: Int, instance: Unit) {}
            override fun insertTopDown(index: Int, instance: Unit) {}
            override fun move(from: Int, to: Int, count: Int) {}
            override fun remove(index: Int, count: Int) {}
            override fun onClear() {}
        }
        val handler = Handler(Looper.getMainLooper())
        val observer = Snapshot.registerGlobalWriteObserver {
            handler.post { Snapshot.sendApplyNotifications() }
        }
        val recomposer = Recomposer(coroutineContext)
        val composition = Composition(applier, recomposer)
        val loop = launch { recomposer.runRecomposeAndApplyChanges() }
        val probe = SearchProbe(initial)
        try {
            composition.setContent { probe.Content() }
            probe.pending()
            probe.exercise()
            delay(2 * LIBRARY_DEBOUNCE_MS)
            probe.checkQuiet()
        } finally {
            composition.dispose()
            observer.dispose()
            recomposer.cancel()
            loop.cancelAndJoin()
        }
    }
