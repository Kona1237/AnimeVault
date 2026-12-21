package pl.jankonkol.animevault.ui

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.activity.ComponentActivity
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.*
import pl.jankonkol.animevault.Event
import pl.jankonkol.animevault.ResumeBatch
import pl.jankonkol.animevault.ResumeBatch.Choice
import pl.jankonkol.animevault.ResumeOptions
import pl.jankonkol.animevault.ResumeTransfer
import pl.jankonkol.animevault.Telemetry

// The root survives removal of the settings LazyColumn item. Only the active
// review belongs to the Activity's non-configuration store.
private val LocalBatchModel = staticCompositionLocalOf<BatchReviewModel> { error("Missing review host") }

@Composable
internal fun PrivateBatchContent(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSaveableStateRegistry provides null, content = content)
}

@Composable
internal fun BatchReviewHost(activity: ComponentActivity, content: @Composable () -> Unit) {
    val model = remember(activity) { ViewModelProvider(activity)[BatchReviewModel::class.java] }
    CompositionLocalProvider(LocalBatchModel provides model) { content() }
    model.pending?.let { draft ->
        PrivateBatchContent {
            BatchPanel(false, emptyList(), draft.review, draft.choices, model.saving,
                cancel = { model.discard(draft) }, confirm = { model.approve(draft) })
        }
    }
    model.result?.let { message ->
        AlertDialog(onDismissRequest = model::acknowledge,
            text = { Text(message) },
            confirmButton = { TextButton(onClick = model::acknowledge) { Text("OK") } })
    }
}

@Composable
internal fun BatchTransfer(enabled: Boolean) {
    var exporting by remember { mutableStateOf<Boolean?>(null) }
    var result by remember { mutableStateOf("") }
    Text("Paczka do 100 pozycji. Wybierz ustawienia oddzielnie dla każdego ID. Przekaż hasło osobno.")
    OutlinedButton(enabled = enabled && exporting == null, onClick = { exporting = true }) {
        Text("Eksportuj wiele pozycji")
    }
    OutlinedButton(enabled = enabled && exporting == null, onClick = { exporting = false }) {
        Text("Importuj wiele pozycji")
    }
    if (result.isNotEmpty()) Text(result)
    exporting?.let { mode ->
        PrivateBatchContent {
            BatchDialog(mode) { message -> exporting = null; result = message }
        }
    }
}

@Composable
private fun BatchDialog(export: Boolean, finish: (String) -> Unit) {
    val context = LocalContext.current
    val model = LocalBatchModel.current
    val resolver = context.applicationContext.contentResolver
    val scope = rememberCoroutineScope()
    val batch = remember(context) { checkNotNull(ResumeTransfer.batch(context.applicationContext, true)) }
    val choices = remember { mutableStateMapOf<String, Choice>() }
    var ids by remember { mutableStateOf(emptyList<String>()) }
    var handedOff by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf<Uri?>(null) }
    var packet by remember { mutableStateOf<ByteArray?>(null) }
    var passwordPrompt by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    DisposableEffect(batch) {
        onDispose {
            if (!handedOff) batch.revoke()
            packet?.fill(0)
        }
    }

    fun cancel() {
        if (!busy) finish("Anulowano. Lokalne pozycje pozostały bez zmian.")
    }
    fun perform(password: CharArray? = null, block: suspend () -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            busy = true
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                finish("Operacja nie powiodła się. Sprawdź plik i hasło. Po lokalnej zmianie ponów podgląd.")
            } finally {
                password?.fill('\u0000')
                busy = false
            }
        }
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val bytes = packet
        packet = null
        picking = false
        if (uri?.scheme != ContentResolver.SCHEME_CONTENT || bytes == null) cancel()
        else perform {
            withContext(Dispatchers.IO) {
                Telemetry.trace(Event.SAVE) { writeDocument(resolver, uri, bytes) }
            }
            finish("Zapisano zaszyfrowaną paczkę.")
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (picking && uri?.scheme == ContentResolver.SCHEME_CONTENT) {
            source = uri
            passwordPrompt = true
        } else cancel()
        picking = false
    }
    LaunchedEffect(batch) {
        perform {
            if (export) ids = withContext(Dispatchers.IO) { batch.available() }
            else {
                picking = true
                open.launch(arrayOf("*/*"))
            }
        }
    }

    if (passwordPrompt) {
        BackupPasswordDialog(creating = export, dismiss = { cancel() }) { password ->
            passwordPrompt = false
            perform(password) {
                if (export) {
                    val selection = choices.toMap().mapNotNull { (id, value) ->
                        (value as? Choice.Import)?.let { id to it.mask }
                    }.toMap()
                    packet = withContext(Dispatchers.IO) { batch.export(selection, password) }
                    picking = true
                    save.launch("AnimeVault.avbatch")
                } else {
                    val uri = checkNotNull(source)
                    source = null
                    var candidate: ResumeBatch.Review? = null
                    try {
                        withContext(Dispatchers.IO) {
                            candidate = batch.preview(password) { checkNotNull(resolver.openInputStream(uri)) }
                        }
                        currentCoroutineContext().ensureActive()
                        model.attach(batch, checkNotNull(candidate))
                        handedOff = true
                        finish("")
                    } finally {
                        // Cancellation may win after preview returns but before dispatch to Main.
                        if (!handedOff) candidate?.reject()
                    }
                }
            }
        }
        return
    }
    if (picking) return
    BatchPanel(export, ids, null, choices, busy, ::cancel) { passwordPrompt = true }
}

