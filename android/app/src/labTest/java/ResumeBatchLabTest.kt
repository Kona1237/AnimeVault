package pl.jankonkol.animevault

import android.content.ContentResolver
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.test.InstrumentationTestCase
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import pl.jankonkol.animevault.ResumeBatch.Choice
import pl.jankonkol.animevault.data.EncryptedPortable
import pl.jankonkol.animevault.ui.writeDocument

class ResumeBatchLabTest : InstrumentationTestCase() {
    private val context by lazy { instrumentation.targetContext }
    private val store by lazy { context.getSharedPreferences(ResumeTransfer.STORE, 0) }
    private val control by lazy { context.filesDir.resolve("resume41.run") }
    private val token by lazy { control.readLines()[0].also { check(ResumeNative.valid(it)) } }
    private val saf by lazy { control.readLines()[1] == "saf" }
    private val wire by lazy { context.filesDir.resolve("resume41-$token.avbatch") }
    private val receipt by lazy { context.filesDir.resolve("resume41-$token.receipt") }
    private val filename by lazy { "41" + control.readLines()[2].also { check(it.matches(Regex("[0-9a-f]{6}"))) } + ".avbatch" }
    private val password = "Synthetic-fixture-only-41".toCharArray()
    private val remote = ResumeOptions("ja", "off", true)
    private val local = ResumeOptions("pl", "en", false)
    private val indices = 0 until 100
    private fun id(n: Int) = token.dropLast(4) + n.toString(16).padStart(4, '0')
    private fun grant(n: Int) = checkNotNull(ResumeTransfer.authorized(context, id(n), true, 7))
    private fun session() = checkNotNull(ResumeTransfer.batch(context, true))
    private fun sent(n: Int) = 10_000L + n * 37
    private fun prior(n: Int) = 90_000L + n
    private fun sendMask(n: Int) = n % 8
    private fun receiveMask(n: Int) = n / 8 % 8
    private fun keep(n: Int) = n < 30 && n % 2 == 0
    private fun choices() = indices.associate { id(it) to if (keep(it)) Choice.Keep else Choice.Import(receiveMask(it)) }
    private fun options(mask: Int, fallback: ResumeOptions = ResumeOptions()) = ResumeOptions(
        if (mask and 1 != 0) remote.audio else fallback.audio,
        if (mask and 2 != 0) remote.captions else fallback.captions,
        if (mask and 4 != 0) remote.described else fallback.described,
    )

    private fun status(line: String) {
        instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\nB41 $line\n") })
    }

    private fun phase(name: String, peer: Boolean, block: () -> Unit) {
        check(Build.VERSION.SDK_INT == 37)
        check(context.packageName == "pl.jankonkol.animevault.lab" + if (peer) ".peer" else "")
        val dir = context.cacheDir.resolve("resume41-$token-$name")
        check(dir.mkdir())
        val events = LocalEvents(dir, limit = 2048)
        Telemetry.installForTest(events)
        try {
            // Rotate before the measured operations and scan every surviving generation.
            repeat(21) { Telemetry.flush() }
            block()
        } finally {
            Telemetry.stop()
            check(events.await())
        }
        val files = checkNotNull(dir.resolve("telemetry").listFiles())
        check(files.map { it.name }.toSet() == setOf("events.jsonl", "events.1.jsonl", "events.2.jsonl"))
        val schema = Regex("""\{"ts":"[0-9T:.Z-]+","event":"(SAMPLE|EXPORT|IMPORT|SAVE|READ|START)","module":"android","status":"(OK|ERROR)","error_code":"(NONE|IO|INVALID|UNEXPECTED)","duration_ms":[0-9]+,"cpu_ms":[0-9]+,"peak_rss":[0-9]+,"dropped":0,"session_id":"([a-f0-9-]{36})"\}""")
        val sessions = mutableSetOf<String>()
        val seen = files.flatMap { file ->
            check(file.length() > 0)
            file.readLines().map { line ->
                val match = checkNotNull(schema.matchEntire(line))
                val session = match.groupValues[4]
                check(ResumeNative.valid(session) && !line.contains(token.dropLast(4), true))
                check(!line.contains(password.concatToString()) && !line.contains("://"))
                sessions.add(session)
                match.groupValues[1] to match.groupValues[2]
            }
        }
        check(sessions.size == 1)
        when (name) {
            "send" -> check(("EXPORT" to "OK") in seen)
            "deny" -> check(("IMPORT" to "ERROR") in seen && ("IMPORT" to "OK") in seen && ("SAVE" to "OK") !in seen)
            "reopen" -> check(("READ" to "OK") in seen)
            "accept" -> check(("IMPORT" to "OK") in seen && seen.count { it == ("SAVE" to "OK") } == 1)
        }
        status("phase=$name generations=3 privacy=OK")
    }

