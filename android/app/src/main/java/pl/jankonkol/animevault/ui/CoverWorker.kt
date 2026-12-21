package pl.jankonkol.animevault.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import coil3.ImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import java.io.IOException
import java.net.InetAddress
import okhttp3.Dns
import pl.jankonkol.animevault.data.posterHttpClient
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import pl.jankonkol.animevault.AnimeVaultApp
import pl.jankonkol.animevault.Event
import pl.jankonkol.animevault.Telemetry
import pl.jankonkol.animevault.data.LibraryStatus

open class CoverWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object {
        internal const val WORK_NAME = "animevault-cover-prefetch"
        internal val budgets = listOf(16, 32, 64)
        internal var clearing by mutableStateOf(false)
            private set
        internal val cacheLock = Mutex()
        private fun prefs(ctx: Context) = ctx.getSharedPreferences("covers", Context.MODE_PRIVATE)

        internal fun status(ctx: Context) = LibraryStatus.entries.find {
            it.name == prefs(ctx).getString("list", null)
        }

        internal fun budget(ctx: Context) = prefs(ctx).getInt("budgetMiB", 32)
            .takeIf { it in budgets } ?: 32

        internal fun paused(ctx: Context) = prefs(ctx).getBoolean("paused", false)

        internal fun checkpoint(ctx: Context): Pair<Int, Int> {
            val settings = prefs(ctx)
            return settings.getInt("stored", 0) to settings.getInt("planned", 0)
        }

        internal fun start(ctx: Context, status: LibraryStatus?, mib: Int) {
            require(mib in budgets)
            if (clearing || VaultCoverCache.offline(ctx).value) return
            val constraints = Constraints.Builder().apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val wifi = NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build()
                    setRequiredNetworkRequest(wifi, NetworkType.CONNECTED)
                } else {
                    setRequiredNetworkType(NetworkType.CONNECTED)
                }
            }.build()
            val request = OneTimeWorkRequestBuilder<CoverWorker>().setConstraints(constraints).build()
            enqueue(ctx,status,mib,request)
        }

        @Synchronized internal fun enqueue(ctx: Context, status: LibraryStatus?, mib: Int, request: androidx.work.OneTimeWorkRequest) {
            require(mib in budgets)
            val resuming = paused(ctx) && status(ctx) == status && budget(ctx) == mib
            prefs(ctx).edit {
                putString("activeWork",request.id.toString())
                if (!resuming) {
                    remove("stored")
                    remove("planned")
                }
                putString("list", status?.name)
                putInt("budgetMiB", mib)
                putBoolean("paused", false)
                putBoolean("enabled", true)
            }
            WorkManager.getInstance(ctx).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }

        @Synchronized internal fun stop(ctx: Context, pause: Boolean): androidx.work.Operation {
            prefs(ctx).edit {
                putBoolean("enabled", false)
                putBoolean("paused", pause)
            }
            return WorkManager.getInstance(ctx).cancelUniqueWork(WORK_NAME)
        }

        internal suspend fun applyPreview(ctx: Context, plan: CoverPreview) = cacheLock.withLock {
            check(!clearing && !paused(ctx))
            val current = (ctx.applicationContext as AnimeVaultApp).vault.repository.views.value
            val disk = VaultCoverCache.loader(ctx).diskCache as TripCoverDisk
            disk.applyPreview(current.bundle.libraryEntries, plan)
        }

        internal suspend fun clear(ctx: Context) {
            if (clearing) return
            clearing = true
            try {
                val cancellation = stop(ctx, pause = false)
                withContext(Dispatchers.IO + NonCancellable) {
                    cancellation.result.get()
                    // Wait for the cancelled batch to release its disk editor.
                    cacheLock.withLock {
                        Telemetry.trace(Event.COVER_CACHE) { VaultCoverCache.clear(VaultCoverCache.loader(ctx)) }
                    }
                }
            } finally {
                clearing = false
            }
        }
    }

    internal open fun online(network: ConnectivityManager) =
        network.getNetworkCapabilities(network.activeNetwork)?.validatedWifi() == true
    internal open fun images(): ImageLoader? {
        val ctx = applicationContext
        val manager = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        val wifi = manager.activeNetwork ?: return null
        if (manager.getNetworkCapabilities(wifi)?.validatedWifi() != true) return null
        fun requireWifi() {
            if (isStopped || manager.activeNetwork != wifi ||
                manager.getNetworkCapabilities(wifi)?.validatedWifi() != true
            ) throw IOException("Wi-Fi unavailable")
        }
        val client = posterWifiClient(wifi, ::requireWifi)
        return ImageLoader.Builder(ctx)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = client)) }
            .diskCache(checkNotNull(VaultCoverCache.loader(ctx).diskCache))
            .build()
    }
    internal open fun rows() = (applicationContext as AnimeVaultApp).vault.repository.views.value.bundle.libraryEntries

    internal open suspend fun checkpointed(count: Int) = Unit

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val network = ctx.getSystemService(ConnectivityManager::class.java) ?: return@withContext Result.retry()
        val settings = prefs(ctx)
        fun current() = settings.getString("activeWork", null)?.let { it == id.toString() } ?: true
        fun enabled() = !isStopped && current() && settings.getBoolean("enabled", false) &&
            !VaultCoverCache.offline(ctx).value && !settings.getBoolean("offline", false)
        fun allowed() = enabled() && online(network)
        var done = 0
        var total = 0
        fun counts(full: Boolean = false, space: Boolean = false) =
            workDataOf("done" to done, "total" to total, "full" to full, "space" to space)
        try {
            if (!current()) return@withContext Result.failure()
            if (!allowed()) return@withContext Result.retry()
            Telemetry.start(ctx.filesDir)
            val rowsSnapshot = rows()
            val outcome = network.untilWifiLost {
                cacheLock.withLock {
                    if (!allowed()) return@withLock CoverOutcome.PAUSED
                    val rows = rowsSnapshot
                    val job = currentCoroutineContext().job
                    val loader = images() ?: return@withLock CoverOutcome.PAUSED
                    prefetchCovers(ctx, loader, rows, status(ctx),
                        budget(ctx) * 1024L * 1024L, { job.isActive && allowed() }) { current, size ->
                        currentCoroutineContext().ensureActive()
                        done = current
                        total = size
                        synchronized(Companion) {
                            if (current()) settings.edit {
                                putInt("stored", done)
                                putInt("planned", total)
                            }
                        }
                        setProgress(counts())
                        checkpointed(done)
                    }
                }
            }
            if (outcome == CoverOutcome.COMPLETE && rows().let { fresh ->
                coverQueue(fresh,status(ctx)) != coverQueue(rowsSnapshot,status(ctx))
            }) return@withContext Result.retry()
            when (outcome) {
                CoverOutcome.COMPLETE -> Result.success(counts())
                CoverOutcome.BUDGET -> Result.success(counts(full = true))
                CoverOutcome.SPACE -> Result.success(counts(space = true))
                CoverOutcome.PAUSED -> Result.retry()
                CoverOutcome.FAILED -> if (allowed()) Result.failure(counts()) else Result.retry()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.failure(counts())
        }
    }
}

