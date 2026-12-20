package pl.jankonkol.animevault.data

import java.time.Instant
import java.time.LocalDate
import java.time.Year
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.Locale

internal val LibraryStatus.isAutomatic: Boolean
    get() = this == LibraryStatus.PLANNED || this == LibraryStatus.UPCOMING || this == LibraryStatus.INTERESTED

internal fun LibraryEntry.withReleaseStatus(now: Instant, firstAiring: Long? = null): LibraryEntry {
    if (!status.isAutomatic) return this
    val today = now.atOffset(ZoneOffset.UTC).toLocalDate()
    val releaseValue = releaseDate?.trim()?.removeSuffix("-00")?.removeSuffix("-00")
    val releaseInstant = releaseValue?.let { parseReleaseDate { Instant.parse(it) } }
    val releaseDate = releaseValue?.let { parseReleaseDate { LocalDate.parse(it) } }
    val unreleased = when {
        episodesWatched > 0 || (airedEpisodes ?: 0) > 0 -> false
        firstAiring != null -> firstAiring > now.epochSecond
        releaseInstant != null -> releaseInstant > now
        releaseDate != null -> releaseDate > today
        isUnreleased == true -> true
        else -> {
            val period = seasonPeriod()
            val month = releaseValue?.let { parseReleaseDate { YearMonth.parse(it) } }
            val releaseYear = month?.year ?: releaseValue?.let { parseReleaseDate { Year.parse(it).value } } ?: period.year
            val releaseSeason = month?.let { (it.monthValue - 1) / 3 } ?: period.season?.ordinal ?: -1
            if (releaseYear == null) isUnreleased == null && status == LibraryStatus.UPCOMING
            else releaseYear > today.year || releaseYear == today.year &&
                (month?.isAfter(YearMonth.from(today)) ?: (releaseSeason > (today.monthValue - 1) / 3))
        }
    }
    val automatic = if (unreleased) LibraryStatus.UPCOMING else LibraryStatus.INTERESTED
    return if (automatic == status) this else copy(status = automatic)
}

// Keep manual history intact. Only the presentation layer may mask a zero-progress completion.
internal fun LibraryEntry.forReleaseDisplay(now: Instant, firstAiring: Long? = null): LibraryEntry {
    if (status != LibraryStatus.COMPLETED || episodesWatched != 0) return withReleaseStatus(now, firstAiring)
    val inferred = copy(status = LibraryStatus.INTERESTED).withReleaseStatus(now, firstAiring)
    return if (inferred.status == LibraryStatus.UPCOMING) inferred else this
}

internal fun HubBundlePayload.withReleaseStatuses(now: Instant, display: Boolean = false): HubBundlePayload {
    val premieres = airingSchedule.filter { it.episode == 1 }.sortedBy(AiringEntry::airsAt)
    val byId = premieres.groupBy { it.animeId.lowercase(Locale.ROOT) }
    val byMalId = premieres.filter { it.malId != null }.groupBy(AiringEntry::malId)
    var changed = false
    val entries = libraryEntries.map { entry ->
        if (!entry.status.isAutomatic && !(display && entry.status == LibraryStatus.COMPLETED)) return@map entry
        val airing = byId[entry.id.lowercase(Locale.ROOT)]?.firstOrNull {
            entry.id.isNotBlank() && (it.malId == null || entry.malId == null || it.malId == entry.malId)
        }
            ?: byMalId[entry.malId]?.firstOrNull()
        val resolved = if (display) entry.forReleaseDisplay(now, airing?.airsAt)
            else entry.withReleaseStatus(now, airing?.airsAt)
        if (resolved !== entry) changed = true
        resolved
    }
    return if (changed) copy(libraryEntries = entries) else this
}

private inline fun <T> parseReleaseDate(parse: () -> T): T? = try {
    parse()
} catch (_: DateTimeParseException) {
    null
}
