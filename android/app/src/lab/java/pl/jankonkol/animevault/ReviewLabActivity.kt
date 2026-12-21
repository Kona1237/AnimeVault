package pl.jankonkol.animevault

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import pl.jankonkol.animevault.ui.AnimeVaultTheme
import pl.jankonkol.animevault.ui.BatchReviewHost
import pl.jankonkol.animevault.ui.BatchReviewModel
import pl.jankonkol.animevault.ui.PlayerSourceCard

// Only DocumentsUI is substituted. The production resolver still reads encrypted
// bytes from an actual content URI through OpenDocument.parseResult.
class ReviewLabActivity : ComponentActivity() {
    companion object {
        var current: ReviewLabActivity? = null
            private set
        var selections = 0
            private set
        var replay: Bundle? = null
    }

    internal val model get() = ViewModelProvider(this)[BatchReviewModel::class.java]
    var lastState: Bundle? = null
        private set

    private val picker = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
            ) {
                check(contract is ActivityResultContracts.OpenDocument)
                val file = cacheDir.resolve("updates/review44.avbatch")
                check(file.isFile)
                val uri = FileProvider.getUriForFile(this@ReviewLabActivity, "$packageName.updates", file)
                selections++
                window.decorView.post {
                    check(dispatchResult(requestCode, android.app.Activity.RESULT_OK, Intent().setData(uri)))
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val restored = savedInstanceState ?: replay
        replay = null
        super.onCreate(restored)
        setContent {
            AnimeVaultTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    BatchReviewHost(this@ReviewLabActivity) {
                        Column(Modifier.verticalScroll(rememberScrollState())) { PlayerSourceCard() }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        current = this
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        lastState = outState
    }

    fun capture() = Bundle().also { onSaveInstanceState(it) }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }
}
