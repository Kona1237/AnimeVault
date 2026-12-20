package pl.jankonkol.animevault.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import pl.jankonkol.animevault.data.AiringEntry
import pl.jankonkol.animevault.data.HubBundlePayload
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.displayTitle
import pl.jankonkol.animevault.data.findLibraryEntry
import pl.jankonkol.animevault.data.forReleaseDisplay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val polish = Locale.forLanguageTag("pl-PL")
private val dateFormat = DateTimeFormatter.ofPattern("EEEE, d MMMM", polish)
private val timeFormat = DateTimeFormatter.ofPattern("HH:mm", polish)

internal enum class CalendarWeek(val firstDay: Long) {
    PREVIOUS(-7), CURRENT(0), NEXT(7);

    fun start(today: LocalDate): LocalDate = today.plusDays(firstDay + 1 - today.dayOfWeek.value)
}

internal fun calendarWindow(
    weeks: Map<CalendarWeek, Map<LocalDate, List<CalendarEvent>>>,
    today: LocalDate,
): Map<LocalDate, List<CalendarEvent>> = buildMap {
    for (week in CalendarWeek.entries) {
        val start = week.start(today)
        for (offset in 0L until 7L) {
            val date = start.plusDays(offset)
            put(date, weeks[week]?.get(date).orEmpty())
        }
    }
}

private fun AiringEntry.calendarKey(): String {
    val identity = animeId.takeIf(String::isNotBlank)?.let { "id:$it" }
        ?: malId?.let { "mal:$it" } ?: "title:$title"
    return "$identity:$episode:$airsAt"
}

internal data class CalendarEvent(val airing: AiringEntry, val anime: LibraryEntry, val time: String)

internal fun calendarDays(
    bundle: HubBundlePayload,
    today: LocalDate,
    zone: ZoneId,
    week: CalendarWeek = CalendarWeek.CURRENT,
    now: Instant = Instant.now(),
): Map<LocalDate, List<CalendarEvent>> {
    val start = week.start(today)
    val end = start.plusDays(7)
    return bundle.airingSchedule.distinctBy(AiringEntry::calendarKey).sortedBy(AiringEntry::airsAt).mapNotNull { event ->
        val airing = Instant.ofEpochSecond(event.airsAt).atZone(zone)
        val date = airing.toLocalDate()
        if (date < start || date >= end) return@mapNotNull null
        val library = bundle.findLibraryEntry(event.animeId, event.malId, event.title)
        val anime = (library?.copy(
            coverUrl = library.coverUrl ?: event.coverUrl,
            englishTitle = library.englishTitle ?: event.englishTitle,
            romajiTitle = library.romajiTitle ?: event.romajiTitle,
        ) ?: LibraryEntry(
            id = event.animeId.ifBlank { "airing:${event.title}" }, title = event.title, malId = event.malId,
            coverUrl = event.coverUrl, year = event.year, genres = event.genres,
            synopsisPl = event.synopsisPl, trailerUrl = event.trailerUrl,
            englishTitle = event.englishTitle, romajiTitle = event.romajiTitle,
            releaseDate = airing.toInstant().toString().takeIf { event.episode == 1 },
            airedEpisodes = (event.episode - 1).coerceAtLeast(0),
        )).forReleaseDisplay(now, event.airsAt.takeIf { event.episode == 1 })
        date to CalendarEvent(event, anime, airing.format(timeFormat))
    }.groupBy({ it.first }, { it.second })
}

// Every date has a header and at least one row, even on days without releases.
internal fun todayHeaderIndex(days: Map<LocalDate, List<CalendarEvent>>, today: LocalDate): Int =
    days.entries.takeWhile { it.key < today }.sumOf { 1 + it.value.size.coerceAtLeast(1) }

// Sunday has the shortest tail: today plus the seven days of next week.
internal const val calendarDayBodyFraction = 1f / 8f

@Composable
private fun LazyItemScope.CalendarDayBody(content: @Composable () -> Unit) {
    val minimumHeight = Modifier.fillParentMaxHeight(calendarDayBodyFraction)
    Box {
        // Reserve a minimum without constraining wrapped text or a tall card.
        Spacer(minimumHeight)
        content()
    }
}

@Composable
internal fun CalendarScreen(
    weeks: Map<CalendarWeek, Map<LocalDate, List<CalendarEvent>>>,
    today: LocalDate,
    onOpen: (LibraryEntry) -> Unit,
) {
    val days = calendarWindow(weeks, today)
    val state = androidx.compose.runtime.key(today) {
        rememberLazyListState(initialFirstVisibleItemIndex = todayHeaderIndex(days, today))
    }
    VaultList(state = state) {
        days.forEach { (date, entries) ->
            item(key = date.toString()) {
                val formatted = date.format(dateFormat).replaceFirstChar { it.titlecase(polish) }
                Text(
                    if (date == today) "Dzisiaj · $formatted" else formatted,
                    Modifier.padding(top = 8.dp, bottom = 2.dp),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            if (entries.isEmpty()) {
                item(key = "empty:$date") {
                    CalendarDayBody {
                        Text("Brak zaplanowanych emisji", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            itemsIndexed(entries, key = { _, event -> event.airing.calendarKey() },
                contentType = { _, _ -> "airing" }) { index, event ->
                if (index == 0) CalendarDayBody { CalendarEventCard(event, onOpen) }
                else CalendarEventCard(event, onOpen)
            }
        }
    }
}

@Composable
private fun CalendarEventCard(event: CalendarEvent, onOpen: (LibraryEntry) -> Unit) {
    VaultCard(onClick = { onOpen(event.anime) }) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
            Cover(event.anime.coverUrl, Modifier.width(50.dp).height(70.dp), malId = event.anime.malId ?: event.airing.malId)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(event.anime.displayTitle(LocalTitleLanguage.current), style = MaterialTheme.typography.titleMedium)
                StatusPill(event.anime.status)
                Text("Odcinek ${event.airing.episode}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            VaultPill(event.time, VaultGold)
        }
    }
}
