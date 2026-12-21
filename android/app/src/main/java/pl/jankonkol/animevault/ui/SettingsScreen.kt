package pl.jankonkol.animevault.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import pl.jankonkol.animevault.BuildConfig
import pl.jankonkol.animevault.VaultServices
import pl.jankonkol.animevault.data.animeDNA
import pl.jankonkol.animevault.data.LocalVaultRepository
import pl.jankonkol.animevault.data.TitleLanguage
import pl.jankonkol.animevault.data.UNRATED_SCORE
import pl.jankonkol.animevault.data.normalizeLibraryText
import pl.jankonkol.animevault.data.ratingFilterCounts

internal val LocalTitleLanguage = staticCompositionLocalOf { TitleLanguage.ENGLISH }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScreen(
    services: VaultServices,
    vault: LocalVaultRepository.VaultView,
    scope: CoroutineScope,
    busy: Boolean,
    visible: Boolean,
    onBusy: (Boolean) -> Unit,
    onTitleLanguage: (TitleLanguage) -> Unit,
) {
    SyncScreen(services, vault, scope, busy, visible, onBusy) { paired ->
        if (vault.awaitingPairing || vault.migration != null) {
            item(key = "migration") { MigrationSettings(services,vault.migration,busy) }
        }
        item(key = "appearance") {
            VaultCard(padding = PaddingValues(14.dp), spacing = 6.dp) {
                Text("Wygląd i tytuły", style = MaterialTheme.typography.titleMedium)
                Text("Język tytułów", color = MaterialTheme.colorScheme.onSurfaceVariant)
                val language = LocalTitleLanguage.current
                FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TitleLanguage.entries.forEach { option ->
                        FilterChip(
                            selected = language == option,
                            onClick = { onTitleLanguage(option) },
                            label = { Text(option.label) },
                        )
                    }
                }
            }
        }
        item(key = "portable") { PortableSettings(services) }
        item(key = "alerts") { AlertSettings() }
        item(key = "granite") { GraniteSettings() }
        item(key = "player") { PlayerSourceCard() }
        item(key = "covers") { CoverSettings(vault, paired, services::scheduleOutbox) }
        item(key = "about") {
            val entries = vault.bundle.libraryEntries
            val tagCount = remember(entries) {
                entries.flatMap { it.tags }.map { normalizeLibraryText(it.name) }
                    .filter(String::isNotEmpty).toSet().size
            }
            val ratedCount = remember(entries) {
                entries.size - (ratingFilterCounts(entries)[UNRATED_SCORE] ?: 0)
            }
            val profileCount = remember(entries) {
                entries.count { it.animeDNA != null }
            }
            val taggedCount = remember(entries) {
                entries.count { entry -> entry.tags.any { normalizeLibraryText(it.name).isNotEmpty() } }
            }
            val musicCount = remember(entries) {
                entries.count { it.openingThemes.any(String::isNotBlank) || it.endingThemes.any(String::isNotBlank) }
            }
            val staffCount = remember(entries) {
                entries.count { !it.director.isNullOrBlank() || it.cast.any(String::isNotBlank) }
            }
            val wikipediaCount = remember(entries) {
                entries.count { !it.wikipediaEnSummary.isNullOrBlank() }
            }
            VaultCard(padding = PaddingValues(14.dp), spacing = 6.dp) {
                Text("Informacje o aplikacji", style = MaterialTheme.typography.titleMedium)
                Text("AnimeVault · Wersja ${BuildConfig.VERSION_NAME} · Kompilacja ${BuildConfig.VERSION_CODE}")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("Anime · ${entries.size}")
                    Text("Ocenione · $ratedCount")
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("Unikalne tagi · $tagCount")
                    Text("Profile DNA · $profileCount")
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("Anime z tagami · $taggedCount")
                    Text("Muzyka OP / ED · $musicCount")
                    Text("Reżyser lub obsada ANN · $staffCount")
                    Text("Wikipedia (EN) · $wikipediaCount")
                }
                val syncMode = if (paired) "Mac mini Hub" else "Lokalny"
                Text("Tryb synchronizacji · $syncMode", color = MaterialTheme.colorScheme.onSurfaceVariant)
                val databaseStatus = when {
                    vault.lastHubSequence != null -> "Zweryfikowana migawka Hubu"
                    entries.isNotEmpty() -> "Biblioteka lokalna"
                    else -> "Pusta"
                }
                Text("Status bazy · $databaseStatus", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
