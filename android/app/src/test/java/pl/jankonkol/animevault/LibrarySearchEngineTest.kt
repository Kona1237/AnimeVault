package pl.jankonkol.animevault

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.jankonkol.animevault.data.AnimeTag
import pl.jankonkol.animevault.data.DnaPreset
import pl.jankonkol.animevault.data.ClientDeltaPayload
import pl.jankonkol.animevault.data.HubBundlePayload
import pl.jankonkol.animevault.data.LibraryFieldPatch
import pl.jankonkol.animevault.data.LibraryMutation
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.LibraryFacet
import pl.jankonkol.animevault.data.LibraryFacetKind
import pl.jankonkol.animevault.data.LibraryFilters
import pl.jankonkol.animevault.data.LibrarySearchEngine
import pl.jankonkol.animevault.data.LibraryStatus
import pl.jankonkol.animevault.data.RatingSort
import pl.jankonkol.animevault.data.UNRATED_SCORE
import pl.jankonkol.animevault.data.collapsedFilterCount
import pl.jankonkol.animevault.ui.LibraryFiltersSaver

class LibrarySearchEngineTest {
    private val frieren = LibraryEntry(
        "1", "Frieren: Beyond Journey’s End", status = LibraryStatus.WATCHING, score = 9,
        alternateTitles = listOf("Sousou no Frieren", "Frieren: U kresu drogi"),
        genres = listOf("Przygodowe", "Fantasy"),
        tags = listOf(AnimeTag("Podróż", 96), AnimeTag("PODROZ", 50), AnimeTag("Magia", 89)),
        dnaProfile = mapOf("Światotwórstwo" to 89, "Emocje" to 76, "Psychologia" to 60, "Komedia" to 0),
        studio = "Madhouse", country = "Japonia", season = "fall", year = 2023,
        notes = "Powtórka w weekend", synopsisPl = "Elfka wraca na północ.", aiSummary = "Refleksja o czasie.",
    )
    private val shiro = LibraryEntry(
        "2", "Shiro", status = LibraryStatus.INTERESTED,
        tags = listOf(AnimeTag("podróż", 84), AnimeTag("Spisek", 100)),
        dnaProfile = mapOf("Mrok" to 70, "Tajemnica" to 80, "Światotwórstwo" to 59),
    )
    private val gate = LibraryEntry("3", "Steins;Gate", status = LibraryStatus.DROPPED)
    private val engine = LibrarySearchEngine(listOf(frieren, shiro, gate))

    @Test
    fun newestFirstIncludesOfflineEditsAndKeepsExplicitSort() {
        val old = frieren.copy(lastModified = 10.1)
        val recent = gate.copy(lastModified = 10.2)
        val bundle = HubBundlePayload(libraryEntries = listOf(shiro, old, recent))
        val search = LibrarySearchEngine(bundle.libraryEntries)
        assertEquals(listOf(recent, old, shiro), search.search("").entries)
        assertEquals(listOf(old, shiro, recent), search.search("", LibraryFilters(sort = RatingSort.TITLE)).entries)
        assertEquals(0, LibraryFilters().activeCount)

        val delta = ClientDeltaPayload(
            libraryMutations = listOf(LibraryMutation(shiro.id, score = 8)),
            fieldPatches = listOf(14L, 11L).map {
                LibraryFieldPatch(shiro.id, baseHubSequence = 1uL, editedAt = it, score = 8)
            },
        )
        val edited = delta.applyTo(bundle).libraryEntries
        assertEquals(listOf(shiro.copy(score = 8, lastModified = 14.0), recent, old),
            LibrarySearchEngine(edited).search("").entries)
    }

