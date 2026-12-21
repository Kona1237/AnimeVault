package pl.jankonkol.animevault

import android.test.InstrumentationTestCase
import java.util.UUID
import pl.jankonkol.animevault.data.*

class PortableJourneyTest : InstrumentationTestCase() {
    private val dir get() = instrumentation.targetContext.also {
        check(it.packageName.endsWith(".lab"))
    }.cacheDir.resolve("portable-lab").apply { mkdirs() }
    private val marker get() = dir.resolve("last")
    private fun rows() = (1..1000).map {
        LibraryEntry("sample-$it","Fixture $it",malId=it.toLong(),episodesWatched=it%9,
            totalEpisodes=12,score=it%10+1,notes="Synthetic $it")
    }

    fun testImport() {
        val file = dir.resolve(UUID.randomUUID().toString())
        val repo = LocalVaultRepository(file)
        val bytes = PortableLibrary.encode(rows())
        val damaged = bytes.clone().apply { this[lastIndex]++ }
        assertTrue(runCatching { PortableLibrary.preview(damaged.inputStream()) }.isFailure)
        val preview = PortableLibrary.preview(bytes.inputStream())
        assertEquals(1000,preview.count)
        assertFalse(file.exists())
        repo.restorePortable(preview)
        marker.writeText(file.name + "\n" + android.os.Process.myPid())
    }

    fun testReopen() {
        val (id,pid) = marker.readLines()
        assertTrue(android.os.Process.myPid() != pid.toInt())
        val repo = LocalVaultRepository(dir.resolve(UUID.fromString(id).toString()))
        assertEquals(rows(),repo.views.value.bundle.libraryEntries)
        assertTrue(PortableLibrary.encode(rows()).contentEquals(repo.exportPortable()))
    }
}
