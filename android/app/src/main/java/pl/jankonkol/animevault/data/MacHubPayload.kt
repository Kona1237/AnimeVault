package pl.jankonkol.animevault.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.put
import pl.jankonkol.animevault.crypto.Avs1Crypto
import java.time.Instant
import java.util.UUID
import kotlin.math.roundToInt

internal data class DecodedHubPayload(val payload: HubBundlePayload, val macPayload: Boolean = false)

@Serializable
private data class MacBundle(
    val schemaVersion: Int,
    val hubDeviceID: String,
    val library: List<JsonObject>,
    val recommendations: List<MacRecommendation>,
    val seasonalCatalogs: List<MacSeasonalCatalog>? = null,
    val reserveRecommendations: List<MacRecommendation> = emptyList(),
    val translationsPL: Map<String, String> = emptyMap(),
    val feedback: List<MacFeedback> = emptyList(),
    val airingSchedule: List<MacAiringEntry>? = null,
    val tastePatternsSummary: JsonElement? = null,
    val appliedClientSequences: Map<String, ULong>? = null,
    val backlogRecommendations: List<BacklogRecommendation>? = null,
    val backlogReserve: List<BacklogRecommendation>? = null,
)

@Serializable
private data class MacSeasonalCatalog(val year: Int, val season: String, val anime: List<MacRecommendation>)

@Serializable
private data class MacAiringEntry(
    val animeId: String,
    val title: String,
    val episode: Int,
    val airsAt: Double,
    val coverUrl: String? = null,
    val malId: Long? = null,
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    val synopsisPl: String? = null,
    val trailerUrl: String? = null,
    val englishTitle: String? = null,
    val romajiTitle: String? = null,
) {
    fun toAiringEntry() = AiringEntry(
        animeId, title, episode, airsAt.toLong(), coverUrl, malId, year, genres,
        synopsisPl, trailerUrl, englishTitle, romajiTitle,
    )
}

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
private data class MacRecommendation(
    val malID: Long? = null,
    val title: String,
    val matchPercentage: Double,
    val polishSummary: String? = null,
    val trailerURL: String? = null,
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    @JsonNames("coverUrl", "image") val coverImageURL: String? = null,
    val totalEpisodes: Int? = null,
    val englishTitle: String? = null,
    val romajiTitle: String? = null,
    val releaseDate: String? = null,
    val catalogStatus: String? = null,
    val reason: String? = null,
    val score: Double? = null,
    val isUnreleased: Boolean? = null,
    val airedEpisodes: Int? = null,
    val season: String? = null,
)

@Serializable
private data class MacFeedback(
    val malID: Long? = null,
    val title: String,
    val reason: String? = null,
    val sentiment: FeedbackSentiment? = null,
    val note: String? = null,
    val viewingExperience: String? = null,
    val recommendationReason: String? = null,
    val suppressed: Boolean? = null,
    val updatedAt: Double? = null,
    val deleted: Boolean = false,
)

private val swiftStatus = mapOf(
    LibraryStatus.WATCHING to "Watching",
    LibraryStatus.COMPLETED to "Completed",
    LibraryStatus.ON_HOLD to "On-Hold",
    LibraryStatus.PLANNED to "Plan to Watch",
    LibraryStatus.INTERESTED to "Interested",
    LibraryStatus.UPCOMING to "Plan to Watch",
    LibraryStatus.DROPPED to "Dropped",
)

