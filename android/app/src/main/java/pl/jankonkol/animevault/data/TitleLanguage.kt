package pl.jankonkol.animevault.data

internal enum class TitleLanguage(val label: String) {
    ENGLISH("Angielskie"),
    ROMAJI("Romaji"),
}

internal fun LibraryEntry.displayTitle(language: TitleLanguage): String =
    displayTitle(language, title, englishTitle, romajiTitle)

internal fun Recommendation.displayTitle(language: TitleLanguage): String =
    displayTitle(language, title, englishTitle, romajiTitle)

private fun displayTitle(language: TitleLanguage, title: String, english: String?, romaji: String?): String =
    when (language) {
        TitleLanguage.ENGLISH -> english?.takeIf(String::isNotBlank) ?: title
        TitleLanguage.ROMAJI -> romaji?.takeIf(String::isNotBlank) ?: title
    }
