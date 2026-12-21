package pl.jankonkol.animevault

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

// Non-exported, lab only. The system picker owns every selection and cancellation.
class ResumeDocumentLabActivity : ComponentActivity() {
    private class Result(val uri: Uri?)
    private val results = ArrayBlockingQueue<Result>(1)
    private val create = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        results.add(Result(it))
    }
    private val open = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        results.add(Result(it))
    }

    fun launch(filename: String?) {
        check(results.isEmpty())
        if (filename == null) open.launch(arrayOf("*/*")) else create.launch(filename)
    }

    fun awaitSelection(): Uri? = checkNotNull(results.poll(180, TimeUnit.SECONDS)) { "SAF timeout" }.uri
}
