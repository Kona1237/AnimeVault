package pl.jankonkol.animevault.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.launch

@Composable
internal fun GraniteSettings() {
    val ctx = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf(Granite.installed(ctx)) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    fun change(action: suspend () -> Unit) {
        busy = true
        scope.launch {
            error = runCatching { action() }.isFailure
            installed = Granite.installed(ctx)
            busy = false
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
        if (files.isNotEmpty()) change {
            Granite.install(ctx,files.map { uri -> { checkNotNull(ctx.contentResolver.openInputStream(uri)) } })
        }
    }
    VaultCard {
        Text("Szukanie po znaczeniu",style = MaterialTheme.typography.titleMedium)
        Text(if (installed) (if (Granite.mini(ctx)) "MiniLM · 129 MiB" else if (Granite.e5(ctx)) "Multilingual E5 · 129 MiB" else "Granite · 117,5 MiB") + " · Wpisz pytanie w bibliotece i wybierz „Połącz tekst i znaczenie”. Pierwsze indeksowanie może potrwać."
             else "Wybierz tokenizer.json razem z modelem. Do wyszukiwania między językami wybierz paraphrase-multilingual-MiniLM-L12-v2 (Xenova, model_quantized.onnx, 162 MiB). Dla polskich opisów polecamy multilingual-e5-small (Xenova, model_quantized.onnx, 162 MiB wolnego miejsca). Możesz też wybrać Granite 97M multilingual r2 ONNX (model_int8.onnx, 150 MiB).")
        if (error) Text("Sprawdź wersję obu plików i wolne miejsce. Wyszukiwanie tekstowe działa dalej.")
        if (busy) LinearProgressIndicator()
        else if (installed) {
            IndexControls()
            TextButton(onClick = { change {
                IndexWorker.schedule(ctx, false)
                IndexWorker.cancel(ctx)
                Granite.release(ctx, true)
            } }) { Text("Usuń model i indeks") }
        }
        else TextButton(onClick = { pick.launch(arrayOf("*/*")) }) { Text("Wybierz dwa pliki") }
    }
}

@Composable
private fun IndexControls() {
    val ctx = LocalContext.current.applicationContext
    val jobs = remember(ctx) {
        WorkManager.getInstance(ctx).getWorkInfosForUniqueWorkFlow(IndexWorker.WORK_NAME)
    }
    val infos by jobs.collectAsStateWithLifecycle(initialValue = emptyList())
    val job = infos.firstOrNull { !it.state.isFinished } ?: infos.firstOrNull()
    val active = job != null && !job.state.isFinished
    val automatic = job?.tags?.contains(IndexWorker.AUTOMATIC) == true
    val running = job?.state == WorkInfo.State.RUNNING
    val data = if (running) job?.progress else job?.outputData
    val done = data?.getInt("done", 0) ?: 0
    val total = data?.getInt("total", 0) ?: 0
    var paused by remember(ctx) { mutableStateOf(IndexWorker.paused(ctx)) }
    var scheduled by remember(ctx) { mutableStateOf(IndexWorker.scheduled(ctx)) }

    Text("Indeksowanie biblioteki", style = MaterialTheme.typography.titleSmall)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Raz dziennie podczas ładowania", Modifier.weight(1f))
        Switch(checked = scheduled, onCheckedChange = {
            IndexWorker.schedule(ctx, it)
            scheduled = it
        })
    }
    Text(when {
        paused -> "Pauza. Wznowienie wykorzysta zapisane bloki. Do tego czasu harmonogram jest wstrzymany."
        running && total > 0 -> "Indeksowanie · $done z $total"
        running -> "Przygotowywanie indeksu…"
        active && automatic -> "Oczekuje na ładowanie i uruchomienie przez Androida."
        active -> "W kolejce do indeksowania."
        job?.state == WorkInfo.State.SUCCEEDED -> "Zindeksowano $done wpisów."
        job?.state == WorkInfo.State.CANCELLED -> "Anulowano ostatnie zadanie."
        job?.state == WorkInfo.State.FAILED -> when (data?.getString("error")) {
            "space" -> "Brak miejsca na indeks. Zwolnij miejsce i uruchom indeksowanie ponownie."
            "model" -> "Brak modelu. Zainstaluj go ponownie."
            else -> "Indeksowanie nie powiodło się. Spróbuj ponownie."
        }
        else -> "Indeks powstaje lokalnie. Podczas pracy możesz wyszukiwać tekstowo."
    })
    if (running && !paused) {
        if (total > 0) LinearProgressIndicator(
            progress = { (done.toFloat() / total).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        ) else LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    Row {
        when {
            paused -> TextButton(onClick = {
                IndexWorker.resume(ctx)
                paused = false
            }) { Text("Wznów teraz") }
            !active || (!running && automatic) ->
                TextButton(onClick = { IndexWorker.startNow(ctx) }) { Text("Uruchom teraz") }
        }
        if (active && !paused) TextButton(onClick = {
            IndexWorker.pause(ctx)
            paused = true
        }) { Text("Pauza") }
        if (active || paused) TextButton(onClick = {
            IndexWorker.cancel(ctx)
            paused = false
        }) { Text("Anuluj") }
    }
}
