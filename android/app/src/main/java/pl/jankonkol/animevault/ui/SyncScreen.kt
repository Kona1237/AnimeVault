package pl.jankonkol.animevault.ui

import android.content.ActivityNotFoundException
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import pl.jankonkol.animevault.BuildConfig
import pl.jankonkol.animevault.VaultServices
import pl.jankonkol.animevault.crypto.Avs1Crypto
import pl.jankonkol.animevault.data.HubSyncClient
import pl.jankonkol.animevault.data.LocalVaultRepository
import pl.jankonkol.animevault.update.Ed25519UpdateVerifier
import pl.jankonkol.animevault.update.HomeWifiUpdateClient
import pl.jankonkol.animevault.update.InstallResult
import java.io.IOException
import java.security.GeneralSecurityException
import kotlin.time.TimeSource

@Composable
internal fun SyncScreen(
    services: VaultServices,
    vault: LocalVaultRepository.VaultView,
    scope: CoroutineScope,
    busy: Boolean,
    visible: Boolean,
    onBusy: (Boolean) -> Unit,
    settingsItems: LazyListScope.(paired: Boolean) -> Unit,
) {
    var url by remember { mutableStateOf(DEFAULT_HUB) }
    var token by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var lastSync by remember { mutableStateOf<Pair<HubSyncClient.SyncResult, Long>?>(null) }
    var error by remember { mutableStateOf(false) }
    var pairedHub by remember { mutableStateOf("") }
    val needsHttps = pairedHub.startsWith("http://", ignoreCase = true)
    val paired = pairedHub.isNotBlank() && !needsHttps
    var ready by remember { mutableStateOf(false) }

    val updateKeyConfigured = BuildConfig.UPDATE_RELEASE_PUBLIC_KEY_HEX.isNotEmpty()
    var updateResult by remember(pairedHub) { mutableStateOf<HomeWifiUpdateClient.CheckResult?>(null) }
    var updateAction by remember(pairedHub) { mutableStateOf<String?>(null) }
    var updateNotice by remember(pairedHub) { mutableStateOf<String?>(null) }
    var updateFailure by remember(pairedHub) { mutableStateOf<String?>(null) }

    suspend fun checkForUpdate() {
        updateAction = "Sprawdzanie aktualizacji…"
        updateNotice = null
        updateFailure = null
        try {
            services.checkForUpdate()?.let { updateResult = it }
        } catch (failure: IOException) {
            updateResult = null
            updateFailure = updateError(failure)
        } catch (failure: GeneralSecurityException) {
            updateResult = null
            updateFailure = syncError(failure)
        } catch (_: IllegalArgumentException) {
            updateResult = null
            updateFailure = "Nieprawidłowa konfiguracja aktualizacji."
        } finally {
            updateAction = null
        }
    }

    LaunchedEffect(services) {
        try {
            val saved = services.pairedUrl()
            pairedHub = saved
            if (url == DEFAULT_HUB) url = saved
        } catch (_: GeneralSecurityException) {
            message = "Nie udało się odczytać parowania z pamięci telefonu."
            error = true
        } catch (_: IllegalArgumentException) {
            message = "Zapisane parowanie jest nieprawidłowe."
            error = true
        } finally {
            ready = true
        }
    }

    LaunchedEffect(visible) {
        if (!visible) {
            token = ""
            key = ""
        }
    }
    if (!visible) return
    VaultList(spacing = 12.dp) {
        item {
            VaultCard(padding = PaddingValues(14.dp), spacing = 8.dp) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Synchronizacja", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    VaultPill(
                        "E2EE · AVS1 v${vault.bundleVersion ?: 2}",
                        if (vault.lastHubSequence == null) MaterialTheme.colorScheme.onSurfaceVariant else VaultGreen,
                    )
                }
                Text(
                    when {
                        needsHttps -> "Mac mini Hub · Zmień adres na HTTPS"
                        paired -> "Mac mini Hub · Sparowano"
                        else -> "Mac mini Hub · Do sparowania"
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("Zmiany do wysłania · ${vault.pendingDeltaCount}")
                if (vault.quarantinedDeltaCount > 0) {
                    Text(
                        "Zmiany odłożone z powodu limitu 8 MiB · ${vault.quarantinedDeltaCount}",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text("Ostatnia sekwencja Hub · ${vault.lastHubSequence ?: "—"}")
                val (result, elapsedMs) = lastSync ?: (null to null)
                val bundle = result?.bundleTransfer ?: vault.bundleTransfer
                bundle?.let { Text(transferText("Migawka", it)) }
                result?.knowledgeTransfer?.let { Text(transferText("Pakiet wiedzy (AVK)", it)) }
                elapsedMs?.let { Text("Czas synchronizacji · $it ms") }
            }
        }
        settingsItems(paired)
        item {
            val available = updateResult?.availableUpdate
            UpdatesCard(
                keyConfigured = updateKeyConfigured,
                enabled = ready && paired && !busy && updateAction == null,
                status = updateAction ?: updateFailure ?: updateNotice ?: when {
                    !updateKeyConfigured -> "Brak klucza wydania w tej kompilacji."
                    !paired -> "Sparuj aplikację z hubem, aby sprawdzić aktualizacje."
                    available != null -> "Dostępna wersja ${available.manifest.androidVersion}"
                    updateResult is HomeWifiUpdateClient.CheckResult.NoRelease -> "Hub nie opublikował aktualizacji Androida."
                    updateResult != null -> "Aktualna"
                    else -> "Oczekuje na sprawdzenie"
                },
                working = updateAction != null,
                error = updateFailure != null,
                onCheck = {
                    updateAction = "Sprawdzanie aktualizacji…"
                    scope.launch { checkForUpdate() }
                },
                onDownload = available?.let { update ->
                    {
                        updateAction = "Pobieranie i weryfikowanie APK…"
                        updateNotice = null
                        updateFailure = null
                        scope.launch {
                            try {
                                updateNotice = when (services.downloadAndInstallUpdate(update)) {
                                    InstallResult.PROMPT_OPENED -> "APK zweryfikowany. Dokończ instalację w oknie Androida."
                                    InstallResult.PERMISSION_REQUIRED ->
                                        "Zezwól na instalowanie z tego źródła, następnie ponownie wybierz Pobierz i zainstaluj."
                                }
                            } catch (failure: IOException) {
                                if (failure is Ed25519UpdateVerifier.Rejected &&
                                    failure.reason == Ed25519UpdateVerifier.Reason.EXPIRED
                                ) {
                                    updateResult = null
                                }
                                updateFailure = updateError(failure)
                            } catch (failure: GeneralSecurityException) {
                                updateFailure = syncError(failure)
                            } catch (_: ActivityNotFoundException) {
                                updateFailure = "Android nie znalazł instalatora lub ustawień instalacji."
                            } catch (_: SecurityException) {
                                updateFailure = "Android odmówił otwarcia instalatora."
                            } catch (_: IllegalArgumentException) {
                                updateFailure = "Nie udało się przygotować instalatora."
                            } finally {
                                updateAction = null
                            }
                        }
                    }
                },
            )
        }
        item {
            VaultCard(padding = PaddingValues(14.dp), spacing = 8.dp) {
                Text("Konfiguracja połączenia", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = ready && !busy,
                    singleLine = true,
                    label = { Text("Adres HTTPS Hubu") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                if (needsHttps || url.trim().startsWith("http://", ignoreCase = true)) {
                    Text(
                        "Wpisz adres HTTPS, token klienta i dotychczasowy klucz sejfu. Zapisane dane i kolejka synchronizacji zostaną zachowane.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = ready && !busy,
                    singleLine = true,
                    label = { Text(if (paired) "Token parowania · zapisany" else "Token parowania") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = ready && !busy,
                    singleLine = true,
                    label = { Text(if (paired) "Klucz sejfu · zapisany" else "Klucz sejfu · 64 znaki hex") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
            }
        }
        item {
            Button(
                enabled = ready && !busy && url.isNotBlank() && (paired || (token.isNotBlank() && key.isNotBlank())),
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    onBusy(true)
                    error = false
                    message = null
                    lastSync = null
                    scope.launch {
                        try {
                            val started = TimeSource.Monotonic.markNow()
                            val result = services.pairAndSync(url, token, key)
                            lastSync = result?.let { it to started.elapsedNow().inWholeMilliseconds }
                            message = result?.feedbackText() ?: "Wprowadź dane parowania."
                        } catch (failure: Avs1Crypto.Rollback) {
                            error = true
                            message = syncError(failure)
                        } catch (failure: IOException) {
                            error = true
                            message = syncError(failure)
                        } catch (failure: IllegalArgumentException) {
                            error = true
                            message = syncError(failure)
                        } catch (failure: GeneralSecurityException) {
                            error = true
                            message = syncError(failure)
                        } finally {
                            try {
                                val saved = services.pairedUrl()
                                pairedHub = saved
                                if (saved.isNotBlank() && url.trim().trimEnd('/') == saved) {
                                    token = ""
                                    key = ""
                                }
                            } catch (_: GeneralSecurityException) {
                                pairedHub = ""
                            } catch (_: IllegalArgumentException) {
                                pairedHub = ""
                            } finally {
                                onBusy(false)
                            }
                        }
                    }
                },
            ) { Text(if (paired) "Synchronizuj teraz" else "Synchronizuj") }
        }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        message?.let { status ->
            item { Text(status, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary) }
        }
    }
}

private fun transferText(label: String, transfer: LocalVaultRepository.BundleTransfer): String = buildString {
    append("$label · HTTP ${transfer.status} · ${transfer.downloadedBytes} B")
    if (transfer.resumed) append(" · Wznowiono")
    if (transfer.savedBytes > 0) append(" · Oszczędzono ${transfer.savedBytes} B")
}

@Composable
private fun UpdatesCard(
    keyConfigured: Boolean,
    enabled: Boolean,
    status: String,
    working: Boolean,
    error: Boolean,
    onCheck: () -> Unit,
    onDownload: (() -> Unit)?,
) {
    VaultCard(
        padding = PaddingValues(14.dp), spacing = 8.dp,
        containerColor = Color(0xFF211731), borderColor = Color(0xFF4D3967),
    ) {
        Text("Aktualizacje z Hubu", style = MaterialTheme.typography.titleMedium)
        if (keyConfigured) VaultPill("Przypięty klucz wydania", Color(0xFFD9C8FF), Color(0xFF392858))
        Text(status, color = if (error && !working) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
        OutlinedButton(onClick = onCheck, enabled = enabled && keyConfigured, modifier = Modifier.fillMaxWidth()) {
            Text("Sprawdź aktualizacje")
        }
        if (onDownload != null) {
            Button(onClick = onDownload, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                Text("Pobierz i zainstaluj")
            }
        }
    }
}

private fun updateError(error: IOException): String = when (error) {
    is Ed25519UpdateVerifier.Rejected -> when (error.reason) {
        Ed25519UpdateVerifier.Reason.SIGNATURE -> "Podpis Ed25519 nie pasuje do przypiętego klucza."
        Ed25519UpdateVerifier.Reason.MANIFEST -> "Nieprawidłowy manifest aktualizacji."
        Ed25519UpdateVerifier.Reason.EXPIRED -> "Manifest aktualizacji wygasł."
        Ed25519UpdateVerifier.Reason.ROLLBACK -> "Odrzucono zbyt starą kompilację."
        Ed25519UpdateVerifier.Reason.APK -> "APK nie pasuje do podpisanego wydania lub zainstalowanej aplikacji."
    }
    is HubSyncClient.HttpFailure -> if (error.status == 401) "Hub odrzucił token parowania."
        else "Hub zwrócił błąd HTTP ${error.status} podczas aktualizacji."
    is HomeWifiUpdateClient.InvalidTransfer -> "Hub zwrócił nieprawidłową odpowiedź aktualizacji."
    else -> "Błąd połączenia lub zapisu pliku aktualizacji."
}

private const val DEFAULT_HUB = ""

internal fun HubSyncClient.SyncResult.feedbackText(): String = when {
    updatedBundle || uploadedBatches > 0 -> "Synchronizacja zakończona."
    bundleTransfer?.status == 304 -> "Brak zmian · HTTP 304 · 0 B paczki"
    else -> "Synchronizacja zakończona. Brak nowych danych."
}

internal fun syncError(error: Exception): String = when (error) {
    is Avs1Crypto.Rollback -> "Hub zwrócił starszą lub powtórzoną sekwencję."
    is Avs1Crypto.InvalidEnvelope -> "Nie udało się zweryfikować zaszyfrowanej paczki Hub."
    is HubSyncClient.HttpFailure -> if (error.status == 401) "Hub odrzucił token parowania."
        else "Hub zwrócił błąd HTTP ${error.status}."
    // Only display fixed validation hints. Parser errors may contain private input.
    is IllegalArgumentException -> when (val hint = error.message) {
        "Wpisz poprawny adres Hub, łącznie z https://.",
        "Zmień zapisany adres Hubu na zaufany adres HTTPS.",
        "Wpisz adres HTTPS Hubu bez ścieżki, parametrów i danych logowania.",
        "Wpisz poprawny token parowania.",
        "Klucz sejfu musi mieć 64 znaki szesnastkowe." -> hint
        else -> "Dane parowania są nieprawidłowe."
    }
    is GeneralSecurityException -> "Nie udało się odczytać danych parowania."
    else -> "Nie udało się zsynchronizować. Sprawdź połączenie z Mac mini."
}
