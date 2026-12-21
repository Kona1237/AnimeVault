package pl.jankonkol.animevault

import android.test.InstrumentationTestCase
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import pl.jankonkol.animevault.crypto.Avs1Crypto
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.CatalogRequest

class VaultJourneyTest : InstrumentationTestCase() {
    private val context get() = instrumentation.targetContext.also { check(it.packageName.endsWith(".lab")) }
    private val root get() = context.filesDir.resolve("journeys")
    private val session get() = root.resolve(UUID.fromString(root.resolve("active").readText()).toString())
    internal val credentials = HubConnection.fromInput("https://fixture.invalid", "synthetic", "12".repeat(32))
    private val marker = "FixtureJourneyPrivate"

    internal inner class Transport {
        var online = false
        var snapshot = HubBundlePayload()
        var revision = 1uL
        var posted = byteArrayOf()
        var uploads = 0
        var firstUpload = byteArrayOf()
        val envelopes = mutableMapOf<ULong, ByteArray>()

        fun client(repo: LocalVaultRepository) = HubSyncClient(repo, connect = { url ->
            object : HttpURLConnection(url) {
                val body = ByteArrayOutputStream()
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
                override fun getOutputStream() = body
                override fun getHeaderField(name: String?) = null
                override fun getResponseCode(): Int = when (url.path) {
                    "/v1/avk" -> 404
                    "/v1/bundle", "/v1/health" -> 200
                    "/v1/delta" -> {
                        posted = body.toByteArray()
                        if (!online) throw IOException("offline")
                        val opened = Avs1Crypto.open(credentials.masterKey, posted, Avs1Crypto.Kind.CLIENT_DELTA)
                        val delta = vaultJson.decodeFromString<ClientDeltaPayload>(opened.payload.decodeToString())
                        snapshot = delta.applyTo(snapshot)
                        revision++
                        if (uploads==0) firstUpload=posted
                        uploads++
                        201
                    }
                    else -> error("Unexpected route")
                }
                override fun getInputStream() = if (url.path == "/v1/health") {
                    vaultJson.encodeToString(HubSyncClient.Health("ok", "hub", revision)).byteInputStream()
                } else envelopes.getOrPut(revision) {
                    Avs1Crypto.seal(
                        credentials.masterKey,
                        Avs1Crypto.Header(Avs1Crypto.Kind.HUB_BUNDLE, revision, 1700000000u, "fixture-hub"),
                        vaultJson.encodeToString(snapshot).encodeToByteArray(),
                        version = Avs1Crypto.VERSION_V2,
                    )
                }.inputStream()
            }
        }, backoff = {})
    }

    private lateinit var events: LocalEvents
    private fun scan(dir: java.io.File, status: String) {
        Telemetry.stop()
        assertTrue(events.await())
        val files = dir.resolve("telemetry").listFiles()!!.filter { it.extension == "jsonl" }
        assertTrue(files.isNotEmpty())
        val records = files.flatMap { it.readLines() }
        assertTrue(records.any { "\"event\":\"SYNC\"" in it && "\"status\":\"$status\"" in it })
        assertFalse(records.any { marker in it || dir.path in it || "fixture.invalid" in it || credentials.token in it || "12".repeat(32) in it })
    }

    fun testOffline() {
        root.mkdirs()
        root.resolve("active").writeText(UUID.randomUUID().toString())
        val dir = session
        check(dir.mkdir())
        dir.resolve("pid").writeText(android.os.Process.myPid().toString())
        events = LocalEvents(dir)
        Telemetry.installForTest(events)
        val repo = LocalVaultRepository(dir.resolve("first"))
        val source = "1234\t2026\t12\t$marker".encodeToByteArray()
        val catalog = OfflineCatalog(source) { throw IOException() }
        runBlocking {
            CatalogRequest(listOf("Journey"), true, 1).load(catalog::search, { error("Network") }) {
                assertEquals(1, repo.addCatalogEntries(it.rows))
            }
        }
        assertTrue(repo.incrementEpisode(repo.search(marker).single().id))
        val hub = Transport()
        try {
            Telemetry.trace(Event.SYNC) { hub.client(repo).sync(credentials, false) }
            fail("Offline upload acknowledged")
        } catch (_: IOException) {
            assertTrue(hub.posted.isNotEmpty())
            dir.resolve("retry").writeBytes(hub.posted)
        }
        assertTrue(repo.views.value.pendingDeltaCount > 0)
        scan(dir, "ERROR")
    }

    fun testResume() {
        val dir = session
        assertFalse(dir.resolve("pid").readText() == android.os.Process.myPid().toString())
        events = LocalEvents(dir)
        Telemetry.installForTest(events)
        val a = LocalVaultRepository(dir.resolve("first"))
        val b = LocalVaultRepository(dir.resolve("second"))
        val hub = Transport().apply { online = true }
        val first = hub.client(a)
        val second = hub.client(b)
        assertEquals(1, a.search(marker).single().episodesWatched)
        assertEquals(1, Telemetry.trace(Event.SYNC) { first.sync(credentials, false) }.uploadedBatches)
        assertTrue(dir.resolve("retry").readBytes().contentEquals(hub.posted))
        second.sync(credentials)
        val id = b.search(marker).single().id
        assertTrue(a.incrementEpisode(id))
        assertTrue(a.incrementEpisode(id))
        assertTrue(b.incrementEpisode(id))
        assertTrue(b.setScore(id, 8))
        second.sync(credentials, false)
        first.sync(credentials)
        second.sync(credentials)
        first.sync(credentials)
        assertEquals(3, hub.uploads)
        for (file in listOf("first", "second")) {
            val repo = LocalVaultRepository(dir.resolve(file))
            val entry = repo.views.value.bundle.libraryEntries.single()
            assertEquals(3, entry.episodesWatched)
            assertEquals(8, entry.score)
            assertEquals(0, repo.views.value.pendingDeltaCount)
        }
        scan(dir, "OK")
    }
}
