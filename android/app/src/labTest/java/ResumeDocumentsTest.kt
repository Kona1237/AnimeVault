package pl.jankonkol.animevault

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.test.InstrumentationTestCase
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs
import pl.jankonkol.animevault.data.EncryptedPortable
import pl.jankonkol.animevault.ui.writeDocument

@androidx.media3.common.util.UnstableApi
class ResumeDocumentsTest : InstrumentationTestCase() {
    private val context by lazy { instrumentation.targetContext }
    private val store by lazy { context.getSharedPreferences(ResumeTransfer.STORE, 0) }
    private val runFile by lazy { context.filesDir.resolve("resume35.run") }
    private val run by lazy { runFile.readText().trim().also { check(ResumeNative.valid(it)) } }
    private val marker by lazy { context.filesDir.resolve("resume35.receipt") }
    private val media by lazy { ResumeMedia(instrumentation, run) }
    private val password = "Synthetic-35-only-fixture-78".toCharArray()
    private fun id(n: Int) = run.dropLast(4) + n.toString(16).padStart(4, '0')
    private fun grant(n: Int) = checkNotNull(ResumeTransfer.authorized(context, id(n), true))
    private fun local(n: Int) = 100L + n
    private fun filename(n: Int) = (3501 + n).toString() + ".avpos"
    private fun status(line: String) {
        instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\nSAF35 $line\n") })
    }

    private fun phase(name: String, peer: Boolean, event: Event, minimum: Int, block: () -> Unit) {
        check(context.packageName == "pl.jankonkol.animevault.lab" + if (peer) ".peer" else "")
        val dir = File(context.cacheDir, "resume35-$run-$name")
        check(dir.mkdir())
        val events = LocalEvents(dir)
        Telemetry.installForTest(events)
        try {
            block()
        } finally {
            Telemetry.stop()
            check(events.await())
        }
        val rows = dir.resolve("telemetry").listFiles()!!.filter { it.extension == "jsonl" }.flatMap { it.readLines() }
        val forbidden = listOf(run.dropLast(4), password.concatToString(), "http:", "https:", "content:",
            "storage.googleapis.com", "private32", "tracks.", "AVPOS01", ".avpos", "com.android.providers")
        check(rows.isNotEmpty() && rows.all { row ->
            forbidden.none { row.contains(it, ignoreCase = true) } && "\"dropped\":0," in row
        })
        check(rows.count { "\"event\":\"$event\"" in it && "\"status\":\"OK\"" in it } >= minimum)
        status("phase=$name privacy=OK")
    }