internal fun decodeHubPayload(json: String, deviceId: String): DecodedHubPayload {
    val tree = vaultJson.parseToJsonElement(json)
    if (tree !is JsonObject || "libraryEntries" in tree || "library" !in tree) {
        return DecodedHubPayload(vaultJson.decodeFromJsonElement<HubBundlePayload>(tree))
    }
    val mac = vaultJson.decodeFromJsonElement<MacBundle>(tree)
    if (mac.schemaVersion !in 1..2 || mac.hubDeviceID != deviceId ||
        mac.reserveRecommendations.size > 40 ||
        mac.recommendations.size + mac.reserveRecommendations.size > SYNCED_RECOMMENDATION_LIMIT ||
        (mac.recommendations + mac.reserveRecommendations).any { it.matchPercentage !in 0.0..100.0 }
    ) {
        throw Avs1Crypto.InvalidEnvelope("Invalid macOS Hub payload")
    }
    val library = mac.library.map { record ->
        val id = record.string("uuid") ?: throw Avs1Crypto.InvalidEnvelope("Missing macOS anime UUID")
        UUID.fromString(id)
        val title = record.string("title") ?: throw Avs1Crypto.InvalidEnvelope("Missing macOS anime title")
        val malId = record["malID"]?.jsonPrimitive?.longOrNull
        LibraryEntry(
            id = id,
            title = record.string("englishTitle") ?: record.string("romajiTitle") ?: title,
            malId = malId,
            status = macRecordStatus(record.string("status")),
            episodesWatched = record.number("watchedEpisodes") ?: 0,
            totalEpisodes = record.number("totalEpisodes")?.takeIf { it > 0 },
            score = record.number("score")?.takeIf { it in 1..10 },
            synopsisPl = malId?.let { mac.translationsPL[it.toString()] } ?: record.string("synopsis"),
            trailerUrl = record.string("trailerURL") ?: record.string("trailerEmbedURL"),
            coverUrl = posterUrl(record.string("coverImageURL")) ?: posterUrl(record.string("coverUrl"))
                ?: posterUrl(record.string("image")),
            alternateTitles = listOfNotNull(title, record.string("romajiTitle"), record.string("japaneseTitle")).distinct(),
            year = record.number("year")?.takeIf { it > 0 },
            genres = record.string("genres").orEmpty().split('|').map(String::trim).filter(String::isNotEmpty),
            lastModified = record["lastModified"]?.jsonPrimitive?.doubleOrNull,
        ).withMacMetadata(record).withLegacyFields(record)
    }
    fun convert(item: MacRecommendation) = Recommendation(
        item.malID?.toString() ?: item.title, item.title, item.matchPercentage.roundToInt(),
        item.polishSummary ?: item.malID?.let { mac.translationsPL[it.toString()] },
        item.trailerURL, item.coverImageURL, item.malID, item.year, item.genres, item.totalEpisodes,
        englishTitle = item.englishTitle, romajiTitle = item.romajiTitle, releaseDate = item.releaseDate,
        isUnreleased = item.isUnreleased ?: item.catalogStatus?.equals("Not yet aired", ignoreCase = true),
        airedEpisodes = item.airedEpisodes, season = item.season,
        reason = item.reason, score = item.score, catalogStatus = item.catalogStatus,
    )
    val recommendations = (mac.recommendations + mac.reserveRecommendations).map(::convert)
        .distinctBy(Recommendation::id)
    val feedback = mac.feedback.map { item ->
        val sentiment = if (item.deleted) null else item.sentiment ?: item.reason?.let { FeedbackSentiment.DISLIKE }
        val reason = item.reason?.let { wire ->
            FeedbackReason.entries.firstOrNull { vaultJson.encodeToJsonElement(it) == JsonPrimitive(wire) }
        }
        FeedbackSignal(item.malID, item.title, sentiment, reason.takeUnless { item.deleted },
            item.note, item.viewingExperience, item.recommendationReason, item.suppressed, item.deleted,
            item.updatedAt?.toLong())
    }
    return DecodedHubPayload(
        HubBundlePayload(
            library, recommendations, mac.tastePatternsSummary.tasteSummaryText(), feedback,
            mac.airingSchedule.orEmpty().map(MacAiringEntry::toAiringEntry), mac.appliedClientSequences,
            backlogRecommendations = mac.backlogRecommendations,
            backlogReserve = mac.backlogReserve,
            seasonalCatalogs = mac.seasonalCatalogs?.map { catalog ->
                SeasonalCatalog(catalog.year, catalog.season, catalog.anime.map(::convert))
            },
        ),
        macPayload = true,
    )
}

