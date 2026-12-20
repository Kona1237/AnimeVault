package pl.jankonkol.animevault.data

import java.text.Collator
import java.util.Locale

internal enum class RatingSort { HIGH_FIRST, LOW_FIRST, TITLE, UPDATED, YEAR_DESCENDING, YEAR_ASCENDING }

internal const val UNRATED_SCORE = 0
internal val DEFAULT_RATING_SORT = RatingSort.TITLE

private val LibraryEntry.ratingBucket: Int get() = score ?: UNRATED_SCORE

internal fun ratingFilterCounts(entries: List<LibraryEntry>): Map<Int, Int> =
    entries.groupingBy { it.ratingBucket }.eachCount()

internal fun ratingEntries(
    entries: List<LibraryEntry>,
    score: Int? = UNRATED_SCORE,
    sort: RatingSort = DEFAULT_RATING_SORT,
    titleFor: (LibraryEntry) -> String = LibraryEntry::title,
): List<LibraryEntry> {
    val title = Collator.getInstance(Locale.forLanguageTag("pl-PL")).apply { strength = Collator.SECONDARY }
    val byTitle = Comparator<LibraryEntry> { first, second -> title.compare(titleFor(first), titleFor(second)) }
    val order = when (sort) {
        RatingSort.HIGH_FIRST -> compareByDescending<LibraryEntry> { it.ratingBucket }.then(byTitle)
        RatingSort.LOW_FIRST -> compareBy<LibraryEntry> { it.ratingBucket }.then(byTitle)
        RatingSort.TITLE -> byTitle
        RatingSort.UPDATED -> compareByDescending<LibraryEntry> { it.lastModified ?: Double.NEGATIVE_INFINITY }.then(byTitle)
        RatingSort.YEAR_DESCENDING -> compareByDescending<LibraryEntry> { it.year ?: 0 }.then(byTitle)
        RatingSort.YEAR_ASCENDING -> compareBy<LibraryEntry> { it.year?.takeIf { year -> year > 0 } ?: Int.MAX_VALUE }.then(byTitle)
    }.thenBy(LibraryEntry::id)
    return entries.filter { score == null || it.ratingBucket == score }.sortedWith(order)
}
