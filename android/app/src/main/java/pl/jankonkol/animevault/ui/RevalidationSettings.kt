package pl.jankonkol.animevault.ui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.LibraryStatus

@Composable
internal fun RevalidationSettings(
    entries: List<LibraryEntry>, budget: Int, enabled: Boolean, offline: Boolean,
    onRunning: (Boolean) -> Unit, onRefresh: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var mask by rememberSaveable { mutableIntStateOf(0) }
    var revision by remember { mutableIntStateOf(0) }
    var task by remember { mutableStateOf<Job?>(null) }
    var message by remember(mask) { mutableStateOf("") }
    var resume by rememberSaveable(mask) { mutableStateOf(false) }
    var done by remember { mutableIntStateOf(0) }
    var plan by remember(mask, revision, budget) { mutableStateOf<RevalidationPlan?>(null) }
    var failed by remember(mask, revision, budget) { mutableStateOf(false) }
    LaunchedEffect(mask, revision, budget, enabled) {
        if (mask == 0 || !enabled) return@LaunchedEffect
        plan = null
        failed = false
        try {
            val disk = VaultCoverCache.loader(context).diskCache as TripCoverDisk
            plan = revalidationPlan(entries, mask, disk::unverifiedBytes)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        } catch (_: LinkageError) {
            failed = true
        }
    }
    HorizontalDivider()
    Text("Potwierdź miniatury bez znanej sumy", style = MaterialTheme.typography.titleSmall)
    Text("Wybierz listy. Pobierzemy przez Wi-Fi tylko zapisane obrazy bez sumy odniesienia. " +
        "Wspólne miniatury liczymy raz. Pozostań na tym ekranie do zakończenia.")
    LibraryStatus.entries.forEach { status ->
        val bit = 1 shl status.ordinal
        FilterChip(selected = mask and bit != 0, enabled = task == null,
            onClick = { mask = mask xor bit }, label = { Text(status.label) })
    }
    val preview = plan
    when {
        task != null -> {
            Text("Potwierdzono · $done z ${preview?.keys?.size ?: 0}")
            LinearProgressIndicator()
            TextButton(onClick = { task?.cancel() }) { Text("Anuluj potwierdzanie") }
        }
        offline -> Text("Wyłącz tryb tylko zapisanych okładek, aby ponownie pobrać obrazy.")
        mask == 0 -> Unit
        !enabled -> Text("Najpierw zakończ bieżące pobieranie lub zmianę planu.")
        failed -> Text("Nie można odczytać pamięci. Sprawdź wolne miejsce.")
        preview == null -> Text("Obliczanie kosztu…")
        preview.keys.isEmpty() -> Text("Na tych listach nie ma miniatur wymagających potwierdzenia.")
        else -> {
            Text("Do pobrania · ${preview.keys.size} · około %.2f MiB".format(preview.estimate / COVER_MIB.toDouble()))
            Text("Szacunek według zapisanych obrazów. Rozmiar może się zmienić. Limit pamięci · $budget MiB.")
            Button(onClick = {
                if (task != null) return@Button
                done = 0
                message = ""
                onRunning(true)
                val operation = scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        val outcome = revalidateOnWifi(context, preview, budget * COVER_MIB) { done = it }
                        resume = outcome != CoverOutcome.COMPLETE
                        message = when (outcome) {
                            CoverOutcome.COMPLETE -> "Potwierdzono miniatury · $done."
                            CoverOutcome.PAUSED -> "Wstrzymano. Sprawdź Wi-Fi i wznów."
                            CoverOutcome.SPACE -> "Zwolnij miejsce na urządzeniu i wznów."
                            CoverOutcome.BUDGET -> "Zwiększ limit pamięci i wznów."
                            CoverOutcome.FAILED -> "Nie udało się potwierdzić obrazu. Spróbuj ponownie."
                        }
                    } catch (e: CancellationException) {
                        resume = true
                        message = "Anulowano. Przy wznowieniu pominiemy potwierdzone miniatury."
                        throw e
                    } catch (_: Exception) {
                        resume = true
                        message = "Przerwano pobieranie. Sprawdź pamięć i połączenie Wi-Fi."
                    } finally {
                        task = null
                        onRunning(false)
                        revision++
                        onRefresh()
                    }
                }
                task = operation
                operation.start()
            }) { Text(if (resume) "Wznów przez Wi-Fi" else "Pobierz ponownie przez Wi-Fi") }
        }
    }
    if (message.isNotEmpty()) Text(message)
    if (enabled && mask != 0) TextButton(onClick = { revision++ }) { Text("Przelicz koszt") }
}