private fun JsonElement?.tasteSummaryText(): String? = when (this) {
    is JsonPrimitive -> contentOrNull?.takeIf { isString }
    is JsonObject -> {
        fun labels(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .mapNotNull { it.string("labelPL") }

        buildList {
            val seeds = number("dnaSeedCount") ?: 0
            if (seeds > 0) add("Profile DNA uwzględnione w analizie – $seeds")
            val positive = (labels("positiveDnaPatterns") + labels("positiveRankedTags")).distinct()
            val negative = (labels("negativeDnaPatterns") + labels("negativeRankedTags")).distinct()
            if (positive.isNotEmpty()) add("Preferujesz – ${positive.joinToString(", ")}")
            if (negative.isNotEmpty()) add("Rzadziej wybierasz – ${negative.joinToString(", ")}")
        }.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }
    else -> null
}

internal fun encodeMacDelta(
    delta: ClientDeltaPayload,
    current: HubBundlePayload,
    deviceId: String,
    time: Instant,
): String = buildJsonObject {
    val editedIds = delta.libraryMutations.mapTo(hashSetOf(), LibraryMutation::animeId)
    val addedIds = delta.libraryAdditions.mapTo(hashSetOf(), LibraryEntry::id)
    val lastEditById = delta.latestLibraryEditTimes()
    val fallbackTime = time.epochSecond

    // Schema 1 readers require a complete MacSyncRecord. Patch-capable readers
    // use fieldPatches for updates and these records for new entries.
    val changed = delta.applyTo(current).libraryEntries.filter { it.id in editedIds || it.id in addedIds }
        .map { entry ->
            val editedAt = lastEditById[entry.id] ?: if (entry.id in addedIds) {
                entry.lastModified?.toLong() ?: fallbackTime
            } else fallbackTime
            val record = if (entry.id in addedIds && entry.synopsisPl == null) {
                entry.copy(synopsisPl = entry.englishSynopsis)
            } else entry
            macRecord(record.withLegacyAlienStageId(), editedAt)
        }
    val feedback = delta.feedbackSignals.map { item ->
        buildJsonObject {
            item.malId?.let { put("malID", it) }
            put("title", item.title)
            item.sentiment?.let { put("sentiment", vaultJson.encodeToJsonElement(it)) }
            item.reason?.let { put("reason", vaultJson.encodeToJsonElement(it)) }
            // Older Swift readers require both strings. Preserve existing
            // values and use the recommendation title as the legacy fallback.
            item.note?.let { put("note", it) } ?: run {
                if (current.appliedClientSequences == null) put("note", "")
            }
            item.recommendationReason?.let { put("recommendationReason", it) } ?: run {
                if (current.appliedClientSequences == null) put("recommendationReason", item.title)
            }
            item.viewingExperience?.let { put("viewingExperience", it) }
            item.suppressed?.let { put("suppressed", it) }
            if (item.deleted) put("deleted", true)
            put("updatedAt", item.updatedAt ?: fallbackTime)
        }
    }
    put("schemaVersion", 1)
    put("clientDeviceID", deviceId)
    put("createdAt", fallbackTime)
    put("libraryMutations", vaultJson.encodeToJsonElement(changed))
    put("feedbackSignals", vaultJson.encodeToJsonElement(feedback))
    put("fieldPatches", JsonArray(delta.withLegacyAlienStageId(current).fieldPatches.map { patch ->
        val encoded = vaultJson.encodeToJsonElement(patch) as JsonObject
        JsonObject(if (patch.status == null) encoded else encoded + ("status" to JsonPrimitive(swiftStatus.getValue(patch.status))))
    }))
}.toString()

// Keep only Swift-only fields required to round-trip the legacy writer.
private val macOnlyFields = setOf(
    "japaneseTitle", "mediaType", "finishDate", "tags", "updateOnImport", "bannerImageURL",
    "metadataFetched", "trailerEmbedURL", "trailerThumbnailURL", "lastMALSyncAt", "malUpdatedAt",
    "lastSyncedStatus", "lastSyncedScore", "lastSyncedWatchedEpisodes", "lastSyncedStartDate",
    "lastSyncedFinishDate", "lastSyncedTags", "lastSyncedComments", "createdAt",
)

internal fun LibraryEntry.withLegacyFields(record: JsonObject): LibraryEntry = copy(
    legacyMacFields = record.filter { (key, value) ->
        key in macOnlyFields && value != JsonNull && value != JsonPrimitive("") && value != JsonPrimitive(false) &&
            (key != "tags" || value is JsonPrimitive && value.isString)
    }.toMutableMap().apply {
        // Keep original catalog text only when the projected fields differ.
        record["title"]?.takeIf { record.string("title") != title }?.let { put("title", it) }
        record["synopsis"]?.takeIf { record.string("synopsis") != synopsisPl }?.let { put("synopsis", it) }
        record["themes"]?.takeIf { record.string("themes") != subgenres.joinToString("|") }?.let { put("themes", it) }
    }.takeIf { it.isNotEmpty() }?.let(::JsonObject),
)

private fun macRecord(entry: LibraryEntry, timestamp: Long) = buildJsonObject {
    put("uuid", entry.id)
    entry.malId?.let { put("malID", it) }
    put("title", entry.title)
    put("englishTitle", entry.englishTitle.orEmpty())
    put("romajiTitle", entry.romajiTitle.orEmpty())
    put("startDate", entry.startDate.orEmpty())
    for (field in listOf("japaneseTitle", "mediaType", "finishDate", "tags", "bannerImageURL")) put(field, "")
    put("totalEpisodes", entry.totalEpisodes ?: 0)
    put("updateOnImport", false)
    put("genres", entry.genres.joinToString("|"))
    put("themes", entry.subgenres.joinToString("|"))
    put("coverImageURL", entry.coverUrl.orEmpty())
    put("synopsis", entry.synopsisPl.orEmpty())
    put("year", entry.year ?: 0)
    put("season", entry.season.orEmpty())
    put("comments", entry.notes.orEmpty())
    put("studio", entry.studio.orEmpty())
    put("metadataFetched", false)
    entry.trailerUrl?.let { put("trailerURL", it) }
    entry.releaseDate?.let { put("releaseDate", it) }
    entry.catalogStatus?.let { put("catalogStatus", it) }
    entry.watchPageURL?.let { put("watchPageURL", it) }
    put("createdAt", timestamp)
    entry.legacyMacFields?.forEach { (key, value) -> put(key, value) }
    put("status", swiftStatus.getValue(entry.status))
    put("score", entry.score ?: 0)
    put("watchedEpisodes", entry.episodesWatched)
    put("lastModified", timestamp)
    put("needsMALExport", true)
}

internal fun macRecordStatus(status: String?): LibraryStatus = when (status?.lowercase(java.util.Locale.ROOT)) {
    "watching" -> LibraryStatus.WATCHING
    "completed" -> LibraryStatus.COMPLETED
    "on-hold", "onhold" -> LibraryStatus.ON_HOLD
    "dropped" -> LibraryStatus.DROPPED
    "upcoming" -> LibraryStatus.UPCOMING
    else -> LibraryStatus.INTERESTED
}

internal fun LibraryEntry.withMacMetadata(record: JsonObject): LibraryEntry {
    val polishTitle = record.string("polishTitle") ?: record.string("titlePL")
    return copy(
        alternateTitles = if (polishTitle == null || polishTitle in alternateTitles) alternateTitles
            else alternateTitles + polishTitle,
        season = season ?: record.string("season"),
        englishTitle = englishTitle ?: record.string("englishTitle"),
        romajiTitle = romajiTitle ?: record.string("romajiTitle"),
        startDate = startDate ?: record.string("startDate"),
        releaseDate = releaseDate ?: record.string("releaseDate"),
        catalogStatus = catalogStatus ?: record.string("catalogStatus"),
        isUnreleased = isUnreleased ?: (record["isUnreleased"] as? JsonPrimitive)?.booleanOrNull
            ?: record.string("catalogStatus")?.equals("Not yet aired", ignoreCase = true),
        watchPageURL = watchPageURL ?: record.string("watchPageURL"),
        airedEpisodes = airedEpisodes ?: record.number("airedEpisodes"),
        tags = tags.ifEmpty { record.rankedTags() },
        dnaProfile = dnaProfile.ifEmpty { record.dnaScores() },
        dna = dna ?: record.animeDna(),
        romanceDynamic = romanceDynamic ?: record.string("romanceDynamic"),
        romanceDynamicSummaryPL = romanceDynamicSummaryPL ?: record.string("romanceDynamicSummaryPL"),
        aiSummary = aiSummary ?: record.string("aiSummary"),
        studio = studio ?: record.string("studio"),
        country = country ?: record.string("country") ?: record.string("countryOfOrigin"),
        notes = notes ?: record.string("notes") ?: record.string("comments"),
        director = director ?: record.string("director"),
        cast = cast.ifEmpty { record.strings("cast") },
        openingThemes = openingThemes.ifEmpty { record.strings("openingThemes") },
        endingThemes = endingThemes.ifEmpty { record.strings("endingThemes") },
        contentWarnings = contentWarnings.ifEmpty { record.strings("contentWarnings") },
        wikipediaEnSummary = wikipediaEnSummary ?: record.string("wikipediaEnSummary"),
        englishSynopsis = englishSynopsis ?: record.string("englishSynopsis"),
        streamingPlatforms = streamingPlatforms.ifEmpty { record.strings("streamingPlatforms") },
        crossIds = crossIds.ifEmpty {
            val ids = record["crossIds"] as? JsonObject
            ids?.keys.orEmpty().mapNotNull { source -> ids?.string(source)?.let { source to it } }.toMap()
        },
        subgenres = subgenres.ifEmpty {
            record.strings("subgenres").ifEmpty {
                record.string("themes").orEmpty().split('|').map(String::trim).filter(String::isNotEmpty)
            }
        },
        relatedSeasons = relatedSeasons.ifEmpty {
            (record["relatedSeasons"] as? JsonArray)
                ?.let { vaultJson.decodeFromJsonElement(RelatedSeasonsSerializer, it) }.orEmpty()
        },
    )
}

internal fun JsonObject.strings(key: String): List<String> = (get(key) as? JsonArray)
    ?.mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull?.trim() }
    ?.filter(String::isNotEmpty).orEmpty()