    @Test
    fun matchesEverySearchFieldAndCombinesWordsAcrossFields() {
        val queries = listOf(
            "beyond journey", "u kresu drogi", "sousou", "przygodowe", "magia", "emocjonalne",
            "madhouse", "japonia", "jesien 2023", "fall",
            "powtorka", "elfka", "refleksja", "przygodowe MADHOUSE polnoc",
        )
        for (query in queries) assertEquals(query, listOf(frieren), engine.search(query).entries)
        assertEquals(listOf(frieren, shiro), engine.search("swiatotworstwo").entries)
        assertEquals(listOf(gate), engine.search(" STEINS ; Gate  ").entries)
        assertTrue(engine.search("komedia").entries.isEmpty())
        assertTrue(engine.search("madhouse spisek").entries.isEmpty())
        assertEquals(listOf(frieren, shiro, gate), engine.search("  ").entries)
    }

    @Test
    fun matchesMultiSourceKnowledgeWithTheExistingNormalization() {
        val enriched = frieren.copy(
            director = "Keiichirō Saitō",
            cast = listOf("Atsumi Tanezaki"),
            openingThemes = listOf("YOASOBI – Yūsha"),
            endingThemes = listOf("milet – Anytime Anywhere"),
            contentWarnings = listOf("Fantasy violence"),
            wikipediaEnSummary = "An elven mage revisits her past.",
            streamingPlatforms = listOf("Crunchyroll"),
            crossIds = mapOf("AniList" to "154587"),
        )
        val search = LibrarySearchEngine(listOf(enriched, shiro, gate))
        for (query in listOf(
            "keiichiro saito", "atsumi tanezaki", "yoasobi yusha", "milet anytime", "crunchyroll",
            "fantasy violence", "elven mage", "anilist 154587", "tanezaki yusha crunchyroll",
        )) {
            assertEquals(query, listOf(enriched), search.search(query).entries)
        }
        assertTrue(search.search("steins yoasobi").entries.isEmpty())
    }

    @Test
    fun facetOrderingTracksLiveCountsAndNormalizedLabelsIncludingRestoredFilters() {
        val restored = LibraryFacet(LibraryFacetKind.TAG, "Łąka")
        val filters = LibraryFilters(facets = setOf(restored))
        val search = LibrarySearchEngine(listOf(
            gate.copy(genres = listOf("Żaba", "Łódź", "Magia", "Akcja")),
            shiro.copy(genres = listOf("Żaba")),
        ))
        fun labels(query: String, selection: LibraryFilters = LibraryFilters()) =
            search.search(query, selection).tiles.filter {
                it.facet.kind == LibraryFacetKind.GENRE || it.facet == restored
            }.map { it.label to it.count }
        assertEquals(listOf("Żaba" to 2, "Akcja" to 1, "Łódź" to 1, "Magia" to 1), labels(""))
        assertEquals(listOf("Akcja" to 1, "Łódź" to 1, "Magia" to 1, "Żaba" to 1), labels("steins"))
        assertEquals(listOf("Akcja", "Łąka", "Łódź", "Magia", "Żaba").map { it to 0 }, labels("", filters))
    }

    @Test
    fun liveCountsRespectOtherFacetsAndKeepInterestedAndDroppedSeparate() {
        val all = engine.search("")
        assertEquals(1, all.statusCounts[LibraryStatus.INTERESTED])
        assertEquals(1, all.statusCounts[LibraryStatus.DROPPED])
        assertEquals(listOf(shiro), engine.search("", LibraryFilters(selectedStatuses = setOf(LibraryStatus.INTERESTED))).entries)
        assertEquals(listOf(gate), engine.search("", LibraryFilters(selectedStatuses = setOf(LibraryStatus.DROPPED))).entries)
        val journey = LibraryFacet(LibraryFacetKind.TAG, "podroz")
        val magic = LibraryFacet(LibraryFacetKind.TAG, "magia")
        val adventure = LibraryFacet(LibraryFacetKind.GENRE, "przygodowe")
        val fantasy = LibraryFacet(LibraryFacetKind.DNA, DnaPreset.WORLD_BUILDING.id)
        assertEquals(2, all.tiles.single { it.facet == journey }.count)
        assertEquals(1, all.tiles.single { it.facet == magic }.count)

        val filters = LibraryFilters()
            .toggling(adventure).toggling(fantasy).toggling(journey).toggling(magic)
        val selected = engine.search("", filters.copy(selectedStatuses = setOf(LibraryStatus.WATCHING), selectedRatings = setOf(9)))
        assertEquals(listOf(frieren), selected.entries)
        assertEquals(1, selected.allStatusCount)
        assertEquals(1, selected.scoreCounts[9])
        assertEquals(1, selected.tiles.single { it.facet == magic }.count)
        assertEquals(0, selected.tiles.single { it.facet.key == "spisek" }.count)
        assertTrue(engine.search("", filters.copy(selectedRatings = setOf(3))).entries.isEmpty())
        assertTrue(engine.search("Steins", filters).entries.isEmpty())
        assertEquals("Podróż", engine.search("Steins", filters).tiles.single { it.facet == journey }.label)
        assertEquals(listOf(frieren, shiro), engine.search("", filters.toggling(magic)).entries)
        assertEquals(
            listOf(shiro, gate, frieren),
            engine.search("", LibraryFilters(sort = RatingSort.LOW_FIRST)).entries,
        )
    }

