package pl.jankonkol.animevault
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.data.*

class SuggestedTagTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun onlyConfirmedTagPersistsWithoutEditingManualTagsOrOutbox() {
        val file = folder.root.resolve("test")
        val repo = LocalVaultRepository(file)
        val manual = listOf(AnimeTag("custom",52),AnimeTag("sport",8))
        repo.addCatalogEntry(LibraryEntry("sample","A",tags=manual))
        val id = repo.views.value.bundle.libraryEntries.single().id
        val before = file.readBytes()
        assertThrows(IllegalStateException::class.java) { repo.approveTag("missing",SuggestedTag.MUSIC) }
        repo.approveTag(id,SuggestedTag.SPORT)
        assertArrayEquals(before,file.readBytes())
        repo.approveTag(id,SuggestedTag.MUSIC)
        repo.approveTag(id,SuggestedTag.MUSIC)
        val view = LocalVaultRepository(file).views.value
        assertEquals(manual+AnimeTag("Muzyka",100),view.bundle.libraryEntries.single().tags)
        assertEquals(1,view.pendingDeltaCount)
    }
}
