package pl.jankonkol.animevault.ui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import pl.jankonkol.animevault.data.*

@Composable
internal fun TagSuggestion(entry: LibraryEntry, approve: suspend (SuggestedTag) -> Unit) {
    val context = LocalContext.current.applicationContext
    val text = listOf(entry.synopsisPl, entry.englishSynopsis, entry.aiSummary).firstOrNull { !it.isNullOrBlank() } ?: return
    if (!remember(context) { Granite.installed(context) }) return
    val scope = rememberCoroutineScope()
    var tags by remember(entry.id,text) { mutableStateOf(emptyList<SuggestedTag>()) }
    var busy by remember(entry.id) { mutableStateOf(false) }
    var feedback by remember(entry.id,text) { mutableStateOf("") }
    VaultCard {
        Text("Lokalny tag z opisu", style = MaterialTheme.typography.titleMedium)

        if (busy) LinearProgressIndicator()
        else if (tags.isEmpty()) {
            TextButton(onClick = {
                busy = true
                feedback = ""
                scope.launch {
                    try {
                        tags = Granite.proposals(context,text).filterNot { choice ->
                            entry.tags.any { it.name.equals(choice.label,true) }
                        }
                        if (tags.isEmpty()) feedback = "Brak nowej propozycji."
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { feedback = "Nie udało się odczytać modelu." }
                    finally { busy = false }
                }
            }) { Text("Zaproponuj tagi") }
        } else {
            tags.forEach { candidate ->
                OutlinedButton(onClick = {
                    busy = true
                    scope.launch {
                        try {
                            approve(candidate)
                            feedback = "Zapisano tag: ${candidate.label}"
                            tags = tags - candidate
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { feedback = "Nie udało się zapisać tagu." }
                        finally { busy = false }
                    }
                }) { Text("Dodaj · ${candidate.label}") }
            }
            TextButton(onClick = { tags = emptyList(); feedback = "Pominięto pozostałe propozycje." }) {
                Text("Żadna z pozostałych")
            }
        }
        if (feedback.isNotBlank()) Text(feedback)
    }
}
