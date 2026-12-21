package pl.jankonkol.animevault.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.LibraryStatus
import pl.jankonkol.animevault.data.displayTitle
import pl.jankonkol.animevault.data.knownEpisodeTotal

internal val ScreenPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 24.dp)

@Composable
internal fun VaultList(
    spacing: Dp = 10.dp,
    state: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier.fillMaxSize(),
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        state = state,
        modifier = modifier,
        contentPadding = ScreenPadding,
        verticalArrangement = Arrangement.spacedBy(spacing, Alignment.Top),
        content = content,
    )
}

@Composable
internal fun <T> VaultSegments(options: List<T>, selected: T, onSelect: (T) -> Unit, label: (T) -> String) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                icon = {},
            ) {
                Text(label(option), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
internal fun EmptyNotice(title: String, detail: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Start)
        Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Start)
    }
}

@Composable
internal fun VaultCard(
    onClick: (() -> Unit)? = null,
    padding: PaddingValues = PaddingValues(10.dp),
    spacing: Dp = 0.dp,
    containerColor: Color = VaultSurface,
    borderColor: Color = VaultStroke,
    content: @Composable ColumnScope.() -> Unit,
) {
    val modifier = Modifier.fillMaxWidth()
    val colors = CardDefaults.outlinedCardColors(containerColor = containerColor)
    val border = BorderStroke(1.dp, borderColor)
    val body: @Composable ColumnScope.() -> Unit = {
        Column(Modifier.fillMaxWidth().padding(padding), Arrangement.spacedBy(spacing), content = content)
    }
    if (onClick == null) {
        OutlinedCard(modifier, VaultCardShape, colors, border = border, content = body)
    } else {
        OutlinedCard(onClick, modifier, shape = VaultCardShape, colors = colors, border = border, content = body)
    }
}

@Composable
internal fun VaultPill(
    label: String,
    foreground: Color,
    background: Color = VaultElevated,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier, shape = CircleShape, color = background, contentColor = foreground) {
        Text(label, Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun StatusPill(status: LibraryStatus) {
    val (text, fill) = when (status) {
        LibraryStatus.WATCHING -> Color(0xFFD9C8FF) to Color(0xFF392858)
        LibraryStatus.INTERESTED -> Color(0xFFD3D6EE) to Color(0xFF323349)
        LibraryStatus.COMPLETED -> Color(0xFFCFC7DD) to VaultCanvas
        LibraryStatus.ON_HOLD -> VaultGold to Color(0xFF3D3121)
        LibraryStatus.PLANNED, LibraryStatus.UPCOMING -> Color(0xFFBADDCB) to Color(0xFF25362E)
        LibraryStatus.DROPPED -> Color(0xFFFFA29C) to Color(0xFF402825)
    }
    VaultPill(status.label, text, fill)
}

internal val LibraryStatus.label: String
    get() = when (this) {
        LibraryStatus.WATCHING -> "Oglądane"
        LibraryStatus.INTERESTED -> "Interesujące"
        LibraryStatus.COMPLETED -> "Zobaczone"
        LibraryStatus.PLANNED -> "Planowane"
        LibraryStatus.UPCOMING -> "Nadchodzące"
        LibraryStatus.ON_HOLD -> "Zawieszone"
        LibraryStatus.DROPPED -> "Porzucone"
    }

internal val LibraryEntry.progress: String
    get() = knownEpisodeTotal?.let { "$episodesWatched / $it odc." } ?: "$episodesWatched odc."

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EntrySummary(entry: LibraryEntry, showLibraryState: Boolean = true, showCover: Boolean = true, extraBadge: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        if (showCover) Cover(entry.coverUrl, Modifier.width(58.dp).height(82.dp), malId = entry.malId)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(entry.displayTitle(LocalTitleLanguage.current), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (entry.genres.isNotEmpty()) {
                Text(
                    entry.genres.joinToString(" · "), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (showLibraryState) StatusPill(entry.status)
                entry.score?.takeIf { it in 1..10 }?.let { VaultPill("★ $it", VaultGold) }
                if (showLibraryState) VaultPill("▶ ${entry.progress}", MaterialTheme.colorScheme.onSurfaceVariant)
                extraBadge()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RatingSelector(score: Int?, onScore: (Int) -> Unit, stars: Boolean = false) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        for (rating in 1..10) {
            FilterChip(
                selected = rating == score,
                onClick = { onScore(rating) },
                shape = CircleShape,
                label = { Text(if (stars) "★ $rating" else rating.toString()) },
                colors = FilterChipDefaults.filterChipColors(
                    labelColor = VaultGold,
                    selectedContainerColor = Color(0xFF463622),
                    selectedLabelColor = VaultGold,
                ),
            )
        }
    }
}
