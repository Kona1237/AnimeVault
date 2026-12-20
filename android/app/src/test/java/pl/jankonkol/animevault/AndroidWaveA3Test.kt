package pl.jankonkol.animevault

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import pl.jankonkol.animevault.data.AiringEntry
import pl.jankonkol.animevault.data.AnimeDNA
import pl.jankonkol.animevault.data.AnimeSeason
import pl.jankonkol.animevault.data.HubBundlePayload
import pl.jankonkol.animevault.data.HubKnowledgePackPayload
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.LibraryFacet
import pl.jankonkol.animevault.data.LibraryFacetKind
import pl.jankonkol.animevault.data.LibraryFilters
import pl.jankonkol.animevault.data.LibrarySearchEngine
import pl.jankonkol.animevault.data.LibraryStatus
import pl.jankonkol.animevault.data.Recommendation
import pl.jankonkol.animevault.data.RomanceDynamic
import pl.jankonkol.animevault.data.SeasonPeriod
import pl.jankonkol.animevault.data.SeasonSelectionStore
import pl.jankonkol.animevault.data.TagGlossary
import pl.jankonkol.animevault.data.decodeHubPayload
import pl.jankonkol.animevault.data.newRecommendations
import pl.jankonkol.animevault.data.rankedBacklog
import pl.jankonkol.animevault.data.romanceKind
import pl.jankonkol.animevault.data.vaultJson
import pl.jankonkol.animevault.data.withKnowledge
import pl.jankonkol.animevault.ui.CalendarWeek
import pl.jankonkol.animevault.ui.calendarDayBodyFraction
import pl.jankonkol.animevault.ui.calendarWindow
import pl.jankonkol.animevault.ui.todayHeaderIndex
import pl.jankonkol.animevault.ui.calendarDays
import java.lang.reflect.Proxy
import java.time.LocalDate
import java.time.ZoneId

class AndroidWaveA3Test {
    @Test
    fun emptySundayHasEnoughContentToStartAtTodayHeader() {
        val sunday = LocalDate.of(2026, 3, 29)
        val window = calendarWindow(emptyMap(), sunday)
        val header = todayHeaderIndex(window, sunday)
        val rows = window.keys.flatMap { listOf(it.toString(), "empty:$it") }
        assertEquals(sunday.toString(), rows[header])
        assertEquals("empty:$sunday", rows[header + 1])
        val remainingBodies = rows.drop(header).count { it.startsWith("empty:") }
        assertEquals(8, remainingBodies)
        assertEquals(1f, remainingBodies * calendarDayBodyFraction, 0.00001f)
    }

    @Test
    fun calendarCentersCurrentWeekAcrossDstIncludingEmptyDates() {
        val today = LocalDate.of(2026, 3, 29)
        val zone = ZoneId.of("Europe/Warsaw")
        fun episode(day: Long, number: Int = 1): AiringEntry = AiringEntry(
            "anime", "Anime", number, today.plusDays(day).atStartOfDay(zone).toEpochSecond(),
        )

        val events = (-14L..8L).filterNot { it == 3L }.map { episode(it) }.reversed() + listOf(episode(0), episode(0, 2))
        val bundle = HubBundlePayload(airingSchedule = events)
        val weeks = CalendarWeek.entries.associateWith { calendarDays(bundle, today, zone, it) }
        val window = calendarWindow(weeks, today)
        assertEquals((-13L..7L).map(today::plusDays), window.keys.toList())
        assertEquals(21, window.values.sumOf { it.size })
        assertEquals(emptyList<Any>(), window.getValue(today.plusDays(3)))
        assertEquals("00:00", window.getValue(today.plusDays(7)).single().time)
        assertEquals((-13L..-7L).map(today::plusDays), weeks.getValue(CalendarWeek.PREVIOUS).keys.toList())
        val current = weeks.getValue(CalendarWeek.CURRENT)
        assertEquals((-6L..0).map(today::plusDays), current.keys.toList())
        assertEquals(listOf(1, 2), current.getValue(today).map { it.airing.episode })
        assertEquals((1L..7).filterNot { it == 3L }.map(today::plusDays), weeks.getValue(CalendarWeek.NEXT).keys.toList())
        assertEquals(26, todayHeaderIndex(window, today))
        assertEquals(current, calendarDays(bundle, today, zone))
    }

