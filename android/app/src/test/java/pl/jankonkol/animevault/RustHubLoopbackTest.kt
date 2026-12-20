package pl.jankonkol.animevault

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.crypto.Avs1Crypto
import pl.jankonkol.animevault.data.*
import java.io.File
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit

class RustHubLoopbackTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun rustHubRelaysV2BetweenAndroidAndTheRustCodec() {
        val app = generateSequence(File(".").canonicalFile) { it.parentFile }
            .first { it.resolve("src/test/rust/avs1_loopback.rs").isFile }
        val checkout = System.getenv("ANIMEVAULT_RUST_ROOT")?.let(::File)
            ?: generateSequence(app) { it.parentFile }.firstOrNull {
                it.resolve("rust/animevault_hub/Cargo.toml").isFile &&
                    it.resolve("rust/animevault_core/Cargo.toml").isFile
            }
        assumeTrue("Set ANIMEVAULT_RUST_ROOT to the checkout containing rust/", checkout != null)
        val root = checkNotNull(checkout)
        val target = app.resolve("build/rust-loopback").path
        val hubManifest = root.resolve("rust/animevault_hub/Cargo.toml")
        runCommand("cargo", "build", "--release", "--locked", "--offline",
            "--manifest-path", hubManifest.path, "--target-dir", target)

        val helperCrate = folder.newFolder("codec")
        val core = root.resolve("rust/animevault_core")
        val corePath = core.path.replace("\\", "\\\\").replace("\"", "\\\"")
        val helperManifest = helperCrate.resolve("Cargo.toml")
        helperManifest.writeText("""
            [package]
            name = "avs1_loopback"
            version = "0.1.0"
            edition = "2021"

            [dependencies]
            animevault_core = { path = "$corePath" }

            [[bin]]
            name = "avs1_loopback"
            path = "main.rs"
        """.trimIndent())
        core.resolve("Cargo.lock").copyTo(helperCrate.resolve("Cargo.lock"))
        app.resolve("src/test/rust/avs1_loopback.rs").copyTo(helperCrate.resolve("main.rs"))
        runCommand("cargo", "build", "--release", "--offline",
            "--manifest-path", helperManifest.path, "--target-dir", target)

        val helper = File(target, "release/avs1_loopback").path
        val bundle = fixtureBundle.copy(tastePatternsSummary = "Wzorzec testowy z Rust. ".repeat(600))
        val bundleJson = folder.newFile("bundle.json").apply { writeText(vaultJson.encodeToString(bundle)) }
        val bundleEnvelope = folder.root.resolve("bundle.avsync")
        runCommand(helper, "seal-bundle", bundleJson.path, bundleEnvelope.path)

        val hubLog = folder.newFile("hub.log")
        val publisherFile = folder.newFile("publisher.token").apply {
            writeText(PUBLISHER_TOKEN)
            java.nio.file.Files.setPosixFilePermissions(toPath(),
                java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
        }
        val hub = ProcessBuilder(File(target, "release/animevault_hub").path,
            "--bind", "127.0.0.1:0", "--data-dir", folder.newFolder("hub").path,
            "--publisher-token-file", publisherFile.path, "--require-publisher-token")
            .redirectErrorStream(true).redirectOutput(hubLog)
            .apply { environment()["ANIMEVAULT_HUB_TOKEN"] = TOKEN }
            .start()
        try {
            val baseUrl = waitForHub(hub, hubLog)
            val incoming = bundleEnvelope.readBytes()
            assertEquals(2, wireVersion(incoming))
            request(baseUrl, "PUT", "/v1/bundle", 204, incoming)

            val state = folder.root.resolve("vault")
            val repo = LocalVaultRepository(state)
            val client = testHubSyncClient(repo)
            val credentials = HubConnection.fromInput(baseUrl.replaceFirst("http:", "https:"), TOKEN, TEST_KEY_HEX)
            assertTrue(client.sync(credentials).updatedBundle)
            val storedBundle = vaultJson.parseToJsonElement(state.readText()).jsonObject.getValue("bundle")
            assertEquals(vaultJson.parseToJsonElement(bundleJson.readText()), storedBundle)
            assertEquals(LibraryStatus.INTERESTED, repo.views.value.bundle.libraryEntries.last().status)
            reportCompression("Rust → Android bundle", incoming, bundleJson.length().toInt())

            assertTrue(repo.incrementEpisode("fixture-a"))
            val recommendations = (1..40).map { index ->
                Recommendation("rust-loopback-$index", "Polecana seria anime z testu synchronizacji $index", 91)
            }
            for (item in recommendations) assertTrue(repo.recordOpinion(item, FeedbackSentiment.LIKE))
            val outgoing = checkNotNull(repo.prepareDelta(testKey)).envelope()
            // Simulate a committed upload whose acknowledgement never reached the repository.
            request(baseUrl, "POST", "/v1/delta", 201, outgoing)
            assertEquals(1, client.sync(credentials, pullBundle = false).uploadedBatches)
            assertEquals(0, repo.views.value.pendingDeltaCount)
            val listing = vaultJson.parseToJsonElement(request(baseUrl, "GET", "/v1/deltas", 200).decodeToString())
            val stored = listing.jsonObject.getValue("deltas").jsonArray.single().jsonObject
            val relayed = Base64.getDecoder().decode(stored.getValue("envelopeBase64").jsonPrimitive.content)
            assertArrayEquals(outgoing, relayed)
            assertEquals(2, wireVersion(relayed))

            val deltaEnvelope = folder.newFile("delta.avsync").apply { writeBytes(relayed) }
            val deltaJson = folder.root.resolve("delta.json")
            runCommand(helper, "open-delta", deltaEnvelope.path, deltaJson.path)
            val delta = vaultJson.decodeFromString<ClientDeltaPayload>(deltaJson.readText())
            assertEquals(listOf(LibraryMutation("fixture-a", episodesWatched = 2)), delta.libraryMutations)
            assertEquals(recommendations.map { FeedbackSignal(it.malId, it.title, FeedbackSentiment.LIKE) },
                delta.feedbackSignals.map { it.copy(updatedAt = null) })
            reportCompression("Android → Rust delta", relayed, deltaJson.length().toInt())
        } finally {
            hub.destroy()
            if (!hub.waitFor(5, TimeUnit.SECONDS)) {
                hub.destroyForcibly()
                hub.waitFor(5, TimeUnit.SECONDS)
            }
        }
    }

