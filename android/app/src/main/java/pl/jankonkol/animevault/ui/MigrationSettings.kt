package pl.jankonkol.animevault.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import pl.jankonkol.animevault.VaultServices
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.MigrationReview

private fun LibraryEntry.summary() =
    "${status.label} · odc. $episodesWatched · ocena ${score ?: "—"}\n${notes.orEmpty()}"

@Composable
internal fun MigrationSettings(services: VaultServices, review: MigrationReview?, busy: Boolean) {
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    VaultCard(padding = PaddingValues(14.dp), spacing = 8.dp) {
        Text("Uzgodnij bibliotekę", style = MaterialTheme.typography.titleMedium)
        if (review == null) {
            Text("Sparuj telefon i pobierz bibliotekę z Huba. Do zatwierdzenia zmian wysyłka jest wstrzymana.")
            return@VaultCard
        }
        if (review.ambiguous) {
            Text("Sprzeczne identyfikatory. Usuń duplikaty na urządzeniu źródłowym i zsynchronizuj Hub ponownie. Wysyłka wstrzymana.")
            return@VaultCard
        }
        var show by remember(review) { mutableStateOf(false) }
        var local by remember(review) { mutableStateOf(emptySet<Int>()) }
        Text("Nowe wpisy z kopii: ${review.additions}. Konflikty: ${review.conflicts.size}. Wysyłka wstrzymana.")
        Button(enabled = !busy && !saving, onClick = { show=true }) { Text("Porównaj wersje") }
        if (error) Text("Nie zapisano wyboru. Sprawdź najnowszy podgląd i ponów próbę.")
        if (show) AlertDialog(
            onDismissRequest = { show=false },
            title = { Text("Zachowaj wybrane wersje") },
            text = {
                LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    item {
                        Text("Dodamy ${review.additions} wpisów. Pojedyncza ocena zostaje zawsze. Pozostałe pola zastąpi wybrana wersja.")
                        TextButton(onClick={ local=review.conflicts.toSet() }) { Text("Wszystkie z kopii") }
                        TextButton(onClick={ local=emptySet() }) { Text("Wszystkie z Huba") }
                    }
                    items(review.conflicts) { i ->
                        val row = review.rows[i]
                        val hub = review.hubAt(i)
                        Text(row.title,style=MaterialTheme.typography.titleSmall)
                        Text("Kopia · ${row.summary()}")
                        Text("Hub · ${hub.title} · ${hub.summary()}")
                        Row {
                            FilterChip(i in local,{local=local+i},{Text("Kopia")})
                            Spacer(Modifier.width(8.dp))
                            FilterChip(i !in local,{local=local-i},{Text("Hub")})
                        }
                    }
                }
            },
            dismissButton = { TextButton(onClick={ show=false }) { Text("Wróć") } },
            confirmButton = {
                TextButton(enabled=!busy && !saving,onClick={
                    val choices = local
                    saving=true
                    error=false
                    show=false
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { services.repository.resolveMigration(review,choices) }
                            services.scheduleOutbox()
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { error=true }
                        finally { saving=false }
                    }
                }) { Text("Zatwierdź i wyślij") }
            },
        )
    }
}
