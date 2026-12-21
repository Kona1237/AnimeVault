package pl.jankonkol.animevault

import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import java.util.UUID
import pl.jankonkol.animevault.ui.PortableSettings

internal fun Context.migrationProfile(): Context {
    check(packageName in setOf("pl.jankonkol.animevault.source.lab","pl.jankonkol.animevault.target.lab"))
    val run = UUID.fromString(filesDir.resolve("migration-run").readText()).toString()
    val root = filesDir.resolve(run)
    check(root.isDirectory)
    return object : ContextWrapper(this) {
        override fun getFilesDir() = root
    }
}

// Lab builds only. The system picker, password dialog and restore use production code.
class MigrationLabActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val profile = runCatching { applicationContext.migrationProfile() }.getOrNull()
        if (profile == null) { finish(); return }
        val services=VaultServices(profile)
        setContent { MaterialTheme { Surface { PortableSettings(services) } } }
    }
}
