package pl.jankonkol.animevault

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.ResumeBatch.Choice
import pl.jankonkol.animevault.ui.BatchReviewModel

class BatchReviewLifecycleTest {
    private val point = ResumeBatch.Point(1000L, ResumeOptions("ja", "off", true))
    private val items = List(100) {
        ResumeBatch.Item(UUID.randomUUID().toString(), if (it < 30) point.copy(ms = 9) else null, point)
    }
    private var disposed = 0
    private var writes = 0
    private fun review() = ResumeBatch.Review(items, { _, _ -> ++writes }, { disposed++ })
    private fun session() = ResumeBatch(Any(), { emptySet() }, { null },
        { _, _ -> error("decrypt") }, { _, _ -> error("encrypt") }, { _, _ -> writes++ })

    private fun model(store: ViewModelStore) =
        ViewModelProvider(store, ViewModelProvider.NewInstanceFactory())[BatchReviewModel::class.java]

    @Test fun nonConfigurationStoreKeepsOnlyTheSamePendingReview() {
        val store = ViewModelStore()
        val first = model(store)
        val batch = session()
        first.attach(batch, review())
        val draft = checkNotNull(first.pending)
        val expected = items.mapIndexed { i, item ->
            item.id to if (i < 30 && i % 2 == 0) Choice.Keep else Choice.Import(i % 8)
        }.toMap()
        draft.choices.putAll(expected)
        repeat(10) {
            val current = checkNotNull(model(store).pending)
            assertSame(draft, current)
            assertEquals(30, current.review.items.count { it.conflict })
            assertEquals(expected, current.choices.toMap())
        }
        assertEquals(0, disposed)
        repeat(3) { assertNull(model(ViewModelStore()).pending) }
        store.clear()
        assertTrue(draft.choices.isEmpty())
        assertNull(first.pending)
        assertThrows(IllegalStateException::class.java) { draft.review.approve(expected) }
        assertThrows(IllegalStateException::class.java) { batch.available() }
        assertEquals(1, disposed)
        assertEquals(0, writes)
    }

    @Test fun incompleteAndStaleCallbacksCannotPublishOrDiscardAnotherDocument() {
        val owner = BatchReviewModel()
        owner.attach(session(), review())
        val old = checkNotNull(owner.pending)
        old.choices[items.first().id] = Choice.Import(7)
        owner.approve(old)
        assertFalse(owner.saving)
        owner.discard(old)
        assertTrue(old.choices.isEmpty())
        owner.attach(session(), review())
        val fresh = checkNotNull(owner.pending)
        owner.discard(old)
        owner.approve(old)
        assertSame(fresh, owner.pending)
        assertTrue(fresh.choices.isEmpty())
        owner.discard(fresh)
        assertEquals(2, disposed)
        assertEquals(0, writes)
    }
}
