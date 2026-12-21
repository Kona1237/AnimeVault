package pl.jankonkol.animevault

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.crypto.Avs1Crypto
import pl.jankonkol.animevault.data.*
import java.io.File
import java.net.InetSocketAddress
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList

class AndroidWave1BTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun swiftHubBundleAndKnowledgePackDecodeMergeAndSurviveRestart() {
        val state = folder.root.resolve("vault-state.json")
        val repo = LocalVaultRepository(state)
        // Swift MacSyncCore.swift wire keys with the Hub's secondsSince1970 date strategy.
        val bundle = """
            {"schemaVersion":1,"publishedAt":1796600000.125,"hubDeviceID":"test-hub",
             "library":[{"uuid":"13B2D953-733A-4C92-9D91-714B08AD78BE","malID":1001,
                         "title":"Seria testowa","status":"Watching","watchedEpisodes":3,
                         "score":8,"synopsis":"Opis po polsku.","year":2026}],
             "recommendations":[{"malID":1002,"title":"Druga seria","matchPercentage":97.5,
                                  "reason":"Za rozbudowany świat.","score":8.74,"genres":["Fantasy"]}],
             "translationsPL":{"1002":"Polskie tłumaczenie."},
             "feedback":[{"malID":1003,"title":"Trzecia seria","sentiment":"dislike","reason":"notMyTaste",
                          "note":"Uwaga","recommendationReason":"Powód","updatedAt":1796600000.25}],
             "appliedClientSequences":{"android-fixture":18446744073709551615},
             "airingSchedule":[{"animeId":"1001","title":"Seria testowa","episode":4,"airsAt":1796600000.75,
                                "malId":1001,"year":2026,"genres":["Fantasy"],"synopsisPl":"Zapowiedź",
                                "coverUrl":"https://cdn.myanimelist.net/cover","trailerUrl":"https://example.test/trailer",
                                "englishTitle":"Test Series","romajiTitle":"Tesuto"}],
             "tastePatternsSummary":{"dnaSeedCount":12,
                "positiveDnaPatterns":[{"key":"worldBuilding","positiveCount":8,"negativeCount":1,
                                        "meanScore":8.4,"lift":1.25,"labelPL":"Rozbudowany świat"}],
                "negativeDnaPatterns":[],"positiveRankedTags":[],
                "negativeRankedTags":[{"key":"gore","positiveCount":0,"negativeCount":5,
                                        "meanScore":5.5,"lift":0.3,"labelPL":"Brutalność"}]}}
        """.trimIndent()
        assertTrue(repo.mergeBundle(testKey, seal(Avs1Crypto.Kind.HUB_BUNDLE, 47u, bundle)))
        val parsed = repo.views.value.bundle
        assertEquals(47uL, repo.views.value.lastHubSequence)
        assertEquals(ULong.MAX_VALUE, parsed.appliedClientSequences?.get("android-fixture"))
        assertEquals("Profile DNA uwzględnione w analizie – 12\nPreferujesz – Rozbudowany świat\n" +
            "Rzadziej wybierasz – Brutalność", parsed.tastePatternsSummary)
        assertEquals("Rozpoznany starszy opis", decodeHubPayload(
            """{"schemaVersion":1,"hubDeviceID":"test-hub","library":[],"recommendations":[],
                "tastePatternsSummary":"Rozpoznany starszy opis"}""", "test-hub",
        ).payload.tastePatternsSummary)
        assertEquals(AiringEntry("1001", "Seria testowa", 4, 1796600000L,
            "https://cdn.myanimelist.net/cover", 1001L, 2026, listOf("Fantasy"), "Zapowiedź",
            "https://example.test/trailer", "Test Series", "Tesuto"), parsed.airingSchedule.single())
        val recommendation = parsed.recommendations.single()
        assertEquals(98, recommendation.matchPercent)
        assertEquals("Za rozbudowany świat.", recommendation.reason)
        assertEquals(8.74, requireNotNull(recommendation.score), 0.00001)
        assertEquals("Polskie tłumaczenie.", recommendation.summaryPl)
        assertEquals(FeedbackReason.NOT_MY_TASTE, parsed.feedbackSignals.single().reason)

