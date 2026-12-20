package pl.jankonkol.animevault

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.data.HubConnection
import pl.jankonkol.animevault.data.HubSyncClient
import pl.jankonkol.animevault.data.vaultJson
import pl.jankonkol.animevault.update.ApkIdentity
import pl.jankonkol.animevault.update.Ed25519UpdateVerifier
import pl.jankonkol.animevault.update.MAX_UPDATE_APK_BYTES
import pl.jankonkol.animevault.update.requireMatchingApk
import pl.jankonkol.animevault.update.Ed25519UpdateVerifier.Reason
import pl.jankonkol.animevault.update.HomeWifiUpdateClient
import pl.jankonkol.animevault.update.UPDATE_APK_NAME
import pl.jankonkol.animevault.update.UpdateEnvelope
import pl.jankonkol.animevault.update.UpdateManifest
import java.io.Closeable
import java.net.InetSocketAddress
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.HexFormat
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

class UpdateVerifierTest {
    @get:Rule val folder = TemporaryFolder()

    private val verifier = Ed25519UpdateVerifier(PUBLIC_KEY_1)
    private val apk = Random(34).nextBytes(2 * CHUNK_BYTES + 123)

    @Test
    fun rfc8032Section71Vector1() = verifyVector(
        PUBLIC_KEY_1,
        "",
        "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
            "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
    )

    @Test
    fun rfc8032Section71Vector2() = verifyVector(
        PUBLIC_KEY_2,
        "72",
        "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da" +
            "085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00",
    )

    @Test
    fun rfc8032Section71Vector3() = verifyVector(
        "fc51cd8e6218a1a38da47ed00230f0580816ed13ba3303ac5deb911548908025",
        "af82",
        "6291d657deec24024827e69c3abe01a30ce548a284743a445e3680d7db5ac3ac" +
            "18ff9b538d16f290ae67f760984dc6594a7c15e9716ed28dc027beceea1ec40a",
    )

    @Test
    fun rejectsIdentityKeysAndNonCanonicalScalars() {
        val signature = hex.parseHex(
            "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
                "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
        )
        val identity = ByteArray(32).apply { this[0] = 1 }
        assertFalse(Ed25519UpdateVerifier.verifySignature(identity, byteArrayOf(), signature))
        val scalarOrder = hex.parseHex("edd3f55c1a631258d69cf7a2def9de1400000000000000000000000000000010")
        scalarOrder.copyInto(signature, 32)
        assertFalse(Ed25519UpdateVerifier.verifySignature(hex.parseHex(PUBLIC_KEY_1), byteArrayOf(), signature))
    }

    @Test
    fun acceptsValidAvu1ManifestAndExactApk() {
        val manifest = manifest()
        val verified = verifier.verifyManifest(sign(manifest), CURRENT_BUILD, NOW)
        val file = folder.newFile().apply { writeBytes(apk) }
        assertEquals(manifest, verified.manifest)
        verifier.verifyApk(file, verified)
    }

    @Test
    fun rejectsTamperedManifest() {
        val signed = sign(manifest())
        val changedBytes = vaultJson.encodeToString(manifest().copy(version = "4.9.1")).encodeToByteArray()
        rejections(Reason.SIGNATURE) {
            verifier.verifyManifest(signed.copy(manifestBase64 = Base64.getEncoder().encodeToString(changedBytes)), CURRENT_BUILD, NOW)
        }
    }

    @Test
    fun rejectsSignatureWithoutAvu1Domain() {
        val unsignedDomain = sign(manifest(), domain = byteArrayOf())
        rejections(Reason.SIGNATURE) { verifier.verifyManifest(unsignedDomain, CURRENT_BUILD, NOW) }
    }

