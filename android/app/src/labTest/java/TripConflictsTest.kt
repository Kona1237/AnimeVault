package pl.jankonkol.animevault

import android.test.InstrumentationTestCase
import java.io.File
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import pl.jankonkol.animevault.crypto.Avs1Crypto
import pl.jankonkol.animevault.data.*

/** One method per process. Only the authenticated Hub bundle moves between app sandboxes. */
class TripConflictsTest : InstrumentationTestCase() {
    private val fixture = VaultJourneyTest()
    private val key get() = fixture.credentials.masterKey
    private val context get() = instrumentation.targetContext
    private val peer get() = when (context.packageName) {
        "pl.jankonkol.animevault.lab" -> false
        "pl.jankonkol.animevault.lab.peer" -> true
        else -> error("Expected an isolated lab")
    }
    private val wire get() = context.filesDir.resolve("trip29.avs1")
    private val marker = "PrivateTrip29"
    private val ids = 1..100

    private fun seed(n: Int) = LibraryEntry(
        "trip-$n", "$marker $n", 900000L + n, LibraryStatus.WATCHING,
        episodesWatched = n % 8, totalEpisodes = 12, notes = "$marker-note-$n",
        trailerUrl = "https://trip.invalid/$marker/$n",
    )

    // Each client leads on 50 items. The other client's independent score must survive.
    private fun leads(n: Int, isPeer: Boolean) = (n % 2 == 0) == isPeer
    private fun score(n: Int) = 1 + n % 10

    private fun verifyRows(bundle: HubBundlePayload, primaryEdited: Boolean, peerEdited: Boolean) {
        val rows = bundle.libraryEntries
        check(rows.size == ids.count())
        val byId = rows.associateBy { it.id }
        check(byId.size == rows.size && rows.distinctBy { it.malId }.size == rows.size)
        for (n in ids) {
            val base = seed(n)
            val actual = checkNotNull(byId[base.id])
            val leaderEdited = if (leads(n, true)) peerEdited else primaryEdited
            val scored = if (leads(n, true)) primaryEdited else peerEdited
            val advance = if (leaderEdited) 2 else if (scored) 1 else 0
            check(actual.copy(lastModified = null) == base.copy(
                episodesWatched = base.episodesWatched + advance,
                score = if (scored) score(n) else null,
            ))
        }
    }

    private fun publish(bundle: HubBundlePayload, revision: ULong) {
        wire.writeBytes(Avs1Crypto.seal(
            key, Avs1Crypto.Header(Avs1Crypto.Kind.HUB_BUNDLE, revision, 1700000000u, "fixture-hub"),
            vaultJson.encodeToString(bundle).encodeToByteArray(),
        ))
    }