        val pack = """
            {"schemaVersion":1,"publishedAt":1796600000.125,"hubDeviceID":"test-hub","profilesByMALID":{
                "1001":{"season":"fall","musicThemes":[
                    {"kind":"OP","title":"Otwarcie","artists":["Zespół"],"episodeRange":"1–12"},
                    {"kind":"ED","title":"Zakończenie","artists":["Zespół"]}],
                    "openingThemes":["Otwarcie — Zespół (odc. 1–12)"],"endingThemes":[],
                    "director":"Reżyser Testowy","directors":["Reżyser Testowy"],"cast":[],
                    "castCredits":[{"name":"Aktor Testowy","role":"Bohater","language":"JP"}],
                    "studios":["Studio Testowe"],"wikipediaEnSummary":"Wikipedia text.",
                    "englishSynopsis":"English synopsis.","streamingPlatforms":["Platforma"],
                    "platforms":[{"name":"Platforma","url":"https://example.test/watch","regions":["PL"]}],
                    "contentWarnings":["Przemoc"],"crossIds":{"ann":"42","anilist":"99"},
                    "relations":[{"malID":1002,"kind":"sequel","title":"Druga seria","urls":[]}],
                    "relatedSeasons":[{"malId":1002,"title":"Druga seria","relationLabel":"Następny sezon",
                                       "year":2027,"episodes":12}],
                    "anilistTags":[{"name":"Podróż","rank":96}],"countryOfOrigin":"JP",
                    "dna":{"romanceStructure":"single_clear_pair","protagonistProgression":3,"plotDrive":2,
                           "narrativeMaturity":3,"humorTone":"dry_witty","visualModernity":2,"worldBuilding":3,
                           "emotionalWeight":3,"isekaiSlopIndex":0,"pacing":"slow_burn"},
                    "aiSummary":"Krótki opis AI.","conciseSummaryPL":"Krótki opis AI.","themes":["Wędrówka"],
                    "title":"Seria testowa","year":2026,"episodes":12,"status":"Currently Airing",
                    "coverUrl":"https://cdn.myanimelist.net/cover","releaseDate":"2026-10-01",
                    "watchPageURL":"https://example.test/anime"},
                "1002":{"musicThemes":[],"openingThemes":[],"endingThemes":[],"directors":[],"cast":[],
                    "castCredits":[],"studios":[],"streamingPlatforms":[],"platforms":[],"contentWarnings":[],
                    "crossIds":{},"relations":[],"relatedSeasons":[],"anilistTags":[],"themes":[],
                    "title":"Druga seria","status":"Not yet aired","coverUrl":"https://s4.anilist.co/sequel"}
            }}
        """.trimIndent()
        val wire = seal(Avs1Crypto.Kind.KNOWLEDGE_PACK, 47u, pack)
        assertTrue(repo.mergeKnowledgePack(testKey, wire, LocalVaultRepository.BundleCache(
            "https://example.test", "\"avk-47\"", wire.size,
        )))
        val reopened = LocalVaultRepository(state).views.value
        assertEquals(47uL, reopened.knowledgeSequence)
        val entry = reopened.bundle.libraryEntries.single()
        assertEquals("fall", entry.season)
        assertEquals("JP", entry.country)
        assertEquals("2026-10-01", entry.releaseDate)
        assertEquals(listOf(AnimeTag("Podróż", 96)), entry.tags)
        assertEquals(10, requireNotNull(entry.dna).let { it.categories().size + it.scores().size })
        assertEquals("Krótki opis AI.", entry.aiSummary)
        assertEquals(listOf("Wędrówka"), entry.subgenres)
        assertEquals("Studio Testowe", entry.studio)
        assertEquals("Reżyser Testowy", entry.director)
        assertEquals(listOf("Bohater · Aktor Testowy (JP)"), entry.cast)
        assertEquals(listOf("Otwarcie — Zespół (odc. 1–12)"), entry.openingThemes)
        assertEquals(listOf("Zakończenie — Zespół"), entry.endingThemes)
        assertEquals("Wikipedia text.", entry.wikipediaEnSummary)
        assertEquals("English synopsis.", entry.englishSynopsis)
        assertEquals(listOf("Platforma"), entry.streamingPlatforms)
        assertEquals(mapOf("Platforma" to "https://example.test/watch"), entry.streamingPlatformUrls)
        assertEquals(listOf("Przemoc"), entry.contentWarnings)
        assertEquals(mapOf("ann" to "42", "anilist" to "99"), entry.crossIds)
        assertEquals("https://example.test/anime", entry.watchPageURL)
        assertEquals(RelatedSeason("Druga seria", "Następny sezon", 2027, 12, LibraryStatus.UPCOMING,
            "https://s4.anilist.co/sequel", 1002), entry.relatedSeasons.single())
        assertEquals(0, reopened.pendingDeltaCount)
    }

    @Test
    fun syncDownloadsKnowledgePackAndReusesDurableEtagOn304And404() {
        val base = fixtureBundle.copy(libraryEntries = listOf(
            fixtureBundle.libraryEntries.first().copy(malId = 29, notes = "Moja notatka"),
            fixtureBundle.libraryEntries.last().copy(malId = 30, year = 2027, totalEpisodes = 12),
        ))
        val bundleWire = sealedBundle(1u, base)
        val packWire = seal(Avs1Crypto.Kind.KNOWLEDGE_PACK, 1u, """
            {"schemaVersion":1,"hubDeviceID":"test-hub","profilesByMALID":{
                "29":{"rankedTags":[{"name":"Podróż","rank":95}],"dna":{"worldBuilding":3,"pacing":"slow_burn"},
                      "conciseSummaryPL":"AVK exclusive summary","countryOfOrigin":"JP","season":"fall",
                      "musicThemes":[{"kind":"OP","title":"Yūsha","artists":["YOASOBI"],"episodeRange":"1–12"}],
                      "directors":["Reżyser"],"cast":[{"name":"Aktor","role":"Rola","language":"JP"},"Aktorka"],
                      "wikipediaEnSummary":"Wikipedia","englishSynopsis":"Synopsis",
                      "streamingPlatforms":["A",{"name":"Platforma","url":"https://example.test/stream"}],
                      "contentWarnings":["Warning"],"crossIDs":{"ann":["42","99"]},
                      "watchPageURL":"https://ogladajanime.pl/anime/fixture",
                      "relations":[{"malID":30,"title":"Drugi sezon","kind":"sequel","image":"https://cdn.myanimelist.net/cover"},
                                   {"malId":31,"title":"Poprzedni","relationLabel":"Poprzedni sezon","coverUrl":"https://example.test/old",
                                    "year":2024,"episodes":8,"status":"completed"}]},
                "30":{"anilistTags":[{"name":"Podróż","rank":91}],"aiSummary":"Krótki opis","country":"KR",
                      "openingThemes":["OP flat"],"endingThemes":["ED flat"],"director":"Director flat"}}
            }
        """.trimIndent())
        val conditional = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/health") { exchange ->
            exchange.use {
                val body = """{"status":"ok","role":"hub","latestSequence":1}""".encodeToByteArray()
                it.sendResponseHeaders(200, body.size.toLong())
                it.responseBody.write(body)
            }
        }
        server.createContext("/v1/bundle") { exchange ->
            exchange.use {
                it.sendResponseHeaders(200, bundleWire.size.toLong())
                it.responseBody.write(bundleWire)
            }
        }
        server.createContext("/v1/avk") { exchange ->
            exchange.use {
                conditional += it.requestHeaders.getFirst("If-None-Match").orEmpty()
                it.responseHeaders.set("ETag", "\"pack-1\"")
                when (conditional.size) {
                    1 -> {
                        it.sendResponseHeaders(200, packWire.size.toLong())
                        it.responseBody.write(packWire)
                    }
                    2 -> it.sendResponseHeaders(304, -1)
                    else -> it.sendResponseHeaders(404, -1)
                }
            }
        }
        server.start()
        try {
            val hub = HubConnection.fromInput("https://127.0.0.1:${server.address.port}", "test", TEST_KEY_HEX)
            val stateFile = folder.root.resolve("vault-state.json")
            val repo = LocalVaultRepository(stateFile)
            val afterSync = testHubSyncClient(repo).sync(hub)
            assertEquals(packWire.size.toLong(), afterSync.knowledgeTransfer?.downloadedBytes)
            val (enriched, flat) = repo.views.value.bundle.libraryEntries
            assertEquals("Moja notatka", enriched.notes)
            assertEquals(listOf(AnimeTag("Podróż", 95)), enriched.tags)
            assertEquals(3, enriched.dna?.worldBuilding)
            assertEquals("AVK exclusive summary", enriched.aiSummary)
            assertEquals("JP", enriched.country)
            assertEquals("fall", enriched.season)
            assertEquals(listOf("Yūsha — YOASOBI (odc. 1–12)"), enriched.openingThemes)
            assertEquals("Reżyser", enriched.director)
            assertEquals(listOf("Rola · Aktor (JP)", "Aktorka"), enriched.cast)
            assertEquals("Wikipedia", enriched.wikipediaEnSummary)
            assertEquals("Synopsis", enriched.englishSynopsis)
            assertEquals(listOf("A", "Platforma"), enriched.streamingPlatforms)
            assertEquals("https://example.test/stream", enriched.streamingPlatformUrls["Platforma"])
            assertEquals("https://ogladajanime.pl/anime/fixture", enriched.watchPageURL)
            assertEquals(listOf("Warning"), enriched.contentWarnings)
            assertEquals(mapOf("ann" to "42"), enriched.crossIds)
            assertEquals("Następny sezon", enriched.relatedSeasons.first().relationLabel)
            assertEquals(12, enriched.relatedSeasons.first().episodes)
            assertEquals(2027, enriched.relatedSeasons.first().year)
            assertEquals(LibraryStatus.COMPLETED, enriched.relatedSeasons.last().status)
            assertEquals(listOf("OP flat"), flat.openingThemes)
            assertEquals(listOf("ED flat"), flat.endingThemes)
            assertEquals("Director flat", flat.director)
            assertFalse(stateFile.readText().contains("AVK exclusive summary"))
            assertTrue(folder.root.resolve("knowledge-pack.json").readText().contains("AVK exclusive summary"))

            val reopened = LocalVaultRepository(stateFile)
            val client = testHubSyncClient(reopened)
            assertEquals(enriched, reopened.views.value.bundle.libraryEntries.first())
            assertEquals(LocalVaultRepository.BundleTransfer(304, 0, packWire.size.toLong()), client.pullKnowledgePack(hub))
            assertEquals(LocalVaultRepository.BundleTransfer(404, 0), client.pullKnowledgePack(hub))
            assertEquals(listOf("", "\"pack-1\"", "\"pack-1\""), conditional)
            assertEquals(enriched, reopened.views.value.bundle.libraryEntries.first())

            val alternate = seal(Avs1Crypto.Kind.KNOWLEDGE_PACK, 2u,
                """{"profilesByMalId":{"29":{"aiSummary":"Alternate case"}}}""")
            assertTrue(reopened.mergeKnowledgePack(testKey, alternate, LocalVaultRepository.BundleCache(hub.baseUrl, null, alternate.size)))
            assertEquals("Alternate case", reopened.views.value.bundle.libraryEntries.first().aiSummary)
            assertThrows(Avs1Crypto.Rollback::class.java) {
                reopened.mergeKnowledgePack(testKey, packWire, LocalVaultRepository.BundleCache(hub.baseUrl, null, packWire.size))
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun editTimestampsAndBaseSequenceSurviveLaterBundleUploadAndRestartWithoutClockRatchet() {
        val clock = MutableClock(1_000)
        val state = folder.root.resolve("vault")
        val id = "13B2D953-733A-4C92-9D91-714B08AD78BE"
        fun macBundle(sequence: ULong) = seal(Avs1Crypto.Kind.HUB_BUNDLE, sequence, """
            {"schemaVersion":1,"hubDeviceID":"test-hub","library":[
              {"uuid":"$id","malID":29,"title":"Anime","status":"Watching","score":8,
               "watchedEpisodes":5,"lastModified":99999,"comments":"Old"}
            ],"recommendations":[]}
        """.trimIndent())
        val repo = LocalVaultRepository(state, clock)
        assertTrue(repo.mergeBundle(testKey, macBundle(1u)))
        val stamp = repo.editStamp()
        clock.second = 1_001
        assertTrue(repo.editDetails(repo.views.value.bundle.libraryEntries.single(), score = 0, stamp = stamp))
        assertTrue(repo.mergeBundle(testKey, macBundle(2u)))
        val anime = repo.views.value.bundle.libraryEntries.single()
        assertTrue(repo.editDetails(anime, comments = "", episodeChange = -1))
        clock.second = 5_000
        val reopened = LocalVaultRepository(state, clock)
        val delta = checkNotNull(reopened.prepareDelta(testKey))
        val opened = Avs1Crypto.open(testKey, delta.envelope(), Avs1Crypto.Kind.CLIENT_DELTA)
        val wire = vaultJson.parseToJsonElement(opened.payload.decodeToString()).jsonObject
        val patches = wire.getValue("fieldPatches").jsonArray.map { it.jsonObject }
        assertEquals(listOf("1000", "1001"), patches.map { it.getValue("editedAt").jsonPrimitive.content })
        assertEquals(listOf("1", "2"), patches.map { it.getValue("baseHubSequence").jsonPrimitive.content })
        assertEquals("0", patches[0].getValue("score").jsonPrimitive.content)
        assertFalse("comments" in patches[0])
        assertFalse("score" in patches[1])
        assertEquals("", patches[1].getValue("comments").jsonPrimitive.content)
        assertEquals("4", patches[1].getValue("watchedEpisodes").jsonPrimitive.content)
        assertEquals("true", patches[1].getValue("allowEpisodeDecrease").jsonPrimitive.content)
        assertEquals("1001", wire.getValue("libraryMutations").jsonArray.single().jsonObject
            .getValue("lastModified").jsonPrimitive.content)
        assertFalse(state.readText().contains("\"macRecords\""))
        assertFalse(state.readText().contains("macDeltaTime"))
        assertNull(reopened.views.value.bundle.libraryEntries.single().score)
    }

    @Test
    fun appliedClientSequencesRetireConflictingAwaitingOverlayAndCommittedInflight() {
        val file = folder.root.resolve("vault")
        val seed = fixtureBundle.copy(appliedClientSequences = emptyMap())
        val repo = LocalVaultRepository(file)
        assertTrue(repo.mergeBundle(testKey, sealedBundle(1u, seed)))
        assertTrue(repo.setScore("fixture-a", 9))
        val flight = checkNotNull(repo.prepareDelta(testKey))
        val device = Avs1Crypto.inspect(flight.envelope()).deviceId
        repo.acknowledge(flight.sequence)

        val reopened = LocalVaultRepository(file)
        val conflict = seed.copy(libraryEntries = seed.libraryEntries.map { it.copy(score = 4) })
        assertTrue(reopened.mergeBundle(testKey, sealedBundle(2u, conflict)))
        assertEquals(9, reopened.views.value.bundle.libraryEntries.first().score)
        assertTrue(reopened.incrementEpisode("fixture-a"))
        val next = checkNotNull(reopened.prepareDelta(testKey))
        val receipt = conflict.copy(appliedClientSequences = mapOf(device to flight.sequence))
        assertTrue(reopened.mergeBundle(testKey, sealedBundle(3u, receipt)))
        assertEquals(4, reopened.views.value.bundle.libraryEntries.first().score)
        assertEquals(2, reopened.views.value.bundle.libraryEntries.first().episodesWatched)

        val allApplied = receipt.copy(appliedClientSequences = mapOf(device to next.sequence))
        assertTrue(reopened.mergeBundle(testKey, sealedBundle(4u, allApplied)))
        assertEquals(1, reopened.views.value.bundle.libraryEntries.first().episodesWatched)
        assertEquals(0, reopened.views.value.pendingDeltaCount)
        assertNull(reopened.prepareDelta(testKey))
    }

    @Test
    fun legacyValueObservationKeepsSeparateSequencesForLaterReceipts() {
        val repo = LocalVaultRepository(folder.root.resolve("vault"))
        assertTrue(repo.mergeBundle(testKey, sealedBundle(1u)))
        assertTrue(repo.setScore("fixture-a", 9))
        val first = checkNotNull(repo.prepareDelta(testKey))
        repo.acknowledge(first.sequence)
        assertTrue(repo.editDetails(repo.views.value.bundle.libraryEntries.first(), comments = "Second edit"))
        val second = checkNotNull(repo.prepareDelta(testKey))
        repo.acknowledge(second.sequence)

        assertTrue(repo.mergeBundle(testKey, sealedBundle(2u)))
        val device = Avs1Crypto.inspect(first.envelope()).deviceId
        val rolledOut = fixtureBundle.copy(appliedClientSequences = mapOf(device to first.sequence))
        assertTrue(repo.mergeBundle(testKey, sealedBundle(3u, rolledOut)))
        val entry = repo.views.value.bundle.libraryEntries.first()
        assertNull(entry.score)
        assertEquals("Second edit", entry.notes)
    }

    @Test
    fun changingOpinionAndUndoPreserveSyncedFeedbackFields() {
        val recommendation = fixtureBundle.recommendations.first()
        val previous = FeedbackSignal(
            recommendation.malId, recommendation.title, FeedbackSentiment.DISLIKE, FeedbackReason.UNAVAILABLE,
            note = "Existing note", viewingExperience = "completed", recommendationReason = "Existing reason", suppressed = true,
        )
        val repo = LocalVaultRepository(folder.root.resolve("vault"), MutableClock(1_000))
        assertTrue(repo.mergeBundle(testKey, sealedBundle(1u, fixtureBundle.copy(feedbackSignals = listOf(previous)))))
        assertTrue(repo.recordOpinion(recommendation, FeedbackSentiment.LIKE))
        val opinion = repo.views.value.bundle.feedbackSignals.single()
        assertEquals(previous.copy(sentiment = FeedbackSentiment.LIKE, reason = null, updatedAt = 1_000), opinion)
        assertTrue(repo.recordOpinion(recommendation, null))
        assertFalse(repo.recordOpinion(recommendation, null))
        val delta = openDelta(checkNotNull(repo.prepareDelta(testKey)).envelope())
        assertEquals(opinion.copy(sentiment = null, deleted = true), delta.feedbackSignals.single())
    }

    @Test
    fun hubAcceptsOnlyHttpsOrigins() {
        val rejected = listOf(
            "http://127.0.0.1", "http://localhost", "http://[::1]", "http://192.0.2.1",
            "http://198.51.100.1", "http://203.0.113.1", "http://example.test",
            "https://${testAuthority("fixture", "vault.example")}", "https://example.test/prefix", "https://example.test/?q=test",
            "https://example.test/#fragment", "https://example.test:0",
        )
        rejected.forEach { address ->
            assertThrows(IllegalArgumentException::class.java) {
                HubConnection.fromInput(address, "test", TEST_KEY_HEX)
            }
        }
        assertEquals(
            "https://example.test",
            HubConnection.fromInput("https://example.test/", "test", TEST_KEY_HEX).baseUrl,
        )
    }

    @Test
    fun watchButtonStaysAboveLibraryControls() {
        val detailPath = "app/src/main/java/pl/jankonkol/animevault/ui/AnimeDetailSheet.kt"
        val source = generateSequence(File(".").absoluteFile) { it.parentFile }
            .map { it.resolve(detailPath) }.first(File::isFile).readText()
        val watch = source.indexOf("item(key = \"watch-action\")")
        val library = source.indexOf("item(key = \"your-library\")")
        assertTrue(watch >= 0 && watch < library)
        assertTrue(source.substring(watch, library).contains("OgladajAnimeButton("))
        assertTrue(source.substring(library).contains("Twoja biblioteka"))
    }

    private fun seal(kind: Avs1Crypto.Kind, sequence: ULong, json: String) = Avs1Crypto.seal(
        testKey, Avs1Crypto.Header(kind, sequence, 1_700_000_000u, "test-hub"), json.encodeToByteArray(),
    )

    private class MutableClock(var second: Long) : Clock() {
        override fun instant(): Instant = Instant.ofEpochSecond(second)
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(instant(), zone)
    }
}