    private fun wireVersion(wire: ByteArray): Int =
        ByteBuffer.wrap(wire).order(ByteOrder.LITTLE_ENDIAN).getShort(4).toInt()

    private fun reportCompression(direction: String, wire: ByteArray, rawBytes: Int) {
        val deviceEnd = 24 + wire[23].toUByte().toInt()
        val headerEnd = deviceEnd + 16
        val nonce = wire.copyOfRange(deviceEnd, deviceEnd + 12)
        val key = Avs1Crypto.hkdf(testKey, nonce + wire.copyOfRange(24, deviceEnd), "AVS1-AEAD-v1".encodeToByteArray(), 32)
        val frame = Avs1Crypto.aead(false, key, nonce, wire.copyOf(headerEnd), wire, headerEnd)
        assertEquals(0x03, frame[0].toInt())
        assertEquals(0, frame.size % 4096)
        val zlibBytes = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN).getInt(1)
        assertTrue(zlibBytes < rawBytes)
        println(String.format(Locale.ROOT,
            "%s AVS1 v2: %d raw JSON bytes, %d zlib bytes (%.1f%%), %d wire bytes (%.1f%%)",
            direction, rawBytes, zlibBytes, 100.0 * zlibBytes / rawBytes, wire.size, 100.0 * wire.size / rawBytes))
    }

    private fun waitForHub(process: Process, log: File): String {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (process.isAlive && System.nanoTime() < deadline) {
            val line = log.readLines().firstOrNull { it.matches(Regex("Listening on 127\\.0\\.0\\.1:[0-9]+")) }
            if (line != null) return "http://" + line.removePrefix("Listening on ")
            Thread.sleep(25)
        }
        error("Rust Hub did not announce a loopback port\n${log.readText()}")
    }

    private fun request(baseUrl: String, method: String, path: String, status: Int, body: ByteArray? = null): ByteArray {
        val connection = URI(baseUrl + path).toURL().openConnection() as java.net.HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.setRequestProperty("Authorization", "Bearer ${if (method == "PUT") PUBLISHER_TOKEN else TOKEN}")
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            assertEquals("$method $path", status, connection.responseCode)
            return connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }

    private fun runCommand(vararg command: String) {
        val log = folder.newFile()
        val process = ProcessBuilder(*command).redirectErrorStream(true).redirectOutput(log).start()
        try {
            check(process.waitFor(240, TimeUnit.SECONDS)) { "Timed out: ${command.joinToString(" ")}" }
            assertEquals(log.readText(), 0, process.exitValue())
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private companion object {
        const val PUBLISHER_TOKEN = "fixture-local-publisher"
        const val TOKEN = "synthetic-avs1-loopback-token"
    }
}
