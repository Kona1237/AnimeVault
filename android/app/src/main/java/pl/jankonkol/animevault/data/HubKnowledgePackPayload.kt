package pl.jankonkol.animevault.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Locale

@Serializable
internal data class HubKnowledgePackPayload(
    val schemaVersion: Int = 1,
    val hubDeviceID: String? = null,
    val profilesByMALID: Map<String, JsonObject>? = null,
    val profilesByMalId: Map<String, JsonObject>? = null,
    val publishedAt: Double? = null,
) {
    fun profiles(): Map<Long, LibraryEntry> {
        val records = profilesByMALID ?: profilesByMalId
        require(schemaVersion == 1 && records != null) { "Invalid Hub knowledge pack" }
        return records.mapNotNull { (key, value) ->
            val id = key.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            id to value.knowledgeProfile(id)
        }.toMap()
    }
}

internal fun LibraryEntry.withKnowledge(profile: LibraryEntry?): LibraryEntry {
    if (profile == null) return this
    return copy(
        coverUrl = posterUrl(coverUrl) ?: posterUrl(profile.coverUrl),
        tags = profile.tags.ifEmpty { tags },
        dna = profile.dna ?: dna,
        romanceDynamic = profile.romanceDynamic ?: romanceDynamic,
        romanceDynamicSummaryPL = profile.romanceDynamicSummaryPL
            ?: romanceDynamicSummaryPL.takeIf { profile.romanceDynamic == null || profile.romanceDynamic == romanceDynamic },
        dnaProfile = if (profile.dna != null) emptyMap() else profile.dnaProfile.ifEmpty { dnaProfile },
        aiSummary = profile.aiSummary ?: aiSummary,
        country = profile.country ?: country,
        season = profile.season ?: season,
        releaseDate = releaseDate ?: profile.releaseDate,
        studio = studio ?: profile.studio,
        director = profile.director ?: director,
        cast = profile.cast.ifEmpty { cast },
        openingThemes = profile.openingThemes.ifEmpty { openingThemes },
        endingThemes = profile.endingThemes.ifEmpty { endingThemes },
        wikipediaEnSummary = profile.wikipediaEnSummary ?: wikipediaEnSummary,
        englishSynopsis = profile.englishSynopsis ?: englishSynopsis,
        streamingPlatforms = profile.streamingPlatforms.ifEmpty { streamingPlatforms },
        streamingPlatformUrls = streamingPlatformUrls + profile.streamingPlatformUrls,
        watchPageURL = profile.watchPageURL ?: watchPageURL,
        contentWarnings = profile.contentWarnings.ifEmpty { contentWarnings },
        crossIds = crossIds + profile.crossIds,
        subgenres = (subgenres + profile.subgenres).distinct(),
        relatedSeasons = profile.relatedSeasons.ifEmpty { relatedSeasons },
    )
}

internal fun HubBundlePayload.withKnowledge(profiles: Map<Long, LibraryEntry>): HubBundlePayload {
    if (profiles.isEmpty()) return this
    val entriesByMal = libraryEntries.mapNotNull { entry -> entry.malId?.let { it to entry } }.toMap()
    return copy(recommendations = recommendations.map { item ->
        val tags = profiles[item.malId]?.tags.orEmpty()
        if (tags.isEmpty()) item else item.copy(tags = tags)
    }, libraryEntries = libraryEntries.map { entry ->
        val enriched = entry.withKnowledge(profiles[entry.malId])
        if (enriched.relatedSeasons.isEmpty()) enriched else enriched.copy(
            relatedSeasons = enriched.relatedSeasons.map { season ->
                val related = entriesByMal[season.malId]
                val profile = profiles[season.malId]
                season.copy(
                    coverUrl = posterUrl(season.coverUrl) ?: posterUrl(related?.coverUrl) ?: posterUrl(profile?.coverUrl),
                    year = season.year ?: related?.year ?: profile?.year,
                    episodes = season.episodes ?: related?.totalEpisodes ?: profile?.totalEpisodes,
                    status = season.status ?: related?.status ?: profile?.catalogStatus?.relatedLibraryStatus(),
                )
            },
        )
    })
}