internal fun JsonObject.rankedTags(): List<AnimeTag> {
    // Older Swift records use `tags` for the unranked MAL text field.
    val tags = get("anilistTags") as? JsonArray ?: get("rankedTags") as? JsonArray ?: get("tags") as? JsonArray
        ?: return emptyList()
    return tags.mapNotNull { item ->
        val fields = item as? JsonObject ?: return@mapNotNull null
        val name = fields.string("name") ?: fields.string("tag") ?: return@mapNotNull null
        val rank = fields.number("rank") ?: return@mapNotNull null
        AnimeTag(name, rank)
    }.rankedTags()
}

internal fun JsonObject.dnaScores(): Map<String, Int> = (get("dnaProfile") as? JsonObject)
    ?.mapNotNull { (dimension, value) -> (value as? JsonPrimitive)?.intOrNull?.let { dimension to it.coerceIn(0, 100) } }
    ?.toMap().orEmpty()

internal fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
internal fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.intOrNull


internal fun JsonObject.long(key: String) = (get(key) as? JsonPrimitive)?.longOrNull

internal fun JsonObject.animeDna(): AnimeDNA? {
    val values = get("dna") as? JsonObject ?: return null
    fun metric(name: String) = values.number(name)?.coerceIn(0, 3)
    return AnimeDNA(
        romanceStructure = values.string("romanceStructure")?.takeIf { it in AnimeDNA.romanceLabels },
        humorTone = values.string("humorTone")?.takeIf { it in AnimeDNA.humorLabels },
        pacing = values.string("pacing")?.takeIf { it in AnimeDNA.pacingLabels },
        plotDrive = metric("plotDrive"),
        protagonistProgression = metric("protagonistProgression"),
        worldBuilding = metric("worldBuilding"),
        narrativeMaturity = metric("narrativeMaturity"),
        emotionalWeight = metric("emotionalWeight"),
        visualModernity = metric("visualModernity"),
        isekaiSlopIndex = metric("isekaiSlopIndex"),
    ).takeIf { it.categories().isNotEmpty() || it.scores().isNotEmpty() }
}
