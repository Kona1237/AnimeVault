package pl.jankonkol.animevault.data

import pl.jankonkol.animevault.Event
import pl.jankonkol.animevault.Telemetry
import java.util.Locale

internal enum class AnimeSeason(val label: String) {
    WINTER("Zima"),
    SPRING("Wiosna"),
    SUMMER("Lato"),
    AUTUMN("Jesień"),
}

internal data class SeasonPeriod(val year: Int?, val season: AnimeSeason? = null) {
    val key: String get() = "${year ?: 0}:${season?.name.orEmpty()}"
    val label: String get() = when {
        season != null -> "${season.label} $year"
        year != null -> "Rok $year"
        else -> "Bez przypisanego sezonu"
    }
}

internal data class SeasonGroup(val period: SeasonPeriod, val entries: List<LibraryEntry>)

private val releaseMonth = Regex("^(\\d{4})-(\\d{2})(?:-.*)?$")
private val seasonFormat = Regex("^(?:(\\d{4})\\s+)?([\\p{L}]+)(?:\\s+(\\d{4}))?$")

internal fun LibraryEntry.seasonPeriod(): SeasonPeriod {
    val match = season?.trim()?.lowercase(Locale.ROOT)?.let(seasonFormat::matchEntire)
    val namedSeason = when (match?.groupValues?.get(2)) {
        "winter", "zima" -> AnimeSeason.WINTER
        "spring", "wiosna" -> AnimeSeason.SPRING
        "summer", "lato" -> AnimeSeason.SUMMER
        "fall", "autumn", "jesień", "jesien" -> AnimeSeason.AUTUMN
        else -> null
    }
    val dateParts = releaseDate?.trim()?.let(releaseMonth::matchEntire)?.groupValues
    val dateYear = dateParts?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
    val fallbackSeason = dateParts?.get(2)?.toIntOrNull()?.takeIf { it in 1..12 }
        ?.let { AnimeSeason.entries[(it - 1) / 3] }
    val releaseYear = year?.takeIf { it in 1..9999 } ?: dateYear
    val seasonYear = match?.let { (it.groupValues[1].ifEmpty { it.groupValues[3] }).toIntOrNull() }
        ?.takeIf { it > 0 } ?: releaseYear
    return if (namedSeason != null && seasonYear != null) SeasonPeriod(seasonYear, namedSeason)
    else SeasonPeriod(releaseYear, fallbackSeason.takeIf { season.isNullOrBlank() && releaseYear != null })
}

internal fun seasonGroups(entries: List<LibraryEntry>): List<SeasonGroup> = entries
    .groupBy(LibraryEntry::seasonPeriod)
    .entries
    .sortedWith(compareByDescending<Map.Entry<SeasonPeriod, List<LibraryEntry>>> { it.key.year ?: 0 }
        .thenByDescending { it.key.season?.ordinal ?: -1 })
    .map { (period, titles) -> SeasonGroup(period, titles.sortedBy { it.title.lowercase(Locale.ROOT) }) }

@kotlinx.serialization.Serializable
data class SeasonalCatalog(val year: Int, val season: String, val anime: List<Recommendation>)

internal fun HubBundlePayload.upcomingSeasons(today: java.time.LocalDate): List<SeasonGroup> {
    val legacy = if (seasonalCatalogs == null) libraryEntries.groupBy(LibraryEntry::seasonPeriod) else emptyMap()
    return List(3) { offset ->
        val date = today.plusMonths(3L * offset)
        val quarter = (date.monthValue - 1) / 3
        val period = SeasonPeriod(date.year, AnimeSeason.entries[quarter])
        val wire = listOf("winter", "spring", "summer", "fall")[quarter]
        val catalog = seasonalCatalogs?.firstOrNull { it.year == date.year && it.season == wire }
        val entries = catalog?.anime?.mapIndexed { index, item ->
            // The wire ID may just be a title. Never use it as a library primary key.
            item.asLibraryEntry("seasonal:${period.key}:$index").copy(
                year = item.year ?: date.year, season = item.season ?: wire,
                malId = item.malId?.takeIf { it > 0 },
            )
        } ?: legacy[period].orEmpty()
        SeasonGroup(period, entries)
    }
}

internal fun List<SeasonGroup>.selectedSeason(saved: SeasonPeriod?): SeasonGroup =
    firstOrNull { it.period == saved || (saved?.season == null && it.period.year == saved?.year) } ?: first()

internal fun HubBundlePayload.resolveForOpen(item: LibraryEntry): LibraryEntry? =
    Telemetry.trace(Event.OPEN) { detailMatch(item) }

internal fun HubBundlePayload.detailMatch(item: LibraryEntry): LibraryEntry? {
    if (!item.id.startsWith("seasonal:")) return findLibraryEntry(item.id, item.malId, item.title)
    item.malId?.let { id -> libraryEntries.firstOrNull { it.malId == id }?.let { return it } }
    return libraryEntries.singleOrNull {
        (item.malId == null || it.malId == null) && it.year == item.year &&
            (it.title.trim().equals(item.title.trim(), ignoreCase = true) ||
                it.alternateTitles.any { alias -> alias.trim().equals(item.title.trim(), ignoreCase = true) })
    }
}