    private fun digest(): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256")
        for ((key, value) in store.all.toSortedMap()) {
            hash.update(key.encodeToByteArray())
            hash.update((value as String).encodeToByteArray())
        }
        return hash.digest()
    }

    private fun saveReceipt() {
        check(!receipt.exists())
        DataOutputStream(receipt.outputStream()).use {
            it.writeInt(Process.myPid())
            it.write(digest())
        }
    }

    private fun verifyReceipt() {
        DataInputStream(receipt.inputStream()).use {
            check(it.readInt() != Process.myPid())
            val before = ByteArray(32)
            it.readFully(before)
            check(it.read() == -1 && before.contentEquals(digest()))
        }
        check(receipt.delete())
    }

    private fun noWrites(block: () -> Unit) {
        instrumentation.waitForIdleSync()
        fun aliases() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.aliases().toList().toSet()
        val keys = aliases()
        val before = store.all.toMap()
        val writes = AtomicInteger()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> writes.incrementAndGet() }
        store.registerOnSharedPreferenceChangeListener(listener)
        try {
            block()
            instrumentation.waitForIdleSync()
            check(writes.get() == 0 && before == store.all && keys == aliases())
        } finally { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private fun pick(create: Boolean, cancel: Boolean = false, action: (Uri) -> Unit) {
        val picker = instrumentation.startActivitySync(Intent(context, ResumeDocumentLabActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ResumeDocumentLabActivity
        try {
            val mode = if (cancel) "CANCEL" else if (create) "CREATE" else "OPEN"
            status("picker=$mode file=$filename")
            instrumentation.runOnMainSync { picker.launch(if (create) filename else null) }
            val uri = picker.awaitSelection()
            if (cancel) check(uri == null)
            else {
                check(uri != null && uri.scheme == ContentResolver.SCHEME_CONTENT)
                action(uri)
            }
        } finally {
            instrumentation.runOnMainSync { picker.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    fun testSend() = phase("send", false) {
        check(!wire.exists() && !receipt.exists() && indices.none { store.contains(id(it)) })
        indices.forEach { grant(it).checkpoint(sent(it), remote) }
        check(store.edit().commit())
        val batch = session()
        check(batch.available().containsAll(indices.map(::id)))
        val packet = batch.export(indices.associate { id(it) to sendMask(it) }, password)
        check(packet.decodeToString(0, 8) == "AVBAT01\n" && !packet.decodeToString().contains(token.dropLast(4)))
        check(packet.size == 52 + indices.sumOf { if (sendMask(it) == 0) 60L else 85L }.toInt())
        if (saf) pick(true) { writeDocument(context.contentResolver, it, packet) }
        else wire.writeBytes(packet)
        saveReceipt()
        status("exported=100")
    }

    fun testDeny() = phase("deny", true) {
        check(!receipt.exists() && (0..100).none { store.contains(id(it)) })
        if (saf) {
            noWrites { pick(false, true) { error("Unexpected URI") } }
            check(!wire.exists())
            pick(false) { uri ->
                checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                    val bytes = ByteArray(EncryptedPortable.BATCH_LIMIT + 52)
                    var size = 0
                    while (size < bytes.size) {
                        val n = input.read(bytes, size, bytes.size - size)
                        if (n < 0) break
                        check(n > 0)
                        size += n
                    }
                    check(input.read() == -1)
                    wire.writeBytes(bytes.copyOf(size))
                }
            }
        }
        val bytes = wire.readBytes()
        fun preview(batch: ResumeBatch = session()) = batch.preview(password) { bytes.inputStream() }
        noWrites {
            check(ResumeTransfer.batch(context, false) == null)
            check(runCatching { session().preview(password) { throw IOException() } }.exceptionOrNull() is IOException)
            for (bad in listOf(bytes.copyOf(bytes.lastIndex), bytes.clone().also { it[40] = (it[40].toInt() xor 1).toByte() })) {
                check(runCatching { session().preview(password) { bad.inputStream() } }.exceptionOrNull() is IllegalArgumentException)
            }
            val rejected = preview()
            rejected.reject()
            check(runCatching { rejected.approve(choices()) }.exceptionOrNull() is IllegalStateException)
            val batch = session()
            val revoked = preview(batch)
            batch.revoke()
            check(runCatching { revoked.approve(choices()) }.exceptionOrNull() is IllegalStateException)
        }
        repeat(30) { grant(it).checkpoint(prior(it), local) }
        grant(100).checkpoint(456, local)
        check(store.edit().commit())
        val stale = preview()
        grant(28).checkpoint(777, local)
        check(store.edit().commit())
        saveReceipt()
        noWrites {
            check(runCatching { stale.approve(choices()) }.exceptionOrNull() is IllegalStateException)
            check(grant(28).position() == 777L)
            val pending = preview()
            var steps = 0
            check(runCatching {
                pending.approve(choices()) { if (++steps == 86) throw CancellationException() }
            }.exceptionOrNull() is CancellationException)
            check(steps == 86)
            check(preview().items.size == 100) // Leave an unapproved review at process exit.
        }
        status("denied=3 damaged=2 io=1 stale=1 interrupted=1 writes=0")
    }

    private fun verifyResults() {
        indices.forEach { n ->
            val start = if (n < 30) local else ResumeOptions()
            val expected = if (keep(n)) (if (n == 28) 777L else prior(n)) to local
                else sent(n) to options(sendMask(n) and receiveMask(n), start)
            check(grant(n).snapshot() == expected)
        }
        check(grant(100).snapshot() == (456L to local))
    }

    fun testAccept() = phase("accept", true) {
        verifyReceipt()
        val review = session().preview(password) { wire.inputStream() }
        check(review.items.size == 100 && review.items.count { it.conflict } == 30)
        review.items.forEachIndexed { n, item ->
            check(item.id == id(n) && item.conflict == (n < 30))
            check(item.incoming == ResumeBatch.Point(sent(n), options(sendMask(n))))
            val expected = if (n < 30) ResumeBatch.Point(if (n == 28) 777L else prior(n), local) else null
            check(item.local == expected)
        }
        val before = store.all.toMap()
        check(review.approve(choices()) == 85)
        val changed = indices.filter { before[id(it)] != store.getString(id(it), null) }
        check(changed == indices.filterNot(::keep))
        noWrites { check(runCatching { review.approve(choices()) }.exceptionOrNull() is IllegalStateException) }
        verifyResults()
        saveReceipt()
        status("restart=OK reviewed=100 conflicts=30 kept=15 replaced=15 inserted=70")
    }

    fun testReopen() = phase("reopen", true) {
        verifyReceipt()
        Telemetry.trace(Event.READ) { verifyResults() }
        status("restart=OK checked=100 lost=0")
    }

    fun testSender() = phase("sender", false) {
        verifyReceipt()
        indices.forEach { check(grant(it).snapshot() == (sent(it) to remote)) }
        status("restart=OK source=100")
    }

    fun testClean() {
        val peer = context.packageName.endsWith(".peer")
        phase(if (peer) "cleanPeer" else "cleanLab", peer) {
            check(!receipt.exists())
            val edit = store.edit()
            for (n in 0..(if (peer) 100 else 99)) edit.remove(id(n))
            check(edit.commit())
            if (wire.exists()) check(wire.delete())
            check(control.delete())
        }
    }
}
