package pl.jankonkol.animevault

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.crypto.Avs1Crypto
import pl.jankonkol.animevault.data.HubConnection
import pl.jankonkol.animevault.data.HubSyncClient
import pl.jankonkol.animevault.data.LocalVaultRepository
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

class HubWeakNetworkTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun rankingResetUsesConditionalGetWithoutSendingQueuedProgress() {
        val bytes = sealedBundle(1u)
        val tag = "\"snapshot-1\""
        BundleHub { exchange ->
            if (exchange.requestHeaders.getFirst("If-None-Match") == tag) {
                exchange.sendResponseHeaders(304, -1)
            } else exchange.sendBundle(bytes, tag)
        }.use { hub ->
            val repo = LocalVaultRepository(folder.root.resolve("vault"))
            val client = testHubSyncClient(repo)
            assertEquals(200, client.refreshRanking(hub.credentials).status)
            assertTrue(repo.incrementEpisode("fixture-a"))
            val before = repo.views.value
            assertEquals(304, client.refreshRanking(hub.credentials).status)
            assertEquals(before.bundle, repo.views.value.bundle)
            assertEquals(1, repo.views.value.pendingDeltaCount)
            assertEquals(listOf(null, tag), hub.requests.map { it.validator })
        }
    }

    @Test
    fun etagIsPersistedAcrossRestartAnd304HasZeroResponseBody() {
        val bundle = sealedBundle(1u)
        val file = folder.root.resolve("vault")
        val tag = "W/\"snapshot-1\""
        BundleHub { exchange ->
            if (exchange.requestHeaders.getFirst("If-None-Match") == tag) {
                exchange.responseHeaders.set("ETag", tag.removePrefix("W/"))
                exchange.sendResponseHeaders(304, -1)
            } else {
                exchange.sendBundle(bundle, tag)
            }
        }.use { hub ->
            assertTrue(testHubSyncClient(LocalVaultRepository(file)).sync(hub.credentials).updatedBundle)
            val reopened = LocalVaultRepository(file)
            val warm = testHubSyncClient(reopened).sync(hub.credentials)
            assertFalse(warm.updatedBundle)
            assertEquals(LocalVaultRepository.BundleTransfer(304, 0, bundle.size.toLong()), warm.bundleTransfer)
            assertEquals(warm.bundleTransfer, reopened.views.value.bundleTransfer)
            assertEquals(1, hub.healthCalls.get())
            assertEquals(listOf(null, tag), hub.requests.map { it.validator })
        }
    }

    @Test
    fun lostConnectionResumesWithStrongValidatorAndKeepsVerifiedPrefix() {
        val droppedAfter = 64 * 1024 + 8 * 1024
        val bytes = largeBundle()
        val tag = "\"snapshot-1\""
        val backoff = mutableListOf<Long>()
        BundleHub { exchange ->
            if (exchange.requestHeaders.getFirst("Range") == null) {
                exchange.dropBundle(bytes, tag, droppedAfter)
            } else {
                exchange.sendRange(bytes, tag, droppedAfter)
            }
        }.use { hub ->
            val repo = LocalVaultRepository(folder.root.resolve("vault"))
            val result = testHubSyncClient(repo) { backoff += it }.sync(hub.credentials)
            assertTrue(result.updatedBundle)
            assertEquals(1uL, repo.views.value.lastHubSequence)
            assertEquals(listOf(Request(null, null, null), Request(null, "bytes=$droppedAfter-", tag)), hub.requests)
            assertEquals(listOf(200L), backoff)
            assertEquals(
                LocalVaultRepository.BundleTransfer(206, bytes.size.toLong(), droppedAfter.toLong(), resumed = true),
                result.bundleTransfer,
            )
        }
    }

    @Test
    fun changedRepresentationRestartsFromFullResponseWithoutOldPrefix() {
        val bytes = largeBundle()
        val replacement = sealedBundle(2u)
        val droppedAfter = 64 * 1024
        BundleHub { exchange ->
            if (exchange.requestHeaders.getFirst("Range") == null) {
                exchange.dropBundle(bytes, "\"old\"", droppedAfter)
            } else {
                exchange.sendBundle(replacement, "\"new\"")
            }
        }.use { hub ->
            val repo = LocalVaultRepository(folder.root.resolve("vault"))
            val result = testHubSyncClient(repo) { }.sync(hub.credentials)
            assertEquals(2uL, repo.views.value.lastHubSequence)
            assertEquals("\"old\"", hub.requests.last().ifRange)
            assertEquals(
                LocalVaultRepository.BundleTransfer(200, (droppedAfter + replacement.size).toLong()),
                result.bundleTransfer,
            )
        }
    }

    @Test
    fun invalidContentRangeNeverReachesTheRepository() {
        val bytes = largeBundle()
        val droppedAfter = 64 * 1024
        val tag = "\"snapshot-1\""
        BundleHub { exchange ->
            if (exchange.requestHeaders.getFirst("Range") == null) {
                exchange.dropBundle(bytes, tag, droppedAfter)
            } else {
                exchange.sendRange(bytes, tag, droppedAfter - 1)
            }
        }.use { hub ->
            val repo = LocalVaultRepository(folder.root.resolve("vault"))
            assertThrows(IOException::class.java) { testHubSyncClient(repo) { }.sync(hub.credentials) }
            assertNull(repo.views.value.lastHubSequence)
            assertEquals(2, hub.requests.size)
        }
    }

    @Test
    fun transportRetriesExactlyThreeTimesWithExponentialBackoff() {
        val delays = mutableListOf<Long>()
        BundleHub { it.sendResponseHeaders(503, -1) }.use { hub ->
            val repo = LocalVaultRepository(folder.root.resolve("vault"))
            val failure = assertThrows(HubSyncClient.HttpFailure::class.java) {
                testHubSyncClient(repo) { delays += it }.sync(hub.credentials)
            }
            assertEquals(503, failure.status)
            assertEquals(listOf(200L, 400L, 800L), delays)
            assertEquals(4, hub.requests.size)
        }
    }

    @Test
    fun etagFromUnverifiedPayloadIsNeverReused() {
        val bundle = sealedBundle(1u)
        val calls = AtomicInteger()
        BundleHub { exchange ->
            val body = if (calls.getAndIncrement() == 0) {
                bundle.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
            } else {
                bundle
            }
            exchange.sendBundle(body, "\"snapshot-1\"")
        }.use { hub ->
            val repo = LocalVaultRepository(folder.root.resolve("vault"))
            val client = testHubSyncClient(repo)
            assertThrows(Avs1Crypto.InvalidEnvelope::class.java) { client.sync(hub.credentials) }
            assertTrue(client.sync(hub.credentials).updatedBundle)
            assertEquals(listOf(null, null), hub.requests.map { it.validator })
        }
    }

    private fun largeBundle(): ByteArray {
        val random = Random(21)
        val summary = CharArray(220_000) { ('a'.code + random.nextInt(26)).toChar() }.concatToString()
        return sealedBundle(1u, fixtureBundle.copy(tastePatternsSummary = summary))
    }

    private data class Request(val validator: String?, val range: String?, val ifRange: String?)

    private class BundleHub(handler: (HttpExchange) -> Unit) : Closeable {
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests = CopyOnWriteArrayList<Request>()
        val healthCalls = AtomicInteger()
        val credentials = HubConnection.fromInput("https://127.0.0.1:${server.address.port}", "test-token", TEST_KEY_HEX)

        init {
            server.createContext("/v1/health") { exchange ->
                exchange.use {
                    healthCalls.incrementAndGet()
                    val json = """{"status":"ok","role":"hub","latestSequence":1}""".encodeToByteArray()
                    exchange.sendResponseHeaders(200, json.size.toLong())
                    exchange.responseBody.write(json)
                }
            }
            server.createContext("/v1/bundle") { exchange ->
                exchange.use {
                    requests += with(exchange.requestHeaders) {
                        Request(getFirst("If-None-Match"), getFirst("Range"), getFirst("If-Range"))
                    }
                    handler(exchange)
                }
            }
            server.start()
        }

        override fun close() = server.stop(0)
    }

    private fun HttpExchange.sendBundle(bytes: ByteArray, tag: String) {
        responseHeaders.set("ETag", tag)
        sendResponseHeaders(200, bytes.size.toLong())
        responseBody.write(bytes)
    }

    private fun HttpExchange.dropBundle(bytes: ByteArray, tag: String, prefixLength: Int) {
        responseHeaders.set("ETag", tag)
        responseHeaders.set("Connection", "close")
        sendResponseHeaders(200, bytes.size.toLong())
        responseBody.write(bytes, 0, prefixLength)
        responseBody.flush()
    }

    private fun HttpExchange.sendRange(bytes: ByteArray, tag: String, start: Int) {
        responseHeaders.set("ETag", tag)
        responseHeaders.set("Content-Range", "bytes $start-${bytes.lastIndex}/${bytes.size}")
        sendResponseHeaders(206, (bytes.size - start).toLong())
        responseBody.write(bytes, start, bytes.size - start)
    }
}
