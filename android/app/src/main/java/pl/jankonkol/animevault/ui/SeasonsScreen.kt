package pl.jankonkol.animevault.ui

import android.content.Context
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import pl.jankonkol.animevault.data.HubBundlePayload
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.SeasonSelectionStore
import pl.jankonkol.animevault.data.detailMatch
import pl.jankonkol.animevault.data.selectedSeason
import pl.jankonkol.animevault.data.upcomingSeasons
import pl.jankonkol.animevault.data.withReleaseStatus
import java.time.Instant
import java.time.LocalDate

@Composable
internal fun SeasonsScreen(
    bundle: HubBundlePayload,
    today: LocalDate,
    onOpen: (LibraryEntry) -> Unit,
    onAdd: (LibraryEntry) -> Unit,
) {
    val context = LocalContext.current
    val store = remember(context) {
        SeasonSelectionStore(context.getSharedPreferences("season_selection", Context.MODE_PRIVATE))
    }
    var saved by remember(store) { mutableStateOf(store.load()) }
    val groups = remember(bundle.seasonalCatalogs, bundle.libraryEntries, today) { bundle.upcomingSeasons(today) }
    val selected = groups.selectedSeason(saved)
    key(selected.period) {
        VaultList {
            items(groups, key = { it.period.key }) { group ->
                val active = group.period == selected.period
                VaultCard(
                    borderColor = if (active) VaultAccent else VaultStroke,
                    onClick = {
                        store.save(group.period)
                        saved = group.period
                    },
                ) {
                    Text(
                        "${group.period.label} · ${group.entries.size}",
                        style = MaterialTheme.typography.titleMedium,
                        color = if (active) VaultAccent else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            if (bundle.seasonalCatalogs == null) {
                item { Text("Migawka bez katalogów sezonowych. Pokazano tylko anime z biblioteki.") }
            }
            if (selected.entries.isEmpty()) {
                item { EmptyNotice("Brak anime", "Brak pozycji dla tego sezonu w ostatniej migawce.") }
            }
            items(selected.entries, key = { "row:${it.id}" }) { item ->
                val existing = remember(bundle.libraryEntries, item) { bundle.detailMatch(item) }
                VaultCard(onClick = { onOpen(item.withReleaseStatus(Instant.now())) }) {
                    EntrySummary(existing ?: item, showLibraryState = existing != null)
                    if (existing == null) {
                        FilledTonalButton(onClick = { onAdd(item) }) { Text("Dodaj do biblioteki") }
                    }
                }
            }
        }
    }
}
