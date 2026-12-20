package pl.jankonkol.animevault.data

import pl.jankonkol.animevault.Event
import pl.jankonkol.animevault.Telemetry
internal enum class LibraryFacetKind { GENRE, DNA, TAG, ROMANCE }

internal data class LibraryFacet(val kind: LibraryFacetKind, val key: String)

internal data class LibraryFilters(
    val selectedStatuses: Set<LibraryStatus> = emptySet(),
    val selectedRatings: Set<Int> = emptySet(),
    val sort: RatingSort? = null,
    val facets: Set<LibraryFacet> = emptySet(),
) {
    val activeCount: Int get() = selectedStatuses.size + selectedRatings.size + facets.size + if (sort == null) 0 else 1

    fun toggling(facet: LibraryFacet): LibraryFilters =
        copy(facets = if (facet in facets) facets - facet else facets + facet)
}

internal fun collapsedFilterCount(activeCount: Int, expanded: Boolean): Int =
    if (expanded) 0 else (activeCount - 2).coerceAtLeast(0)

internal data class LibraryFacetCount(val facet: LibraryFacet, val label: String, val count: Int)

internal data class LibraryCompatibility(val matchedCount: Int, val total: Int, val strength: Int)

internal data class LibrarySearchResult(
    val entries: List<LibraryEntry>,
    val compatibilityById: Map<String, LibraryCompatibility>,
    val allStatusCount: Int,
    val statusCounts: Map<LibraryStatus, Int>,
    val allRatingCount: Int,
    val scoreCounts: Map<Int, Int>,
    val tiles: List<LibraryFacetCount>,
)

internal class LibrarySearchEngine(entries: List<LibraryEntry>) {
    private val index = entries.map(::IndexedEntry)
    private val facetLabels = buildMap {
        DnaPreset.entries.forEach { put(LibraryFacet(LibraryFacetKind.DNA, it.id), it.label) }
        RomanceDynamic.entries.forEach { put(LibraryFacet(LibraryFacetKind.ROMANCE, it.wire), it.label) }
        index.forEach { indexed ->
            indexed.entry.genres.forEach { genre ->
                val key = normalizeLibraryText(genre)
                if (key.isNotEmpty()) putIfAbsent(LibraryFacet(LibraryFacetKind.GENRE, key), genre.trim())
            }
        }
        index.flatMap { it.tags.values }.sortedByDescending(AnimeTag::rank).forEach { tag ->
            putIfAbsent(LibraryFacet(LibraryFacetKind.TAG, normalizeLibraryText(tag.name)), tag.name)
        }
    }

    // Labels are fixed for the lifetime of this index. Counts change on every keystroke.
    private val facetSortKeys = facetLabels.mapValues { normalizeLibraryText(it.value) }

    // Keep dense offsets on the index so each search needs only local counters.
    private val facetOffsets = facetLabels.keys.withIndex().associate { it.value to it.index }

    init {
        for (row in index) {
            val keys = row.facetStrengths.keys
            val offsets = IntArray(keys.size)
            var i = 0
            for (key in keys) offsets[i++] = facetOffsets.getValue(key)
            row.offsets = offsets
        }
    }