    @Test
    fun rejectsWrongPublicKeyEvenWhenItsSignatureIsValid() {
        val signed = sign(manifest(), publicKey = PUBLIC_KEY_2, seed = SEED_2)
        assertEquals(manifest(), Ed25519UpdateVerifier(PUBLIC_KEY_2).verifyManifest(signed, CURRENT_BUILD, NOW).manifest)
        rejections(Reason.SIGNATURE) { verifier.verifyManifest(signed, CURRENT_BUILD, NOW) }
        rejections(Reason.SIGNATURE) {
            verifier.verifyManifest(signed.copy(publicKeyHex = PUBLIC_KEY_1), CURRENT_BUILD, NOW)
        }
    }

    @Test
    fun rejectsUnknownSchemaVersion() {
        rejections(Reason.MANIFEST) {
            verifier.verifyManifest(sign(manifest().copy(schemaVersion = 2)), CURRENT_BUILD, NOW)
        }
    }

    @Test
    fun expiryBoundaryPreventsFreeze() {
        val signed = sign(manifest())
        rejections(Reason.EXPIRED) { verifier.verifyManifest(signed, CURRENT_BUILD, EXPIRES_AT) }
        rejections(Reason.EXPIRED) { verifier.verifyManifest(signed, CURRENT_BUILD, EXPIRES_AT + 1) }
        assertNotNull(verifier.verifyManifest(signed, CURRENT_BUILD, EXPIRES_AT - 1))
        for (published in listOf(NOW + 301, EXPIRES_AT, EXPIRES_AT + 1)) {
            val invalid = sign(manifest().copy(publishedAt = published))
            rejections(Reason.EXPIRED) { verifier.verifyManifest(invalid, CURRENT_BUILD, NOW) }
        }
    }

    @Test
    fun rejectsBuildsAtOrBelowInstalledOrBelowSignedMinimum() {
        val artifact = apkMetadata()
        for (old in listOf(withApk(artifact.copy(buildNumber = CURRENT_BUILD - 1)),
            withApk(artifact.copy(minAllowedBuild = 16)))) {
            rejections(Reason.ROLLBACK) { verifier.verifyManifest(sign(old), CURRENT_BUILD, NOW) }
        }
        assertThrows(Ed25519UpdateVerifier.AlreadyInstalled::class.java) {
            verifier.verifyManifest(sign(withApk(apkMetadata().copy(buildNumber = CURRENT_BUILD))), CURRENT_BUILD, NOW)
        }
    }

    @Test
    fun rejectsTamperedApkAndWrongByteLength() {
        val verified = verifier.verifyManifest(sign(manifest()), CURRENT_BUILD, NOW)
        val changed = apk.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
        val file = folder.newFile().apply { writeBytes(changed) }
        rejections(Reason.APK) { verifier.verifyApk(file, verified) }
        file.writeBytes(apk + 0.toByte())
        rejections(Reason.APK) { verifier.verifyApk(file, verified) }
        file.writeBytes(apk.copyOf(apk.size - 1))
        rejections(Reason.APK) { verifier.verifyApk(file, verified) }
    }

    @Test
    fun rejectsUnsolicited304AndRetainsRangeResumeWithUniqueInstallerFiles() {
        val droppedAfter = 23_711
        val backoff = mutableListOf<Long>()
        val signed = sign(manifest())
        val client = updateClient { backoff += it }
        var serveManifest = true

        UpdateHub(
            manifest = { exchange ->
                if (serveManifest) exchange.sendManifest(signed) else exchange.sendResponseHeaders(304, -1)
            },
            artifact = { exchange ->
                val range = exchange.requestedRange(apk)
                exchange.sendRange(apk, range, dropAfter = droppedAfter.takeIf { exchange.requestHeaders.getFirst("Range") == null })
            },
        ).use { hub ->
            val update = checkNotNull(client.checkForUpdate(hub.credentials).availableUpdate)
            serveManifest = false
            assertThrows(HomeWifiUpdateClient.InvalidTransfer::class.java) { client.checkForUpdate(hub.credentials) }

            val directory = folder.newFolder("updates")
            val stale = directory.resolve("avu1-interrupted.part.apk").apply { writeText("partial") }
            val first = client.downloadVerifiedApk(hub.credentials, update, folder.root).file
            val second = client.downloadVerifiedApk(hub.credentials, update, folder.root).file
            assertEquals(directory, first.parentFile)
            assertFalse(stale.exists())
            assertFalse(first == second)
            assertArrayEquals(apk, first.readBytes())
            assertArrayEquals(apk, second.readBytes())
            assertEquals(listOf(200L, 200L), backoff)
            val oneDownload = listOf(Request(null, null, null), Request(null, "bytes=$droppedAfter-", ARTIFACT_ETAG))
            assertEquals(oneDownload + oneDownload, hub.artifactRequests)
            assertEquals(listOf(null, null), hub.manifestRequests.map(Request::ifNoneMatch))
            assertTrue(hub.authorizations.all { it == "Bearer test-update-token" })
        }
    }

