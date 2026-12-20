package pl.jankonkol.animevault

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.crypto.Avs1Crypto
import pl.jankonkol.animevault.data.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.DeflaterOutputStream

class RepositoryParityTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun caseInsensitiveSearchAlternateTitlesAndStatusFiltersUseOfflineState() {
        val repo = fixtureRepo()
        assertEquals(listOf("fixture-a"), repo.search("  FiXtUrE   dawn ").map(LibraryEntry::id))
        assertEquals(listOf("fixture-b"), repo.search("orbit", LibraryStatus.INTERESTED).map(LibraryEntry::id))
        assertTrue(repo.search("orbit", LibraryStatus.COMPLETED).isEmpty())
        assertTrue(repo.search("not present").isEmpty())
        assertFalse(repo.setStatus("fixture-b", LibraryStatus.INTERESTED))
        assertEquals(listOf("fixture-b"), repo.search("", LibraryStatus.INTERESTED).map(LibraryEntry::id))
    }

    @Test
    fun episodeAndScorePersistAndRespectBounds() {
        val file = folder.root.resolve("vault")
        val repo = fixtureRepo(file)
        assertTrue(repo.incrementEpisode("fixture-a"))
        assertTrue(repo.incrementEpisode("fixture-a"))
        assertFalse(repo.incrementEpisode("fixture-a"))
        assertFalse(repo.incrementEpisode("missing"))
        assertTrue(repo.setScore("fixture-a", 7))
        assertFalse(repo.setScore("fixture-a", 7))
        assertThrows(IllegalArgumentException::class.java) { repo.setScore("fixture-a", 11) }

        val reloaded = LocalVaultRepository(file)
        val entry = reloaded.search("dawn").single()
        assertEquals(3, entry.episodesWatched)
        assertEquals(7, entry.score)
        assertEquals(1, reloaded.views.value.pendingDeltaCount)
        val delta = openDelta(reloaded.prepareDelta(testKey)!!.envelope())
        assertEquals(
            listOf(LibraryMutation("fixture-a", score = 7, status = LibraryStatus.COMPLETED, episodesWatched = 3)),
            delta.libraryMutations,
        )
    }

    @Test
    fun opinionUsesRustFeedbackSignalsNamesAndSentiments() {
        val repo = fixtureRepo()
        val first = fixtureBundle.recommendations[0]
        val second = fixtureBundle.recommendations[1]
        assertTrue(repo.recordOpinion(first, FeedbackSentiment.LIKE))
        assertFalse(repo.recordOpinion(first, FeedbackSentiment.LIKE))
        assertTrue(repo.recordOpinion(second, FeedbackSentiment.DISLIKE, FeedbackReason.VISUAL_STYLE))
        val delta = openDelta(repo.prepareDelta(testKey)!!.envelope())
        val wire = vaultJson.parseToJsonElement(vaultJson.encodeToString(delta)).jsonObject
        val feedback = wire.getValue("feedbackSignals").jsonArray.map { it.jsonObject }
        assertEquals(setOf("malId", "title", "sentiment", "reason", "updatedAt"), feedback.first().keys)
        assertEquals("like", feedback.first().getValue("sentiment").jsonPrimitive.content)
        assertEquals("dislike", feedback.last().getValue("sentiment").jsonPrimitive.content)
        assertEquals("visualStyle", feedback.last().getValue("reason").jsonPrimitive.content)

        val expected = listOf(
            "notMyTaste", "haremOrTriangle", "genericIsekai", "childishHumor", "sexualizedHumor", "visualStyle",
            "audioLanguage", "alreadySeen", "wrongSeason", "unwantedFormat", "unavailable", "notNow", "other",
        )
        assertEquals(expected, FeedbackReason.entries.map { reason ->
            vaultJson.parseToJsonElement(vaultJson.encodeToString(reason)).jsonPrimitive.content
        })
    }

    @Test
    fun preparingDeltaFreezesPrefixAndRetriesIdenticalBytes() {
        val file = folder.root.resolve("vault")
        val firstRepo = fixtureRepo(file)
        firstRepo.incrementEpisode("fixture-a")
        val first = firstRepo.prepareDelta(testKey)!!
        firstRepo.incrementEpisode("fixture-a")
        val reopened = LocalVaultRepository(file)
        assertArrayEquals(first.envelope(), reopened.prepareDelta(testKey)!!.envelope())
        reopened.acknowledge(first.sequence)
        assertEquals(1, reopened.views.value.pendingDeltaCount)
        val next = reopened.prepareDelta(testKey)!!
        assertEquals(first.sequence + 1u, next.sequence)
        assertEquals(3, openDelta(next.envelope()).libraryMutations.single().episodesWatched)
    }

    @Test
    fun splitsOversizedBatchAndKeepsBothEditsInOrder() {
        val repo = fixtureRepo()
        assertTrue(repo.addUpcoming(largeRecommendation("first", 6, 12)))
        assertTrue(repo.addUpcoming(largeRecommendation("second", 6, 34)))

        val first = checkNotNull(repo.prepareDelta(testKey))
        assertEquals(1, first.editCount)
        assertTrue(first.envelope().size <= HUB_DELTA_UPLOAD_LIMIT)
        assertEquals("first", openDelta(first.envelope()).libraryAdditions.single().title)
        repo.acknowledge(first.sequence)

        val second = checkNotNull(repo.prepareDelta(testKey))
        assertEquals(first.sequence + 1u, second.sequence)
        assertTrue(second.envelope().size <= HUB_DELTA_UPLOAD_LIMIT)
        assertEquals("second", openDelta(second.envelope()).libraryAdditions.single().title)
        repo.acknowledge(second.sequence)
        assertNull(repo.prepareDelta(testKey))
        assertEquals(0, repo.views.value.quarantinedDeltaCount)
    }

    @Test
    fun oversizedSingleEditIsQuarantinedAndFollowingEditSurvivesRestart() {
        val file = folder.root.resolve("vault")
        val repo = fixtureRepo(file)
        assertTrue(repo.addUpcoming(largeRecommendation("oversized", 12, 56)))
        assertTrue(repo.incrementEpisode("fixture-a"))

        val flight = checkNotNull(repo.prepareDelta(testKey))
        assertEquals(1uL, flight.sequence)
        assertEquals(1, repo.views.value.quarantinedDeltaCount)
        assertEquals(1, repo.views.value.pendingDeltaCount)
        assertTrue(repo.search("oversized").isEmpty())

        val reopened = LocalVaultRepository(file)
        assertEquals(1, reopened.views.value.quarantinedDeltaCount)
        assertArrayEquals(flight.envelope(), reopened.prepareDelta(testKey)?.envelope())
        assertEquals(LibraryMutation("fixture-a", episodesWatched = 2),
            openDelta(flight.envelope()).libraryMutations.single())
        reopened.acknowledge(flight.sequence)

        val drained = LocalVaultRepository(file)
        assertEquals(0, drained.views.value.pendingDeltaCount)
        assertEquals(1, drained.views.value.quarantinedDeltaCount)
        assertNull(drained.prepareDelta(testKey))
        assertEquals(2, drained.search("dawn").single().episodesWatched)
    }

    @Test
    fun recoversLegacyOversizedReservationAndQuarantinesLastEdit() {
        val file = folder.root.resolve("legacy-vault")
        val large = largeRecommendation("oversized", 12, 78).asLibraryEntry("oversized")
        val pending = ClientDeltaPayload(libraryAdditions = listOf(large))
        val encoded = vaultJson.encodeToString(pending)
        val envelope = Avs1Crypto.seal(
            testKey, Avs1Crypto.Header(Avs1Crypto.Kind.CLIENT_DELTA, 1u, 1u, "old-phone"),
            encoded.encodeToByteArray(),
        )
        assertTrue(envelope.size > HUB_DELTA_UPLOAD_LIMIT)
        val base64 = java.util.Base64.getEncoder().encodeToString(envelope)
        file.writeText("""
            {"deviceId":"old-phone","nextSequence":2,"pending":[$encoded],
            "inFlight":{"sequence":1,"editCount":1,"base64":"$base64"}}
        """.trimIndent())

        assertNull(LocalVaultRepository(file).prepareDelta(testKey))
        val reopened = LocalVaultRepository(file)
        assertEquals(0, reopened.views.value.pendingDeltaCount)
        assertEquals(1, reopened.views.value.quarantinedDeltaCount)
        assertTrue(reopened.addUpcoming(fixtureBundle.recommendations.first()))
        assertEquals(2uL, reopened.prepareDelta(testKey)?.sequence)
    }

    private fun largeRecommendation(title: String, mebibytes: Int, seed: Int): Recommendation {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val random = kotlin.random.Random(seed)
        val summary = CharArray(mebibytes * 1024 * 1024) { alphabet[random.nextInt(alphabet.length)] }
        return Recommendation(title, title, 91, summary.concatToString())
    }

    @Test
    fun invalidBundleCannotAdvanceTheDurableAntiRollbackLedger() {
        val file = folder.root.resolve("vault")
        val repo = fixtureRepo(file)
        val invalid = Avs1Crypto.seal(
            testKey, Avs1Crypto.Header(Avs1Crypto.Kind.HUB_BUNDLE, 3u, 1u, "test-hub"),
            "{\"unknown\":42}".encodeToByteArray(),
        )
        assertThrows(Avs1Crypto.InvalidEnvelope::class.java) { repo.mergeBundle(testKey, invalid) }
        val reopened = LocalVaultRepository(file)
        assertEquals(1uL, reopened.views.value.lastHubSequence)
        assertThrows(Avs1Crypto.Rollback::class.java) {
            reopened.mergeBundle(testKey, sealedBundle(1u, fixtureBundle.copy(tastePatternsSummary = "Different data")))
        }
        assertThrows(Avs1Crypto.Rollback::class.java) {
            reopened.mergeBundle(testKey, sealedBundle(1u, fixtureBundle, raw = true))
        }
        assertTrue(reopened.mergeBundle(testKey, sealedBundle(2u, fixtureBundle, raw = true)))
    }

    @Test
    fun legacyAndroidV1ZlibBundleStillMerges() {
        val repo = fixtureRepo()
        val payload = vaultJson.encodeToString(fixtureBundle).encodeToByteArray()
        val compressed = ByteArrayOutputStream().also { out ->
            DeflaterOutputStream(out).use { it.write(payload) }
        }.toByteArray()
        val legacy = Avs1Crypto.seal(
            testKey, Avs1Crypto.Header(Avs1Crypto.Kind.HUB_BUNDLE, 2u, 1_700_000_000u, "test-hub"),
            compressed, version = Avs1Crypto.VERSION_V1,
        )
        assertTrue(repo.mergeBundle(testKey, legacy))
        assertEquals(fixtureBundle.withReleaseStatuses(java.time.Instant.EPOCH), repo.views.value.bundle)
    }

    private fun fixtureRepo(file: File = folder.root.resolve("vault")) =
        LocalVaultRepository(file).apply { mergeBundle(testKey, sealedBundle(1u)) }
}

