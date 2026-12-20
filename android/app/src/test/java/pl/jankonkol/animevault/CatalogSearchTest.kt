package pl.jankonkol.animevault

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.*

class CatalogSearchTest {
    @Test fun partialRetryRequiresSupportFromOtherWords() = runBlocking {
        val calls = mutableListOf<String>()
        val rows = searchCatalog("Violet Evergarden Movi", {
            calls += it
            if (it == "evergarden") listOf(LibraryEntry("a", "Violet Evergarden Movie"),
                LibraryEntry("b", "Evergarden Diaries")) else emptyList()
        }, { emptyList() })
        assertEquals(listOf("Violet Evergarden Movi", "evergarden"), calls)
        assertEquals("a", rows.single().id)
    }

    @Test fun independentProviderIds() {
        val rows = decodeAniSearch("""{"data":{"Page":{"media":[
            {"id":8,"idMal":null,"title":{"english":"A"}},
            {"id":9,"title":{"english":"B"}},
            {"id":9,"title":{"english":"B"}},
            {"id":10,"idMal":8,"title":{"english":"C"}},
            {"id":0,"idMal":0,"title":{"english":"Invalid"}}
        ]}}}""")
        assertEquals(listOf("catalog-anilist-8", "catalog-anilist-9", "catalog-mal-8"), rows.map { it.id })
        assertEquals(listOf(null, null, 8L), rows.map { it.malId })
    }

    @Test fun alienStageUsesVerifiedRecordDuringOutage() = runBlocking {
        for (query in listOf(" ALIEN   Stage ", "alnst", "https://myanimelist.net/anime/55255/Alien_Stage")) {
            val entry = searchCatalog(query, {
                assertEquals("Alien Stage", it)
                emptyList()
            }, { throw java.io.IOException() }).single()
            assertEquals("Alien Stage", entry.title)
            assertEquals(55255L, entry.malId)
            assertEquals("catalog-mal-55255", entry.id)
            assertEquals(12, entry.totalEpisodes)
            assertEquals("2022-09-07", entry.startDate)
        }
    }

    @Test fun liveMalWinsForAlias() = runBlocking {
        val live = LibraryEntry("catalog-mal-55255", "Alien Stage", 55255L, studio = "live")
        assertEquals(live, searchCatalog("ALNST", { emptyList() }, {
            assertEquals("Alien Stage", it)
            listOf(LibraryEntry("other", "Other", 12L), live)
        }).single())
    }

    @Test fun missingMalChecksJikanWithoutConflatingRemakes() = runBlocking {
        val old = LibraryEntry("catalog-anilist-9", "Same", year = 1980)
        val newer = LibraryEntry("catalog-mal-9", "Same", 9L, year = 2020)
        assertEquals(listOf(newer, old), searchCatalog("Same", { listOf(old) }, { listOf(newer) }))
        assertEquals(listOf(old), searchCatalog("Same", { listOf(old) }, { throw java.io.IOException() }))
    }

    @Test fun unrelatedJikanHitsCannotDisplaceAniList() = runBlocking {
        val exact = LibraryEntry("catalog-anilist-10", "Exact")
        val unrelated = (1L..12L).map { LibraryEntry("catalog-mal-$it", "Other $it", it) }
        assertEquals(listOf(exact), searchCatalog("Exact", { listOf(exact) }, { unrelated }))
    }

    @Test fun malLinkRequiresMatchingIdentity() = runBlocking {
        val url = "https://myanimelist.net/anime/54233/Whisper?x=1"
        assertEquals("https://api.jikan.moe/v4/anime/54233", catalogSearchUri(url).toString())
        val rows = decodeCatalogSearch("""{"data":{"mal_id":54233,"title":"Whisper"}}""")
        assertEquals(rows, searchCatalog(url, { error("unexpected") }, { rows }))
        assertTrue(searchCatalog(url.replace("54233", "123"), { error("unexpected") }, { rows }).isEmpty())
    }

    @Test fun whisperAliasesUseVerifiedTitle() = runBlocking {
        for (ending in listOf("song", "sonc")) {
            val result = searchCatalog("whispering me a love $ending", {
                assertEquals("Whisper Me a Love Song", it)
                decodeAniSearch("""{"data":{"Page":{"media":[{"id":160181,"idMal":54233,
                    "title":{"english":"Whisper Me a Love Song"}}]}}}""")
            }, { error("unexpected fallback") })
            assertEquals(54233L, result.single().malId)
        }
    }

    @Test fun emptyResultsUseJikanWithoutRewritingUnrelatedTitles() = runBlocking {
        val calls = mutableListOf<String>()
        searchCatalog("Alien Stage 2", { calls.add(it); emptyList() }, { calls.add(it); emptyList() })
        assertEquals(listOf("Alien Stage 2", "Alien Stage 2"), calls)
    }
}