    @Test
    fun acceptsFullSizeRustManifestEnvelopeAndRejectsOversizeDecodedManifest() {
        val rawSize = vaultJson.encodeToString(manifest()).encodeToByteArray().size
        val padding = 64 * 1024 - rawSize
        val signed = sign(manifest(), padding = padding)
        val client = updateClient()
        UpdateHub(manifest = { it.sendManifest(signed) }).use { hub ->
            val result = client.checkForUpdate(hub.credentials)
            assertTrue(result.downloadedBytes > 64 * 1024)
            assertEquals(manifest(), result.availableUpdate?.manifest)
        }
        rejections(Reason.MANIFEST) {
            verifier.verifyManifest(sign(manifest(), padding = padding + 1), CURRENT_BUILD, NOW)
        }
    }

    @Test
    fun expiredManifestDoesNotPermitDownload() {
        val clock = AtomicLong(NOW)
        val client = updateClient(clock::get)
        val signed = sign(manifest())
        UpdateHub(manifest = { it.sendManifest(signed) }).use { hub ->
            val update = checkNotNull(client.checkForUpdate(hub.credentials).availableUpdate)
            clock.set(EXPIRES_AT)
            rejections(Reason.EXPIRED) { client.checkForUpdate(hub.credentials) }
            rejections(Reason.EXPIRED) { client.downloadVerifiedApk(hub.credentials, update, folder.root) }
            assertEquals(listOf(null, null), hub.manifestRequests.map(Request::ifNoneMatch))
            assertTrue(hub.artifactRequests.isEmpty())
        }
    }

    @Test
    fun alreadyInstalledManifestProducesUpToDateInsteadOfInstallCandidate() {
        val client = updateClient()
        val signed = sign(withApk(apkMetadata().copy(buildNumber = CURRENT_BUILD)))
        UpdateHub(manifest = { it.sendManifest(signed) }).use { hub ->
            val result = client.checkForUpdate(hub.credentials)
            assertTrue(result is HomeWifiUpdateClient.CheckResult.UpToDate)
            assertNull(result.availableUpdate)
        }
    }

    @Test
    fun absentAndroidArtifactHasDistinctStatusAndUsesIndependentAndroidBuilds() {
        val client = updateClient()
        val macOnly = manifest().copy(version = "4.10.0", buildNumber = 4100, minAllowedBuild = 4000,
            artifacts = UpdateManifest.Artifacts())
        UpdateHub(manifest = { it.sendManifest(sign(macOnly)) }).use { hub ->
            val result = client.checkForUpdate(hub.credentials)
            assertTrue(result is HomeWifiUpdateClient.CheckResult.NoRelease)
            assertNull(result.availableUpdate)
        }

        val apk = checkNotNull(manifest().artifacts.androidApk)
        val combined = macOnly.copy(artifacts = UpdateManifest.Artifacts(apk.copy(buildNumber = 15, version = "0.2.0")))
        val verified = verifier.verifyManifest(sign(combined), CURRENT_BUILD, NOW)
        assertEquals("0.2.0", verified.manifest.androidVersion)
        assertThrows(Ed25519UpdateVerifier.AlreadyInstalled::class.java) {
            verifier.verifyManifest(sign(combined), 15L, NOW)
        }
        rejections(Reason.ROLLBACK) { verifier.verifyManifest(sign(combined), 16L, NOW) }
    }