internal const val TEST_KEY_HEX = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
internal val testKey: ByteArray get() = hex(TEST_KEY_HEX)
internal val fixtureBundle = HubBundlePayload(
    libraryEntries = listOf(
        LibraryEntry("fixture-a", "Fixture Dawn", status = LibraryStatus.WATCHING, episodesWatched = 1, totalEpisodes = 3),
        LibraryEntry("fixture-b", "Fixture Dusk", status = LibraryStatus.PLANNED, alternateTitles = listOf("Orbit sample")),
    ),
    recommendations = listOf(
        Recommendation("fixture-c", "Fixture Nova", 91, "Przykładowy opis."),
        Recommendation("fixture-d", "Fixture Orbit", 82),
    ),
    tastePatternsSummary = "Przykładowy wzorzec.",
    airingSchedule = listOf(AiringEntry("fixture-a", "Fixture Dawn", 2, 1_700_000_000L)),
)

internal fun sealedBundle(sequence: ULong, bundle: HubBundlePayload = fixtureBundle, raw: Boolean = false): ByteArray =
    Avs1Crypto.seal(
        testKey, Avs1Crypto.Header(Avs1Crypto.Kind.HUB_BUNDLE, sequence, 1_700_000_000u, "test-hub"),
        vaultJson.encodeToString(bundle).encodeToByteArray(),
        version = if (raw) Avs1Crypto.VERSION_V1 else Avs1Crypto.VERSION_V2,
    )

internal fun openDelta(bytes: ByteArray): ClientDeltaPayload =
    vaultJson.decodeFromString(
        Avs1Crypto.open(testKey, bytes, Avs1Crypto.Kind.CLIENT_DELTA)
            .payload.decodeToString(),
    )
