package pl.jankonkol.animevault

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import pl.jankonkol.animevault.ui.Cover

class LabCoverFramesActivity : ComponentActivity() {
    var startBenchmark by androidx.compose.runtime.mutableStateOf(false)
    val intervals = mutableListOf<LongRange>()
    val finished = java.util.concurrent.CountDownLatch(1)
    var failure: Throwable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val grid = rememberLazyGridState()
            LazyVerticalGrid(GridCells.Fixed(4), state = grid, modifier = Modifier.fillMaxSize()) {
                items(100) { index ->
                    Cover("https://cdn.myanimelist.net/${index + 1}.png", Modifier.height(160.dp))
                }
            }
            if (startBenchmark) LaunchedEffect(Unit) {
                try {
                    val layout = snapshotFlow { grid.layoutInfo }.first { it.visibleItemsInfo.isNotEmpty() }
                    val distance = 25 * layout.visibleItemsInfo.first().size.height - layout.viewportSize.height
                    check(distance > 0)
                    suspend fun traverse(direction: Int, measured: Boolean) {
                        val start = withFrameNanos { it }
                        grid.animateScrollBy(direction * distance.toFloat(), tween(4000, easing = LinearEasing))
                        val end = withFrameNanos { it }
                        check(if (direction > 0) !grid.canScrollForward else !grid.canScrollBackward)
                        if (measured) intervals.add(start until end)
                    }
                    traverse(1, false)
                    traverse(-1, false)
                    traverse(1, true)
                    traverse(-1, true)
                    repeat(5) { withFrameNanos { } }
                } catch (error: Throwable) {
                    failure = error
                } finally {
                    finished.countDown()
                }
            }
        }
    }
}
