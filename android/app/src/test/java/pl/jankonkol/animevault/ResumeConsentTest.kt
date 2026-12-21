package pl.jankonkol.animevault

import org.junit.Assert.*
import org.junit.Test

class ResumeConsentTest {
    private val consent = ResumeConsent(Any())
    private var snapshot: String? = "prior"
    private var writes = 0

    private fun review(replacement: String? = "next") = consent.review(
        100, replacement?.let { 500L }, replacement?.let { 500L }, snapshot, replacement,
        snapshot = { snapshot }, persist = { snapshot = it; writes++ },
    )

    @Test fun previewAndRejectAreReadOnly() {
        for (replacement in listOf("next", null)) {
            val decision = review(replacement)
            assertEquals(100L, decision.localMs)
            assertEquals(replacement?.let { 500L }, decision.incomingMs)
            assertEquals(decision.incomingMs, decision.resultMs)
            assertTrue(decision.changes)
            assertEquals(0, writes)
            decision.reject()
            assertThrows(IllegalStateException::class.java) { decision.approve() }
        }
        assertEquals(0, writes)
        assertEquals("prior", snapshot)
    }

    @Test fun revokedGrantCannotApproveOrIssueMoreReviews() {
        val change = review()
        val deletion = review(null)
        consent.revoke()
        consent.revoke()
        assertThrows(IllegalStateException::class.java) { change.approve() }
        assertThrows(IllegalStateException::class.java) { deletion.approve() }
        assertThrows(IllegalStateException::class.java) { review() }
        assertEquals(0, writes)
    }

    @Test fun staleDecisionCannotOverwriteNewCheckpointEvenAfterRetry() {
        val change = review()
        val deletion = review(null)
        snapshot = "newer"
        assertThrows(IllegalStateException::class.java) { change.approve() }
        assertThrows(IllegalStateException::class.java) { deletion.approve() }
        snapshot = "prior"
        assertThrows(IllegalStateException::class.java) { change.approve() }
        assertEquals(0, writes)
    }

    @Test fun noOpDoesNotResealAndEachEditIsSingleUse() {
        assertFalse(review("prior").approve())
        assertEquals(0, writes)
        val change = review()
        assertTrue(change.approve())
        assertEquals("next", snapshot)
        assertThrows(IllegalStateException::class.java) { change.approve() }
        val deletion = review(null)
        assertTrue(deletion.approve())
        assertNull(snapshot)
        assertThrows(IllegalStateException::class.java) { deletion.approve() }
        assertEquals(2, writes)
    }
}
