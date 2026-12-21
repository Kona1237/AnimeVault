package pl.jankonkol.animevault

import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.CatalogRequest

class OfflineCatalogFlowTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun offlineBatchSurvivesRestartWithoutDuplicates() = runBlocking {
        val titles = catalogTitles(
            "Alien Stage;alien stage;https://myanimelist.net/anime/55255;Whispering me a love sonc;__missing__",
            commas = false,
        )
        var reads = 0
        val groups = mutableListOf<CatalogGroup>()
        CatalogRequest(titles, true, 1).load(local = { queries ->
            reads++
            OfflineCatalog(File("src/main/assets/catalog.tsv").readBytes()) {
                File("src/main/assets/catalog.avc").readBytes()
            }.search(queries)
                .withCatalogPosters { File("src/main/assets/$CATALOG_POSTERS").inputStream() }
        }, remote = { error("Offline request reached network") }, emit = { groups.add(it) })
        assertEquals(1, reads)
        assertEquals(titles, groups.map { it.query })
        assertTrue(groups.all { it.offline })
        assertEquals(listOf(55255L, 55255L, 54233L, null), groups.map { it.rows.singleOrNull()?.malId })
        assertTrue(groups.last().rows.isEmpty())
        val rows = groups.flatMap { it.rows }
        val state = File(folder.root, "state.json")
        assertEquals(2, LocalVaultRepository(state).addCatalogEntries(rows))
        val reopened = LocalVaultRepository(state)
        assertEquals(0, reopened.addCatalogEntries(rows))
        val saved = reopened.views.value.bundle.libraryEntries
        assertEquals(2, saved.size)
        assertEquals(setOf(55255L, 54233L), saved.map { it.malId }.toSet())
    }

    @Test fun tenAliasesAndMissingPosterIndex() = runBlocking {
        val names = List(10) { "alias-$it" }
        val groups = mutableListOf<CatalogGroup>()
        val lines = names.mapIndexed { i, alias -> "${i+1}\t2026\t12\tFixture $i\t$alias" }
        CatalogRequest(names, true, 2).load(
            local = { offlineTitles(lines.asSequence(), it).withCatalogPosters { throw IOException() } },
            remote = { error("Unexpected remote lookup") }, emit = { groups.add(it) },
        )
        assertEquals((1L..10L).toList(), groups.map { it.rows.single().malId })
    }

    @Test fun autoStillUsesRemoteAndRejectsOversizeBatch() = runBlocking {
        var calls = 0
        val request = CatalogRequest(listOf("fixture"), false, 3)
        request.load(local = { error("Unexpected fallback") }, remote = {
            calls++
            listOf(LibraryEntry("fixture", it, 1L))
        }) { assertFalse(it.offline) }
        assertEquals(1, calls)
        val invalid = request.copy(titles = List(11) { "fixture-$it" }, offlineOnly = true)
        val failure = runCatching {
            invalid.load({ error("Unexpected local search") }, { error("Unexpected network") }) {}
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
    }
}