    // Hash the full encrypted store, including the keys, without logging any of it.
    private fun digest(): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256")
        for ((key, value) in store.all.toSortedMap()) {
            hash.update(key.encodeToByteArray())
            hash.update((value as String).encodeToByteArray())
        }
        return hash.digest()
    }

    private fun persistReceipt() {
        check(store.edit().commit())
        marker.outputStream().buffered().let { java.io.DataOutputStream(it) }.use {
            it.writeInt(Process.myPid())
            it.write(digest())
        }
    }

    private fun verifyReceipt() {
        java.io.DataInputStream(marker.inputStream()).use {
            check(it.readInt() != Process.myPid())
            val before = ByteArray(32)
            it.readFully(before)
            check(it.read() == -1 && before.contentEquals(digest()))
        }
        status("restart=OK unchanged=OK")
    }

    private fun withPicker(block: (ResumeDocumentLabActivity) -> Unit) {
        val picker = instrumentation.startActivitySync(Intent(context, ResumeDocumentLabActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ResumeDocumentLabActivity
        try {
            block(picker)
        } finally {
            instrumentation.runOnMainSync { picker.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    private fun select(picker: ResumeDocumentLabActivity, grant: ResumeTransfer, n: Int, create: Boolean, cancel: Boolean = false): Uri? {
        val filename = filename(n)
        val action = if (create) "CREATE" else "OPEN"
        status("wait=$action file=$filename cancel=" + if (cancel) "1" else "0")
        instrumentation.runOnMainSync { picker.launch(if (create) filename else null) }
        val uri = picker.awaitSelection()
        instrumentation.waitForIdleSync()
        check((uri == null) == cancel)
        return grant.selected(uri)
    }

    fun testSend() = phase("send", false, Event.EXPORT, 20) {
        check(!marker.exists())
        for (n in 0..19) {
            check(!store.contains(id(n)))
            val observed = media.play(n, null)
            check(grant(n).position() == observed)
        }
        withPicker { picker ->
            for (n in 0..19) {
                val grant = grant(n)
                val packet = grant.export(password)
                check(packet.size == EncryptedPortable.RESUME_WIRE_SIZE)
                check(packet.decodeToString(0, 8) == "AVPOS02\n")
                check(!packet.decodeToString().contains(run.dropLast(4)))
                val uri = checkNotNull(select(picker, grant, n, true))
                Telemetry.trace(Event.SAVE) { writeDocument(context.contentResolver, uri, packet) }
            }
        }
        persistReceipt()
        status("sent=20")
    }

    fun testSenderReopen() = phase("sender", false, Event.SAMPLE, 1) {
        verifyReceipt()
        for (n in 0..19) check(grant(n).position() in media.target(n)..(media.target(n) + 1000))
        Telemetry.flush()
    }

    private fun preview(n: Int, grant: ResumeTransfer, uri: Uri): ResumeConsent.Review {
        val before = store.all.toMap()
        val decision = grant.preview(password) { checkNotNull(context.contentResolver.openInputStream(uri)) }
        check(before == store.all && decision.localMs == local(n))
        check(checkNotNull(decision.incomingMs) in media.target(n)..(media.target(n) + 1000))
        check(decision.resultMs == decision.incomingMs && decision.changes)
        return decision
    }

    fun testDeny() = phase("deny", true, Event.IMPORT, 20) {
        check(!marker.exists())
        for (n in 0..20) {
            check(!store.contains(id(n)))
            grant(n).checkpoint(local(n))
        }
        val before = store.all.toMap()
        withPicker { picker ->
            repeat(10) { n ->
                val grant = grant(n)
                val packet = if (n < 5) grant.export(password) else null
                var providerCalls = 0
                select(picker, grant, 30 + n, create = packet != null, cancel = true)?.let { uri ->
                    providerCalls++
                    if (packet == null) grant.preview(password) { checkNotNull(context.contentResolver.openInputStream(uri)) }
                    else writeDocument(context.contentResolver, uri, packet)
                }
                check(providerCalls == 0)
                check(before == store.all)
            }
            status("cancel=10 writes=0")
            for (n in 19 downTo 0) {
                val grant = grant(n)
                val decision = preview(n, grant, checkNotNull(select(picker, grant, n, false)))
                if (n >= 10) {
                    grant.revoke()
                    var opened = false
                    check(runCatching { grant.preview(password) { opened = true; error("revoked") } }
                        .exceptionOrNull() is IllegalStateException && !opened)
                    check(runCatching { grant.export(password) }.exceptionOrNull() is IllegalStateException)
                    check(runCatching { grant.checkpoint(900) }.exceptionOrNull() is IllegalStateException)
                    check(runCatching { grant.previewDelete() }.exceptionOrNull() is IllegalStateException)
                } else decision.reject()
                check(runCatching { decision.approve() }.exceptionOrNull() is IllegalStateException)
                check(before == store.all)
            }
        }
        persistReceipt()
        status("revoked=10 rejected=10 writes=0")
    }

    fun testAccept() = phase("accept", true, Event.IMPORT, 20) {
        verifyReceipt()
        withPicker { picker ->
            for (n in 19 downTo 0) {
                val before = store.all.toMap()
                val grant = grant(n)
                val decision = preview(n, grant, checkNotNull(select(picker, grant, n, false)))
                check(decision.approve())
                check(grant.position() == decision.incomingMs)
                check(before - id(n) == store.all - id(n))
            }
        }
        val before = store.all.toMap()
        val deletion = grant(20).previewDelete()
        check(deletion.localMs == local(20) && deletion.resultMs == null && before == store.all)
        check(deletion.approve() && before - id(20) == store.all)
        persistReceipt()
        status("accepted=20 deleted=1")
    }

    fun testReopen() = phase("reopen", true, Event.PLAYBACK, 20) {
        verifyReceipt()
        check(!store.contains(id(20)))
        for (n in 0..19) {
            val expected = grant(n).position()
            check(expected in media.target(n)..(media.target(n) + 1000))
            val observed = media.play(n, expected)
            status("resume=" + (n + 1) + " ext=" + media.ext(n) + " deltaMs=" + abs(observed - expected) + " foreign=0")
        }
        status("resumed=20")
    }

    fun testClean() {
        check(context.packageName in setOf("pl.jankonkol.animevault.lab", "pl.jankonkol.animevault.lab.peer"))
        check(marker.isFile)
        val before = store.all.toMap()
        val synthetic = (0..20).map(::id).toSet()
        check(synthetic.count { it in before } == 20)
        val edit = store.edit()
        synthetic.forEach { edit.remove(it) }
        check(edit.commit() && store.all == before - synthetic)
        check(marker.delete() && runFile.delete())
    }
}
