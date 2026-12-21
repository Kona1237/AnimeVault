package pl.jankonkol.animevault

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.ui.*
import pl.jankonkol.animevault.data.*

class DiscoveryJourneyTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun fiftyWeightCombinationsSurviveReload() {
        val state = folder.root.resolve("library")
        val repo = LocalVaultRepository(state)
        assertTrue(repo.addCatalogEntry(LibraryEntry("a","Fixture",1)))
        assertTrue(repo.setScore(repo.views.value.bundle.libraryEntries.single().id, 8))
        val file = folder.root.resolve("prefs")
        for (genre in -2..2) for (tag in -2..2) for (reverse in listOf(false,true)) {
            val rows = listOf(
                Recommendation("a","A",75,genres = listOf("Action","Action")),
                Recommendation("b","B",75,tags = listOf(AnimeTag("Space",90))),
                Recommendation("c","C",75)
            ).let { if (reverse) it.reversed() else it }
            file.writeText(Json.encodeToString(mapOf("G · Action" to genre, "T · Space" to tag)))
            val ranked = personalize(rows,readWeights(file.readText()))
            val expected = rows.sortedByDescending { when(it.id) { "a" -> genre; "b" -> tag; else -> 0 } }
            assertEquals(expected,ranked.map { it.item })
            assertEquals(genre != 0,ranked.single { it.item.id == "a" }.explanation.contains("Action"))
            assertEquals(tag != 0,ranked.single { it.item.id == "b" }.explanation.contains("Space"))
            assertEquals(rows,personalize(rows,emptyMap()).map { it.item })
            assertEquals(8,LocalVaultRepository(state).views.value.bundle.libraryEntries.single().score)
        }
    }

    @Test fun invalidSettingsAndMissingMetadata() {
        assertTrue(readWeights("{").isEmpty())
        val original = listOf(Recommendation("b","B",50),Recommendation("a","A",80))
        assertEquals(original,personalize(original,mapOf("G · None" to 1)).map { it.item })
    }
}