    @Test
    fun seasonPreferencesRestoreYearAndSeasonAcrossStoreInstances() {
        val values = mutableMapOf<String, Any?>()
        assertNull(SeasonSelectionStore(preferences(values)).load())
        val store = SeasonSelectionStore(preferences(values))
        for (season in AnimeSeason.entries + listOf(null)) {
            val selection = SeasonPeriod(2027, season)
            store.save(selection)
            assertEquals(selection, SeasonSelectionStore(preferences(values)).load())
        }
        store.save(SeasonPeriod(null))
        assertEquals(SeasonPeriod(null), SeasonSelectionStore(preferences(values)).load())
    }

    @Test
    fun newRecommendationsExcludeLibraryMatches() {
        val bundle = HubBundlePayload(
            libraryEntries = listOf(LibraryEntry("stored", "Old title", malId = 42)),
            recommendations = listOf(
                Recommendation("elsewhere", "Translated title", 99, malId = 42),
                Recommendation("stored", "Another title", 90),
                Recommendation("new", "New anime", 82),
            ),
        )
        assertEquals(listOf("new"), bundle.newRecommendations().map(Recommendation::id))
    }

    @Test
    fun backlogFallbackCombinesResumePriorityGenreAndDna() {
        val completed = LibraryEntry(
            "favorite", "Favorite", status = LibraryStatus.COMPLETED, score = 10,
            genres = listOf("Sci-Fi"), dna = AnimeDNA(worldBuilding = 3),
        )
        val resume = LibraryEntry("resume", "Resume", status = LibraryStatus.ON_HOLD, episodesWatched = 3)
        val affinity = LibraryEntry("match", "Zeta", status = LibraryStatus.PLANNED, genres = listOf("sci fi"), dna = AnimeDNA(worldBuilding = 3))
        val genreOnly = affinity.copy(id = "genre", title = "Alpha", dna = AnimeDNA(worldBuilding = 0))
        val upcoming = LibraryEntry("upcoming", "Upcoming", status = LibraryStatus.UPCOMING)
        val bundle = HubBundlePayload(libraryEntries = listOf(
            upcoming, genreOnly, completed, affinity, resume,
            LibraryEntry("watching", "Watching", status = LibraryStatus.WATCHING),
            LibraryEntry("dropped", "Dropped", status = LibraryStatus.DROPPED),
        ))
        assertEquals(listOf("resume", "match", "genre", "upcoming"), bundle.rankedBacklog().map(LibraryEntry::id))
    }

    @Test
    fun syncedBacklogOrderTakesPrecedenceAndOmitsIneligibleDuplicates() {
        val bundle = decodeHubPayload(
            """
            {
              "libraryEntries": [
                {"id":"resume","title":"Resume","status":"onHold","episodesWatched":2},
                {"id":"upcoming","title":"Upcoming","status":"upcoming","malId":42},
                {"id":"watching","title":"Watching","status":"watching"}
              ],
              "recommendations": [],
              "backlogRecommendations": [{"id":"watching"},{"malID":42},{"animeId":"upcoming"},{"id":"unknown"}]
            }
            """.trimIndent(),
            "hub",
        ).payload
        assertEquals(listOf("upcoming", "resume"), bundle.rankedBacklog().map(LibraryEntry::id))
    }

    @Test
    fun romanceParsesPhoneMacAndKnowledgePackProfiles() {
        val phone = decodeHubPayload(
            """{"libraryEntries":[{"id":"a","title":"A","romanceDynamic":"open_love_triangle","romanceDynamicSummaryPL":"Trzy osoby."}],"recommendations":[]}""",
            "hub",
        ).payload.libraryEntries.single()
        assertEquals(RomanceDynamic.OPEN_LOVE_TRIANGLE, phone.romanceKind)
        assertEquals("Trzy osoby.", phone.romanceDynamicSummaryPL)
        assertEquals(phone, vaultJson.decodeFromString<LibraryEntry>(vaultJson.encodeToString(LibraryEntry.serializer(), phone)))

        val mac = decodeHubPayload(
            """
            {
              "schemaVersion":1,"hubDeviceID":"hub","recommendations":[],
              "library":[{
                "uuid":"3e505e35-777b-4ee7-81e6-74e64b561dbc","title":"Anime",
                "romanceDynamic":"confirmed_single_lead","romanceDynamicSummaryPL":"Jeden główny wybór."
              }],
              "backlogRecommendations":[{"uuid":"3e505e35-777b-4ee7-81e6-74e64b561dbc"}]
            }
            """.trimIndent(),
            "hub",
        ).payload
        assertEquals(RomanceDynamic.CONFIRMED_SINGLE_LEAD, mac.libraryEntries.single().romanceKind)
        assertEquals("Jeden główny wybór.", mac.libraryEntries.single().romanceDynamicSummaryPL)
        assertEquals(mac.libraryEntries, mac.rankedBacklog())

        val knowledge = vaultJson.decodeFromString<HubKnowledgePackPayload>(
            """{"profilesByMALID":{"42":{"romanceDynamic":"true_harem","romanceDynamicSummaryPL":"Kilka relacji."}}}""",
        ).profiles().getValue(42)
        val enriched = phone.withKnowledge(knowledge)
        assertEquals(RomanceDynamic.TRUE_HAREM, enriched.romanceKind)
        assertEquals("Kilka relacji.", enriched.romanceDynamicSummaryPL)
        assertNull(phone.withKnowledge(knowledge.copy(romanceDynamicSummaryPL = null)).romanceDynamicSummaryPL)
    }

