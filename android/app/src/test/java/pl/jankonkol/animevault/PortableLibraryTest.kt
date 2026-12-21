package pl.jankonkol.animevault

import java.io.File
import kotlinx.serialization.encodeToString
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.data.*

class PortableLibraryTest {
    @get:Rule val folder = TemporaryFolder()
    private fun fixture(i: Int) = LibraryEntry(
        "row-$i","Podróż 空 $i",10000L+i,LibraryStatus.entries[i%7],i%10,12,
        if (i%2==0) null else 9,notes="Notatka $i",year=2020,lastModified=1234567.0+i)
    private fun file(name: String) = File(folder.root,name)
    private fun preview(bytes: ByteArray) = PortableLibrary.preview(bytes.inputStream())

    @Test fun thousandEntriesSurviveNewDeviceAndReopen() {
        val records = (1..1000).map(::fixture)
        val source = file("source")
        val data = vaultJson.encodeToString(HubBundlePayload(libraryEntries=records))
        source.writeText("""{"deviceId":"old-device","keyFingerprint":"old-binding","bundle":$data}""")
        val original = LocalVaultRepository(source)
        val expected = original.views.value.bundle.libraryEntries
        assertEquals(1000,expected.size)
        val bytes = original.exportPortable()
        assertFalse(bytes.decodeToString().contains("old-device"))
        assertFalse(bytes.decodeToString().contains("old-binding"))
        val candidate = preview(bytes)
        assertEquals(1000,candidate.count)
        assertEquals(500,candidate.rated)
        val dest = file("target")
        val repo = LocalVaultRepository(dest)
        assertFalse(dest.exists())
        repo.restorePortable(candidate)
        val reopened = LocalVaultRepository(dest)
        val actual = reopened.views.value.bundle.libraryEntries
        assertEquals(expected.size,actual.size)
        expected.indices.forEach { assertEquals(expected[it],actual[it]) }
        assertEquals(1000,reopened.views.value.pendingDeltaCount)
        assertArrayEquals(bytes,reopened.exportPortable())
        assertFalse(dest.readText().contains("old-device"))
    }

    @Test fun corruptTruncatedAndOversizeLeaveDiskAndMemoryAlone() {
        val bytes = PortableLibrary.encode(listOf(fixture(1)))
        val dest = file("target")
        val repo = LocalVaultRepository(dest)
        for (invalid in listOf(bytes.copyOf(20),bytes.copyOf(bytes.size-1),
            bytes.clone().apply { this[42]++ },bytes+0.toByte(),ByteArray(8*1024*1024+41))) {
            assertThrows(IllegalArgumentException::class.java) { repo.restorePortable(preview(invalid)) }
            assertFalse(dest.exists())
            assertTrue(repo.views.value.bundle.libraryEntries.isEmpty())
        }
        assertThrows(IllegalArgumentException::class.java) { PortableLibrary.encode(listOf(fixture(1),fixture(1))) }
        assertThrows(IllegalArgumentException::class.java) { PortableLibrary.encode(listOf(fixture(1).copy(score=11))) }
    }

    @Test fun racingEditAfterPreviewWinsAndMetadataIsOmitted() {
        val dest = file("existing")
        val repo = LocalVaultRepository(dest)
        val bytes = PortableLibrary.encode(listOf(fixture(1).copy(coverUrl="private-marker",aiSummary="private-marker")))
        assertFalse(bytes.decodeToString().contains("private-marker"))
        val candidate = preview(bytes)
        repo.addCatalogEntry(fixture(2))
        val before = dest.readBytes()
        assertThrows(IllegalStateException::class.java) { repo.restorePortable(candidate) }
        assertArrayEquals(before,dest.readBytes())
        assertEquals(fixture(2).title,repo.views.value.bundle.libraryEntries.single().title)
    }

    @Test fun futurePremiereKeepsAutomaticStatus() {
        val row = fixture(1).copy(status=LibraryStatus.UPCOMING, episodesWatched=0, releaseDate="2099-01-01")
        val dest = file("future")
        LocalVaultRepository(dest).restorePortable(preview(PortableLibrary.encode(listOf(row))))
        assertEquals(row,LocalVaultRepository(dest).views.value.bundle.libraryEntries.single())
    }

    @Test fun failedWriteLeavesViewUnchanged() {
        val parent = file("obstruction").apply { writeText("unchanged") }
        val repo = LocalVaultRepository(parent.resolve("target"))
        val before = repo.views.value
        assertThrows(java.io.IOException::class.java) { repo.restorePortable(preview(PortableLibrary.encode(listOf(fixture(3))))) }
        assertEquals(before,repo.views.value)
        assertEquals("unchanged",parent.readText())
    }
}
