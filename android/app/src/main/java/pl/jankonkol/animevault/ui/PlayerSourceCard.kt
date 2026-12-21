package pl.jankonkol.animevault.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import java.util.UUID
import kotlinx.coroutines.*
import pl.jankonkol.animevault.Event
import pl.jankonkol.animevault.ResumeConsent
import pl.jankonkol.animevault.ResumeTransfer
import pl.jankonkol.animevault.ResumeOptions
import pl.jankonkol.animevault.Telemetry
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import pl.jankonkol.animevault.PlayerActivity
import pl.jankonkol.animevault.mediaOrigin
import pl.jankonkol.animevault.allowedSubtitle

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun PlayerSourceCard() {
    val context = LocalContext.current
    var url by remember { mutableStateOf("") }
    val subtitles = remember { mutableStateMapOf("pl" to "", "en" to "") }
    val valid = mediaOrigin(url) != null
    val scope = rememberCoroutineScope()
    val resolver = context.contentResolver
    var consent by remember { mutableStateOf(false) }
    var id by remember { mutableStateOf("") }
    var mask by remember(id, consent) { mutableIntStateOf(0) }
    val session = remember(context, id, consent, mask) { ResumeTransfer.authorized(context, id, consent, mask) }
    val validId = session != null
    DisposableEffect(session) { onDispose { session?.revoke() } }
    var review by remember { mutableStateOf<ResumeConsent.Review?>(null) }
    var message by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf<Uri?>(null) }
    var sealed by remember { mutableStateOf<ByteArray?>(null) }
    val idle = !busy && !picking && !creating && source == null && review == null

    fun pick(action: () -> Unit) {
        if (!validId || picking) return
        picking = true
        message = ""
        try {
            action()
        } catch (_: Exception) {
            picking = false
            sealed = null
            message = "Nie można otworzyć wyboru pliku."
        }
    }

    fun runOperation(password: CharArray? = null, action: suspend (ResumeTransfer) -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            busy = true
            message = ""
            try {
                val grant = requireNotNull(session)
                action(grant)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "Operacja nie powiodła się. Sprawdź ID, zapisaną pozycję, hasło i plik."
            } finally {
                password?.fill('\u0000')
                busy = false
            }
        }
    }

    val save = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val packet = sealed
        sealed = null
        val destination = if (picking) session?.selected(uri) else null
        picking = false
        if (destination != null && packet != null) {
            runOperation {
                withContext(Dispatchers.IO) {
                    Telemetry.trace(Event.SAVE) { writeDocument(resolver, destination, packet) }
                }
                message = "Zapisano zaszyfrowaną pozycję."
            }
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (picking) source = session?.selected(uri)
        picking = false
    }

    val input = source
    if (validId && (creating || input != null)) {
        BackupPasswordDialog(
            creating = input == null,
            dismiss = { creating = false; source = null },
        ) { password ->
            creating = false
            source = null
            runOperation(password) { grant ->
                if (input == null) {
                    sealed = withContext(Dispatchers.IO) { grant.export(password) }
                    pick { save.launch("AnimeVault.avpos") }
                } else {
                    review = withContext(Dispatchers.IO) {
                        grant.preview(password) { checkNotNull(resolver.openInputStream(input)) }
                    }
                }
            }
        }
    }

    fun revoke() {
        session?.revoke()
        review?.reject()
        review = null
        source = null
        sealed = null
        creating = false
        consent = false
        id = ""
        message = "Cofnięto zgodę. Lokalne pozycje pozostały bez zmian."
    }

    review?.let { decision ->
        val deleting = decision.incomingMs == null
        fun reject() {
            decision.reject()
            review = null
            message = "Bez zmian."
        }
        fun time(ms: Long?) = if (ms == null) "brak" else
            java.lang.String.format(java.util.Locale.ROOT, "%d:%02d.%03d", ms / 60000, ms / 1000 % 60, ms % 1000)
        AlertDialog(
            onDismissRequest = { reject() },
            title = { Text(when {
                deleting -> "Usunąć lokalną pozycję?"
                decision.localMs != null -> "Porównaj zapisane pozycje"
                else -> "Podgląd importu"
            }) },
            text = {
                Text(if (deleting) "Pozycja ${time(decision.localMs)} dla wybranego ID zostanie usunięta tylko na tym urządzeniu."
                else "Lokalnie: ${time(decision.localMs)}\nW pliku: ${time(decision.incomingMs)}\nPo zatwierdzeniu: ${time(decision.resultMs)}\n" +
                    if (decision.changes) "Wygrywa nowsza zmiana, a przy remisie dalsza pozycja."
                    else "Zapis lokalny pozostanie bez zmian.")
            },
            confirmButton = {
                TextButton(onClick = {
                    review = null
                    runOperation {
                        val changed = withContext(Dispatchers.IO) { decision.approve() }
                        message = when {
                            !changed -> "Zachowano pozycję lokalną."
                            deleting -> "Usunięto lokalną pozycję."
                            else -> "Wczytano pozycję. Podaj aktualny adres i wybierz Odtwórz."
                        }
                    }
                }) { Text(if (deleting) "Usuń" else "Zatwierdź") }
            },
            dismissButton = {
                TextButton(onClick = { reject() }) { Text("Odrzuć") }
                TextButton(onClick = { revoke() }) { Text("Cofnij zgodę") }
            },
        )
    }

    VaultCard(padding = PaddingValues(14.dp), spacing = 6.dp) {
        Text("Odtwarzacz", style = MaterialTheme.typography.titleMedium)
        Text("Własne lub licencjonowane MP4 i HLS (.m3u8) z storage.googleapis.com lub test-streams.mux.dev. Wszystkie segmenty muszą pochodzić z tego samego hosta.")
        OutlinedTextField(value = url, onValueChange = { url = it.trim().take(4096) },
            label = { Text("Adres HTTPS") }, singleLine = true, isError = url.isNotEmpty() && !valid)
        Text("Opcjonalne napisy WebVTT z tego samego hosta co film.", style = MaterialTheme.typography.bodySmall)
        for (language in listOf("pl", "en")) {
            val value = subtitles.getValue(language)
            OutlinedTextField(value = value, onValueChange = { subtitles[language] = it.trim().take(4096) },
                label = { Text("Napisy ${language.uppercase()} (.vtt)") }, singleLine = true,
                isError = value.isNotEmpty() && !allowedSubtitle(url, value))
        }
        Text("Pozycja na innym urządzeniu", style = MaterialTheme.typography.titleSmall)
        Text("Zaznacz zgodę na obu urządzeniach. Zapis dotyczy podanego ID. Plik zawiera ID, licznik zmian, pozycję i opcjonalnie wybrane ustawienia. Nie zawiera adresów. Przekaż hasło osobno.")
        FilterChip(selected = consent, enabled = idle, onClick = {
            if (consent) revoke() else {
                consent = true
                message = ""
            }
        }, label = { Text(if (consent) "Zgoda włączona · wyłącz" else "Zezwól na zapis i przenoszenie pozycji") })
        if (consent) {
            Text("Utwórz ID raz dla materiału. Zachowaj je i wklej na drugim urządzeniu, także po zmianie adresu. Po powrocie z odtwarzacza wybierz eksport.")
            OutlinedTextField(value = id, enabled = idle, singleLine = true,
                onValueChange = { id = it.trim().lowercase().take(37); message = "" },
                label = { Text("ID materiału (UUID v4)") }, isError = id.isNotEmpty() && !validId)
            OutlinedButton(enabled = idle, onClick = {
                id = UUID.randomUUID().toString()
                message = "Zachowaj to ID przed odtwarzaniem."
            }) { Text("Utwórz nowe ID") }
            OutlinedButton(enabled = idle && validId, onClick = {
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(
                    ClipData.newPlainText("ID materiału", id))
            }) { Text("Kopiuj ID") }
            if (validId) {
                Text("Wybierz osobno przed odtwarzaniem, eksportem i importem. Odtwarzacz zapisze tylko zaznaczone ustawienia. Bez zaznaczeń przeniesiesz samą pozycję.")
                for ((bit, label) in listOf(
                    ResumeOptions.AUDIO to "Język audio",
                    ResumeOptions.TEXT to "Napisy (język lub wyłączone)",
                    ResumeOptions.DESCRIPTION to "Audiodeskrypcja",
                )) {
                    FilterChip(selected = mask and bit != 0, enabled = idle,
                        onClick = { mask = mask xor bit }, label = { Text(label) })
                }
            }
            OutlinedButton(enabled = idle && validId, onClick = { creating = true }) {
                Text("Eksportuj pozycję")
            }
            OutlinedButton(enabled = idle && validId, onClick = { pick { open.launch(arrayOf("*/*")) } }) {
                Text("Importuj pozycję")
            }
            OutlinedButton(enabled = idle && validId, onClick = {
                runOperation { grant -> review = withContext(Dispatchers.IO) { grant.previewDelete() } }
            }) { Text("Usuń pozycję lokalną") }
            BatchTransfer(enabled = idle)
            if (busy) LinearProgressIndicator()
        }
        if (message.isNotEmpty()) Text(message)
        Button(enabled = idle && (!consent || validId) && valid && subtitles.values.all { it.isEmpty() || allowedSubtitle(url, it) }, onClick = {
            context.startActivity(Intent(context, PlayerActivity::class.java).putExtra("source", url).apply {
                if (consent && validId) {
                    putExtra(ResumeTransfer.EXTRA_ID, id)
                    putExtra(ResumeTransfer.EXTRA_CONSENT, true)
                    putExtra(ResumeTransfer.EXTRA_OPTIONS, mask)
                }
                subtitles.forEach { (lang, value) -> putExtra("vtt-$lang", value) }
            })
            subtitles.keys.toList().forEach { subtitles[it] = "" }
            url = ""
        }) { Text("Odtwórz") }
    }
}