    @Test
    fun ordinaryApkDownloadStreamsThroughOneGetWithoutRange() {
        val client = updateClient()
        UpdateHub(manifest = { it.sendManifest(sign(manifest())) }, artifact = {
            it.sendRange(apk, it.requestedRange(apk))
        }).use { hub ->
            val update = checkNotNull(client.checkForUpdate(hub.credentials).availableUpdate)
            assertArrayEquals(apk, client.downloadVerifiedApk(hub.credentials, update, folder.root).file.readBytes())
            assertEquals(listOf(Request(null, null, null)), hub.artifactRequests)
        }
    }

    @Test
    fun refusesChangedEtagWithoutPublishingPartialApk() {
        val client = updateClient()
        val signed = sign(manifest())
        UpdateHub(manifest = { it.sendManifest(signed) }, artifact = { exchange ->
            val range = exchange.requestedRange(apk)
            exchange.sendRange(apk, range, dropAfter = 23_711.takeIf { range.first == 0 },
                tag = if (range.first == 0) ARTIFACT_ETAG else "\"replacement\"")
        }).use { hub ->
            val update = checkNotNull(client.checkForUpdate(hub.credentials).availableUpdate)
            assertThrows(HomeWifiUpdateClient.InvalidTransfer::class.java) {
                client.downloadVerifiedApk(hub.credentials, update, folder.root)
            }
            assertTrue(folder.root.resolve("updates").list().orEmpty().isEmpty())
            assertEquals(2, hub.artifactRequests.size)
        }
    }

    @Test
    fun retriesThreeTimesAndDoesNotPublishAfterHttpFailure() {
        val backoff = mutableListOf<Long>()
        val client = updateClient() { backoff += it }
        val signed = sign(manifest())
        UpdateHub(manifest = { it.sendManifest(signed) }, artifact = { it.sendResponseHeaders(503, -1) }).use { hub ->
            val update = checkNotNull(client.checkForUpdate(hub.credentials).availableUpdate)
            val error = assertThrows(HubSyncClient.HttpFailure::class.java) {
                client.downloadVerifiedApk(hub.credentials, update, folder.root)
            }
            assertEquals(503, error.status)
            assertEquals(listOf(200L, 400L, 800L), backoff)
            assertEquals(4, hub.artifactRequests.size)
            assertTrue(folder.root.resolve("updates").list().orEmpty().isEmpty())
        }
    }

    @Test
    fun rejectsArtifactWithValidRangesAndWrongDigestBeforeAtomicPublish() {
        val alteredApk = apk.copyOf().apply { this[0] = (first().toInt() xor 1).toByte() }
        val client = updateClient()
        val signed = sign(manifest())
        UpdateHub(manifest = { it.sendManifest(signed) }, artifact = { it.sendRange(alteredApk, it.requestedRange(alteredApk)) }).use { hub ->
            val update = checkNotNull(client.checkForUpdate(hub.credentials).availableUpdate)
            val directory = folder.newFolder("updates")
            val previous = directory.resolve(UPDATE_APK_NAME).apply { writeText("previous APK") }
            rejections(Reason.APK) { client.downloadVerifiedApk(hub.credentials, update, folder.root) }
            assertEquals("previous APK", previous.readText())
            assertEquals(listOf(UPDATE_APK_NAME), directory.list()?.toList())
        }
    }

    @Test
    fun rejectsWrongPackageOversizedApkAndMissingPlatformMetadata() {
        val valid = apkMetadata()
        for (metadata in listOf(valid.copy(packageName = "other.app"), valid.copy(bytes = MAX_UPDATE_APK_BYTES + 1))) {
            rejections(Reason.MANIFEST) { verifier.verifyManifest(sign(withApk(metadata)), CURRENT_BUILD, NOW) }
        }
        val raw = vaultJson.encodeToString(manifest()).replace(",\"packageName\":\"${BuildConfig.APPLICATION_ID}\"", "")
        rejections(Reason.MANIFEST) {
            verifier.verifyManifest(sign(manifest(), rawManifest = raw), CURRENT_BUILD, NOW)
        }
    }

