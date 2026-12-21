package pl.jankonkol.animevault.data

import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import pl.jankonkol.animevault.Event
import pl.jankonkol.animevault.Telemetry


// A generation owns the two indexes. A cancelled query can leave reusable
// construction running, but only its own active coroutine may publish a result.
internal class LibrarySearchSnapshot(
    val rows: List<LibraryEntry>,
    private val titles: TitleFts = TitleFts(rows),
    private val lifetime: Job = Job(),
) : Lazy<LibrarySearchEngine> by lazy({ LibrarySearchEngine(rows, titles, lifetime) }), AutoCloseable {
    @Volatile private var ftsAttempted = false

    fun cold(hybrid: Boolean) = !isInitialized() || (hybrid && !ftsAttempted)

    fun prepareTitles() {
        if (!ftsAttempted) {
            titles.ready(lifetime)
            ftsAttempted = true
        }
    }

    fun retire() = lifetime.cancel()
    override fun close() {
        retire()
        titles.close()
    }
}

internal data class LibraryLookup(
    val engine: Lazy<LibrarySearchEngine>,
    val query: String,
    val language: TitleLanguage,
    val hybrid: Boolean,
) {
    fun preview(filters: LibraryFilters, job: Job): LibrarySearchResult? {
        job.ensureActive()
        val snapshot = engine as? LibrarySearchSnapshot ?: return null
        if (!snapshot.cold(hybrid) || query.isBlank()) return null
        return LibrarySearchEngine.preview(snapshot.rows, query, filters, job)
    }

    fun resolve(filters: LibraryFilters, job: Job): LibrarySearchResult {
        job.ensureActive()
        val index = engine.value
        job.ensureActive()
        if (hybrid && query.isNotBlank()) {
            (engine as? LibrarySearchSnapshot)?.prepareTitles()
            job.ensureActive()
        }
        val titleFor = { entry: LibraryEntry -> entry.displayTitle(language) }
        return if (hybrid) index.hybrid(query, filters, job, titleFor)
        else index.search(query, filters, job, titleFor)
    }
}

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

internal enum class MatchReason { EXACT, PREFIX, FRAGMENT, SEMANTIC }

internal data class LibrarySearchResult(
    val entries: List<LibraryEntry>,
    val compatibilityById: Map<String, LibraryCompatibility>,
    val allStatusCount: Int,
    val statusCounts: Map<LibraryStatus, Int>,
    val allRatingCount: Int,
    val scoreCounts: Map<Int, Int>,
    val tiles: List<LibraryFacetCount>,
    val reasons: Map<String, MatchReason> = emptyMap(),
    val provisional: Boolean = false,
)

