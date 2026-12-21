package pl.jankonkol.animevault.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import coil3.ImageLoader
import kotlinx.coroutines.*
import pl.jankonkol.animevault.Event
import pl.jankonkol.animevault.Telemetry
import pl.jankonkol.animevault.data.*

internal data class TripSnapshot(val saved: Int, val planned: Int, val textReady: Boolean, val vectors: Int?,
    val missing: List<PlannedCover>, val corrupt: List<PlannedCover>, val unavailable: Int,
    val unverified: List<PlannedCover>) {
    val verified get() = saved - unverified.size
}

internal suspend fun inspectTrip(ctx: android.content.Context, loader: ImageLoader,
    entries: List<LibraryEntry>, status: LibraryStatus?): TripSnapshot = withContext(Dispatchers.IO) {
    Telemetry.trace(Event.COVER_CACHE) {
        val disk = checkNotNull(loader.diskCache)
        val plan = plannedCovers(entries, status, (disk as? TripCoverDisk)?.pinMask() ?: 0)
        val faults = coverFaults(plan, disk::coverHealth)
        val unavailable = entries.count {
            (status == null || it.status == status) && posterUrl(it.coverUrl).isNullOrEmpty()
        }
        val text = LibrarySearchEngine(entries).use { it.ftsReady }
        val unknown = faults.filter { it.health == CoverHealth.UNVERIFIED }.map { it.cover }
        TripSnapshot(plan.size - faults.size + unknown.size, plan.size, text, Granite.indexedCount(ctx,entries),
            faults.filter { it.health == CoverHealth.MISSING }.map { it.cover },
            faults.filter { it.health == CoverHealth.CORRUPT }.map { it.cover }, unavailable, unknown)
    }
}

@Composable
internal fun TripSettings(vault: LocalVaultRepository.VaultView, paired: Boolean,
    status: LibraryStatus?, budget: Int, enabled: Boolean, prepare: () -> Unit, send: () -> Unit) {
    val ctx = LocalContext.current.applicationContext
    val entries = vault.bundle.libraryEntries
    var revision by remember { mutableIntStateOf(0) }
    var checking by remember { mutableStateOf(false) }
    var summary by remember(entries,status,budget,revision) { mutableStateOf("") }
    var missing by remember(entries, status, budget, revision) { mutableStateOf(emptyList<PlannedCover>()) }
    var corrupt by remember(entries, status, budget, revision) { mutableStateOf(emptyList<PlannedCover>()) }
    var unknown by remember(entries, status, budget, revision) { mutableStateOf(emptyList<PlannedCover>()) }
    var showUnknown by remember(entries, status, budget, revision) { mutableStateOf(false) }
    var details by remember(entries, status, budget, revision) { mutableStateOf(false) }
    LaunchedEffect(entries,status,budget,revision) {
        if (revision == 0) return@LaunchedEffect
        checking = true
        try {
            val result = inspectTrip(ctx,VaultCoverCache.loader(ctx),entries,status)
            missing = result.missing
            corrupt = result.corrupt
            unknown = result.unverified
            summary = buildString {
                append("Zapisane okładki z adresem · ${result.saved}/${result.planned}\n")
                append("Potwierdzona zgodność · ${result.verified}/${result.planned}\n")
                append("Bez znanej sumy · ${unknown.size}\n")
                append("Brakujące miniatury · ${missing.size}\n")
                append("Uszkodzone miniatury · ${corrupt.size}\n")
                if (result.unavailable > 0) append("Wpisy bez obsługiwanego adresu · ${result.unavailable}\n")
                append(if (result.textReady) "Indeks tytułów działa." else "Dostępne tylko proste wyszukiwanie tekstowe.")
                append(result.vectors?.let { "\nIndeks znaczeniowy · $it/${entries.size}" } ?: "\nModel opcjonalny nie jest zainstalowany.")
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { summary = "Nie udało się potwierdzić gotowości. Sprawdź pamięć i indeks." }
        catch (_: LinkageError) { summary = "Moduł indeksu jest niedostępny." }
        finally { checking = false }
    }
    HorizontalDivider()
    Text("Podróż offline",style=MaterialTheme.typography.titleMedium)
    Text("Pobierz okładki wybranej listy do limitu $budget MiB i przygotuj indeks całej biblioteki. Filmy nie są pobierane.")
    Button(enabled=enabled && entries.isNotEmpty() && !checking,onClick={
        prepare()
        if (Granite.installed(ctx)) IndexWorker.startNow(ctx)
        summary = "Po zakończeniu pobierania i indeksowania sprawdź stan."
    }) { Text("Przygotuj do podróży") }
    TextButton(enabled=!checking,onClick={ revision++ }) { Text("Sprawdź stan na urządzeniu") }
    if (checking) LinearProgressIndicator() else if (summary.isNotEmpty()) Text(summary)
    if (unknown.isNotEmpty()) {
        Text("Te okładki można wyświetlić offline. Brakuje sumy odniesienia, więc nie można potwierdzić ich zgodności.")
        TextButton(onClick = { showUnknown = true }) { Text("Pokaż bez znanej sumy (${unknown.size})") }
    }
    if (showUnknown) AlertDialog(
        onDismissRequest = { showUnknown = false },
        title = { Text("Bez znanej sumy · ${unknown.size}") },
        text = { LazyColumn { items(unknown, key = { it.url }) { Text(it.title) } } },
        confirmButton = { TextButton(onClick = { showUnknown = false }) { Text("Zamknij") } },
    )
    val affected = missing.size + corrupt.size
    if (affected > 0) {
        TextButton(onClick = { details = true }) { Text("Pokaż do naprawy ($affected)") }
        Text("Po połączeniu z Wi-Fi pobierzemy tylko brakujące i uszkodzone miniatury. Najpierw chronione listy.")
        Button(enabled = enabled && !checking, onClick = prepare) { Text("Zaplanuj naprawę przez Wi-Fi") }
    }
    if (details) AlertDialog(
        onDismissRequest = { details = false },
        title = { Text("Do naprawy · $affected") },
        text = { LazyColumn {
            items(missing, key = { it.url }) { Text("Brak · ${it.title}") }
            items(corrupt, key = { it.url }) { Text("Uszkodzona · ${it.title}") }
        } },
        confirmButton = { TextButton(onClick = { details = false }) { Text("Zamknij") } },
    )
    Text("Zmiany do wysłania · ${vault.pendingDeltaCount}")
    if (vault.quarantinedDeltaCount > 0) Text("Odłożone poza kolejką · ${vault.quarantinedDeltaCount}")
    if (paired) {
        Text("Po powrocie sieci Android wyśle oczekujące zmiany. Możesz też ponownie zlecić wysyłkę.")
        TextButton(enabled=vault.hasSendableChanges,onClick=send) { Text("Zaplanuj wysyłkę po połączeniu") }
    } else Text("Zmiany zostaną na urządzeniu. Wysyłka wymaga sparowania.")
}