    fun search(
        query: String,
        filters: LibraryFilters = LibraryFilters(),
        titleFor: (LibraryEntry) -> String = LibraryEntry::title,
    ): LibrarySearchResult = Telemetry.trace(Event.SEARCH) {
        if (filters.activeCount > 0) Telemetry.hit(Event.FILTER)
        val terms = normalizeLibraryText(query).split(' ').filter(String::isNotEmpty)
        val (romance, preferences) = filters.facets.partition { it.kind == LibraryFacetKind.ROMANCE }
        val ranked = preferences.size >= 2
        val textAndPreferences = index.filter { entry ->
            terms.all { it in entry.text } && (preferences.isEmpty() || preferences.any { it in entry.facetStrengths })
        }
        val candidates = if (romance.isEmpty()) textAndPreferences else textAndPreferences.filter { entry ->
            romance.any { it in entry.facetStrengths }
        }
        val statusCandidates = candidates.filter { it.matchesRating(filters.selectedRatings) }
        val ratingCandidates = candidates.filter { it.matchesStatus(filters.selectedStatuses) }
        val matching = statusCandidates.filter { it.matchesStatus(filters.selectedStatuses) }
        val facetCounts = IntArray(facetOffsets.size)
        for (row in matching) {
            for (offset in row.offsets) facetCounts[offset]++
        }
        val romanceCounts = textAndPreferences.asSequence()
            .filter { it.matchesStatus(filters.selectedStatuses) && it.matchesRating(filters.selectedRatings) }
            .mapNotNull { it.romance }.groupingBy { it.wire }.eachCount()
        val entries = matching.map { it.entry }
        val compatibility = if (ranked) matching.associate { indexed ->
            val strengths = preferences.mapNotNull { indexed.facetStrengths[it] }
            indexed.entry.id to LibraryCompatibility(strengths.size, preferences.size, strengths.sum())
        } else emptyMap()
        val sorted = ratingEntries(entries, null, filters.sort ?: RatingSort.UPDATED, titleFor)

        LibrarySearchResult(
            entries = if (ranked) sorted.sortedWith(
                compareByDescending<LibraryEntry> { compatibility.getValue(it.id).matchedCount }
                    .thenByDescending { compatibility.getValue(it.id).strength },
            ) else sorted,
            compatibilityById = compatibility,
            allStatusCount = statusCandidates.size,
            statusCounts = statusCandidates.groupingBy { it.entry.status }.eachCount(),
            allRatingCount = ratingCandidates.size,
            scoreCounts = ratingFilterCounts(ratingCandidates.map { it.entry }),
            tiles = (facetLabels.keys + filters.facets).map { facet ->
                val count = if (facet.kind == LibraryFacetKind.ROMANCE) romanceCounts[facet.key] else facetOffsets[facet]?.let { facetCounts[it] }
                LibraryFacetCount(facet, facetLabels[facet] ?: facet.key, count ?: 0)
            }.sortedWith(compareByDescending<LibraryFacetCount> { it.count }.thenBy {
                facetSortKeys[it.facet] ?: normalizeLibraryText(it.label)
            }),
        )
    }

    private class IndexedEntry(val entry: LibraryEntry) {
        lateinit var offsets: IntArray
        val tags = entry.tags.rankedTags().associateBy { normalizeLibraryText(it.name) }
        val profile = entry.animeDNA
        val romance = entry.romanceKind
        val traits = if (profile == null) emptyList() else DnaPreset.entries.filter { it.matches(profile) }
        val facetStrengths = buildMap {
            entry.genres.map(::normalizeLibraryText).filter(String::isNotEmpty).forEach {
                put(LibraryFacet(LibraryFacetKind.GENRE, it), 0)
            }
            romance?.let { put(LibraryFacet(LibraryFacetKind.ROMANCE, it.wire), 0) }
            traits.forEach { preset ->
                put(LibraryFacet(LibraryFacetKind.DNA, preset.id), 100)
            }
            tags.filterValues { it.rank >= 60 }.forEach { (key, tag) ->
                put(LibraryFacet(LibraryFacetKind.TAG, key), tag.rank)
            }
        }
        val text = normalizeLibraryText(buildList {
            add(entry.title)
            addAll(entry.alternateTitles)
            addAll(entry.genres)
            addAll(tags.values.map(AnimeTag::name))
            addAll(entry.cast)
            addAll(entry.openingThemes)
            addAll(entry.endingThemes)
            addAll(entry.contentWarnings)
            addAll(entry.streamingPlatforms)
            for ((source, id) in entry.crossIds) {
                add(source)
                add(id)
            }
            addAll(profile?.categories().orEmpty())
            addAll(profile?.scores().orEmpty().map { it.first })
            if (profile?.worldBuilding != null) add("Światotwórstwo world building")
            for (trait in traits) {
                add(trait.id)
                add(trait.label)
            }
            addAll(listOfNotNull(
                entry.englishTitle, entry.romajiTitle, entry.studio, entry.country, entry.season,
                entry.seasonPeriod().season?.label, entry.year?.toString(), entry.notes, entry.synopsisPl, entry.aiSummary,
                entry.director, entry.wikipediaEnSummary, entry.englishSynopsis,
                romance?.label, entry.romanceDynamicSummaryPL,
            ))
        }.joinToString(" "))

        fun matchesStatus(statuses: Set<LibraryStatus>) = statuses.isEmpty() || entry.status in statuses
        fun matchesRating(ratings: Set<Int>) = ratings.isEmpty() || (entry.score ?: UNRATED_SCORE) in ratings
    }
}