    @Test
    fun romanceFiltersCombineSelectedTypesAndConstrainGenreFilters() {
        val entries = RomanceDynamic.entries.map { dynamic ->
            LibraryEntry(
                dynamic.wire, dynamic.label,
                romanceDynamic = dynamic.wire,
                genres = listOf(if (dynamic == RomanceDynamic.TRUE_HAREM) "Comedy" else "Fantasy"),
            )
        } + LibraryEntry("legacy", "Unclassified", genres = listOf("Fantasy"))
        val engine = LibrarySearchEngine(entries)
        val romance = setOf(
            LibraryFacet(LibraryFacetKind.ROMANCE, RomanceDynamic.OPEN_LOVE_TRIANGLE.wire),
            LibraryFacet(LibraryFacetKind.ROMANCE, RomanceDynamic.TRUE_HAREM.wire),
        )
        val tiles = engine.search("").tiles.filter { it.facet.kind == LibraryFacetKind.ROMANCE }
        assertEquals(4, tiles.size)
        assertEquals(listOf(1, 1, 1, 1), tiles.map { it.count })
        assertEquals(romance.map { it.key }.toSet(), engine.search("", LibraryFilters(facets = romance)).entries.map { it.id }.toSet())
        val selected = engine.search("", LibraryFilters(facets = setOf(romance.first())))
        assertEquals(listOf(1, 1, 1, 1), selected.tiles.filter { it.facet.kind == LibraryFacetKind.ROMANCE }.map { it.count })
        val combined = romance + LibraryFacet(LibraryFacetKind.GENRE, "fantasy")
        assertEquals(RomanceDynamic.OPEN_LOVE_TRIANGLE.wire, engine.search("", LibraryFilters(facets = combined)).entries.single().id)
    }

    @Test
    fun glossaryNormalizesLabelsAndCoversAllDnaAndRomanceTypes() {
        assertEquals(TagGlossary.lookup("Sci-Fi"), TagGlossary.lookup("  SCI–FI  "))
        assertNotNull(TagGlossary.lookup("School Club"))
        assertNotNull(TagGlossary.lookup("Isekai"))
        assertEquals(TagGlossary.lookup("Świat"), TagGlossary.lookup("swiatotworstwo"))
        val dna = AnimeDNA("love_triangle", "dry_witty", "slow_burn", 1, 1, 1, 1, 1, 1, 1)
        for (label in dna.categories() + dna.scores().map { it.first }) {
            assertNotNull(label, TagGlossary.lookup(label))
        }
        for (kind in RomanceDynamic.entries) {
            assertNotNull(kind.label, TagGlossary.lookup(kind.wire))
            assertEquals(TagGlossary.lookup(kind.wire), TagGlossary.lookup(kind.label))
        }
        assertNull(TagGlossary.lookup("Tag spoza słownika"))
    }

    private fun preferences(values: MutableMap<String, Any?>): SharedPreferences =
        preferenceProxy(SharedPreferences::class.java) { method, args, _ ->
            when (method) {
                "getInt", "getString" -> values.getOrDefault(args[0] as String, args[1])
                "edit" -> {
                    val pending = mutableMapOf<String, Any?>()
                    preferenceProxy(SharedPreferences.Editor::class.java) { editMethod, editArgs, editor ->
                        when (editMethod) {
                            "putInt", "putString" -> {
                                pending[editArgs[0] as String] = editArgs[1]
                                editor
                            }
                            "apply" -> {
                                pending.forEach { (key, value) ->
                                    if (value == null) values.remove(key) else values[key] = value
                                }
                                null
                            }
                            else -> error("Unexpected preferences edit $editMethod")
                        }
                    }
                }
                else -> error("Unexpected preferences access $method")
            }
        }

    private fun <T : Any> preferenceProxy(type: Class<T>, call: (String, Array<out Any?>, Any) -> Any?): T =
        type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
            call(method.name, args ?: emptyArray(), proxy)
        })
}
