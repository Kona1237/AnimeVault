package pl.jankonkol.animevault

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.DiscoveryNative

internal enum class Alert(val label: String, val keys: (HubBundlePayload) -> List<String>) {
    SEASONS("Nowe sezony", { b -> b.libraryEntries.flatMap { row ->
        row.relatedSeasons.map { it.malId?.toString() ?: "name:${it.title}:${it.year}" }
    } }),
    SCHEDULE("Nowe i przesunięte emisje", { b -> b.airingSchedule.map {
        "${it.malId ?: it.animeId.ifBlank { it.title }}:${it.episode}:${it.airsAt}"
    } }),
    LIBRARY("Nowe wpisy w bibliotece", { b -> b.libraryEntries.map { it.id } });

    val channel get() = "updates.$name"
    fun count(old: HubBundlePayload, new: HubBundlePayload) =
        DiscoveryNative.additions(Json.encodeToString(listOf(keys(old), keys(new))))
}

internal fun Context.alertChannels(): NotificationManager {
    val manager = getSystemService(NotificationManager::class.java)!!
    manager.createNotificationChannels(Alert.entries.map {
        NotificationChannel(it.channel, it.label, NotificationManager.IMPORTANCE_DEFAULT)
    })
    return manager
}

internal fun syncAlerts(context: Context, old: HubBundlePayload, new: HubBundlePayload): Int =
    runCatching {
        Telemetry.trace(Event.ALERTS) {
            if (!context.getSharedPreferences("alerts", 0).getBoolean("enabled", false) ||
                (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED)) return@trace 0
            val manager = context.alertChannels()
            if (!manager.areNotificationsEnabled()) return@trace 0
            Alert.entries.count { type ->
                if (manager.getNotificationChannel(type.channel)?.importance == NotificationManager.IMPORTANCE_NONE)
                    return@count false
                val count = type.count(old, new)
                if (count == 0) return@count false
                val open = PendingIntent.getActivity(context, 0,
                    Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_IMMUTABLE)
                manager.notify(type.channel, 1, Notification.Builder(context, type.channel)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(type.label).setContentText("Liczba zmian: $count")
                    .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open)
                    .setAutoCancel(true).build())
                true
            }
        }
    }.getOrDefault(0)

internal fun syncAndNotify(context: Context, repository: LocalVaultRepository, client: HubSyncClient,
                          credentials: HubConnection, pull: Boolean): HubSyncClient.SyncResult {
    val before = repository.views.value
    return Telemetry.trace(Event.SYNC) { client.sync(credentials, pull) }.also {
        if (pull && before.lastHubSequence != null) syncAlerts(context, before.bundle, repository.views.value.bundle)
    }
}
