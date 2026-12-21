package pl.jankonkol.animevault.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import pl.jankonkol.animevault.data.LibraryFacet
import pl.jankonkol.animevault.data.LibraryFacetCount
import pl.jankonkol.animevault.data.LibraryFacetKind
import pl.jankonkol.animevault.data.LibraryFilters
import pl.jankonkol.animevault.data.LibraryLookup
import pl.jankonkol.animevault.data.LibrarySearchResult
import pl.jankonkol.animevault.data.LibraryStatus
import pl.jankonkol.animevault.data.DnaPreset
import pl.jankonkol.animevault.data.RatingSort
import pl.jankonkol.animevault.data.UNRATED_SCORE
import pl.jankonkol.animevault.data.normalizeLibraryText

internal val LibraryFiltersSaver = listSaver<LibraryFilters, String>(
    save = { filters ->
        listOf(
            filters.selectedStatuses.joinToString(",") { it.name },
            filters.selectedRatings.joinToString(","),
            filters.sort?.name.orEmpty(),
        ) + filters.facets.flatMap { listOf(it.kind.name, it.key) }
    },
    restore = { saved ->
        LibraryFilters(
            selectedStatuses = saved[0].split(',').mapNotNull { name -> LibraryStatus.entries.find { it.name == name } }.toSet(),
            selectedRatings = saved[1].split(',').mapNotNull(String::toIntOrNull).toSet(),
            sort = RatingSort.entries.find { it.name == saved[2] && it != RatingSort.UPDATED },
            facets = saved.drop(3).chunked(2).mapNotNull { (kind, key) ->
                val facetKind = LibraryFacetKind.valueOf(kind)
                val preset = DnaPreset.entries.firstOrNull { it.id == key || it.name == key }
                if (facetKind == LibraryFacetKind.DNA) preset?.let { LibraryFacet(facetKind, it.id) }
                else LibraryFacet(facetKind, key)
            }.toSet(),
        )
    },
)

private val visibleStatuses = listOf(
    LibraryStatus.UPCOMING, LibraryStatus.WATCHING, LibraryStatus.INTERESTED,
    LibraryStatus.COMPLETED, LibraryStatus.ON_HOLD, LibraryStatus.DROPPED,
)

internal val LibraryFacetKind.color: Color
    get() = when (this) {
        LibraryFacetKind.GENRE -> VaultGreen
        LibraryFacetKind.DNA -> VaultGold
        LibraryFacetKind.TAG -> VaultCyan
        LibraryFacetKind.ROMANCE -> VaultAccent
    }

internal fun ratingLabel(score: Int): String = if (score == UNRATED_SCORE) "Nieocenione" else "★ $score"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun LibraryFilterSheet(
    filters: LibraryFilters,
    search: LibraryLookup,
    currentResult: LibrarySearchResult?,
    onFilters: (LibraryFilters) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by rememberSaveable(stateSaver = LibraryFiltersSaver) { mutableStateOf(filters) }
    var query by rememberSaveable { mutableStateOf("") }
    val mainSearchActive = search.query.isNotBlank() || filters.activeCount > 0
    val result = (if (draft == filters && mainSearchActive) currentResult else currentSearchResult(search, draft))
        ?.takeUnless { it.provisional }
    val grid = rememberLazyGridState()
    LaunchedEffect(query) { grid.scrollToItem(0) }
    val facetTiles = result?.tiles.orEmpty()
    val tiles = remember(facetTiles, query) {
        val terms = normalizeLibraryText(query).split(' ').filter(String::isNotEmpty)
        facetTiles.filter { tile ->
            val label = normalizeLibraryText(tile.label)
            terms.all { it in label }
        }
    }

    val (romanceTiles, otherTiles) = remember(tiles) { tiles.partition { it.facet.kind == LibraryFacetKind.ROMANCE } }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = VaultSidebar,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxHeight(0.90f).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.weight(1f).semantics { contentDescription = "Szukaj w filtrach" },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                androidx.compose.material3.IconButton(onClick = { query = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Wyczyść wyszukiwanie w filtrach")
                                }
                            }
                        },
                        placeholder = { Text("Szukaj filtrów…", style = MaterialTheme.typography.bodyMedium) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        singleLine = true,
                        shape = VaultCardShape,
                    )
                    FilledTonalIconButton(
                        onClick = { draft = LibraryFilters() },
                        enabled = draft.activeCount > 0,
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Wyczyść wszystkie filtry")
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CompactMultiPicker(
                        title = "Status",
                        options = visibleStatuses.map { FilterOption(it, it.label, result?.statusCounts?.get(it) ?: 0) },
                        allCount = result?.allStatusCount ?: 0,
                        selected = draft.selectedStatuses,
                        onSelect = { draft = draft.copy(selectedStatuses = it) },
                        modifier = Modifier.weight(1f),
                    )
                    CompactMultiPicker(
                        title = "Ocena",
                        options = ((10 downTo 1).toList() + UNRATED_SCORE).map {
                            FilterOption(it, ratingLabel(it), result?.scoreCounts?.get(it) ?: 0)
                        },
                        allCount = result?.allRatingCount ?: 0,
                        selected = draft.selectedRatings,
                        onSelect = { draft = draft.copy(selectedRatings = it) },
                        modifier = Modifier.weight(1f),
                    )
                    CompactPicker(
                        label = (draft.sort ?: RatingSort.UPDATED).label,
                        description = "Sortowanie",
                        options = listOf(FilterOption<RatingSort?>(null, RatingSort.UPDATED.label)) +
                            RatingSort.entries.filterNot { it == RatingSort.UPDATED }.map { FilterOption(it, it.label) },
                        selected = draft.sort,
                        onSelect = { draft = draft.copy(sort = it) },
                        modifier = Modifier.weight(1.2f),
                    )
                }
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                state = grid,
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 2.dp),
            ) {
                if (romanceTiles.isNotEmpty()) {
                    item(key = "romance-heading", span = { GridItemSpan(maxLineSpan) }) {
                        Text("Dynamika romansu", style = MaterialTheme.typography.titleSmall)
                    }
                    items(romanceTiles, key = { "romance:${it.facet.key}" }, contentType = { it.facet.kind }) { tile ->
                        FacetTile(tile, tile.facet in draft.facets) { draft = draft.toggling(tile.facet) }
                    }
                }
                if (otherTiles.isNotEmpty()) {
                    item(key = "facet-legend", span = { GridItemSpan(maxLineSpan) }) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            FacetLegend("Gatunki", LibraryFacetKind.GENRE)
                            FacetLegend("Anime DNA", LibraryFacetKind.DNA)
                            FacetLegend("Tagi AniList", LibraryFacetKind.TAG)
                        }
                    }
                    items(otherTiles, key = { "${it.facet.kind}:${it.facet.key}" }, contentType = { it.facet.kind }) { tile ->
                        FacetTile(tile, tile.facet in draft.facets) { draft = draft.toggling(tile.facet) }
                    }
                }
                if (tiles.isEmpty() && result != null) {
                    item(key = "no-filters", span = { GridItemSpan(maxLineSpan) }) {
                        Text("Brak pasujących filtrów", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            HorizontalDivider(color = VaultStroke)
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Aktywne filtry · ${draft.activeCount}",
                    Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                )
                Button(onClick = { onFilters(draft); onDismiss() }, enabled = result != null) {
                    Text(result?.let { "Pokaż ${it.entries.size} anime" } ?: "Obliczanie wyników…")
                }
            }
        }
    }
}