    @Test
    fun combinesAlternativeStatusesAndRatingsWithPartialFacetMatches() {
        val upcoming = frieren.copy(id = "upcoming", status = LibraryStatus.UPCOMING, score = 10)
        val unrated = upcoming.copy(id = "unrated", score = null)
        val legacyUnrated = frieren.copy(id = "legacy-unrated", score = UNRATED_SCORE)
        val otherStatus = upcoming.copy(id = "completed", status = LibraryStatus.COMPLETED)
        val otherRating = upcoming.copy(id = "eight", score = 8)
        val noGenre = upcoming.copy(id = "no-genre", genres = emptyList())
        val noDna = upcoming.copy(id = "no-dna", dnaProfile = emptyMap())
        val noTag = upcoming.copy(id = "no-tag", tags = emptyList())
        val search = LibrarySearchEngine(listOf(frieren, upcoming, unrated, legacyUnrated, otherStatus, otherRating, noGenre, noDna, noTag))
        val filters = LibraryFilters(
            selectedStatuses = setOf(LibraryStatus.WATCHING, LibraryStatus.UPCOMING),
            selectedRatings = setOf(9, 10),
            facets = setOf(
                LibraryFacet(LibraryFacetKind.GENRE, "fantasy"),
                LibraryFacet(LibraryFacetKind.DNA, DnaPreset.WORLD_BUILDING.id),
                LibraryFacet(LibraryFacetKind.TAG, "magia"),
            ),
        )
        val rated = search.search("", filters)
        assertEquals(listOf(frieren, upcoming, noGenre, noTag, noDna), rated.entries)
        assertEquals(6, rated.allStatusCount)
        assertEquals(mapOf(LibraryStatus.WATCHING to 1, LibraryStatus.UPCOMING to 4, LibraryStatus.COMPLETED to 1), rated.statusCounts)
        assertEquals(8, rated.allRatingCount)
        assertEquals(mapOf(UNRATED_SCORE to 2, 8 to 1, 9 to 1, 10 to 4), rated.scoreCounts)
        assertEquals(4, rated.tiles.single { it.facet.key == "magia" }.count)

        val includingUnrated = search.search("", filters.copy(selectedRatings = filters.selectedRatings + UNRATED_SCORE))
        assertEquals(listOf(frieren, legacyUnrated, unrated, upcoming, noGenre, noTag, noDna), includingUnrated.entries)
        assertEquals(5, includingUnrated.statusCounts[LibraryStatus.UPCOMING])
        assertEquals(rated.scoreCounts, includingUnrated.scoreCounts)
        assertEquals(listOf(legacyUnrated, unrated), search.search("", filters.copy(selectedRatings = setOf(UNRATED_SCORE))).entries)
    }