private fun JsonObject.knowledgeProfile(id: Long): LibraryEntry {
    val platformNames = (objectsAndStrings("streamingPlatforms") { it.string("name") } +
        objectsAndStrings("platforms") { it.string("name") }).distinct()
    val platformUrls = (objects("streamingPlatforms") + objects("platforms")).mapNotNull {
        val name = it.string("name") ?: return@mapNotNull null
        it.string("url")?.let { url -> name to url }
    }.toMap()
    val music = objects("musicThemes")
    fun themes(kind: String): List<String> = music.filter { it.string("kind").equals(kind, ignoreCase = true) }
        .mapNotNull { track ->
            val title = track.string("title") ?: return@mapNotNull null
            buildString {
                append(title)
                val artists = track.strings("artists").joinToString(", ")
                if (artists.isNotEmpty()) append(" — ").append(artists)
                track.string("episodeRange")?.let { append(" (odc. ").append(it).append(')') }
            }
        }

    val crossIds = (get("crossIds") as? JsonObject ?: get("crossIDs") as? JsonObject)
        ?.mapNotNull { (source, value) ->
            val first = if (value is JsonArray) value.firstOrNull() else value
            (first as? JsonPrimitive)?.contentOrNull?.let { source to it }
        }?.toMap().orEmpty()
    val relations = (get("relatedSeasons") as? JsonArray ?: get("relations") as? JsonArray)
        .orEmpty().mapNotNull(::relatedSeason)

    return LibraryEntry(
        id = id.toString(),
        malId = id,
        title = string("title").orEmpty(),
        year = number("year"),
        totalEpisodes = number("episodes") ?: number("totalEpisodes"),
        coverUrl = string("coverUrl") ?: string("image"),
        tags = rankedTags(),
        dna = animeDna(),
        romanceDynamic = string("romanceDynamic"),
        romanceDynamicSummaryPL = string("romanceDynamicSummaryPL"),
        dnaProfile = dnaScores(),
        aiSummary = string("aiSummary") ?: string("conciseSummaryPL"),
        country = string("countryOfOrigin") ?: string("country"),
        season = string("season"),
        releaseDate = string("releaseDate"),
        studio = string("studio") ?: strings("studios").takeIf { it.isNotEmpty() }?.joinToString(", "),
        director = string("director") ?: strings("directors").takeIf { it.isNotEmpty() }?.joinToString(", "),
        cast = objectsAndStrings("cast", ::formatCastCredit).ifEmpty {
            objects("castCredits").mapNotNull(::formatCastCredit)
        },
        openingThemes = strings("openingThemes").ifEmpty { themes("OP") },
        endingThemes = strings("endingThemes").ifEmpty { themes("ED") },
        wikipediaEnSummary = string("wikipediaEnSummary"),
        englishSynopsis = string("englishSynopsis"),
        streamingPlatforms = platformNames,
        streamingPlatformUrls = platformUrls,
        watchPageURL = string("watchPageURL"),
        crossIds = crossIds,
        contentWarnings = strings("contentWarnings"),
        subgenres = strings("themes"),
        relatedSeasons = relations,
        catalogStatus = string("status"),
    )
}

private fun formatCastCredit(credit: JsonObject): String? {
    val name = credit.string("name") ?: return null
    return listOfNotNull(credit.string("role"), name).joinToString(" · ") +
        credit.string("language")?.let { " ($it)" }.orEmpty()
}

private fun JsonObject.objects(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

private fun JsonObject.objectsAndStrings(key: String, format: (JsonObject) -> String?): List<String> =
    (get(key) as? JsonArray).orEmpty().mapNotNull { item ->
        when (item) {
            is JsonObject -> format(item)
            is JsonPrimitive -> item.contentOrNull?.takeIf { item.isString }
            else -> null
        }?.trim()?.takeIf(String::isNotEmpty)
    }

private fun relatedSeason(element: JsonElement): RelatedSeason? {
    if (element is JsonPrimitive) {
        return element.contentOrNull?.takeIf { element.isString && it.isNotBlank() }?.let(::RelatedSeason)
    }
    val fields = element as? JsonObject ?: return null
    val title = fields.string("title") ?: return null
    val kind = fields.string("kind")
    val label = when (kind?.lowercase(Locale.ROOT)) {
        "prequel" -> "Poprzedni sezon"
        "sequel" -> "Następny sezon"
        else -> null
    }
    return RelatedSeason(
        title, fields.string("relationLabel") ?: label, fields.number("year"), fields.number("episodes"),
        fields.string("status")?.relatedLibraryStatus(), fields.string("coverUrl") ?: fields.string("image"),
        fields.long("malId") ?: fields.long("malID"),
    )
}

private fun String.relatedLibraryStatus(): LibraryStatus? = when (lowercase(Locale.ROOT)) {
    "planned" -> LibraryStatus.PLANNED
    "not yet aired" -> LibraryStatus.UPCOMING
    "currently airing", "finished airing" -> null
    else -> macRecordStatus(this)
}