internal class LibrarySearchEngine(
    entries: List<LibraryEntry>,
    private val titles: TitleFts = TitleFts(entries),
    lifetime: Job? = null,
) : AutoCloseable {
    val ftsReady get() = titles.ready()
    override fun close() = titles.close()
    fun hybrid(query: String, filters: LibraryFilters = LibraryFilters(), job: Job? = null,
        titleFor: (LibraryEntry) -> String = LibraryEntry::title): LibrarySearchResult =
        Telemetry.trace(Event.SEARCH) { titles.rerank(query, search(query, filters, job, titleFor), job) }

    // Bound the cache to one filter on this immutable library snapshot.
    private var pool: Pair<LibraryFilters, List<LibraryEntry>>? = null
    @Synchronized fun semanticPool(filters: LibraryFilters): List<LibraryEntry> {
        pool?.let { if (it.first == filters) return it.second }
        return search("", filters).entries.also { pool = filters to it }
    }

    private val index = entries.mapIndexed { i, row ->
        if (i % 128 == 0) lifetime?.ensureActive()
        IndexedEntry(row)
    }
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
        job: Job? = null,
        titleFor: (LibraryEntry) -> String = LibraryEntry::title,
    ): LibrarySearchResult = Telemetry.trace(Event.SEARCH) {
        job?.ensureActive()
        if (filters.activeCount > 0) Telemetry.hit(Event.FILTER)
        val terms = normalizeSearch(query).split(' ').filter(String::isNotEmpty)
        val (romance, preferences) = filters.facets.partition { it.kind == LibraryFacetKind.ROMANCE }
        val ranked = preferences.size >= 2
        val textAndPreferences = index.filterIndexed { i, entry ->
            if (i % 128 == 0) job?.ensureActive()
            terms.all { it in entry.text } && (preferences.isEmpty() || preferences.any { it in entry.facetStrengths })
        }
        val candidates = if (romance.isEmpty()) textAndPreferences else textAndPreferences.filter { entry ->
            romance.any { it in entry.facetStrengths }
        }
        job?.ensureActive()
        val statusCandidates = candidates.filter { it.matchesRating(filters.selectedRatings) }
        val ratingCandidates = candidates.filter { it.matchesStatus(filters.selectedStatuses) }
        val matching = statusCandidates.filter { it.matchesStatus(filters.selectedStatuses) }
        val facetCounts = IntArray(facetOffsets.size)
        for ((i, row) in matching.withIndex()) {
            if (i % 128 == 0) job?.ensureActive()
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
        job?.ensureActive()
        val sorted = ratingEntries(entries, null, filters.sort ?: RatingSort.UPDATED) { entry ->
            job?.ensureActive()
            titleFor(entry)
        }
        job?.ensureActive()

        LibrarySearchResult(
            entries = if (ranked) sorted.sortedWith(
                compareByDescending<LibraryEntry> {
                    job?.ensureActive()
                    compatibility.getValue(it.id).matchedCount
                }.thenByDescending { compatibility.getValue(it.id).strength },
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

    companion object {
        // Stream a screenful in library order. Never retain a partial index or
        // report partial facet counts. A rare term must not delay the full search.
        fun preview(rows: List<LibraryEntry>, query: String, filters: LibraryFilters, job: Job): LibrarySearchResult? {
            val terms = normalizeSearch(query).split(' ').filter(String::isNotEmpty)
            if (terms.isEmpty()) return null
            val (romance, preferences) = filters.facets.partition { it.kind == LibraryFacetKind.ROMANCE }
            val hits = ArrayList<LibraryEntry>(24)
            val started = System.nanoTime()
            for (row in rows) {
                job.ensureActive()
                if (System.nanoTime() - started >= 100_000_000L) break
                if (filters.selectedStatuses.isNotEmpty() && row.status !in filters.selectedStatuses) continue
                if (filters.selectedRatings.isNotEmpty() && (row.score ?: UNRATED_SCORE) !in filters.selectedRatings) continue
                val indexed = IndexedEntry(row)
                if (terms.any { it !in indexed.text }) continue
                if (romance.isNotEmpty() && romance.none { it in indexed.facetStrengths }) continue
                if (preferences.isNotEmpty() && preferences.none { it in indexed.facetStrengths }) continue
                hits.add(row)
                if (hits.size == 24) break
            }
            job.ensureActive()
            if (hits.isEmpty()) return null
            return LibrarySearchResult(hits, emptyMap(), 0, emptyMap(), 0, emptyMap(), emptyList(), provisional = true)
        }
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
        val text = normalizeSearch(buildList {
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

// Fold Latin accents without dropping Japanese voicing marks or splitting Hangul.
private val latinMarks = Regex("(?<=[\\p{sc=Latin}])\\p{M}+")
private val separators = Regex("[^\\p{L}\\p{N}\\p{M}]+")
internal fun normalizeSearch(text: String): String {
    val n = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKD)
        .lowercase(java.util.Locale.ROOT).replace('ł','l').replace(latinMarks,"")
    return java.text.Normalizer.normalize(n, java.text.Normalizer.Form.NFC)
        .replace(separators," ").trim()
}
