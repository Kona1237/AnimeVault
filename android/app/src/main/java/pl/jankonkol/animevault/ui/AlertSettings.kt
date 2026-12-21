package pl.jankonkol.animevault.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import pl.jankonkol.animevault.Alert
import pl.jankonkol.animevault.alertChannels

@Composable
internal fun AlertSettings() {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("alerts", 0) }
    var enabled by remember { mutableStateOf(prefs.getBoolean("enabled", false)) }
    fun set(value: Boolean) {
        enabled = value
        prefs.edit { putBoolean("enabled", value) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { set(it) }
    VaultCard {
        Text("Powiadomienia po synchronizacji", style = MaterialTheme.typography.titleMedium)
        Text("Pierwsze pobranie jest ciche. Wybierz kategorię, by zmienić jej ustawienia w systemie.")
        Switch(checked = enabled, onCheckedChange = {
            if (it && Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else set(it)
        })
        Alert.entries.forEach { alert ->
            TextButton(onClick = {
                context.alertChannels()
                context.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, alert.channel))
            }) { Text(alert.label) }
        }
    }
}
