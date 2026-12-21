package pl.jankonkol.animevault.ui

import android.content.Context
import android.net.Uri
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.*
import pl.jankonkol.animevault.VaultServices
import pl.jankonkol.animevault.data.EncryptedPortable
import pl.jankonkol.animevault.data.PortableLibrary

@Composable
internal fun PortableSettings(services: VaultServices) {
    val context = LocalContext.current.applicationContext
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    var picking by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf<Uri?>(null) }
    var sealedCopy by remember { mutableStateOf<ByteArray?>(null) }
    var busy by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<PortableLibrary.Preview?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    fun pick(launchPicker: () -> Unit) {
        if (picking || preview != null) return
        picking = true
        message = null
        try {
            launchPicker()
        } catch (_: Exception) {
            picking = false
            sealedCopy = null
            message = "Nie udało się otworzyć wyboru pliku."
        }
    }

    fun runOperation(failure: String, password: CharArray? = null, operation: suspend () -> String?) {
        if (busy) {
            password?.fill('\u0000')
            return
        }
        busy = true
        message = null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                operation()?.let { message = it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = failure
            } finally {
                password?.fill('\u0000')
                busy = false
            }
        }
    }

    val export = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        picking = false
        val bytes = sealedCopy
        sealedCopy = null
        if (uri != null && bytes == null) {
            message = "Kopia wygasła. Ponów eksport."
        } else if (uri != null && bytes != null) {
            runOperation("Nie udało się zapisać kopii. Plik może być niepełny.") {
                withContext(Dispatchers.IO) {
                    writeDocument(resolver,uri,bytes)
                }
                "Zapisano zaszyfrowaną kopię biblioteki."
            }
        }
    }
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        picking = false
        source = uri
    }

    val input = source
    if (exporting || input != null) {
        BackupPasswordDialog(
            creating = input == null,
            dismiss = { exporting = false; source = null },
        ) { password ->
            exporting = false
            source = null
            if (input == null) {
                runOperation("Nie udało się zaszyfrować kopii.", password) {
                    sealedCopy = withContext(Dispatchers.IO) {
                        val bytes = exportProfile(context,services.repository)
                        try {
                            EncryptedPortable.seal(bytes, password)
                        } finally {
                            bytes.fill(0)
                        }
                    }
                    pick { export.launch("AnimeVault.avlib") }
                    null
                }
            } else {
                runOperation("Sprawdź hasło i plik. Wymagana jest zaszyfrowana kopia AVLIB02.", password) {
                    preview = withContext(Dispatchers.IO) {
                        readDocument(resolver,input,password)
                    }
                    null
                }
            }
        }
    }

    val enabled = !picking && !busy && preview == null && !exporting && source == null
    VaultCard(padding = PaddingValues(14.dp), spacing = 6.dp) {
        Text("Kopia biblioteki", style = MaterialTheme.typography.titleMedium)
        Text("Zaszyfrowana kopia .avlib (AVLIB02) zawiera tytuły, oceny, postęp, status, notatki, tagi, język tytułów i wagi rekomendacji. Nie zawiera kluczy ani danych parowania.")
        Text("Do odczytu potrzebujesz hasła. Starsze zaszyfrowane kopie AVLIB02 działają bez nowych ustawień. Jawne AVLIB01 są odrzucane.")
        Text("Przywróć kopię na nowym urządzeniu z pustą biblioteką przed parowaniem. Istniejące dane nie zostaną nadpisane.")
        OutlinedButton(enabled = enabled, onClick = { exporting = true }) {
            Text("Eksportuj kopię")
        }
        OutlinedButton(enabled = enabled, onClick = { pick { importFile.launch(arrayOf("*/*")) } }) {
            Text("Wybierz kopię do przywrócenia")
        }
        if (busy) LinearProgressIndicator()
        message?.let { Text(it) }
    }

    preview?.let { candidate ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text("Przywrócić bibliotekę?") },
            text = { Text("Liczba wpisów: ${candidate.count}\nZ oceną: ${candidate.rated}\n\nPrzywracanie wymaga pustej biblioteki i braku parowania.") },
            dismissButton = {
                TextButton(onClick = { preview = null }) { Text("Anuluj") }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (preview === candidate && !busy) {
                        preview = null
                        runOperation("Nie udało się przywrócić biblioteki.") {
                            try {
                                withContext(Dispatchers.IO) { services.restorePortable(candidate) }
                                "Przywrócono bibliotekę. W Ustawieniach sparuj urządzenie ponownie i zatwierdź uzgodnienie."
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: IllegalStateException) {
                                "Kopię można przywrócić tylko na nowym, niesparowanym urządzeniu z pustą biblioteką."
                            }
                        }
                    }
                }) { Text("Przywróć") }
            },
        )
    }
}

private fun passwordField(context: Context, label: String) = EditText(context).apply {
    hint = label
    isSaveEnabled = false
    isSaveFromParentEnabled = false
    if (android.os.Build.VERSION.SDK_INT >= 30) {
        importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
    }
    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
        InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    setSingleLine()
    // One extra character makes overlong pasted passwords fail instead of silently truncating.
    filters = arrayOf(InputFilter.LengthFilter(EncryptedPortable.MAX_PASSWORD + 1))
}

private fun EditText.takePassword(): CharArray {
    val value = text
    return CharArray(value.length).also {
        value.getChars(0, value.length, it, 0)
        value.clear()
    }
}

@Composable
internal fun BackupPasswordDialog(creating: Boolean, dismiss: () -> Unit, submit: (CharArray) -> Unit) {
    val context = LocalContext.current
    PrivateBatchContent { PasswordPrompt(context, creating, dismiss, submit) }
}

@Composable
private fun PasswordPrompt(context: Context, creating: Boolean, dismiss: () -> Unit, submit: (CharArray) -> Unit) {
    val first = remember { passwordField(context, "Hasło kopii") }
    val repeat = remember { if (creating) passwordField(context, "Powtórz hasło") else null }
    var error by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            first.text.clear()
            repeat?.text?.clear()
        }
    }
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = dismiss,
        title = { Text(if (creating) "Ustaw hasło kopii" else "Otwórz kopię") },
        text = {
            PrivateBatchContent {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (creating) {
                        Text("Użyj unikalnej frazy z kilku losowych słów. Minimum 15 znaków bez spacji, w tym 6 różnych, maksymalnie 128 znaków. Hasła nie można odzyskać.")
                    }
                    AndroidView(factory = { first })
                    if (repeat != null) AndroidView(factory = { repeat })
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Anuluj") } },
        confirmButton = {
            TextButton(onClick = {
                val password = first.takePassword()
                val confirmation = repeat?.takePassword()
                error = when {
                    !EncryptedPortable.strong(password) -> "Hasło nie spełnia wymagań kopii."
                    confirmation != null && !password.contentEquals(confirmation) -> "Hasła różnią się."
                    else -> null
                }
                confirmation?.fill('\u0000')
                if (error == null) submit(password) else password.fill('\u0000')
            }) { Text(if (creating) "Szyfruj" else "Otwórz") }
        },
    )
}
