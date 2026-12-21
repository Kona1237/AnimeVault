package pl.jankonkol.animevault

import java.util.UUID
import kotlinx.serialization.encodeToString
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.crypto.Avs1Crypto
import pl.jankonkol.animevault.data.*

class MigrationTest {
    @get:Rule val folder = TemporaryFolder()
    private val key = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
    private val row = LibraryEntry("a","Fixture",42L,score=7,notes="edited")
    private val remote = row.copy(id="b",score=4,episodesWatched=9,notes="remote")
    private fun merge(repo: LocalVaultRepository, revision: ULong) {
        val bundle = HubBundlePayload(libraryEntries=listOf(remote))
        repo.mergeBundle(key,Avs1Crypto.seal(key,
            Avs1Crypto.Header(Avs1Crypto.Kind.HUB_BUNDLE,revision,1700000000u,"fixture-hub"),
            vaultJson.encodeToString(bundle).encodeToByteArray(),version=Avs1Crypto.VERSION_V2))
    }

    @Test fun noUploadUntilCurrentReviewIsApproved() {
        val file = folder.root.resolve(UUID.randomUUID().toString())
        val repo = LocalVaultRepository(file)
        repo.restorePortable(PortableLibrary.preview(PortableLibrary.encode(listOf(row)).inputStream()))
        assertFalse(repo.views.value.hasSendableChanges)
        assertNull(repo.prepareDelta(key))
        assertTrue(repo.setScore("a",9))
        merge(repo,1u)
        val old = repo.views.value.migration!!
        merge(repo,2u)
        assertThrows(IllegalStateException::class.java) { repo.resolveMigration(old,setOf(0)) }
        val again = LocalVaultRepository(file)
        assertFalse(again.views.value.hasSendableChanges)
        assertNull(again.prepareDelta(key))
        val review = again.views.value.migration!!
        assertEquals(1,review.conflicts.size)
        assertThrows(IllegalArgumentException::class.java) { again.resolveMigration(review,setOf(8)) }
        again.resolveMigration(review,setOf(0))
        val reopened = LocalVaultRepository(file)
        assertNull(reopened.views.value.migration)
        assertTrue(reopened.views.value.hasSendableChanges)
        assertNotNull(reopened.prepareDelta(key))
        val entry = reopened.views.value.bundle.libraryEntries.single()
        assertEquals("b",entry.id)
        assertEquals(9,entry.score)
        assertEquals("edited",entry.notes)
        assertEquals(0,entry.episodesWatched)
    }

    @Test fun preserveOnlyRatingInEitherDirection() {
        for (fromCopy in listOf(false,true)) {
            val a = if (fromCopy) row else row.copy(score=null)
            val b = if (fromCopy) remote.copy(score=null) else remote
            val review = MigrationReview(listOf(a),listOf(b),2u)
            val edits = review.resolve(if (fromCopy) emptySet() else setOf(0),100)
            val result = ClientDeltaPayload.coalesce(edits.asSequence()).applyTo(HubBundlePayload(libraryEntries=listOf(b)))
            assertEquals(if (fromCopy) 7 else 4,result.libraryEntries.single().score)
        }
    }

    @Test fun ambiguousHubIsBlocked() {
        val review = MigrationReview(listOf(row),listOf(remote,remote.copy(id="c")),1u)
        assertTrue(review.ambiguous)
        assertThrows(IllegalStateException::class.java) { review.resolve(emptySet(),100) }
    }
}