    @Test
    fun rejectsApkArchiveWithDifferentIdentityVersionOrCurrentSigners() {
        val declared = apkMetadata()
        val archive = ApkIdentity(declared.packageName, declared.buildNumber, declared.version, setOf("fixture-signer"))
        val installed = archive.copy(buildNumber = CURRENT_BUILD)
        requireMatchingApk(declared, installed, archive)
        for (candidate in listOf(null, archive.copy(packageName = "other.app"), archive.copy(version = "other"),
            archive.copy(buildNumber = declared.buildNumber + 1), archive.copy(signers = emptySet()),
            archive.copy(signers = setOf("different")), archive.copy(signers = setOf("fixture-signer", "extra")))) {
            rejections(Reason.APK) { requireMatchingApk(declared, installed, candidate) }
        }
        rejections(Reason.APK) { requireMatchingApk(declared, archive, archive) }
    }

    @Test
    fun refusesStaleOfferAfterTokenOrVaultKeyChangesAtSameOrigin() {
        val client = updateClient()
        UpdateHub(manifest = { it.sendManifest(sign(manifest())) }).use { hub ->
            val update = checkNotNull(client.checkForUpdate(hub.credentials).availableUpdate)
            val origin = hub.credentials.baseUrl
            for (changed in listOf(
                HubConnection.fromInput(origin, "rotated-token", TEST_KEY_HEX),
                HubConnection.fromInput(origin, hub.credentials.token, "01".repeat(32)),
            )) {
                assertThrows(HomeWifiUpdateClient.InvalidTransfer::class.java) {
                    client.downloadVerifiedApk(changed, update, folder.root)
                }
            }
            assertTrue(hub.artifactRequests.isEmpty())
        }
    }

    private fun updateClient(clock: () -> Long = { NOW }, backoff: (Long) -> Unit = Thread::sleep) =
        HomeWifiUpdateClient(verifier, CURRENT_BUILD, { _, _ -> },
            connect = ::openLoopbackFixture, nowUnix = clock, backoff = backoff)

    private fun apkMetadata() = checkNotNull(manifest().artifacts.androidApk)
    private fun withApk(artifact: UpdateManifest.Apk) = manifest().copy(artifacts = UpdateManifest.Artifacts(artifact))

    private fun manifest() = UpdateManifest(
        schemaVersion = 1,
        version = "4.9.0",
        buildNumber = 15,
        minAllowedBuild = 12,
        publishedAt = NOW,
        expiresAt = EXPIRES_AT,
        artifacts = UpdateManifest.Artifacts(
            UpdateManifest.Apk(
                UPDATE_APK_NAME, hex.formatHex(MessageDigest.getInstance("SHA-256").digest(apk)), apk.size.toLong(),
                buildNumber = 15, version = "0.3.1", packageName = BuildConfig.APPLICATION_ID, minAllowedBuild = 12,
            ),
        ),
    )

    private fun sign(
        manifest: UpdateManifest,
        publicKey: String = PUBLIC_KEY_1,
        seed: String = SEED_1,
        domain: ByteArray = "AVU1-MANIFEST-v1\u0000".encodeToByteArray(),
        padding: Int = 0,
        rawManifest: String = vaultJson.encodeToString(manifest),
    ): UpdateEnvelope {
        val bytes = rawManifest.encodeToByteArray() + ByteArray(padding) { ' '.code.toByte() }
        val privateKey = KeyFactory.getInstance("Ed25519").generatePrivate(
            PKCS8EncodedKeySpec(hex.parseHex("302e020100300506032b657004220420" + seed)),
        )
        val signature = Signature.getInstance("Ed25519").apply {
            initSign(privateKey)
            update(domain)
            update(bytes)
        }.sign()
        return UpdateEnvelope(Base64.getEncoder().encodeToString(bytes), hex.formatHex(signature), publicKey)
    }

