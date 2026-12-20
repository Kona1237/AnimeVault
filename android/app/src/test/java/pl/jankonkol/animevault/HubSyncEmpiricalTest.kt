package pl.jankonkol.animevault

import kotlinx.serialization.encodeToString
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.crypto.Avs1Crypto
import pl.jankonkol.animevault.data.*
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

class HubSyncEmpiricalTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun fullPullQueueWhileOfflineAndRetryAfterProcessRestart() {
        val file = folder.root.resolve("vault")
        MockHub().use { hub ->
            val repo = LocalVaultRepository(file)
            val client = testHubSyncClient(repo)
            assertEquals(1uL, client.health(hub.credentials).latestSequence)
            assertTrue(client.sync(hub.credentials).updatedBundle)
            assertEquals(fixtureBundle.withReleaseStatuses(java.time.Instant.EPOCH), repo.views.value.bundle)
            assertFalse(client.sync(hub.credentials).updatedBundle)

            hub.offline = true
            val recommendation = fixtureBundle.recommendations.first()
            assertTrue(repo.recordOpinion(recommendation, FeedbackSentiment.DISLIKE, FeedbackReason.GENERIC_ISEKAI))
            assertTrue(repo.incrementEpisode("fixture-a"))
            assertThrows(IOException::class.java) { client.sync(hub.credentials, pullBundle = false) }
            assertEquals(2, repo.views.value.pendingDeltaCount)
            assertEquals(0, hub.received.size)

            hub.offline = false
            val reloaded = LocalVaultRepository(file)
            val result = testHubSyncClient(reloaded).sync(hub.credentials)
            assertEquals(1, result.uploadedBatches)
            assertEquals(0, reloaded.views.value.pendingDeltaCount)
            assertEquals(2, reloaded.search("fixture dawn").single().episodesWatched)
            val delta = openDelta(hub.received.single())
            assertEquals(listOf(LibraryMutation("fixture-a", episodesWatched = 2)), delta.libraryMutations)
            assertEquals(
                listOf(FeedbackSignal(null, recommendation.title, FeedbackSentiment.DISLIKE, FeedbackReason.GENERIC_ISEKAI)),
                delta.feedbackSignals.map { it.copy(updatedAt = null) },
            )
        }
    }

    @Test
    fun newerBundleMergesWithoutDiscardingUnpushedOrUnreflectedEdits() {
        MockHub().use { hub ->
            val repo = LocalVaultRepository(folder.root.resolve("vault"))
            val client = testHubSyncClient(repo)
            client.sync(hub.credentials)
            repo.incrementEpisode("fixture-a")
            repo.recordOpinion(fixtureBundle.recommendations.first(), FeedbackSentiment.LIKE)

            val changedByHub = fixtureBundle.copy(
                libraryEntries = fixtureBundle.libraryEntries.map { it.copy(synopsisPl = "Nowy opis testowy.") },
                tastePatternsSummary = "Zmieniony wzorzec testowy.",
            )
            hub.publish(2u, changedByHub)
            hub.rejectPost = true
            assertThrows(HubSyncClient.HttpFailure::class.java) { client.sync(hub.credentials) }
            assertEquals(2uL, repo.views.value.lastHubSequence)
            assertEquals(2, repo.views.value.pendingDeltaCount)
            assertEquals("Nowy opis testowy.", repo.search("dawn").single().synopsisPl)
            assertEquals(2, repo.search("dawn").single().episodesWatched)
            assertEquals(FeedbackSentiment.LIKE, repo.views.value.bundle.feedbackSignals.single().sentiment)

            hub.rejectPost = false
            client.sync(hub.credentials)
            assertEquals(0, repo.views.value.pendingDeltaCount)
            hub.publish(3u, changedByHub)
            client.sync(hub.credentials)
            assertEquals(2, repo.search("dawn").single().episodesWatched)
            val reflected = changedByHub.copy(
                libraryEntries = changedByHub.libraryEntries.map {
                    if (it.id == "fixture-a") it.copy(episodesWatched = 3) else it
                },
                feedbackSignals = repo.views.value.bundle.feedbackSignals,
            )
            hub.publish(4u, reflected)
            client.sync(hub.credentials)
            hub.publish(5u, reflected.copy(feedbackSignals = emptyList()))
            client.sync(hub.credentials)
            assertEquals(3, repo.search("dawn").single().episodesWatched)
            assertTrue(repo.views.value.bundle.feedbackSignals.isEmpty())
        }
    }

    @Test
    fun acknowledgedReversalStaysVisibleWhileHubPublishesOlderEdit() {
        MockHub().use { hub ->
            val repo = LocalVaultRepository(folder.root.resolve("vault"))
            val client = testHubSyncClient(repo)
            client.sync(hub.credentials)
            repo.setStatus("fixture-a", LibraryStatus.COMPLETED)
            client.sync(hub.credentials, pullBundle = false)
            repo.setStatus("fixture-a", LibraryStatus.WATCHING)
            client.sync(hub.credentials, pullBundle = false)
            assertEquals(0, repo.views.value.pendingDeltaCount)

            hub.publish(2u, fixtureBundle.copy(
                libraryEntries = fixtureBundle.libraryEntries.map {
                    if (it.id == "fixture-a") it.copy(status = LibraryStatus.COMPLETED) else it
                },
            ))
            client.sync(hub.credentials)
            assertEquals(LibraryStatus.WATCHING, repo.search("dawn").single().status)
        }
    }

    @Test
    fun unauthorizedDoesNotAcknowledgeAnyQueuedChanges() {
        MockHub().use { hub ->
            val repo = LocalVaultRepository(folder.root.resolve("vault"))
            val client = testHubSyncClient(repo)
            client.sync(hub.credentials)
            repo.incrementEpisode("fixture-a")

            val invalid = HubConnection.fromInput(hub.credentials.baseUrl, "invalid-fixture-token", TEST_KEY_HEX)
            assertEquals(401, assertThrows(HubSyncClient.HttpFailure::class.java) { client.health(invalid) }.status)
            assertEquals(
                401,
                assertThrows(HubSyncClient.HttpFailure::class.java) { client.sync(invalid, pullBundle = false) }.status,
            )
            assertEquals(1, repo.views.value.pendingDeltaCount)
            assertTrue(hub.received.isEmpty())
            assertEquals(1, client.sync(hub.credentials, pullBundle = false).uploadedBatches)
        }
    }

    @Test
    fun firstIncorrectKeyDoesNotPreventCorrectPairing() {
        MockHub().use { hub ->
            val repo = LocalVaultRepository(folder.root.resolve("vault"))
            val client = testHubSyncClient(repo)
            val incorrectKey = HubConnection.fromInput(
                hub.credentials.baseUrl, hub.credentials.token, "11".repeat(32),
            )
            assertThrows(Avs1Crypto.InvalidEnvelope::class.java) { client.sync(incorrectKey) }
            assertNull(repo.views.value.lastHubSequence)
            assertTrue(client.sync(hub.credentials).updatedBundle)
            assertThrows(IllegalArgumentException::class.java) { client.sync(incorrectKey) }
            assertEquals(1uL, repo.views.value.lastHubSequence)
        }
    }

    @Test
    fun lostAcknowledgementRetriesExactBytesAndRequiresExactReceipt() {
        MockHub().use { hub ->
            val file = folder.root.resolve("vault")
            val repo = LocalVaultRepository(file)
            val client = testHubSyncClient(repo)
            client.sync(hub.credentials)
            repo.incrementEpisode("fixture-a")
            hub.loseFirstAcknowledgement = true
            assertThrows(IOException::class.java) { client.sync(hub.credentials, pullBundle = false) }
            assertEquals(1, hub.received.size)
            assertEquals(1, repo.views.value.pendingDeltaCount)

            val reloaded = LocalVaultRepository(file)
            val retry = testHubSyncClient(reloaded)
            hub.changeReceipt = true
            assertEquals(409, assertThrows(HubSyncClient.HttpFailure::class.java) {
                retry.sync(hub.credentials, pullBundle = false)
            }.status)
            assertEquals(1, reloaded.views.value.pendingDeltaCount)

            hub.changeReceipt = false
            assertEquals(1, retry.sync(hub.credentials, pullBundle = false).uploadedBatches)
            assertEquals(0, reloaded.views.value.pendingDeltaCount)
            assertEquals(1, hub.received.size)
            assertEquals(3, hub.posts.get())
            assertEquals(2, hub.receiptRequests.get())
        }
    }

    @Test
    fun lostAcknowledgementTargetsEncodedDeviceAndSequenceWithLargeHistory() {
        MockHub().use { hub ->
            hub.largeHistory = true
            val file = folder.root.resolve("vault").apply { writeText("""{"deviceId":"phone +/&ż"}""") }
            val repo = LocalVaultRepository(file)
            val client = testHubSyncClient(repo)
            client.sync(hub.credentials)
            repo.incrementEpisode("fixture-a")
            hub.loseFirstAcknowledgement = true
            assertThrows(IOException::class.java) { client.sync(hub.credentials, pullBundle = false) }

            assertEquals(1, client.sync(hub.credentials, pullBundle = false).uploadedBatches)
            assertEquals(listOf("device=phone%20%2B%2F%26%C5%BC&sequence=1"), hub.receiptQueries)
            assertEquals(0, repo.views.value.pendingDeltaCount)
        }
    }

    @Test
    fun lostAcknowledgementFallsBackWhenLegacyHubRejectsOrIgnoresTargetedQuery() {
        for (rejectQuery in listOf(true, false)) {
            MockHub().use { hub ->
                hub.legacyTargetedQueryRejected = rejectQuery
                hub.largeHistory = true
                hub.ignoreTargetedQuery = !rejectQuery
                val repo = LocalVaultRepository(folder.newFolder().resolve("vault"))
                val client = testHubSyncClient(repo)
                client.sync(hub.credentials)
                repo.incrementEpisode("fixture-a")
                hub.loseFirstAcknowledgement = true
                assertThrows(IOException::class.java) { client.sync(hub.credentials, pullBundle = false) }

                assertEquals(1, client.sync(hub.credentials, pullBundle = false).uploadedBatches)
                val header = Avs1Crypto.inspect(hub.received.single())
                assertEquals(listOf("device=${header.deviceId}&sequence=1", "after=0"), hub.receiptQueries)
                assertEquals(0, repo.views.value.pendingDeltaCount)
            }
        }
    }

    @Test
    fun redirectsCannotForwardPairingCredentials() {
        MockHub().use { hub ->
            val client = testHubSyncClient(LocalVaultRepository(folder.root.resolve("vault")))
            hub.redirectHealth = true
            assertEquals(302, assertThrows(HubSyncClient.HttpFailure::class.java) { client.health(hub.credentials) }.status)
            assertEquals(0, hub.redirectTargetCalls.get())
        }
    }

    private class MockHub : Closeable {
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        private val token = "synthetic-pair-token"
        val credentials = HubConnection.fromInput("https://127.0.0.1:${server.address.port}", token, TEST_KEY_HEX)
        val received = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()
        val posts = AtomicInteger()
        val receiptRequests = AtomicInteger()
        val receiptQueries = java.util.concurrent.CopyOnWriteArrayList<String>()
        val redirectTargetCalls = AtomicInteger()
        @Volatile private var bundle = sealedBundle(1u, raw = true)
        @Volatile var offline = false
        @Volatile var rejectPost = false
        @Volatile var loseFirstAcknowledgement = false
        @Volatile var changeReceipt = false
        @Volatile var largeHistory = false
        @Volatile var legacyTargetedQueryRejected = false
        @Volatile var ignoreTargetedQuery = false
        @Volatile var redirectHealth = false

        init {
            server.createContext("/v1/health") { exchange ->
                authorize(exchange) {
                    if (redirectHealth) {
                        responseHeaders.add("Location", "/redirect-target")
                        respond(302)
                    } else {
                        val health = HubSyncClient.Health(
                            "ok", "hub", Avs1Crypto.inspect(bundle).sequence, bundle.size.toLong(), received.size.toLong(),
                        )
                        respond(200, vaultJson.encodeToString(health).encodeToByteArray(), "application/json")
                    }
                }
            }
            server.createContext("/v1/bundle") { exchange -> authorize(exchange) { respond(200, bundle) } }
            server.createContext("/v1/delta") { exchange ->
                authorize(exchange) {
                    posts.incrementAndGet()
                    val envelope = requestBody.readBytes()
                    if (rejectPost) {
                        respond(503)
                    } else if (received.any { it.contentEquals(envelope) }) {
                        respond(409)
                    } else {
                        received.add(envelope)
                        if (loseFirstAcknowledgement) respond(503) else respond(201)
                    }
                }
            }
            server.createContext("/v1/deltas") { exchange ->
                authorize(exchange) {
                    receiptRequests.incrementAndGet()
                    val query = requestURI.rawQuery.orEmpty()
                    receiptQueries.add(query)
                    if (legacyTargetedQueryRejected && query.startsWith("device=")) {
                        respond(400)
                        return@authorize
                    }
                    val envelope = received.single()
                    val header = Avs1Crypto.inspect(envelope)
                    val value = if (changeReceipt) envelope.copyOf().apply { set(lastIndex, (last().toInt() xor 1).toByte()) } else envelope
                    val encoded = Base64.getEncoder().encodeToString(value)
                    val json = """{"deltas":[{"sequence":${header.sequence},"deviceID":"${header.deviceId}","envelopeBase64":"$encoded"}]}"""
                    val encodedDevice = java.net.URLEncoder.encode(header.deviceId, Charsets.UTF_8.name()).replace("+", "%20")
                    val targeted = query == "device=$encodedDevice&sequence=${header.sequence}"
                    if (largeHistory && (!targeted || ignoreTargetedQuery)) {
                        val filler = "A".repeat(9 * 1024 * 1024)
                        val older = (1..2).joinToString(",") {
                            """{"sequence":$it,"deviceID":"other-phone","envelopeBase64":"$filler"}"""
                        }
                        respond(200, json.replace("[", "[$older,").encodeToByteArray(), "application/json")
                    } else {
                        respond(200, json.encodeToByteArray(), "application/json")
                    }
                }
            }
            server.createContext("/redirect-target") { exchange ->
                redirectTargetCalls.incrementAndGet()
                exchange.use { it.respond(200) }
            }
            server.start()
        }

        fun publish(sequence: ULong, snapshot: HubBundlePayload) {
            bundle = sealedBundle(sequence, snapshot)
        }

        private fun authorize(exchange: HttpExchange, action: HttpExchange.() -> Unit) {
            exchange.use {
                if (offline) return
                if (it.requestHeaders.getFirst("Authorization") != "Bearer $token") it.respond(401)
                else it.action()
            }
        }

        private fun HttpExchange.respond(code: Int, bytes: ByteArray? = null, type: String = "application/octet-stream") {
            if (bytes != null) responseHeaders.add("Content-Type", type)
            sendResponseHeaders(code, bytes?.size?.toLong() ?: -1L)
            if (bytes != null) responseBody.write(bytes)
        }

        override fun close() = server.stop(0)
    }
}
