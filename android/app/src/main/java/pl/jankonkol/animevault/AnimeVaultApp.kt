package pl.jankonkol.animevault

import android.app.Application
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import pl.jankonkol.animevault.data.CoalescedPull
import pl.jankonkol.animevault.data.HubConnection
import pl.jankonkol.animevault.data.HubHttpsRequired
import pl.jankonkol.animevault.data.HubSyncClient
import pl.jankonkol.animevault.data.LocalVaultRepository
import pl.jankonkol.animevault.data.PairingStore
import pl.jankonkol.animevault.update.Ed25519UpdateVerifier
import pl.jankonkol.animevault.update.HomeWifiUpdateClient
import pl.jankonkol.animevault.update.InstallResult
import pl.jankonkol.animevault.update.launchApkInstaller
import pl.jankonkol.animevault.update.requestApkInstallPermission
import pl.jankonkol.animevault.update.validateApkIdentity
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.concurrent.TimeUnit

class AnimeVaultApp : Application() {
    internal val vault by lazy { VaultServices(this) }
}

internal class VaultServices(private val context: Context) {
    val repository = LocalVaultRepository(context.filesDir.resolve("vault-state.json"), deferKnowledge = true)
    private val pairing = PairingStore(context)
    private val client = HubSyncClient(repository)
    private val syncLock = Mutex()
    private val pulls = CoalescedPull<HubSyncClient.SyncResult?>(
        CoroutineScope(SupervisorJob() + Dispatchers.IO), SystemClock::elapsedRealtime,
    )
    private val updateLock = Mutex()
    private val updater by lazy {
        HomeWifiUpdateClient(
            Ed25519UpdateVerifier(BuildConfig.UPDATE_RELEASE_PUBLIC_KEY_HEX),
            BuildConfig.VERSION_CODE.toLong(),
            validateApkIdentity = { file, artifact -> validateApkIdentity(context, file, artifact) },
        )
    }
    @OptIn(ExperimentalCoroutinesApi::class)
    private val editDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val networkRequired by lazy {
        Constraints.Builder().apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                // Hub access can be local or through a VPN, even without validated internet.
                val hubNetwork = NetworkRequest.Builder()
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()
                setRequiredNetworkRequest(hubNetwork, NetworkType.NOT_REQUIRED)
            }
        }.build()
    }

    suspend fun restorePortable(preview: pl.jankonkol.animevault.data.PortableLibrary.Preview) =
        withContext(Dispatchers.IO) {
            syncLock.withLock {
                Telemetry.trace(Event.IMPORT) {
                    check(pairing.publicUrl().isBlank())
                    repository.restorePortable(preview)
                }
            }
        }

    suspend fun pairedUrl(): String = withContext(Dispatchers.IO) { pairing.publicUrl() }

    suspend fun pairAndSync(url: String, token: String, key: String): HubSyncClient.SyncResult? =
        withContext(Dispatchers.IO) {
            syncLock.withLock {
                val credentials = Telemetry.trace(Event.PAIR) {
                    if (token.isNotBlank() || key.isNotBlank()) {
                        val updated = HubConnection.fromInput(url, token, key)
                        try {
                            repository.checkPairing(updated.masterKey)
                            client.health(updated)
                            pairing.save(updated)
                            schedulePeriodicSync()
                            updated
                        } catch (error: Exception) {
                            updated.masterKey.fill(0)
                            throw error
                        }
                    } else {
                        val existing = pairing.load()
                        if (existing != null && url.trim().trimEnd('/') != existing.baseUrl) {
                            existing.masterKey.fill(0)
                            throw IllegalArgumentException("Podaj token i klucz, aby zmienić adres Hub.")
                        }
                        existing
                    }
                }
                syncWith(credentials, pull = true)
            }
        }

    suspend fun refreshRanking() = withContext(Dispatchers.IO) {
        syncLock.withLock {
            val credentials = pairing.load() ?: return@withLock null
            try {
                Telemetry.trace(Event.RECOMMENDATIONS) { client.refreshRanking(credentials) }
            } finally {
                credentials.masterKey.fill(0)
            }
        }
    }

    suspend fun autoSync(pull: Boolean, foreground: Boolean = false): HubSyncClient.SyncResult? {
        val sync = suspend {
            syncLock.withLock {
                if (!pull && !repository.views.value.hasSendableChanges) return@withLock null
                val credentials = try {
                    pairing.load()
                } catch (_: HubHttpsRequired) {
                    return@withLock null
                }
                syncWith(credentials, pull)
            }
        }
        return if (pull) pulls.run(minIntervalMs = if (foreground) 2_000 else 0, pull = sync)
        else withContext(Dispatchers.IO) { sync() }
    }

    private fun syncWith(credentials: HubConnection?, pull: Boolean): HubSyncClient.SyncResult? {
        credentials ?: return null
        return try {
            syncAndNotify(context, repository, client, credentials, pull)
        } finally {
            credentials.masterKey.fill(0)
        }
    }

    suspend fun checkForUpdate(): HomeWifiUpdateClient.CheckResult? = withContext(Dispatchers.IO) {
        updateLock.withLock {
            val hub = pairing.load() ?: return@withLock null
            try {
                Telemetry.trace(Event.UPDATE) { updater.checkForUpdate(hub) }
            } finally {
                hub.masterKey.fill(0)
            }
        }
    }

    suspend fun downloadAndInstallUpdate(update: HomeWifiUpdateClient.AvailableUpdate): InstallResult =
        updateLock.withLock {
            if (!withContext(Dispatchers.Main) { requestApkInstallPermission(context) }) {
                return@withLock InstallResult.PERMISSION_REQUIRED
            }
            val apk = withContext(Dispatchers.IO) {
                val hub = pairing.load() ?: throw IOException("Missing Hub pairing")
                try {
                    Telemetry.trace(Event.UPDATE) { updater.downloadVerifiedApk(hub, update, context.cacheDir) }
                } finally {
                    hub.masterKey.fill(0)
                }
            }
            withContext(Dispatchers.Main) { launchApkInstaller(context, apk) }
        }

    suspend fun edit(action: () -> Boolean) = withContext(editDispatcher) {
        Telemetry.trace(Event.EDIT) {
            if (action()) scheduleOutbox()
        }
    }

    fun scheduleOutbox() {
        if (!repository.views.value.hasSendableChanges) return
        val request = OneTimeWorkRequestBuilder<OutboxWorker>()
            .setConstraints(networkRequired)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("animevault-outbox", ExistingWorkPolicy.KEEP, request)
    }

    fun schedulePeriodicSync() {
        val request = PeriodicWorkRequestBuilder<HubRefreshWorker>(1, TimeUnit.HOURS)
            .setInitialDelay(15, TimeUnit.MINUTES)
            .setConstraints(networkRequired)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "animevault-hub-refresh", ExistingPeriodicWorkPolicy.KEEP, request,
        )
    }
}

class OutboxWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = syncHub(pull = false)
}

class HubRefreshWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = syncHub(pull = true)
}

private suspend fun CoroutineWorker.syncHub(pull: Boolean): androidx.work.ListenableWorker.Result =
    withContext(Dispatchers.IO) {
        Telemetry.start(applicationContext.filesDir)
        val services = (applicationContext as AnimeVaultApp).vault
        try {
            val result = services.autoSync(pull)
            if (result != null && services.repository.views.value.hasSendableChanges) {
                androidx.work.ListenableWorker.Result.retry()
            } else {
                androidx.work.ListenableWorker.Result.success()
            }
        } catch (error: HubSyncClient.HttpFailure) {
            if (error.retryable) androidx.work.ListenableWorker.Result.retry()
            else androidx.work.ListenableWorker.Result.failure()
        } catch (_: IOException) {
            androidx.work.ListenableWorker.Result.retry()
        } catch (_: IllegalArgumentException) {
            androidx.work.ListenableWorker.Result.failure()
        } catch (_: GeneralSecurityException) {
            androidx.work.ListenableWorker.Result.failure()
        }
    }
