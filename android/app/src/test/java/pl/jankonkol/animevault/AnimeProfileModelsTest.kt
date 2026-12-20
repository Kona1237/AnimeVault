package pl.jankonkol.animevault

import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.data.*

class AnimeProfileModelsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun oldAndroidStateDecodesWithEmptyProfileDefaults() {
        val state = """
            {"deviceId":"android-legacy","bundle":{"libraryEntries":[{"id":"a","title":"Anime","status":"watching",
             "episodesWatched":2}],"recommendations":[]}}
        """.trimIndent()
        val file = folder.newFile().apply { writeText(state) }
        val entry = LocalVaultRepository(file).views.value.bundle.libraryEntries.single()
        assertEquals(2, entry.episodesWatched)
        assertEquals(emptyList<AnimeTag>(), entry.tags)
        assertEquals(emptyMap<String, Int>(), entry.dnaProfile)
        assertNull(entry.aiSummary)
        assertNull(entry.studio)
        assertNull(entry.country)
        assertNull(entry.notes)
        assertNull(entry.director)
        assertTrue(entry.cast.isEmpty())
        assertTrue(entry.openingThemes.isEmpty())
        assertTrue(entry.endingThemes.isEmpty())
        assertTrue(entry.contentWarnings.isEmpty())
        assertNull(entry.wikipediaEnSummary)
        assertTrue(entry.streamingPlatforms.isEmpty())
        assertTrue(entry.crossIds.isEmpty())
        assertTrue(entry.subgenres.isEmpty())
        assertTrue(entry.relatedSeasons.isEmpty())
        val encoded = vaultJson.parseToJsonElement(vaultJson.encodeToString(entry))
        assertTrue((encoded as kotlinx.serialization.json.JsonObject).keys.intersect(knowledgeKeys).isEmpty())
    }

    @Test
    fun multiSourceKnowledgeDecodesFromAndroidStateAndMacPayload() {
        val fields = """
            "director":"Keiichirō Saitō","cast":["Atsumi Tanezaki","Kana Ichinose"],
            "openingThemes":["YOASOBI – Yūsha"],"endingThemes":["milet – Anytime Anywhere"],
            "contentWarnings":["Fantasy violence"],"wikipediaEnSummary":"An elf revisits her past journeys.",
            "streamingPlatforms":["Crunchyroll"],"crossIds":{"MAL":"52991","AniList":"154587"},
            "subgenres":["High fantasy"],"relatedSeasons":["Frieren: sezon 2"]
        """.trimIndent()
        val id = "13B2D953-733A-4C92-9D91-714B08AD78BE"
        val state = folder.newFile().apply {
            writeText(
                """{"bundle":{"libraryEntries":[{"id":"$id","title":"Frieren","status":"watching",$fields}],
                    "recommendations":[]}}""",
            )
        }
        val android = LocalVaultRepository(state).views.value.bundle.libraryEntries.single()
        val mac = decodeHubPayload(
            """{"schemaVersion":1,"hubDeviceID":"mac-hub","library":[
                {"uuid":"$id","title":"Frieren","status":"Watching",$fields}],"recommendations":[]}""",
            "mac-hub",
        ).payload.libraryEntries.single()

        assertEquals("Keiichirō Saitō", android.director)
        assertEquals(listOf("Atsumi Tanezaki", "Kana Ichinose"), android.cast)
        assertEquals(listOf("YOASOBI – Yūsha"), android.openingThemes)
        assertEquals(listOf("milet – Anytime Anywhere"), android.endingThemes)
        assertEquals(listOf("Fantasy violence"), android.contentWarnings)
        assertEquals("An elf revisits her past journeys.", android.wikipediaEnSummary)
        assertEquals(listOf("Crunchyroll"), android.streamingPlatforms)
        assertEquals(mapOf("MAL" to "52991", "AniList" to "154587"), android.crossIds)
        assertEquals(listOf("High fantasy"), android.subgenres)
        assertEquals(listOf(RelatedSeason("Frieren: sezon 2")), android.relatedSeasons)
        assertEquals(android, mac.copy(alternateTitles = emptyList(), legacyMacFields = null))
        assertTrue(vaultJson.encodeToString(android).contains(""""relatedSeasons":["Frieren: sezon 2"]"""))
        assertEquals(android, vaultJson.decodeFromString<LibraryEntry>(vaultJson.encodeToString(android)))
    }

    @Test
    fun mixedSeasonMetadataDecodesFromMacAndAndroidAndSurvivesPersistence() {
        val seasons = """
            "relatedSeasons":["Legacy season",{"title":"Frieren — sezon 3","relationLabel":"Następny sezon",
            "year":2027,"episodes":12,"status":"upcoming","coverUrl":"https://example.com/cover.jpg","malId":63816}]
        """.trimIndent()
        val id = "13B2D953-733A-4C92-9D91-714B08AD78BE"
        val android = vaultJson.decodeFromString<LibraryEntry>("""{"id":"$id","title":"Frieren",$seasons}""")
        val mac = decodeHubPayload(
            """{"schemaVersion":1,"hubDeviceID":"mac-hub","library":[
                {"uuid":"$id","title":"Frieren","status":"Watching",$seasons}],"recommendations":[]}""",
            "mac-hub",
        ).payload.libraryEntries.single()

        val expected = listOf(
            RelatedSeason("Legacy season"),
            RelatedSeason(
                "Frieren — sezon 3", "Następny sezon", 2027, 12,
                LibraryStatus.UPCOMING, "https://example.com/cover.jpg", 63816,
            ),
        )
        assertEquals(expected, android.relatedSeasons)
        assertEquals(expected, mac.relatedSeasons)
        assertEquals(expected, vaultJson.decodeFromString<LibraryEntry>(vaultJson.encodeToString(android)).relatedSeasons)
    }

    @Test
    fun relatedSeasonLinksPreferMalIdAndAllowOnlyUnambiguousLegacyTitles() {
        val current = LibraryEntry("current", "Original", malId = 1)
        val next = LibraryEntry("next", "Next season", malId = 2, alternateTitles = listOf("Drugi sezon"))
        val other = LibraryEntry("other", "Drugi sezon", malId = 3)
        val library = listOf(current, next, other)

        assertEquals(next, RelatedSeason("Drugi sezon", malId = 2).libraryMatch(library, current.id))
        assertEquals(next, RelatedSeason(" Drugi sezon ").libraryMatch(listOf(current, next), current.id))
        assertNull(RelatedSeason("Drugi sezon").libraryMatch(library, current.id))
        assertNull(RelatedSeason("Next season", malId = 42).libraryMatch(library, current.id))
        assertNull(RelatedSeason("Original", malId = 1).libraryMatch(library, current.id))
    }

    @Test
    fun canonicalProfileRoundTripsTenDimensionsAndUsesEightRustPresets() {
        val fields = """
            {"id":"a","title":"Anime","status":"watching","tags":[{"name":"Podróż","rank":96}],
             "dna":{"romanceStructure":"single_clear_pair","humorTone":"dry_witty","pacing":"fast_action",
                    "plotDrive":2,"protagonistProgression":1,"worldBuilding":2,"narrativeMaturity":3,
                    "emotionalWeight":2,"visualModernity":3,"isekaiSlopIndex":0},
             "aiSummary":"Krótki opis.","studio":"Madhouse","country":"Japonia","notes":"Moja notatka."}
        """.trimIndent()
        val entry = vaultJson.decodeFromString<LibraryEntry>(fields)
        assertEquals(entry, vaultJson.decodeFromString<LibraryEntry>(vaultJson.encodeToString(entry)))
        assertEquals(listOf(AnimeTag("Podróż", 96)), entry.tags)
        val dna = checkNotNull(entry.dna)
        assertEquals(listOf("Romans: 1 wyraźna para", "Humor: suchy / błyskotliwy", "Tempo: szybka akcja"), dna.categories())
        assertEquals(listOf(2, 1, 2, 3, 2, 3, 0), dna.scores().map { it.second })
        assertEquals(
            listOf("dark", "fastPacing", "humor", "romance", "emotional", "complexity", "worldBuilding", "action"),
            DnaPreset.entries.map { it.id },
        )
        assertTrue(DnaPreset.entries.all { it.matches(dna) })
        assertTrue(DnaPreset.entries.none { it.matches(AnimeDNA(humorTone = "none", romanceStructure = "none", pacing = "balanced")) })
        assertFalse(DnaPreset.DARK.matches(dna.copy(narrativeMaturity = 2)))
        assertFalse(DnaPreset.ACTION.matches(dna.copy(plotDrive = 1)))
        assertEquals(3, entry.copy(dna = null, dnaProfile = mapOf("Światotwórstwo" to 93)).animeDNA?.worldBuilding)
    }

    @Test
    fun macProjectionKeepsLegacyMetadataAndProjectsRankedProfileFields() {
        val legacyId = "13B2D953-733A-4C92-9D91-714B08AD78BE"
        val legacy = """
            {"uuid":"$legacyId","title":"Legacy","status":"Dropped","tags":"MAL note",
             "comments":"Notatka z Maca","studio":"Studio 1","season":"spring","themes":" Podróże | Magia || "}
        """.trimIndent()
        val enriched = """
            {"uuid":"13B2D953-733A-4C92-9D91-714B08AD78BF","title":"Enriched","englishTitle":"English",
             "polishTitle":"Polski tytuł","romajiTitle":"Romaji","status":"Watching",
             "tags":[{"name":"Walka","rank":107},{"name":"walka","rank":32},{"name":"  ","rank":9},null],
             "dnaProfile":{"worldBuilding":82,"Tajemnica":-1,"unknown":null},
             "aiSummary":"Polskie streszczenie.","studio":"Studio 2","countryOfOrigin":"JP","notes":"Nowa notatka."}
        """.trimIndent()
        val payload = decodeHubPayload(
            """{"schemaVersion":1,"hubDeviceID":"mac-hub","library":[$legacy,$enriched],"recommendations":[]}""",
            "mac-hub",
        )
        val (old, new) = payload.payload.libraryEntries
        assertEquals(LibraryStatus.DROPPED, old.status)
        assertTrue(old.tags.isEmpty())
        assertEquals("Notatka z Maca", old.notes)
        assertEquals("Studio 1", old.studio)
        assertEquals("spring", old.season)
        assertEquals(listOf("Podróże", "Magia"), old.subgenres)
        assertEquals(listOf(AnimeTag("Walka", 100)), new.tags)
        assertEquals(3, new.animeDNA?.worldBuilding)
        assertEquals("Polskie streszczenie.", new.aiSummary)
        assertEquals("Studio 2", new.studio)
        assertEquals("JP", new.country)
        assertEquals("Nowa notatka.", new.notes)
        assertEquals(listOf("Enriched", "Romaji", "Polski tytuł"), new.alternateTitles)

        val beforeProjection = vaultJson.decodeFromString<LibraryEntry>(
            """{"id":"$legacyId","title":"Legacy","status":"interested"}""",
        )
        val state = folder.newFile().apply {
            writeText(
                """{"bundle":{"libraryEntries":[${vaultJson.encodeToString(beforeProjection)}],"recommendations":[]},
                    "macRecords":{"$legacyId":$legacy}}""",
            )
        }
        assertEquals("Notatka z Maca", LocalVaultRepository(state).views.value.bundle.libraryEntries.single().notes)
    }

    private companion object {
        val knowledgeKeys = setOf(
            "director", "cast", "openingThemes", "endingThemes", "contentWarnings",
            "wikipediaEnSummary", "streamingPlatforms", "crossIds", "subgenres", "relatedSeasons",
        )
    }
}