    private fun phase(round: Int, expectedPeer: Boolean? = null) {
        val isPeer = peer
        check(expectedPeer == null || expectedPeer == isPeer)
        if (round == 0 && !isPeer) {
            publish(HubBundlePayload(
                libraryEntries = ids.map(::seed), tastePatternsSummary = UUID.randomUUID().toString(),
                appliedClientSequences = emptyMap(),
            ), 1uL)
        }
        val bytes = wire.readBytes()
        val opened = Avs1Crypto.open(key, bytes, Avs1Crypto.Kind.HUB_BUNDLE)
        val revision = when {
            round == 0 || round == 1 && !isPeer -> 1uL
            round == 1 -> 2uL
            else -> 3uL
        }
        check(opened.header.sequence == revision && opened.header.deviceId == "fixture-hub")
        val incoming = vaultJson.decodeFromString<HubBundlePayload>(opened.payload.decodeToString())
        verifyRows(incoming, revision >= 2uL, revision >= 3uL)
        val receipts = checkNotNull(incoming.appliedClientSequences)
        check(receipts.size == revision.toInt() - 1 && receipts.values.all { it == 1uL })
        val run = UUID.fromString(checkNotNull(incoming.tastePatternsSummary)).toString()
        val dir = context.filesDir.resolve("trip29-$run")
        if (round == 0) check(dir.mkdir()) else check(dir.isDirectory)
        val state = dir.resolve("vault")
        val logDir = dir.resolve("phase-$round")
        if (round > 0) check(dir.resolve("phase-${round - 1}/done").isFile)
        check(logDir.mkdir())
        val events = LocalEvents(logDir)
        Telemetry.installForTest(events)
        try {
            val repo = LocalVaultRepository(state)
            if (round == 0) {
                check(repo.mergeBundle(key, bytes))
                for (n in ids) {
                    val id = seed(n).id
                    check(repo.incrementEpisode(id))
                    if (leads(n, isPeer)) check(repo.incrementEpisode(id))
                    else check(repo.setScore(id, score(n)))
                }
            } else {
                val before = repo.views.value
                check(before.pendingDeltaCount == if (round == 1) 100 else 0)
                if (round == 1) verifyRows(before.bundle, !isPeer, isPeer)
                val hub = fixture.Transport().also {
                    it.online = true
                    it.snapshot = incoming
                    it.revision = revision
                    it.envelopes[revision] = bytes
                }
                val result = Telemetry.trace(Event.SYNC) { hub.client(repo).sync(fixture.credentials) }
                val uploads = if (round == 1) 1 else 0
                check(result.uploadedBatches == uploads && hub.uploads == uploads)
                check(result.bundleTransfer?.downloadedBytes == bytes.size.toLong())
                check(hub.revision == revision + uploads.toULong())
                verifyRows(hub.snapshot, true, isPeer || round > 1)
                val saved = vaultJson.parseToJsonElement(state.readText()).jsonObject
                val device = saved.getValue("deviceId").jsonPrimitive.content
                check(saved.getValue("inFlight") == JsonNull)
                if (round == 1) {
                    val posted = Avs1Crypto.open(key, hub.posted, Avs1Crypto.Kind.CLIENT_DELTA)
                    check(posted.header.deviceId == device && device !in receipts && posted.header.sequence == 1uL)
                    val edits = vaultJson.decodeFromString<ClientDeltaPayload>(posted.payload.decodeToString())
                    val mutations = edits.libraryMutations.associateBy { it.animeId }
                    check(edits.libraryMutations.size == 100 && edits.libraryAdditions.isEmpty())
                    for (n in ids) {
                        val base = seed(n)
                        val edit = checkNotNull(mutations[base.id])
                        val ahead = leads(n, isPeer)
                        check(!edit.allowEpisodeDecrease)
                        check(edit.episodesWatched == base.episodesWatched + (if (ahead) 2 else 1))
                        check(edit.score == if (ahead) null else score(n))
                    }
                    publish(hub.snapshot.copy(appliedClientSequences = receipts + (device to 1uL)), hub.revision)
                } else {
                    check(receipts[device] == 1uL && saved.getValue("acknowledged").jsonArray.isEmpty())
                    check(hub.snapshot == incoming && wire.readBytes().contentEquals(bytes))
                }
            }
            val reopened = LocalVaultRepository(state).views.value
            check(reopened.lastHubSequence == revision && reopened.quarantinedDeltaCount == 0)
            check(reopened.pendingDeltaCount == if (round == 0) 100 else 0)
            verifyRows(reopened.bundle, !isPeer || round > 0, isPeer || round > 1)
            if (round >= 2) check(reopened.bundle.appliedClientSequences == receipts)
        } finally {
            Telemetry.stop()
            check(events.await())
        }
        verifyTelemetry(logDir, round)
        check(logDir.resolve("done").createNewFile())
    }

    private fun verifyTelemetry(dir: File, round: Int) {
        val lines = checkNotNull(dir.resolve("telemetry").listFiles())
            .filter { it.extension == "jsonl" }.flatMap { it.readLines() }
        val fields = setOf("ts", "event", "module", "status", "error_code", "duration_ms",
            "cpu_ms", "peak_rss", "dropped", "session_id")
        val forbidden = listOf(marker, "://", "trip.invalid", "fixture.invalid", dir.path,
            fixture.credentials.token, "12".repeat(32))
        val records = lines.map { line ->
            check(forbidden.none { it in line })
            val row = vaultJson.parseToJsonElement(line).jsonObject
            check(row.keys == fields && row.getValue("dropped").jsonPrimitive.long == 0L)
            check(row.getValue("status").jsonPrimitive.content == "OK")
            UUID.fromString(row.getValue("session_id").jsonPrimitive.content)
            Event.valueOf(row.getValue("event").jsonPrimitive.content)
        }
        check(Event.SAVE in records || round >= 2)
        check(records.count { it == Event.SYNC } == if (round == 0) 0 else 1)
    }

    fun testPreparePrimary() = phase(0, false)
    fun testPreparePeer() = phase(0, true)
    fun testFirstPrimary() = phase(1, false)
    fun testFirstPeer() = phase(1, true)
    fun testSecond() = phase(2)
    fun testThird() = phase(3)
}
