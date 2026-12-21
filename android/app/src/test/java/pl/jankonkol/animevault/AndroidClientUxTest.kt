package pl.jankonkol.animevault

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.crypto.Avs1Crypto
import pl.jankonkol.animevault.data.*
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class AndroidClientUxTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun mixedCatalogBatchPreservesMissingMalIdInMacDelta() {
        val repo = LocalVaultRepository(folder.root.resolve("mixed.json"))
        val mac = """{"schemaVersion":1,"hubDeviceID":"test-hub","library":[],"recommendations":[]}"""
        assertTrue(repo.mergeBundle(testKey, seal(Avs1Crypto.Kind.HUB_BUNDLE, 1u, mac)))
        assertEquals(2, repo.addCatalogEntries(listOf(LibraryEntry("a", "Independent"), LibraryEntry("b", "Series", 42L))))
        val payload = Avs1Crypto.open(testKey, repo.prepareDelta(testKey)!!.envelope(), Avs1Crypto.Kind.CLIENT_DELTA)
        val rows = vaultJson.parseToJsonElement(payload.payload.decodeToString()).jsonObject
            .getValue("libraryMutations").jsonArray.map { it.jsonObject }
        assertEquals(2, rows.size)
        assertFalse("malID" in rows.single { it.getValue("title").jsonPrimitive.content == "Independent" })
        assertEquals("42", rows.single { "malID" in it }.getValue("malID").jsonPrimitive.content)
    }

    @Test
    fun catalogBatchSurvivesReopenAndRespectsDeltaLimit() {
        val file = folder.root.resolve("batch.json")
        val repo = LocalVaultRepository(file)
        val items = (1L..103L).map { LibraryEntry("catalog-$it", "Anime $it", malId = it) }
        assertTrue(repo.addCatalogEntry(items.first()))
        assertEquals(102, repo.addCatalogEntries(items + items.last().copy(id = "alias")))
        val reopened = LocalVaultRepository(file)
        assertEquals(items.map { it.malId }.toSet(), reopened.views.value.bundle.libraryEntries.map { it.malId }.toSet())
        assertEquals(0, reopened.addCatalogEntries(items))
        assertEquals(100, requireNotNull(reopened.prepareDelta(testKey)).editCount)
    }

    @Test
    fun foregroundAndExplicitPullsJoinEvenWhenForegroundObserverIsCancelled() = runBlocking {
        var time = 10L
        val gate = CoalescedPull<Int>(this) { time }
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var pulls = 0

        val foreground = async(start = CoroutineStart.UNDISPATCHED) {
            gate.run(minIntervalMs = 2_000) {
                pulls++
                started.complete(Unit)
                finish.await()
                304
            }
        }
        started.await()
        val explicit = async(start = CoroutineStart.UNDISPATCHED) { gate.run { ++pulls } }
        foreground.cancelAndJoin()
        finish.complete(Unit)

        assertEquals(304, explicit.await())
        assertNull(gate.run(minIntervalMs = 2_000) { ++pulls })
        assertEquals(2, gate.run { ++pulls })
        time += 2_000
        assertEquals(3, gate.run(minIntervalMs = 2_000) { ++pulls })
    }

    @Test
    fun recommendationsKeepWireOrderAndAdvanceOverA304WithoutWrapping() {
        val repo = LocalVaultRepository(folder.root.resolve("vault.json"))
        val wire = sealedBundle(1u, HubBundlePayload(recommendations = recommendations(60)))
        assertTrue(repo.mergeBundle(testKey, wire))
        val first = RecommendationPages(repo.views.value.bundle)
        assertEquals(0, first.visiblePage(0))
        assertEquals((1L..20).toList(), first.items(0).map(Recommendation::malId))

        // A 304 changes the receipt only, just as the Hub client records it.
        repo.recordTransfer(LocalVaultRepository.BundleTransfer(status = 304, downloadedBytes = 0))
        val cached = RecommendationPages(repo.views.value.bundle)
        assertEquals(0, cached.pageAfterRefresh(null))
        assertEquals(1, cached.pageAfterRefresh(0))
        assertEquals((21L..40).toList(), cached.items(1).map(Recommendation::malId))
        assertEquals(2, cached.pageAfterRefresh(1))
        assertEquals((41L..60).toList(), cached.items(2).map(Recommendation::malId))
        assertNull(cached.pageAfterRefresh(2))

        val nowOwned = cached.items(1).map { it.asLibraryEntry("owned-${it.id}") }
        val withoutSecondPage = RecommendationPages(repo.views.value.bundle.copy(libraryEntries = nowOwned))
        assertEquals(2, withoutSecondPage.pageAfterRefresh(0))
        assertEquals((41L..60).toList(), withoutSecondPage.items(2).map(Recommendation::malId))
    }

    @Test
    fun oldCacheRestoresPagesFromTheExactAcceptedEnvelopeAndKeepsLocalEdits() {
        val file = folder.root.resolve("vault.json")
        val cache = LocalVaultRepository.BundleCache("https://hub.example.test", "\"fixture\"", 1234)
        val wire = sealedBundle(1u, fixtureBundle.copy(recommendations = recommendations(60)))
        val repo = LocalVaultRepository(file)
        assertTrue(repo.mergeBundle(testKey, wire, cache))
        assertTrue(repo.incrementEpisode("fixture-a"))
        val before = vaultJson.parseToJsonElement(file.readText()).jsonObject
        val bundle = before.getValue("bundle").jsonObject
        val truncated = JsonObject(bundle + ("recommendations" to JsonArray(bundle.getValue("recommendations").jsonArray.take(20))))
        file.writeText(JsonObject((before - "hasRecommendationPages") + ("bundle" to truncated)).toString())

        val upgraded = LocalVaultRepository(file)
        assertNull(upgraded.bundleCache(cache.url))
        assertEquals(20, upgraded.views.value.bundle.recommendations.size)
        val differentSameSequence = sealedBundle(1u, fixtureBundle.copy(recommendations = recommendations(59)))
        assertThrows(Avs1Crypto.Rollback::class.java) { upgraded.mergeBundle(testKey, differentSameSequence, cache) }
        assertTrue(upgraded.mergeBundle(testKey, wire, cache))
        assertFalse(upgraded.mergeBundle(testKey, wire, cache))
        assertEquals(cache, upgraded.bundleCache(cache.url))
        val reopened = LocalVaultRepository(file)
        assertEquals(60, reopened.views.value.bundle.recommendations.size)
        assertEquals(1, reopened.views.value.pendingDeltaCount)
        assertEquals(2, reopened.views.value.bundle.libraryEntries.first().episodesWatched)
        assertEquals(1uL, reopened.views.value.lastHubSequence)
    }

    @Test
    fun catalogUsesFixedHttpsAndQueuesAnIdempotentMacAddition() {
        val uri = catalogSearchUri("  Żółć & limit=99  ")
        assertEquals("api.jikan.moe", uri.host)
        assertEquals("https", uri.scheme)
        assertEquals("q=%C5%BB%C3%B3%C5%82%C4%87+%26+limit%3D99&limit=12&sfw=true", uri.rawQuery)

        val entries = decodeCatalogSearch("""
            {"data":[{"mal_id":123,"title":"Fixture Romaji","title_english":"Fixture English","year":2099,
              "episodes":12,"season":"winter","status":"Not yet aired","aired":{"from":"2099-01-02T00:00:00+00:00"},
              "synopsis":"Fixture English synopsis.","studios":[{"name":"Fixture Studio"}],
              "genres":[{"name":"Drama"}],
              "images":{"webp":{"large_image_url":"https://${testAuthority("cdn.myanimelist.net", "unsafe.example")}/p.webp"},
                        "jpg":{"image_url":"https://cdn.myanimelist.net/images/anime/test.jpg"}},
              "trailer":{"youtube_id":"abcdefghijk","url":"https://unsafe.example/trailer"}},
              {"mal_id":123,"title":"Duplicate"},{"mal_id":-2,"title":"Invalid"},
              {"mal_id":124,"title":"Unsafe media","images":{"jpg":{"image_url":"http://cdn.myanimelist.net/test.jpg"}},
               "trailer":{"youtube_id":"bad?url=test","url":"https://unsafe.example/trailer"}}]}
        """.trimIndent())
        assertEquals(listOf(123L, 124L), entries.map(LibraryEntry::malId))
        assertNull(entries[1].coverUrl)
        assertNull(entries[1].trailerUrl)
        assertThrows(IOException::class.java) { decodeCatalogSearch("""{"unexpected":[]}""") }

        val file = folder.root.resolve("vault.json")
        val clock = Clock.fixed(Instant.parse("2026-12-11T00:00:00Z"), ZoneOffset.UTC)
        val repo = LocalVaultRepository(file, clock)
        val mac = """{"schemaVersion":1,"hubDeviceID":"test-hub","library":[],"recommendations":[]}"""
        assertTrue(repo.mergeBundle(testKey, seal(Avs1Crypto.Kind.HUB_BUNDLE, 1u, mac)))
        val result = entries.first()
        assertTrue(repo.addCatalogEntry(result))
        assertFalse(repo.addCatalogEntry(result.copy(id = "other-id", title = "Other title")))
        val persisted = LocalVaultRepository(file, clock)
        val local = persisted.views.value.bundle.libraryEntries.single()
        UUID.fromString(local.id)
        assertEquals(LibraryStatus.UPCOMING, local.status)
        assertEquals("Fixture English synopsis.", local.englishSynopsis)
        assertNull(local.synopsisPl)
        val reserved = requireNotNull(persisted.prepareDelta(testKey))
        val published = Avs1Crypto.open(testKey, reserved.envelope(), Avs1Crypto.Kind.CLIENT_DELTA)
        val addition = vaultJson.parseToJsonElement(published.payload.decodeToString()).jsonObject
            .getValue("libraryMutations").jsonArray.single().jsonObject
        assertEquals(local.id, addition.getValue("uuid").jsonPrimitive.content)
        assertEquals("123", addition.getValue("malID").jsonPrimitive.content)
        assertEquals("Plan to Watch", addition.getValue("status").jsonPrimitive.content)
        assertEquals("https://cdn.myanimelist.net/images/anime/test.jpg", addition.getValue("coverImageURL").jsonPrimitive.content)
        assertEquals("https://www.youtube.com/watch?v=abcdefghijk", addition.getValue("trailerURL").jsonPrimitive.contentOrNull)
    }

    @Test
    fun cachedRowsOpenBeforeKnowledgeAndPostersRecoverFromSyncedMetadata() {
        val file = folder.root.resolve("vault.json")
        val repo = LocalVaultRepository(file)
        val mac = """
            {"schemaVersion":1,"hubDeviceID":"test-hub","library":[
                {"uuid":"98765432-1111-2222-3333-444444444444","title":"Alias","malID":29,
                 "coverImageURL":"http://untrusted.example/poster","image":" //cdn.myanimelist.net/poster.jpg "},
                {"uuid":"01234567-1111-2222-3333-444444444444","title":"Missing","malID":30},
                {"uuid":"11234567-1111-2222-3333-444444444444","title":"From cache","malID":31}],
             "recommendations":[{"malID":30,"title":"Missing","matchPercentage":95,"image":"https://s4.anilist.co/30.jpg"}]}
        """.trimIndent()
        assertTrue(repo.mergeBundle(testKey, seal(Avs1Crypto.Kind.HUB_BUNDLE, 1u, mac)))
        val knowledge = """{"hubDeviceID":"test-hub","profilesByMALID":{"31":{"image":"https://s4.anilist.co/31.jpg"}}}"""
        assertTrue(repo.mergeKnowledgePack(
            testKey, seal(Avs1Crypto.Kind.KNOWLEDGE_PACK, 1u, knowledge),
            LocalVaultRepository.BundleCache("https://hub.example.test", null, 123),
        ))

        val deferred = LocalVaultRepository(file, deferKnowledge = true)
        val first = deferred.views.value
        assertEquals(listOf("https://cdn.myanimelist.net/poster.jpg", "https://s4.anilist.co/30.jpg", null),
            first.bundle.libraryEntries.map(LibraryEntry::coverUrl))
        assertNull(first.knowledgeSequence)
        deferred.loadCachedKnowledge()
        assertEquals("https://s4.anilist.co/31.jpg", deferred.views.value.bundle.libraryEntries.last().coverUrl)
        assertEquals(1uL, deferred.views.value.knowledgeSequence)
        assertNull(posterUrl("https://${testAuthority("cdn.myanimelist.net", "unsafe.example")}/poster"))
        assertNull(posterUrl("http://unsafe.example/poster"))
    }

    @Test
    fun signedMacBundleKeepsTwoOptionalReservePages() {
        fun rows(range: IntRange) = range.joinToString { id ->
            """{"malID":$id,"title":"Fixture $id","matchPercentage":82.0}"""
        }
        val payload = """{"schemaVersion":1,"hubDeviceID":"test-hub","library":[],
            "recommendations":[${rows(1..20)}],"reserveRecommendations":[${rows(21..60)}]}"""
        val repo = LocalVaultRepository(folder.root.resolve("reserve"))
        assertTrue(repo.mergeBundle(testKey, seal(Avs1Crypto.Kind.HUB_BUNDLE, 1u, payload)))
        val pages = RecommendationPages(repo.views.value.bundle)
        assertEquals((1L..60L).toList(), (0..2).flatMap { page -> pages.items(page).map { it.malId } })
    }

    private fun recommendations(count: Int) = (1..count).map {
        Recommendation(id = "rec-$it", title = "Fixture $it", matchPercent = 90, malId = it.toLong())
    }

    private fun seal(kind: Avs1Crypto.Kind, sequence: ULong, json: String): ByteArray =
        Avs1Crypto.seal(testKey, Avs1Crypto.Header(kind, sequence, 1_700_000_000u, "test-hub"), json.encodeToByteArray())
}
