package pl.jankonkol.animevault.ui

import pl.jankonkol.animevault.Event
import pl.jankonkol.animevault.Telemetry
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.platform.LocalContext
import pl.jankonkol.animevault.data.CatalogGroup
import pl.jankonkol.animevault.data.catalogTitles
import pl.jankonkol.animevault.data.OfflineCatalog
import pl.jankonkol.animevault.data.CATALOG_POSTERS
import pl.jankonkol.animevault.data.withCatalogPosters
import pl.jankonkol.animevault.data.searchBatch
import pl.jankonkol.animevault.data.searchExternalAnime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.MAX_CATALOG_QUERY_LENGTH
import pl.jankonkol.animevault.data.findLibraryEntry
import java.io.IOException

internal data class CatalogRequest(val titles: List<String>, val offlineOnly: Boolean, val serial: Int) {
    suspend fun load(
        local: (List<String>) -> Map<String, List<LibraryEntry>>,
        remote: suspend (String) -> List<LibraryEntry> = ::searchExternalAnime,
        emit: (CatalogGroup) -> Unit,
    ) {
        searchBatch(titles, local, search = { if (offlineOnly) emptyList() else remote(it) }) {
            emit(if (offlineOnly) it.copy(offline = true) else it)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CatalogSearchSheet(
    initialQuery: String,
    libraryEntries: List<LibraryEntry>,
    onAdd: suspend (List<LibraryEntry>) -> Boolean,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    val assets = LocalContext.current.assets
    val catalog = remember(assets) {
        lazy {
            OfflineCatalog(assets.open("catalog.tsv").use { it.readBytes() }) {
                assets.open("catalog.avc").use { it.readBytes() }
            }
        }
    }
    var commas by rememberSaveable { mutableStateOf(false) }
    val titles = remember(query, commas) { catalogTitles(query, commas) }
    var offlineOnly by rememberSaveable { mutableStateOf(false) }
    var request by remember { mutableStateOf<CatalogRequest?>(null) }
    var groups by remember { mutableStateOf(emptyList<CatalogGroup>()) }
    var expanded by remember { mutableStateOf(false) }
    var searches by remember { mutableStateOf(0) }
    val batch = titles.size > 1
    val matches = remember(groups, expanded, batch) {
        buildList<LibraryEntry> {
            for (g in groups) for (entry in if (batch && !expanded) g.rows.take(1) else g.rows)
                if (match(entry) == null) add(entry)
        }
    }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptyList<LibraryEntry>()) }
    var reviewing by remember { mutableStateOf(false) }
    val pending = remember(selected, libraryEntries) {
        selected.filter { libraryEntries.match(it) == null }
    }
    val showSelected = reviewing && pending.isNotEmpty()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val invalid = titles.size > 10 || titles.any { it.length > MAX_CATALOG_QUERY_LENGTH }
    val canSearch = titles.isNotEmpty() && !invalid && !loading && !adding

    fun submit() {
        if (!canSearch) return
        focus.clearFocus()
        error = null
        reviewing = false
        groups = emptyList()
        loading = true
        expanded = false
        request = CatalogRequest(titles, offlineOnly, ++searches)
    }

    LaunchedEffect(request) {
        val active = request ?: return@LaunchedEffect
        try {
            withContext(Dispatchers.IO) {
                Telemetry.trace(Event.CATALOG) {
                    active.load(local = { queries ->
                        catalog.value.search(queries)
                            .withCatalogPosters { assets.open(CATALOG_POSTERS) }
                    }) { group -> if (request == active) groups = groups + group }
                }
            }
        } catch (_: IOException) {
            error = "Katalog jest chwilowo niedostępny. Spróbuj ponownie."
        } finally {
            if (request == active) loading = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!adding) onDismiss() },
        containerColor = VaultSidebar,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxHeight(0.9f).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Dodaj do biblioteki", style = MaterialTheme.typography.titleLarge)
            if (!showSelected && pending.isEmpty()) {
                Text("Wklej do 10 tytułów. Rozdziel je nową linią lub średnikiem.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it.take(4096)
                        groups = emptyList()
                        error = null
                        reviewing = false
                    },
                    label = { Text("Tytuły anime") },
                    enabled = !loading && !adding,
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(
                                enabled = !loading && !adding,
                                onClick = {
                                    query = ""
                                    groups = emptyList()
                                    error = null
                                    reviewing = false
                                },
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Wyczyść wyszukiwanie")
                            }
                        }
                    },
                    maxLines = 3,
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(onClick = { submit() }, enabled = canSearch) { Text("Szukaj") }
            }
            if (!showSelected) {
                Row(Modifier.fillMaxWidth().toggleable(
                    offlineOnly, enabled = !loading && !adding, role = Role.Checkbox,
                ) {
                    offlineOnly = it
                    request = null
                    groups = emptyList()
                    error = null
                }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(offlineOnly, onCheckedChange = null)
                    Column(Modifier.padding(start = 8.dp)) {
                        Text("Tylko katalog offline")
                        if (offlineOnly) Text("Tytuł, alias, fragment od 3 znaków lub link MAL. Bez pobierania okładek.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if ((commas || query.contains(',')) && !showSelected) {
                Row(Modifier.toggleable(commas, enabled = !loading && !adding, role = Role.Checkbox) {
                    commas = it
                    groups = emptyList()
                }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(commas, onCheckedChange = null)
                    Text("  Rozdziel też przecinkami")
                }
            }
            if (invalid) Text("Maks. 10 tytułów po 160 znaków.", color = MaterialTheme.colorScheme.error)
            if (loading) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Wyszukano ${groups.size} z ${titles.size}", Modifier.weight(1f))
                TextButton(onClick = { request = null; loading = false }) { Text("Zatrzymaj") }
            }
            error?.let {
                Text(
                    it,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (!showSelected && batch && matches.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { expanded = !expanded }, enabled = !adding) {
                        Text(if (expanded) "Po jednym na tytuł" else "Więcej wyników")
                    }
                    TextButton(enabled = !adding && !loading && !expanded, onClick = {
                        selected = pending + matches.filter { libraryEntries.match(it) == null && pending.match(it) == null }
                    }) { Text("Zaznacz pierwsze") }
                }
            }
            if (showSelected) Text("Odznacz tytuł, aby usunąć go z wyboru.")
            val visible = if (showSelected) pending else matches
            key(request, showSelected) {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    if (!showSelected) {
                        if (groups.any { it.offline && it.rows.isNotEmpty() }) item {
                            Text("Katalog lokalny · Anime Offline Database (ODbL)", style = MaterialTheme.typography.bodySmall)
                        }
                        items(groups.filter { it.rows.isEmpty() }) { group ->
                            Text((if (offlineOnly) "Brak w katalogu offline" else if (group.offline) "Katalog niedostępny, brak lokalnie" else "Brak wyników") + " · " + group.query)
                        }
                    }
                    items(visible, key = LibraryEntry::id) { item ->
                        val inLibrary = libraryEntries.match(item) != null
                        val chosen = pending.match(item)
                        VaultCard(
                            padding = PaddingValues(0.dp),
                            borderColor = if (chosen != null) MaterialTheme.colorScheme.primary else VaultStroke,
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().toggleable(
                                    value = chosen != null,
                                    enabled = !inLibrary && !adding,
                                    role = Role.Checkbox,
                                    onValueChange = { checked ->
                                        error = null
                                        selected = if (checked) pending + item else pending.filterNot { it == chosen }
                                        if (selected.isEmpty()) reviewing = false
                                    },
                                ).padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    EntrySummary(item, showLibraryState = false, showCover = !offlineOnly) {
                                        if (inLibrary) Text("W bibliotece")
                                        if (batch && !showSelected) {
                                            val source = groups.firstOrNull { item in it.rows }?.query
                                            if (source != null && !source.equals(item.title, true)) Text("Dla „$source”")
                                        }
                                        Text(item.malId?.let { "MAL #$it" } ?: "Brak powiązania MAL")
                                    }
                                }
                                if (!inLibrary) Checkbox(checked = chosen != null, onCheckedChange = null)
                            }
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    modifier = Modifier.weight(1f),
                    enabled = pending.isNotEmpty() && !adding,
                    onClick = {
                        focus.clearFocus()
                        reviewing = !showSelected
                    },
                ) {
                    Text(if (showSelected) "Wróć do wyników" else "Wybrane (${pending.size})")
                }
                Button(
                    modifier = Modifier.weight(1f),
                    enabled = pending.isNotEmpty() && !adding && !loading,
                    onClick = {
                        if (adding) return@Button
                        focus.clearFocus()
                        adding = true
                        error = null
                        scope.launch {
                            try {
                                if (onAdd(pending)) {
                                    selected = emptyList()
                                    onDismiss()
                                } else {
                                    error = "Nie dodano wszystkich tytułów. Sprawdź wybór i spróbuj ponownie."
                                }
                            } catch (_: IOException) {
                                error = "Nie udało się zapisać wyboru. Spróbuj ponownie."
                            } finally {
                                adding = false
                            }
                        }
                    },
                ) {
                    Text(if (adding) "Dodawanie…" else "Dodaj (${pending.size})")
                }
            }
        }
    }
}

private fun List<LibraryEntry>.match(entry: LibraryEntry): LibraryEntry? =
    findLibraryEntry(this, entry.id, entry.malId, entry.title)
