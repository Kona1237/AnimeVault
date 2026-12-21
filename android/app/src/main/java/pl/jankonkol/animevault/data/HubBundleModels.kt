package pl.jankonkol.animevault.data

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import pl.jankonkol.animevault.crypto.Avs1Crypto
import java.time.Instant
import java.util.Locale

internal val vaultJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Serializable
enum class LibraryStatus {
    @SerialName("watching") WATCHING,
    @SerialName("planned") PLANNED,
    @SerialName("upcoming") UPCOMING,
    @SerialName("completed") COMPLETED,
    @SerialName("interested") INTERESTED,
    @SerialName("onHold") ON_HOLD,
    @SerialName("dropped") DROPPED,
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class LibraryEntry(
    val id: String,
    val title: String,
    val malId: Long? = null,
    val status: LibraryStatus = LibraryStatus.INTERESTED,
    val episodesWatched: Int = 0,
    val totalEpisodes: Int? = null,
    val score: Int? = null,
    val synopsisPl: String? = null,
    val trailerUrl: String? = null,
    val coverUrl: String? = null,
    val alternateTitles: List<String> = emptyList(),
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    val lastModified: Double? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val season: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val tags: List<AnimeTag> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val dna: AnimeDNA? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val dnaProfile: Map<String, Int> = emptyMap(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val aiSummary: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val studio: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val country: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val notes: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val englishTitle: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val romajiTitle: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val startDate: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val releaseDate: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val isUnreleased: Boolean? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val airedEpisodes: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val director: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val cast: List<String> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val openingThemes: List<String> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val endingThemes: List<String> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val contentWarnings: List<String> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val wikipediaEnSummary: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val streamingPlatforms: List<String> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val streamingPlatformUrls: Map<String, String> = emptyMap(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val crossIds: Map<String, String> = emptyMap(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val subgenres: List<String> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @Serializable(with = RelatedSeasonsSerializer::class)
    val relatedSeasons: List<RelatedSeason> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val catalogStatus: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val englishSynopsis: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val watchPageURL: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) internal val legacyMacFields: JsonObject? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val romanceDynamic: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val romanceDynamicSummaryPL: String? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class RelatedSeason(
    val title: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val relationLabel: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val year: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val episodes: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val status: LibraryStatus? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val coverUrl: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val malId: Long? = null,
) {
    internal fun libraryMatch(entries: List<LibraryEntry>, currentId: String): LibraryEntry? {
        val candidates = entries.filterNot { it.id == currentId }
        malId?.let { wanted -> candidates.firstOrNull { it.malId == wanted }?.let { return it } }

        val key = normalizeLibraryText(title)
        if (key.isEmpty()) return null
        return candidates.singleOrNull { entry ->
            (malId == null || entry.malId == null) &&
                sequenceOf(entry.title, entry.englishTitle, entry.romajiTitle)
                    .plus(entry.alternateTitles)
                    .filterNotNull()
                    .any { normalizeLibraryText(it) == key }
        }
    }
}

private object RelatedSeasonSerializer : JsonTransformingSerializer<RelatedSeason>(RelatedSeason.serializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement =
        if (element is JsonPrimitive && element.isString) JsonObject(mapOf("title" to element)) else element

    override fun transformSerialize(element: JsonElement): JsonElement =
        (element as? JsonObject)?.takeIf { it.size == 1 }?.get("title") ?: element
}

internal object RelatedSeasonsSerializer : KSerializer<List<RelatedSeason>> by ListSerializer(RelatedSeasonSerializer)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Recommendation(
    val id: String,
    val title: String,
    val matchPercent: Int,
    val summaryPl: String? = null,
    val trailerUrl: String? = null,
    val coverUrl: String? = null,
    val malId: Long? = null,
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    val totalEpisodes: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val englishTitle: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val romajiTitle: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val startDate: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val releaseDate: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val isUnreleased: Boolean? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val airedEpisodes: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val season: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val reason: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val score: Double? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val catalogStatus: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val tags: List<AnimeTag> = emptyList(),
) {
    internal fun asLibraryEntry(id: String) = LibraryEntry(
        id, title, malId, LibraryStatus.INTERESTED, totalEpisodes = totalEpisodes,
        synopsisPl = summaryPl, trailerUrl = trailerUrl, coverUrl = coverUrl, year = year, genres = genres,
        englishTitle = englishTitle, romajiTitle = romajiTitle, startDate = startDate,
        isUnreleased = isUnreleased, airedEpisodes = airedEpisodes, season = season,
        releaseDate = releaseDate, catalogStatus = catalogStatus,
    )
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class AiringEntry(
    val animeId: String,
    val title: String,
    val episode: Int,
    val airsAt: Long,
    val coverUrl: String? = null,
    val malId: Long? = null,
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    val synopsisPl: String? = null,
    val trailerUrl: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val englishTitle: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val romajiTitle: String? = null,
)

@Serializable
enum class FeedbackSentiment {
    @SerialName("like") LIKE,
    @SerialName("dislike") DISLIKE,
}

@Serializable
enum class FeedbackReason {
    @SerialName("notMyTaste") NOT_MY_TASTE,
    @SerialName("haremOrTriangle") HAREM_OR_TRIANGLE,
    @SerialName("genericIsekai") GENERIC_ISEKAI,
    @SerialName("childishHumor") CHILDISH_HUMOR,
    @SerialName("sexualizedHumor") SEXUALIZED_HUMOR,
    @SerialName("visualStyle") VISUAL_STYLE,
    @SerialName("audioLanguage") AUDIO_LANGUAGE,
    @SerialName("alreadySeen") ALREADY_SEEN,
    @SerialName("wrongSeason") WRONG_SEASON,
    @SerialName("unwantedFormat") UNWANTED_FORMAT,
    @SerialName("unavailable") UNAVAILABLE,
    @SerialName("notNow") NOT_NOW,
    @SerialName("other") OTHER,
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class FeedbackSignal(
    val malId: Long?,
    val title: String,
    val sentiment: FeedbackSentiment? = null,
    val reason: FeedbackReason? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val note: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val viewingExperience: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val recommendationReason: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val suppressed: Boolean? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val deleted: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val updatedAt: Long? = null,
) {
    internal fun identity(): String = malId?.let { "mal:$it" }
        ?: "title:${title.trim().lowercase(Locale.ROOT)}"
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class HubBundlePayload(
    @Required val libraryEntries: List<LibraryEntry> = emptyList(),
    @Required val recommendations: List<Recommendation> = emptyList(),
    val tastePatternsSummary: String? = null,
    val feedbackSignals: List<FeedbackSignal> = emptyList(),
    val airingSchedule: List<AiringEntry> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val appliedClientSequences: Map<String, ULong>? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val backlogRecommendations: List<BacklogRecommendation>? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val backlogReserve: List<BacklogRecommendation>? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val seasonalCatalogs: List<SeasonalCatalog>? = null,
) {
    internal fun validated(): HubBundlePayload {
        if (backlogRecommendations.orEmpty().size > 20 || backlogReserve.orEmpty().size > 40 ||
            libraryEntries.any { it.id.isBlank() || it.episodesWatched < 0 } ||
            libraryEntries.distinctBy(LibraryEntry::id).size != libraryEntries.size ||
            recommendations.any { it.id.isBlank() || it.matchPercent !in 0..100 } ||
            recommendations.distinctBy(Recommendation::id).size != recommendations.size ||
            airingSchedule.any { it.airsAt !in MIN_AIRING_EPOCH..MAX_AIRING_EPOCH }
        ) {
            throw Avs1Crypto.InvalidEnvelope("Invalid Hub bundle values")
        }
        return this
    }

    internal companion object {
        private val MIN_AIRING_EPOCH = Instant.parse("0001-01-02T00:00:00Z").epochSecond
        private val MAX_AIRING_EPOCH = Instant.parse("9999-12-30T00:00:00Z").epochSecond
    }
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class LibraryMutation(
    val animeId: String,
    val score: Int? = null,
    val status: LibraryStatus? = null,
    val episodesWatched: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val allowEpisodeDecrease: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val comments: String? = null,
) {
    init {
        require(animeId.isNotBlank())
        require(score == null || score in 0..10)
        require(episodesWatched == null || episodesWatched >= 0)
    }

    internal fun applyTo(entry: LibraryEntry): LibraryEntry = entry.copy(
        score = if (score == null) entry.score else score.takeIf { it > 0 },
        notes = comments ?: entry.notes,
        status = status ?: entry.status,
        episodesWatched = when {
            episodesWatched == null -> entry.episodesWatched
            allowEpisodeDecrease -> episodesWatched
            else -> maxOf(episodesWatched, entry.episodesWatched)
        },
    )

    internal fun followedBy(newer: LibraryMutation) = LibraryMutation(
        animeId = animeId,
        score = newer.score ?: score,
        status = newer.status ?: status,
        episodesWatched = newer.episodesWatched ?: episodesWatched,
        allowEpisodeDecrease = allowEpisodeDecrease || newer.allowEpisodeDecrease,
        comments = newer.comments ?: comments,
    )

    internal fun afterObserving(entry: LibraryEntry?): LibraryMutation {
        val progress = episodesWatched?.takeUnless {
            entry != null && (it == entry.episodesWatched || !allowEpisodeDecrease && it < entry.episodesWatched)
        }
        return copy(
            score = score?.takeUnless { entry != null && it == (entry.score ?: 0) },
            comments = comments?.takeUnless { entry != null && it == entry.notes.orEmpty() },
            status = status?.takeUnless {
                it == entry?.status || it.isAutomatic && entry?.status?.isAutomatic == true
            },
            episodesWatched = progress,
            allowEpisodeDecrease = progress != null && allowEpisodeDecrease,
        )
    }

    internal fun isEmpty() = score == null && status == null && episodesWatched == null && comments == null
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class LibraryFieldPatch(
    val uuid: String,
    @SerialName("malID") @EncodeDefault(EncodeDefault.Mode.NEVER) val malId: Long? = null,
    val baseHubSequence: ULong,
    val editedAt: Long,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val status: LibraryStatus? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val watchedEpisodes: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val score: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val comments: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val allowEpisodeDecrease: Boolean = false,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ClientDeltaPayload(
    val libraryMutations: List<LibraryMutation> = emptyList(),
    val feedbackSignals: List<FeedbackSignal> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val libraryAdditions: List<LibraryEntry> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val fieldPatches: List<LibraryFieldPatch> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val sequence: ULong? = null,
) {
    internal companion object {
        fun coalesce(deltas: Sequence<ClientDeltaPayload>): ClientDeltaPayload {
            val mutations = linkedMapOf<String, LibraryMutation>()
            val feedback = linkedMapOf<String, FeedbackSignal>()
            val additions = linkedMapOf<String, LibraryEntry>()
            val patches = mutableListOf<LibraryFieldPatch>()
            for (delta in deltas) {
                for (next in delta.libraryMutations) {
                    mutations[next.animeId] = mutations[next.animeId]?.followedBy(next) ?: next
                }
                for (next in delta.feedbackSignals) feedback[next.identity()] = next
                for (next in delta.libraryAdditions) additions[next.id] = next
                patches.addAll(delta.fieldPatches)
            }
            return ClientDeltaPayload(mutations.values.toList(), feedback.values.toList(), additions.values.toList(), patches)
        }
    }

    internal fun afterObserving(bundle: HubBundlePayload): ClientDeltaPayload {
        val library = bundle.libraryEntries.associateBy(LibraryEntry::id)
        val feedback = bundle.feedbackSignals.associateBy(FeedbackSignal::identity)
        return ClientDeltaPayload(
            libraryMutations.map { it.afterObserving(library[it.animeId]) }.filterNot(LibraryMutation::isEmpty),
            feedbackSignals.filter { sent ->
                val remote = feedback[sent.identity()]
                if (sent.deleted) remote != null && !remote.deleted
                else remote == null || remote.deleted || remote.sentiment != sent.sentiment || remote.reason != sent.reason
            },
            libraryAdditions.filterNot { it.id in library },
        )
    }

    internal fun isEmpty() = libraryMutations.isEmpty() && feedbackSignals.isEmpty() && libraryAdditions.isEmpty()

    internal fun latestLibraryEditTimes(): Map<String, Long> =
        fieldPatches.groupingBy(LibraryFieldPatch::uuid)
            .fold(0L) { latest, patch -> maxOf(latest, patch.editedAt) }

    internal fun applyTo(bundle: HubBundlePayload): HubBundlePayload {
        if (isEmpty()) return bundle
        val mutations = libraryMutations.associateBy(LibraryMutation::animeId)
        val feedback = coalesce(sequenceOf(ClientDeltaPayload(feedbackSignals = bundle.feedbackSignals), this))
            .feedbackSignals
        val ids = bundle.libraryEntries.mapTo(hashSetOf(), LibraryEntry::id)
        val entries = bundle.libraryEntries + libraryAdditions.filter { ids.add(it.id) }
        val editTimes = latestLibraryEditTimes()
        return bundle.copy(
            libraryEntries = entries.map { entry ->
                val updated = mutations[entry.id]?.applyTo(entry) ?: return@map entry
                val editedAt = editTimes[entry.id]?.toDouble()
                if (editedAt != null && editedAt > (entry.lastModified ?: Double.NEGATIVE_INFINITY)) {
                    updated.copy(lastModified = editedAt)
                } else updated
            },
            feedbackSignals = feedback,
        )
    }
}

// A legacy bundle can confirm values only. Keep the sequence from the last
// acknowledged edit of each remaining field for a later receipt-capable Hub.
internal fun List<ClientDeltaPayload>.afterObservingLegacyBundle(bundle: HubBundlePayload): List<ClientDeltaPayload> {
    if (isEmpty()) return this
    val remaining = ClientDeltaPayload.coalesce(asSequence()).afterObserving(bundle)
    val mutations = remaining.libraryMutations.associateByTo(mutableMapOf(), LibraryMutation::animeId)
    val feedback = remaining.feedbackSignals.associateByTo(mutableMapOf(), FeedbackSignal::identity)
    val additions = remaining.libraryAdditions.associateByTo(mutableMapOf(), LibraryEntry::id)
    return asReversed().mapNotNull { delta ->
        delta.copy(
            libraryMutations = delta.libraryMutations.mapNotNull retain@{ edit ->
                val unresolved = mutations[edit.animeId] ?: return@retain null
                val owned = unresolved.copy(
                    score = unresolved.score.takeIf { edit.score != null },
                    status = unresolved.status.takeIf { edit.status != null },
                    episodesWatched = unresolved.episodesWatched.takeIf { edit.episodesWatched != null },
                    comments = unresolved.comments.takeIf { edit.comments != null },
                    allowEpisodeDecrease = unresolved.allowEpisodeDecrease && edit.episodesWatched != null,
                )
                mutations[edit.animeId] = unresolved.copy(
                    score = unresolved.score.takeIf { edit.score == null },
                    status = unresolved.status.takeIf { edit.status == null },
                    episodesWatched = unresolved.episodesWatched.takeIf { edit.episodesWatched == null },
                    comments = unresolved.comments.takeIf { edit.comments == null },
                    allowEpisodeDecrease = unresolved.allowEpisodeDecrease && edit.episodesWatched == null,
                )
                owned.takeUnless(LibraryMutation::isEmpty)
            },
            feedbackSignals = delta.feedbackSignals.mapNotNull { feedback.remove(it.identity()) },
            libraryAdditions = delta.libraryAdditions.mapNotNull { additions.remove(it.id) },
        ).takeUnless(ClientDeltaPayload::isEmpty)
    }.asReversed()
}

internal fun Recommendation.libraryMatch(entries: List<LibraryEntry>): LibraryEntry? =
    findLibraryEntry(entries, id, malId, title)

internal fun HubBundlePayload.findLibraryEntry(id: String, malId: Long?, title: String): LibraryEntry? =
    findLibraryEntry(libraryEntries, id, malId, title)

internal fun findLibraryEntry(entries: List<LibraryEntry>, id: String, malId: Long?, title: String): LibraryEntry? =
    entries.firstOrNull { it.id.equals(id, ignoreCase = true) }
        ?: malId?.let { wanted -> entries.firstOrNull { it.malId == wanted } }
        ?: entries.firstOrNull {
            (malId == null || it.malId == null) && it.title.equals(title, ignoreCase = true)
        }