internal fun coverWifiAllowed(wifi: Boolean, cellular: Boolean, internet: Boolean, validated: Boolean) =
    wifi && !cellular && internet && validated

internal fun NetworkCapabilities.validatedWifi() = coverWifiAllowed(
    wifi = hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
    cellular = hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
    internet = hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
    validated = hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
)

internal suspend fun ConnectivityManager.untilWifiLost(
    block: suspend () -> CoverOutcome,
): CoverOutcome = coroutineScope {
    val batch = async(start = CoroutineStart.LAZY) { block() }
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) = batch.cancel()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (!caps.validatedWifi()) batch.cancel()
        }
    }
    registerDefaultNetworkCallback(callback)
    try {
        batch.await()
    } catch (_: CancellationException) {
        ensureActive()
        CoverOutcome.PAUSED
    } finally {
        unregisterNetworkCallback(callback)
    }
}

internal fun posterWifiClient(wifi: Network, requireWifi: () -> Unit): okhttp3.OkHttpClient {
    // Pin both resolution and sockets. A change of default route must never move a batch to mobile.
    return posterHttpClient().newBuilder()
        .socketFactory(wifi.socketFactory)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                requireWifi()
                return wifi.getAllByName(hostname).toList()
            }
        })
        .addInterceptor { chain ->
            requireWifi()
            chain.proceed(chain.request())
        }
        .addNetworkInterceptor { chain ->
            // Check each exchange, including redirects after a route change.
            requireWifi()
            chain.proceed(chain.request())
        }
        .build()
}
