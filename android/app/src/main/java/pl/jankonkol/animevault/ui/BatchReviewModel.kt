package pl.jankonkol.animevault.ui

import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import pl.jankonkol.animevault.ResumeBatch

// Never hold a resolver, Activity, document URI, password or SavedStateHandle here.
internal class BatchReviewModel : ViewModel() {
    class Draft(private val batch: ResumeBatch, val review: ResumeBatch.Review) {
        val choices = mutableStateMapOf<String, ResumeBatch.Choice>()

        fun close() {
            batch.revoke()
            review.reject()
            choices.clear()
        }
    }

    var pending by mutableStateOf<Draft?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    var result by mutableStateOf<String?>(null)
        private set

    fun attach(batch: ResumeBatch, review: ResumeBatch.Review) {
        check(pending == null && !saving)
        pending = Draft(batch, review)
    }

    fun acknowledge() { result = null }

    fun discard(draft: Draft) {
        if (draft === pending && !saving) clearDraft()
    }

    fun approve(draft: Draft) {
        if (draft !== pending || saving) return
        val snapshot = draft.choices.toMap()
        if (snapshot.size != draft.review.items.size || snapshot.values.none { it is ResumeBatch.Choice.Import }) return
        saving = true
        viewModelScope.launch {
            try {
                val count = withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    draft.review.approve(snapshot) { job.ensureActive() }
                }
                result = "Zapisano zmian: $count."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                result = "Nie udało się zatwierdzić zmian. Otwórz paczkę ponownie."
            } finally {
                clearDraft()
                saving = false
            }
        }
    }

    private fun clearDraft() {
        pending?.close()
        pending = null
    }

    override fun onCleared() = clearDraft()
}
