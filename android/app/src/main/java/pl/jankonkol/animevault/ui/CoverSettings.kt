package pl.jankonkol.animevault.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.*
import pl.jankonkol.animevault.Event
import pl.jankonkol.animevault.Telemetry
import pl.jankonkol.animevault.data.LibraryStatus

@Composable
internal fun CoverSettings(vault: pl.jankonkol.animevault.data.LocalVaultRepository.VaultView, paired: Boolean, send: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val jobs = remember(context) {
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(CoverWorker.WORK_NAME)
    }
    val infos by jobs.collectAsStateWithLifecycle(initialValue = null)
    val job = infos?.firstOrNull { !it.state.isFinished } ?: infos?.firstOrNull()
    val active = job != null && !job.state.isFinished
    val running = job?.state == WorkInfo.State.RUNNING
    val data = if (running) job?.progress else job?.outputData
    val done = data?.getInt("done", 0) ?: 0
    val total = data?.getInt("total", 0) ?: 0
    var offline by VaultCoverCache.offline(context)
    var paused by remember { mutableStateOf(CoverWorker.paused(context)) }
    var status by rememberSaveable { mutableStateOf(CoverWorker.status(context)) }
    val prefs = remember(context) { context.getSharedPreferences("covers", 0) }
    var applied by remember { mutableStateOf(prefs.coverPolicy()) }
    var draft by remember { mutableStateOf(applied) }
    var release by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf("") }
    val entries = vault.bundle.libraryEntries
    val budget = applied.mib
    val pending = draft != applied || release
    var usage by remember { mutableStateOf("Sprawdzanie…") }
    val clearing = CoverWorker.clearing
    var clearFailed by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var validating by remember(entries) { mutableStateOf(false) }
    val ready = !validating && infos != null && !clearing && !applying
    val editable = ready && !active && !paused
    var preview by remember(entries, draft, release, revision, editable) { mutableStateOf<CoverPreview?>(null) }
    var previewFailed by remember(entries, draft, release, revision, editable) { mutableStateOf(false) }
    LaunchedEffect(entries, draft, release, revision, editable) {
        if (!editable) return@LaunchedEffect
        val candidate = draft
        val free = release
        try {
            preview = withContext(Dispatchers.IO) {
                val disk = VaultCoverCache.loader(context).diskCache as TripCoverDisk
                disk.preview(entries, candidate, free)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            previewFailed = true
        } catch (_: LinkageError) {
            previewFailed = true
        }
    }
    fun stop(pause: Boolean) {
        CoverWorker.stop(context, pause)
        paused = pause
    }
    LaunchedEffect(offline, active) {
        if (offline && active && !paused && !clearing) stop(pause = true)
    }
    LaunchedEffect(clearing, job?.state, revision) {
        if (clearing) return@LaunchedEffect
        usage = withContext(Dispatchers.IO) {
            try {
                Telemetry.trace(Event.COVER_CACHE) {
                    val cache = checkNotNull(VaultCoverCache.loader(context).diskCache)
                    "%.1f / 64 MiB na dysku".format(cache.size / 1048576.0)
                }
            } catch (_: Exception) {
                "Nie udało się odczytać pamięci okładek"
            }
        }
    }
    VaultCard(padding = PaddingValues(14.dp), spacing = 6.dp) {
        Text("Okładki", style = MaterialTheme.typography.titleMedium)
        Text(usage)
        FilterChip(selected = offline, enabled = !clearing, onClick = {
            offline = !offline
            context.getSharedPreferences("covers", 0).edit().putBoolean("offline", offline).apply()
            if (offline && active && !paused) stop(pause = true)
            Telemetry.hit(Event.COVER_CACHE)
        }, label = { Text("Tylko zapisane okładki") })
        Text("Bez pobierania brakujących obrazów po włączeniu.", style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("Pobierz na później", style = MaterialTheme.typography.titleSmall)
        Text("Tylko przez Wi-Fi z dostępem do internetu. Po utracie sieci pobieranie poczeka na jej powrót.",
            style = MaterialTheme.typography.bodySmall)
        Box {
            var expanded by remember { mutableStateOf(false) }
            OutlinedButton(enabled = editable, onClick = { expanded = true }) {
                Text("Lista · ${status?.label ?: "Wszystkie"}")
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(text = { Text("Wszystkie") }, onClick = { status = null; expanded = false })
                LibraryStatus.entries.forEach { item ->
                    DropdownMenuItem(text = { Text(item.label) }, onClick = { status = item; expanded = false })
                }
            }
        }
        HorizontalDivider()
        Text("Zachowaj okładki z list", style = MaterialTheme.typography.titleSmall)
        Text("Ochrona obejmuje zapisane miniatury. Przy pobieraniu wszystkich list oznaczone mają pierwszeństwo. Wspólna okładka zajmuje miejsce tylko raz.",
            style = MaterialTheme.typography.bodySmall)
        LibraryStatus.entries.forEach { list ->
            val selected = list in draft.keep
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(checked = selected, enabled = editable, onCheckedChange = { keep ->
                    notice = ""
                    draft = draft.copy(keep = if (keep) draft.keep + list else draft.keep - list)
                })
                Text(list.label)
            }
        }
        Text("Limit pamięci · teraz $budget MiB", style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CoverWorker.budgets.forEach { mib ->
                FilterChip(selected = draft.mib == mib, enabled = editable, onClick = {
                    notice = ""
                    draft = draft.copy(mib = mib)
                },
                    label = { Text("$mib MiB") })
            }
        }
        FilterChip(selected = release, enabled = editable, onClick = {
            notice = ""
            release = !release
        }, label = { Text("Zwolnij miejsce z niechronionych list") })
        if (applying) LinearProgressIndicator() else if (editable) {
            val plan = preview
            when {
                previewFailed -> Text("Nie można obliczyć braków. Zmiana limitu jest zablokowana.",
                    color = MaterialTheme.colorScheme.error)
                plan == null -> Text("Obliczanie braków…")
                else -> {
                    Text("Chronione na dysku · ${plan.pinned - plan.protectedMissing} z ${plan.pinned}")
                    if (plan.reason == 0) {
                        Text("Po zmianie zabraknie ${plan.missing} z ${plan.total} miniatur z adresem.")
                        Text("Do usunięcia · ${plan.victims.size} niechronionych (%.1f MiB)".format(plan.bytes / 1048576.0))
                    }
                    plan.warning?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (pending) Button(enabled = plan.reason == 0, onClick = {
                        applying = true
                        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            try {
                                CoverWorker.applyPreview(context, plan)
                                release = false
                                notice = "Zapisano plan. Usunięte miniatury · ${plan.victims.size}."
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                notice = "Nie udało się potwierdzić całej zmiany. Sprawdź aktualny podgląd."
                            } finally {
                                applied = prefs.coverPolicy()
                                revision++
                                applying = false
                            }
                        }
                    }) { Text("Zastosuj plan · ${draft.mib} MiB") }
                }
            }
            TextButton(onClick = { revision++; notice = "" }) { Text("Odśwież podgląd") }
            if (pending) TextButton(onClick = {
                draft = applied
                release = false
                notice = ""
            }) { Text("Odrzuć zmiany") }
        }
        if (notice.isNotEmpty()) Text(notice)
        val (stored, planned) = CoverWorker.checkpoint(context)
        if ((paused || (active && !running)) && planned > 0) {
            Text("Ostatni zapis · $stored z $planned", style = MaterialTheme.typography.bodySmall)
        }
        val message = when {
            clearing -> "Czyszczenie pamięci…"
            paused && offline -> "Pauza. Wyłącz tryb tylko zapisanych okładek, aby wznowić."
            paused -> "Pauza. Wznowienie pominie zapisane okładki."
            running && total > 0 -> "W pamięci · $done z $total"
            running -> "Przygotowywanie pobierania…"
            active -> "W kolejce. Oczekiwanie na Wi-Fi z internetem i uruchomienie przez system."
            job?.state == WorkInfo.State.FAILED -> "Nie udało się pobrać wszystkich okładek."
            job?.state == WorkInfo.State.CANCELLED -> "Anulowano pobieranie."
            data?.getBoolean("space", false) == true ->
                "Mało miejsca na urządzeniu. Zwolnij miejsce i ponów pobieranie braków. Zapisano $done z $total."
            data?.getBoolean("full", false) == true ->
                "Za mały budżet na kolejną okładkę. Zwiększ limit i ponów pobieranie braków. Zapisano $done z $total."
            job?.state == WorkInfo.State.SUCCEEDED -> "Zapisane okładki · $done z $total"
            else -> null
        }
        if (message != null) Text(message, style = MaterialTheme.typography.bodySmall)
        if (running && !paused && !clearing) {
            if (total > 0) LinearProgressIndicator(
                progress = { (done.toFloat() / total).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            ) else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        Row {
            if (active && !paused) {
                TextButton(enabled = ready, onClick = { stop(pause = true) }) { Text("Pauza") }
            } else {
                Button(enabled = ready && !offline && !pending, onClick = {
                    CoverWorker.start(context, status, budget)
                    paused = false
                }) { Text(if (paused) "Wznów" else "Pobierz okładki") }
            }
            if (active || paused) {
                TextButton(enabled = ready, onClick = { stop(pause = false) }) { Text("Anuluj") }
            }
        }
        key(job?.id, job?.state, clearing, revision) {
            TripSettings(vault, paired, status, budget, editable && !offline && !pending, {
                CoverWorker.start(context, status, budget)
            }, send)
        }
        key(entries) {
            RevalidationSettings(entries, budget, editable && !offline && !pending, offline,
                onRunning = { validating = it },
                onRefresh = { revision++ })
        }
        if (clearFailed) Text("Nie udało się wyczyścić pamięci okładek.", color = MaterialTheme.colorScheme.error)
        if (applied.keep.isEmpty() && !pending) TextButton(enabled = ready, onClick = { confirm = true }) { Text("Wyczyść pamięć okładek") }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Usunąć zapisane okładki?") },
        text = { Text("Pobieranie zostanie anulowane. Biblioteka i postępy zostaną zachowane.") },
        confirmButton = { TextButton(onClick = {
            confirm = false
            paused = false
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    CoverWorker.clear(context)
                    clearFailed = false
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    clearFailed = true
                }
            }
        }) { Text("Wyczyść") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Anuluj") } },
    )
}
