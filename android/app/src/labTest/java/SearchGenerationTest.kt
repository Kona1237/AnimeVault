package pl.jankonkol.animevault

import android.test.InstrumentationTestCase
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.currentSearchResult

class SearchGenerationTest : InstrumentationTestCase() {
    fun testNoOldFrameOnReplacement() = runBlocking {
        withTimeout(10000) {
            val clock = object : MonotonicFrameClock {
                override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                    yield()
                    return onFrame(System.nanoTime())
                }
            }
            withContext(clock) {
                val tree = object : AbstractApplier<Unit>(Unit) {
                    override fun insertBottomUp(index: Int, instance: Unit) {}
                    override fun insertTopDown(index: Int, instance: Unit) {}
                    override fun move(from: Int, to: Int, count: Int) {}
                    override fun remove(index: Int, count: Int) {}
                    override fun onClear() {}
                }
                val recomposer = Recomposer(coroutineContext)
                val composition = Composition(tree, recomposer)
                val task = launch { recomposer.runRecomposeAndApplyChanges() }
                val frames = mutableListOf<Pair<Int, String?>>()
                val filters = LibraryFilters()
                var generation by mutableIntStateOf(0)
                val searches = List(3) { n ->
                    val entry = LibraryEntry("id$n", "Synthetic")
                    LibraryLookup(lazy { LibrarySearchEngine(listOf(entry)) }, "synthetic", TitleLanguage.ENGLISH, false)
                }
                try {
                    composition.setContent {
                        val index = generation
                        val result = currentSearchResult(searches[index], filters)
                        SideEffect { frames.add(index to result?.entries?.single()?.id) }
                    }
                    repeat(3) { n ->
                        generation = n
                        while (frames.lastOrNull() != (n to "id$n")) {
                            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                            delay(5)
                        }
                    }
                    check(frames.all { (n, id) -> id == null || id == "id$n" })
                } finally {
                    composition.dispose()
                    recomposer.cancel()
                    task.cancelAndJoin()
                }
            }
        }
    }
}
