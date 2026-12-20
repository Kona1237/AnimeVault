package pl.jankonkol.animevault.data

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import kotlin.math.abs

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class BacklogRecommendation(
    @JsonNames("id", "uuid") val animeId: String? = null,
    @JsonNames("malID") val malId: Long? = null,
    val title: String? = null,
)

internal enum class RecommendationMode(val label: String) {
    NEW_ANIME("Nowe"),
    BACKLOG("Nieobejrzane z bazy"),
}

internal fun HubBundlePayload.newRecommendations(): List<Recommendation> =
    recommendations.filter { it.libraryMatch(libraryEntries) == null }

internal const val SYNCED_RECOMMENDATION_LIMIT = 60
private const val RECOMMENDATION_PAGE_SIZE = 20

internal class RecommendationPages(bundle: HubBundlePayload) : RankedPages<Recommendation>(
    bundle.recommendations.take(SYNCED_RECOMMENDATION_LIMIT).chunked(RECOMMENDATION_PAGE_SIZE)
        .map { page -> page.filter { it.libraryMatch(bundle.libraryEntries) == null } },
)

internal open class RankedPages<T>(private val pages: List<List<T>>) {
    fun visiblePage(requested: Int): Int =
        pages.indices.lastOrNull { it <= requested && pages[it].isNotEmpty() }
            ?: pages.indexOfFirst { it.isNotEmpty() }.coerceAtLeast(0)

    fun items(page: Int): List<T> = pages.getOrElse(page) { emptyList() }

    fun next(page: Int): Int? = pages.indices.firstOrNull { it > page && pages[it].isNotEmpty() }

    fun pageAfterRefresh(previousPage: Int?): Int? = next(previousPage ?: -1)
}

private fun HubBundlePayload.eligibleBacklog(): List<LibraryEntry> {
    val excluded = feedbackSignals.filter { !it.deleted && it.suppressed == true }
        .mapTo(hashSetOf(), FeedbackSignal::identity)
    return libraryEntries.filter {
        (it.status == LibraryStatus.ON_HOLD || it.status == LibraryStatus.INTERESTED ||
            it.status == LibraryStatus.UPCOMING || it.status == LibraryStatus.PLANNED) &&
            it.canIncrement && FeedbackSignal(it.malId, it.title).identity() !in excluded
    }
}

internal fun HubBundlePayload.backlogPages(): RankedPages<LibraryEntry> {
    // Older snapshots had no reserve and used the local ranking as a supplement.
    if (backlogReserve == null) return RankedPages(rankedBacklog().chunked(RECOMMENDATION_PAGE_SIZE))
    val eligible = eligibleBacklog().associateBy(LibraryEntry::id)
    val seen = hashSetOf<String>()
    fun resolve(page: List<BacklogRecommendation>) = page.mapNotNull {
        val entry = findLibraryEntry(it.animeId.orEmpty(), it.malId, it.title.orEmpty())
        eligible[entry?.id]?.takeIf { candidate -> seen.add(candidate.id) }
    }
    return RankedPages(listOf(resolve(backlogRecommendations.orEmpty())) +
        backlogReserve.chunked(RECOMMENDATION_PAGE_SIZE).map(::resolve))
}

internal fun HubBundlePayload.rankedBacklog(): List<LibraryEntry> {
    val eligible = eligibleBacklog()
    val eligibleIds = eligible.mapTo(hashSetOf(), LibraryEntry::id)
    val synced = (backlogRecommendations.orEmpty() + backlogReserve.orEmpty()).mapNotNull { item ->
        findLibraryEntry(item.animeId.orEmpty(), item.malId, item.title.orEmpty())
            ?.takeIf { it.id in eligibleIds }
    }.distinctBy(LibraryEntry::id)
    if (backlogReserve != null) return synced
    val syncedIds = synced.mapTo(hashSetOf(), LibraryEntry::id)

    val rated = libraryEntries.filter { it.status == LibraryStatus.COMPLETED && (it.score ?: 0) in 1..10 }
        .sortedByDescending { it.score }
    val highestScore = rated.firstOrNull()?.score ?: 0
    val favorites = rated.takeWhile { (it.score ?: 0) >= highestScore - 1 }.take(12).map(::TasteProfile)
    val affinity = eligible.filterNot { it.id in syncedIds }.associateWith { entry ->
        val profile = TasteProfile(entry)
        favorites.maxOfOrNull { profile.affinityTo(it) } ?: 0.0
    }
    return synced + affinity.keys.sortedWith(
        compareByDescending<LibraryEntry> { it.status == LibraryStatus.ON_HOLD && it.episodesWatched > 0 }
            .thenByDescending { affinity.getValue(it) }
            .thenByDescending { it.episodesWatched }
            .thenBy { normalizeLibraryText(it.title) }
            .thenBy { it.id },
    )
}

private class TasteProfile(entry: LibraryEntry) {
    private val genres = entry.genres.mapTo(hashSetOf(), ::normalizeLibraryText) - ""
    private val dna = entry.animeDNA
    private val scores = dna?.scores().orEmpty().toMap()

    fun affinityTo(other: TasteProfile): Double {
        val genreAffinity = if (genres.isEmpty() || other.genres.isEmpty()) 0.0
            else genres.intersect(other.genres).size.toDouble() / (genres + other.genres).size
        val comparisons = scores.mapNotNull { (dimension, value) ->
            other.scores[dimension]?.let { 1.0 - abs(value - it) / 3.0 }
        } + listOf(
            dna?.romanceStructure to other.dna?.romanceStructure,
            dna?.humorTone to other.dna?.humorTone,
            dna?.pacing to other.dna?.pacing,
        ).mapNotNull { (first, second) ->
            if (first == null || second == null) null else if (first == second) 1.0 else 0.0
        }
        val dnaAffinity = if (comparisons.isEmpty()) 0.0 else comparisons.average()
        return (genreAffinity * 2 + dnaAffinity) / 3
    }
}