    @Test
    fun ranksThreeTwoAndOneMatchesAndExcludesZero() {
        val two = frieren.copy(id = "two", title = "A sequel", genres = emptyList(), score = 10)
        val one = shiro.copy(id = "one", title = "A prequel", score = 10)
        val search = LibrarySearchEngine(listOf(gate, one, two, frieren))
        val genre = LibraryFacet(LibraryFacetKind.GENRE, "fantasy")
        val trip = LibraryFacet(LibraryFacetKind.TAG, "podroz")
        val magic = LibraryFacet(LibraryFacetKind.TAG, "magia")
        val filters = LibraryFilters(facets = setOf(genre, trip, magic), sort = RatingSort.HIGH_FIRST)

        val result = search.search("", filters)
        assertEquals(listOf(frieren, two, one), result.entries)
        assertEquals(listOf(3, 2, 1), result.entries.map { result.compatibilityById.getValue(it.id).matchedCount })
        assertTrue(result.compatibilityById.values.all { it.total == 3 })
        assertEquals(listOf(two), search.search("sequel", filters).entries)

        val single = search.search("", LibraryFilters(facets = setOf(genre)))
        assertEquals(listOf(frieren), single.entries)
        assertTrue(single.compatibilityById.isEmpty())
    }

    @Test
    fun breaksEqualMatchCountsByTagRankThenSortWithBinaryDnaStrength() {
        val strongerDna = frieren.copy(
            id = "stronger-dna", title = "Z", score = 5, dnaProfile = mapOf("Światotwórstwo" to 99),
        )
        val strongerTag = frieren.copy(
            id = "stronger-tag", title = "A", score = 8, tags = listOf(AnimeTag("Magia", 99)),
        )
        val highestRating = strongerDna.copy(id = "highest-rating", title = "Y", score = 10)
        val filters = LibraryFilters(
            facets = setOf(LibraryFacet(LibraryFacetKind.DNA, DnaPreset.WORLD_BUILDING.id), LibraryFacet(LibraryFacetKind.TAG, "magia")),
            sort = RatingSort.HIGH_FIRST,
        )
        val search = LibrarySearchEngine(listOf(frieren, strongerTag, strongerDna, highestRating))
        val result = search.search("", filters)
        assertEquals(listOf(strongerTag, highestRating, frieren, strongerDna), result.entries)
        assertEquals(199, result.compatibilityById.getValue(strongerTag.id).strength)
        assertEquals(189, result.compatibilityById.getValue(strongerDna.id).strength)
    }

    @Test
    fun onlySelectionsBeyondTwoAreCollapsedAndRemovingUpdatesTheCount() {
        val genre = LibraryFacet(LibraryFacetKind.GENRE, "fantasy")
        val dna = LibraryFacet(LibraryFacetKind.DNA, DnaPreset.WORLD_BUILDING.id)
        val tag = LibraryFacet(LibraryFacetKind.TAG, "magia")
        val filters = LibraryFilters(
            selectedStatuses = setOf(LibraryStatus.WATCHING, LibraryStatus.UPCOMING),
            selectedRatings = setOf(9, 10),
        ).toggling(genre).toggling(dna).toggling(tag)
        assertEquals(7, filters.activeCount)
        assertEquals(5, collapsedFilterCount(filters.activeCount, expanded = false))
        assertEquals(0, collapsedFilterCount(filters.activeCount, expanded = true))
        assertEquals(4, collapsedFilterCount(filters.toggling(dna).activeCount, expanded = false))
        for (count in 0..2) assertEquals(0, collapsedFilterCount(count, expanded = false))
    }

    @Test
    fun savedFiltersRoundTripAndRestoreLegacySingleSelections() {
        val facet = LibraryFacet(LibraryFacetKind.TAG, "magia")
        val filters = LibraryFilters(
            selectedStatuses = setOf(LibraryStatus.UPCOMING, LibraryStatus.WATCHING),
            selectedRatings = setOf(10, UNRATED_SCORE),
            sort = RatingSort.TITLE,
            facets = setOf(facet),
        )
        val saved = with(LibraryFiltersSaver) { SaverScope { true }.save(filters) }
        assertEquals(filters, LibraryFiltersSaver.restore(checkNotNull(saved)))
        assertEquals(
            filters.copy(selectedStatuses = setOf(LibraryStatus.WATCHING), selectedRatings = setOf(9)),
            LibraryFiltersSaver.restore(arrayListOf("WATCHING", "9", "TITLE", "TAG", "magia")),
        )
    }
}
