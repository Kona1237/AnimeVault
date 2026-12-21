package pl.jankonkol.animevault.ui

import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import pl.jankonkol.animevault.R
import pl.jankonkol.animevault.data.MatchReason
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.LibraryFacetCount
import pl.jankonkol.animevault.data.LibraryFilters
import pl.jankonkol.animevault.data.LibraryLookup
import pl.jankonkol.animevault.data.LibrarySearchResult
import pl.jankonkol.animevault.data.collapsedFilterCount

@Composable
internal fun LibraryScreen(
    result: LibrarySearchResult?,
    resolvedQuery: String,
    hybrid: Boolean, onHybrid: (Boolean) -> Unit,
    allRows: List<LibraryEntry>,
    emptyLibrary: Boolean,
    query: MutableState<String>,
    filters: LibraryFilters,
    onFilters: (LibraryFilters) -> Unit,
    search: LibraryLookup,
    onOpen: (LibraryEntry) -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val hasGranite = remember(ctx) { Granite.installed(ctx) }
    var semantic by remember { mutableStateOf(false) }
    var fusion by remember(search,result,semantic,query.value,filters,allRows) { mutableStateOf<LibrarySearchResult?>(null) }
    LaunchedEffect(semantic) {
        if (semantic) try {
            kotlinx.coroutines.awaitCancellation()
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { Granite.release(ctx,false) }
        }
    }
    LaunchedEffect(search,result,semantic,resolvedQuery,query.value,filters,allRows) {
        if (semantic && search.hybrid && result != null && !result.provisional && resolvedQuery.isNotBlank() && resolvedQuery == query.value) {
            fusion = Granite.fuse(ctx, resolvedQuery, result, allRows) {
                search.engine.value.semanticPool(filters)
            }
        }
    }
    val expandedRows = fusion?.entries
    val shown = expandedRows ?: result?.entries.orEmpty()
    var filtersOpen by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var previousQuery by rememberSaveable { mutableStateOf(query.value) }
    var previousFilters by rememberSaveable(stateSaver = LibraryFiltersSaver) { mutableStateOf(filters) }
    LaunchedEffect(query.value, filters) {
        if (previousQuery != query.value || previousFilters != filters) {
            previousQuery = query.value
            previousFilters = filters
            listState.scrollToItem(0)
        }
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp)) {
            OutlinedTextField(
                value = query.value,
                onValueChange = { query.value = it },
                placeholder = {
                    Text("Szukaj tytułu, tagu, DNA, studia…", style = MaterialTheme.typography.bodyMedium)
                },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    Row {
                        if (filters.activeCount > 0 || query.value.isNotEmpty()) {
                            IconButton(onClick = {
                                if (filters.activeCount > 0) onFilters(LibraryFilters()) else query.value = ""
                            }) {
                                Icon(Icons.Default.Close, contentDescription = if (filters.activeCount > 0) "Wyczyść filtry" else "Wyczyść wyszukiwanie")
                            }
                        }
                        IconButton(onClick = { filtersOpen = true }) {
                            Icon(painterResource(R.drawable.ic_filter), contentDescription = "Filtry biblioteki", tint = VaultAccent)
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Szukaj w bibliotece" },
                shape = VaultCardShape,
            )
        }
        if (query.value.isNotBlank() || hybrid) {
            androidx.compose.material3.FilterChip(selected=hybrid,onClick={ semantic = false; onHybrid(!hybrid) },
                label={ Text(if (hybrid) "Trafność · wyłącz ranking" else "Najpierw tytuły i aliasy") })
        }
        if (semantic && hasGranite && remember(ctx) { Granite.mini(ctx) }) {
            Text("MiniLM · Możesz szukać po polsku, angielsku lub japońsku, także w opisach w innym języku.",
                style = MaterialTheme.typography.bodySmall)
        }
        if (hasGranite && (semantic || query.value.isNotBlank())) {
            androidx.compose.material3.TextButton(onClick = { semantic = !semantic; if (semantic) onHybrid(true) }) {
                Text(if (semantic) "Wróć do wyników tekstowych" else "Połącz tekst i znaczenie")
            }
            if (semantic && query.value.isNotBlank() && expandedRows == null) androidx.compose.material3.LinearProgressIndicator()
            if (semantic && fusion === result && result != null && MatchReason.EXACT !in result.reasons.values) Text("Dostępne tylko wyniki tekstowe")
        }
        if (result?.provisional == true && !semantic) androidx.compose.material3.LinearProgressIndicator()
        VaultList(state = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (result == null) {
                item(key = "search-progress") { CircularProgressIndicator(Modifier.size(24.dp)) }
            } else {
                if (filters.activeCount > 0) {
                    item(key = "filters", contentType = "filters") {
                        ActiveLibraryFilters(filters, result.tiles, onFilters)
                    }
                }
                if (shown.isEmpty() && (!semantic || expandedRows != null)) item(key = "empty", contentType = "empty") {
                    if (emptyLibrary) EmptyNotice("Biblioteka jest pusta", "Dodaj anime z katalogu lub połącz się z Mac mini.")
                    else EmptyNotice("Brak wyników", "Zmień zapytanie lub wyczyść filtry.")
                }
                items(shown, key = { "anime:${it.id}" }, contentType = { "anime" }) { entry ->
                    VaultCard(onClick = { onOpen(entry) }) {
                        when ((fusion ?: result).reasons[entry.id]) {
                            MatchReason.EXACT -> Text(when (pl.jankonkol.animevault.data.normalizeSearch(resolvedQuery)) {
                                pl.jankonkol.animevault.data.normalizeSearch(entry.title) -> "Dokładny tytuł"
                                else -> "Dokładny alias lub tytuł obcojęzyczny"
                            })
                            MatchReason.PREFIX -> Text("Początek słowa")
                            MatchReason.FRAGMENT -> Text("Fragment tekstu")
                            MatchReason.SEMANTIC -> Text("Podobne znaczenie opisu lub tytułu")
                            null -> Unit
                        }
                        val compatibility = result.compatibilityById[entry.id]
                        EntrySummary(entry) {
                            if (compatibility != null) {
                                VaultPill(
                                    "Dopasowanie ${compatibility.matchedCount}/${compatibility.total}",
                                    VaultGold,
                                    VaultAccent.copy(alpha = 0.16f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if (filtersOpen) {
        LibraryFilterSheet(filters, search, result, onFilters, onDismiss = { filtersOpen = false })
    }
}

private data class ActiveFilter(val label: String, val color: Color, val remaining: LibraryFilters)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveLibraryFilters(
    filters: LibraryFilters,
    tiles: List<LibraryFacetCount>,
    onFilters: (LibraryFilters) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val pills = buildList {
        filters.selectedStatuses.forEach { status ->
            add(ActiveFilter(status.label, VaultAccent, filters.copy(selectedStatuses = filters.selectedStatuses - status)))
        }
        filters.selectedRatings.forEach { rating ->
            add(ActiveFilter(ratingLabel(rating), VaultGold, filters.copy(selectedRatings = filters.selectedRatings - rating)))
        }
        filters.sort?.let { add(ActiveFilter(it.label, VaultAccent, filters.copy(sort = null))) }
        val labels = tiles.associate { it.facet to it.label }
        filters.facets.forEach { facet ->
            add(ActiveFilter(labels[facet] ?: facet.key, facet.kind.color, filters.toggling(facet)))
        }
    }
    val hidden = collapsedFilterCount(pills.size, expanded)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        pills.take(pills.size - hidden).forEach { pill ->
            InputChip(
                selected = true,
                onClick = { onFilters(pill.remaining) },
                label = { Text(pill.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { FacetDot(pill.color) },
                trailingIcon = {
                    Icon(Icons.Default.Close, contentDescription = "Usuń filtr ${pill.label}", modifier = Modifier.size(15.dp))
                },
            )
        }
        if (pills.size > 2) {
            TextButton(
                onClick = { expanded = !expanded },
                contentPadding = PaddingValues(horizontal = 4.dp),
            ) { Text(if (expanded) "Zwiń ▴" else "+$hidden więcej ▾") }
        }
    }
}