    private fun verifyVector(keyHex: String, messageHex: String, signatureHex: String) {
        val key = hex.parseHex(keyHex)
        val message = hex.parseHex(messageHex)
        val signature = hex.parseHex(signatureHex)
        assertTrue(Ed25519UpdateVerifier.verifySignature(key, message, signature))
        assertFalse(Ed25519UpdateVerifier.verifySignature(key, message + 0.toByte(), signature))
    }

    private fun rejections(reason: Reason, block: () -> Unit) {
        val rejected = assertThrows(Ed25519UpdateVerifier.Rejected::class.java) { block() }
        assertEquals(reason, rejected.reason)
    }

    private class UpdateHub(
        manifest: (HttpExchange) -> Unit,
        artifact: (HttpExchange) -> Unit = { it.sendResponseHeaders(404, -1) },
    ) : Closeable {
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val credentials = HubConnection.fromInput("https://127.0.0.1:${server.address.port}", "test-update-token", TEST_KEY_HEX)
        val authorizations = CopyOnWriteArrayList<String>()
        val manifestRequests = CopyOnWriteArrayList<Request>()
        val artifactRequests = CopyOnWriteArrayList<Request>()

        init {
            route("/v1/updates/manifest", manifestRequests, manifest)
            route("/v1/updates/artifacts/$UPDATE_APK_NAME", artifactRequests, artifact)
            server.start()
        }

        private fun route(path: String, requests: MutableList<Request>, handler: (HttpExchange) -> Unit) {
            server.createContext(path) { exchange ->
                exchange.use {
                    val headers = exchange.requestHeaders
                    val authorization = headers.getFirst("Authorization").orEmpty()
                    authorizations += authorization
                    requests += Request(headers.getFirst("If-None-Match"), headers.getFirst("Range"), headers.getFirst("If-Range"))
                    if (authorization == "Bearer test-update-token" && exchange.requestMethod == "GET") {
                        handler(exchange)
                    } else {
                        exchange.sendResponseHeaders(401, -1)
                    }
                }
            }
        }

        override fun close() = server.stop(0)
    }

    private data class Request(val ifNoneMatch: String?, val range: String?, val ifRange: String?)

    private fun HttpExchange.sendManifest(envelope: UpdateEnvelope) {
        val bytes = vaultJson.encodeToString(envelope).encodeToByteArray()
        responseHeaders.set("ETag", MANIFEST_ETAG)
        sendResponseHeaders(200, bytes.size.toLong())
        responseBody.write(bytes)
    }

    private fun HttpExchange.requestedRange(bytes: ByteArray): IntRange {
        val header = requestHeaders.getFirst("Range") ?: return bytes.indices
        val (start, end) = header.removePrefix("bytes=").split("-")
        return start.toInt()..(end.toIntOrNull() ?: bytes.lastIndex)
    }

    private fun HttpExchange.sendRange(bytes: ByteArray, range: IntRange, dropAfter: Int? = null, tag: String = ARTIFACT_ETAG) {
        responseHeaders.set("ETag", tag)
        val partial = requestHeaders.getFirst("Range") != null
        if (partial) responseHeaders.set("Content-Range", "bytes ${range.first}-${range.last}/${bytes.size}")
        if (dropAfter != null) responseHeaders.set("Connection", "close")
        val length = range.last - range.first + 1
        sendResponseHeaders(if (partial) 206 else 200, length.toLong())
        responseBody.write(bytes, range.first, dropAfter ?: length)
        responseBody.flush()
    }

    private companion object {
        val hex: HexFormat = HexFormat.of()
        const val CHUNK_BYTES = 64 * 1024
        const val CURRENT_BUILD = 14L
        const val NOW = 1796545000L
        const val EXPIRES_AT = 1799137000L
        const val PUBLIC_KEY_1 = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"
        const val SEED_1 = "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"
        const val PUBLIC_KEY_2 = "3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c"
        const val SEED_2 = "4ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb"
        const val MANIFEST_ETAG = "\"manifest-15\""
        const val ARTIFACT_ETAG = "\"apk-15\""
    }
}
