package pl.jankonkol.animevault.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.RatingSort
import pl.jankonkol.animevault.data.UNRATED_SCORE

@Composable
internal fun RatingsScreen(
    entries: List<LibraryEntry>,
    totalCount: Int,
    scoreCounts: Map<Int, Int>,
    filter: Int?,
    onFilter: (Int?) -> Unit,
    sort: RatingSort,
    onSort: (RatingSort) -> Unit,
    onScore: (String, Int) -> Unit,
    onOpen: (LibraryEntry) -> Unit,
) {
    VaultList {
        item {
            val ratingOptions = listOf(
                FilterOption<Int?>(null, "Wszystkie", totalCount),
                FilterOption(UNRATED_SCORE, "Nieocenione", scoreCounts[UNRATED_SCORE] ?: 0),
            ) + (1..10).map { FilterOption(it, "★ $it", scoreCounts[it] ?: 0) }
            val active = ratingOptions.first { it.value == filter }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactPicker(
                    label = "${active.label} (${active.count})",
                    description = "Filtr oceny",
                    options = ratingOptions,
                    selected = filter,
                    onSelect = onFilter,
                    modifier = Modifier.weight(1f),
                )
                CompactPicker(
                    label = sort.label,
                    description = "Sortowanie ocen",
                    options = RatingSort.entries.map { FilterOption(it, it.label) },
                    selected = sort,
                    onSelect = onSort,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (entries.isEmpty()) item {
            EmptyNotice("Brak tytułów do wyświetlenia", "Wybierz inną ocenę lub pobierz bibliotekę w Ustawieniach.")
        }
        items(entries, key = LibraryEntry::id, contentType = { "rating" }) { entry ->
            VaultCard(onClick = { onOpen(entry) }, padding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)) {
                EntrySummary(entry)
                RatingSelector(entry.score, { onScore(entry.id, it) })
            }
        }
    }
}

internal val RatingSort.label: String
    get() = when (this) {
        RatingSort.HIGH_FIRST -> "Ocena ↓"
        RatingSort.LOW_FIRST -> "Ocena ↑"
        RatingSort.TITLE -> "Alfabetycznie (A–Z)"
        RatingSort.UPDATED -> "Ostatnio zmienione"
        RatingSort.YEAR_DESCENDING -> "Najnowsze"
        RatingSort.YEAR_ASCENDING -> "Najstarsze"
    }