@Composable
private fun BatchPanel(
    export: Boolean,
    ids: List<String>,
    review: ResumeBatch.Review?,
    choices: MutableMap<String, Choice>,
    busy: Boolean,
    cancel: () -> Unit,
    confirm: () -> Unit,
) {
    val selected = choices.values.count { it is Choice.Import }
    Dialog(onDismissRequest = { cancel() }, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        PrivateBatchContent {
            Surface(shape = MaterialTheme.shapes.large) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(if (export) "Eksport • wybrano $selected/100" else
                        "Import • wybrano $selected • konflikty ${review?.items?.count { it.conflict } ?: 0}",
                        style = MaterialTheme.typography.titleMedium)
                    if (busy) {
                        LinearProgressIndicator()
                        return@Column
                    }
                    if (export && ids.isEmpty()) Text("Brak zapisanych pozycji.")
                    if (review != null) Text("Rozstrzygnij każdą pozycję. Niewybrane ustawienia pozostaną bez zmian.",
                        style = MaterialTheme.typography.bodySmall)
                    LazyColumn(Modifier.weight(1f, fill = false).testTag("batch-list")) {
                        if (export) itemsIndexed(ids) { index, id ->
                            BatchRow(index, id, null, choices, selected < 100) { choices[id] = it }
                        } else if (review != null) itemsIndexed(review.items) { index, row ->
                            BatchRow(index, row.id, row, choices, true) { choices[row.id] = it }
                        }
                    }
                    Button(
                        enabled = selected in 1..100 && (export || choices.size == review?.items?.size),
                        onClick = confirm,
                    ) { Text(if (export) "Ustaw hasło" else "Zatwierdź wybrane") }
                    TextButton(onClick = { cancel() }) { Text("Anuluj") }
                }
            }
        }
    }
}

private fun ResumeBatch.Point.summary() = buildString {
    append(java.lang.String.format(java.util.Locale.ROOT, "%d:%02d.%03d", ms / 60000, ms / 1000 % 60, ms % 1000))
    options.audio?.let { append(" • audio $it") }
    options.captions?.let { append(" • napisy " + if (it == "off") "wyłączone" else it) }
    options.described?.let { append(" • audiodeskrypcja " + if (it) "tak" else "nie") }
}

@Composable
private fun BatchRow(index: Int, id: String, row: ResumeBatch.Item?, choices: Map<String, Choice>, canAdd: Boolean, decide: (Choice) -> Unit) {
    val choice = choices[id]
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        HorizontalDivider()
        Text(id, style = MaterialTheme.typography.labelLarge)
        if (row != null) {
            if (row.conflict) Text("Konflikt", color = MaterialTheme.colorScheme.error)
            Text("Lokalnie: " + (row.local?.summary() ?: "brak"))
            Text("W pliku: " + row.incoming.summary())
            FilterChip(modifier = Modifier.testTag("keep-$index"), selected = choice == Choice.Keep, onClick = { decide(Choice.Keep) },
                label = { Text(if (row.local == null) "Pomiń" else "Zachowaj lokalną") })
        }
        val take = choice as? Choice.Import
        FilterChip(modifier = Modifier.testTag("take-$index"), selected = take != null, enabled = canAdd || take != null,
            onClick = { decide(if (row == null && take != null) Choice.Keep else take ?: Choice.Import(0)) },
            label = { Text(if (row == null) "Dołącz pozycję" else "Przyjmij pozycję z pliku") })
        if (take != null) {
            val options = row?.incoming?.options
            for ((bit, label) in listOf(
                ResumeOptions.AUDIO to "Język audio",
                ResumeOptions.TEXT to "Napisy",
                ResumeOptions.DESCRIPTION to "Audiodeskrypcja",
            )) {
                val present = options == null || when (bit) {
                    ResumeOptions.AUDIO -> options.audio != null
                    ResumeOptions.TEXT -> options.captions != null
                    else -> options.described != null
                }
                if (present) FilterChip(modifier = Modifier.testTag("option-$index-$bit"), selected = take.mask and bit != 0,
                    onClick = { (choices[id] as? Choice.Import)?.let { decide(Choice.Import(it.mask xor bit)) } }, label = { Text(label) })
            }
        }
    }
}
