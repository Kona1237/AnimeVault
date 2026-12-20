package pl.jankonkol.animevault.data

import kotlinx.serialization.Serializable
import java.text.Normalizer
import java.util.Locale

@Serializable
data class AnimeTag(val name: String, val rank: Int)

@Serializable
data class AnimeDNA(
    val romanceStructure: String? = null,
    val humorTone: String? = null,
    val pacing: String? = null,
    val plotDrive: Int? = null,
    val protagonistProgression: Int? = null,
    val worldBuilding: Int? = null,
    val narrativeMaturity: Int? = null,
    val emotionalWeight: Int? = null,
    val visualModernity: Int? = null,
    val isekaiSlopIndex: Int? = null,
) {
    internal fun categories(): List<String> = listOfNotNull(
        romanceLabels[romanceStructure], humorLabels[humorTone], pacingLabels[pacing],
    )

    internal fun scores(): List<Pair<String, Int>> = listOf(
        "Fabuła" to plotDrive,
        "Rozwój bohatera" to protagonistProgression,
        "Świat" to worldBuilding,
        "Dojrzałość" to narrativeMaturity,
        "Emocje" to emotionalWeight,
        "Oprawa" to visualModernity,
        "Schematyczność isekai" to isekaiSlopIndex,
    ).mapNotNull { (label, score) -> score?.coerceIn(0, 3)?.let { label to it } }

    internal companion object {
        val romanceLabels = mapOf(
            "single_clear_pair" to "Romans: 1 wyraźna para",
            "arranged_or_fake_marriage" to "Romans: aranżowane małżeństwo",
            "love_triangle" to "Trójkąt miłosny",
            "harem" to "Harem",
            "none" to "Bez romansu",
        )
        val humorLabels = mapOf(
            "dry_witty" to "Humor: suchy / błyskotliwy",
            "balanced" to "Humor: zbalansowany",
            "slapstick_juvenile" to "Humor: slapstick",
            "heavy_ecchi" to "Humor: ecchi",
            "none" to "Poważny ton",
        )
        val pacingLabels = mapOf(
            "fast_action" to "Tempo: szybka akcja",
            "balanced" to "Tempo: zbalansowane",
            "slow_burn" to "Tempo: powolne budowanie",
        )

        fun fromLegacy(values: Map<String, Int>): AnimeDNA? {
            if (values.isEmpty()) return null
            val keys = values.mapKeys { (key, _) -> normalizeLibraryText(key) }
            fun scaled(vararg aliases: String): Int? =
                aliases.firstNotNullOfOrNull(keys::get)?.let { score ->
                    when {
                        score >= 80 -> 3
                        score >= 60 -> 2
                        score >= 20 -> 1
                        else -> 0
                    }
                }
            return AnimeDNA(
                worldBuilding = scaled("worldbuilding", "world building", "swiatotworstwo"),
                emotionalWeight = scaled("emotion", "emocje"),
                visualModernity = scaled("visuals", "wizualia"),
            ).takeIf { it.scores().isNotEmpty() }
        }
    }
}

internal enum class RomanceDynamic(val wire: String, val label: String) {
    CONFIRMED_SINGLE_LEAD("confirmed_single_lead", "Jedna główna wybranka / wybranek"),
    OPEN_LOVE_TRIANGLE("open_love_triangle", "Otwarty trójkąt miłosny"),
    TRUE_HAREM("true_harem", "Prawdziwy harem"),
    SINGLE_COUPLE("single_couple", "Jedna para"),
}

internal val LibraryEntry.romanceKind: RomanceDynamic?
    get() = RomanceDynamic.entries.firstOrNull { it.wire == romanceDynamic }

internal val LibraryEntry.animeDNA: AnimeDNA?
    get() = dna ?: AnimeDNA.fromLegacy(dnaProfile)

internal enum class DnaPreset(val id: String, val label: String, val matches: (AnimeDNA) -> Boolean) {
    DARK("dark", "Mroczne", { it.narrativeMaturity == 3 && (it.emotionalWeight ?: 0) >= 2 }),
    FAST_PACING("fastPacing", "Szybkie tempo", { it.pacing == "fast_action" }),
    HUMOR("humor", "Humor", { it.humorTone in AnimeDNA.humorLabels && it.humorTone != "none" }),
    ROMANCE("romance", "Romans", { it.romanceStructure in AnimeDNA.romanceLabels && it.romanceStructure != "none" }),
    EMOTIONAL("emotional", "Emocjonalne", { (it.emotionalWeight ?: 0) >= 2 }),
    COMPLEXITY("complexity", "Złożona fabuła", { (it.narrativeMaturity ?: 0) >= 2 && (it.plotDrive ?: 0) >= 2 }),
    WORLD_BUILDING("worldBuilding", "Światotwórstwo", { (it.worldBuilding ?: 0) >= 2 }),
    ACTION("action", "Akcja", { it.pacing == "fast_action" && (it.plotDrive ?: 0) >= 2 }),
}

internal fun List<AnimeTag>.rankedTags(): List<AnimeTag> = asSequence()
    .map { AnimeTag(it.name.trim(), it.rank.coerceIn(0, 100)) }
    .filter { normalizeLibraryText(it.name).isNotEmpty() }
    .sortedByDescending(AnimeTag::rank)
    .distinctBy { normalizeLibraryText(it.name) }
    .toList()

private val combiningMarks = Regex("\\p{M}+")
private val nonWords = Regex("[^\\p{L}\\p{N}]+")

internal fun normalizeLibraryText(text: String): String =
    Normalizer.normalize(text.lowercase(Locale.ROOT).replace('ł', 'l'), Normalizer.Form.NFD)
        .replace(combiningMarks, "")
        .replace(nonWords, " ")
        .trim()
