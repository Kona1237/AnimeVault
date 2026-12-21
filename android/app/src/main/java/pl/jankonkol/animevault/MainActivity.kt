package pl.jankonkol.animevault

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import androidx.lifecycle.lifecycleScope
import androidx.activity.compose.ReportDrawnWhen
import kotlinx.serialization.SerializationException
import pl.jankonkol.animevault.ui.AnimeVaultScreen
import pl.jankonkol.animevault.ui.AnimeVaultTheme
import pl.jankonkol.animevault.ui.BatchReviewHost
import java.io.IOException

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Telemetry.start(filesDir)
        val pending = lifecycleScope.async(Dispatchers.IO) {
            try {
                Result.success(Telemetry.trace(Event.START) { (application as AnimeVaultApp).vault })
            } catch (error: IOException) {
                Result.failure(error)
            } catch (error: SerializationException) {
                Result.failure(error)
            }
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            AnimeVaultTheme {
                val services by produceState<Result<VaultServices>?>(null) {
                    value = pending.await()
                }
                ReportDrawnWhen { services != null }
                Surface(Modifier.fillMaxSize()) {
                    val loaded = services
                    val vault = loaded?.getOrNull()
                    if (vault != null) {
                        BatchReviewHost(this@MainActivity) { AnimeVaultScreen(vault) }
                    } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (loaded == null) CircularProgressIndicator()
                            else Text("Nie udało się otworzyć danych AnimeVault.")
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        Telemetry.flush()
    }

    override fun onDestroy() {
        super.onDestroy()
        Telemetry.stop()
    }
}