@Composable
private fun FacetLegend(label: String, kind: LibraryFacetKind) {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        FacetDot(kind.color)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun FacetDot(color: Color) {
    Box(Modifier.size(7.dp).background(color, CircleShape))
}

@Composable
private fun FacetTile(tile: LibraryFacetCount, checked: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = if (checked) colors.primaryContainer else VaultSurface,
        contentColor = if (checked) colors.onPrimaryContainer else colors.onSurface,
        border = BorderStroke(1.dp, if (checked) VaultAccent else VaultStroke),
        shape = VaultCardShape,
    ) {
        Row(
            Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = { onClick() })
                .padding(horizontal = 9.dp, vertical = 13.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FacetDot(tile.facet.kind.color)
            Text(tile.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            if (checked) Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(13.dp))
            Text(tile.count.toString(), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun <T> CompactPicker(
    label: String,
    description: String,
    options: List<FilterOption<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    CompactOptionPicker(label, description, options, { it == selected }, onSelect, modifier)
}

@Composable
private fun <T : Any> CompactMultiPicker(
    title: String,
    options: List<FilterOption<T>>,
    allCount: Int,
    selected: Set<T>,
    onSelect: (Set<T>) -> Unit,
    modifier: Modifier,
) {
    val label = if (selected.isEmpty()) title else "$title (${selected.size})"
    CompactOptionPicker(
        label = label,
        description = label,
        options = listOf(FilterOption<T?>(null, "Wszystkie", allCount)) + options,
        isSelected = { if (it == null) selected.isEmpty() else it in selected },
        onSelect = { option ->
            onSelect(when (option) {
                null -> emptySet()
                in selected -> selected - option
                else -> selected + option
            })
        },
        modifier = modifier,
        keepOpen = true,
    )
}

@Composable
private fun <T> CompactOptionPicker(
    label: String,
    description: String,
    options: List<FilterOption<T>>,
    isSelected: (T) -> Boolean,
    onSelect: (T) -> Unit,
    modifier: Modifier,
    keepOpen: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(
            onClick = { open = true },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = description },
            shape = VaultCardShape,
            contentPadding = PaddingValues(horizontal = 8.dp),
            border = BorderStroke(1.dp, VaultStroke),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(15.dp))
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                val checked = isSelected(option.value)
                DropdownMenuItem(
                    modifier = Modifier.semantics { selected = checked },
                    text = { Text(option.label, color = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) },
                    leadingIcon = if (keepOpen) {
                        { Box(Modifier.size(20.dp)) {
                            if (checked) Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        } }
                    } else null,
                    trailingIcon = {
                        option.count?.let { Text(it.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        if (!keepOpen && option.count == null && checked) Icon(Icons.Default.Check, contentDescription = null)
                    },
                    onClick = {
                        onSelect(option.value)
                        if (!keepOpen) open = false
                    },
                )
            }
        }
    }
}
