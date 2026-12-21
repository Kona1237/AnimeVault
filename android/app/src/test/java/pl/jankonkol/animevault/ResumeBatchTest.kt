package pl.jankonkol.animevault

import java.io.IOException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.ResumeBatch.Choice
import pl.jankonkol.animevault.data.EncryptedPortable

class ResumeBatchTest {
    private val password = "Synthetic-batch-only-41".toCharArray()
    private val ids = List(101) { UUID.randomUUID().toString() }
    private val options = ResumeOptions("ja", "off", true)
    private fun row(i: Int, ms: Long = i + 10L, fields: ResumeOptions = options) =
        checkNotNull(ResumeNative.checkpoint(ids[i], null, ms, fields.encode(7)))
    private fun value(i: Int, ms: Long = i + 10L) = Base64.getEncoder().encodeToString(row(i, ms))
    private val data = mutableMapOf<String, String>()
    private var publications = 0
    private var failOn: String? = null
    private fun session() = ResumeBatch(data, { data.keys }, { data[it] },
        { _, encoded -> Base64.getDecoder().decode(encoded) },
        { id, raw ->
            if (id == failOn) throw IOException()
            Base64.getEncoder().encodeToString(raw)
        },
        { _, changes -> publications++; data.putAll(changes) })
    private fun document() = EncryptedPortable.sealBatch(row(0) + row(1), password)
    private fun open(packet: ByteArray, batch: ResumeBatch = session()) =
        batch.preview(password) { packet.inputStream() }
    private val both = ids.take(2).associateWith { Choice.Import(7) }

    @Test fun boundedNativeFrameAndAuthenticatedDomain() {
        val full = ids.take(100).mapIndexed { i, _ -> row(i) }.reduce { a, b -> a + b }
        assertEquals(8500, full.size)
        assertArrayEquals(IntArray(100) { (it + 1) * 85 }, ResumeNative.batchEnds(full))
        assertNull(ResumeNative.batchEnds(full + row(100)))
        assertNull(ResumeNative.batchEnds(row(0) + row(0)))
        assertNull(ResumeNative.batchEnds(row(0) + row(1).copyOf(84)))
        assertNull(ResumeNative.batchEnds(row(0) + row(1).also { it[60] = '/'.code.toByte() }))
        assertThrows(IllegalArgumentException::class.java) { session().export(emptyMap(), password) }
        assertThrows(IllegalArgumentException::class.java) { session().export(ids.associateWith { 0 }, password) }
        val bytes = document()
        assertEquals("AVBAT01\n", bytes.decodeToString(0, 8))
        assertFalse(bytes.contentEquals(document()))
        assertFalse(bytes.decodeToString().contains(ids.first()))
        assertThrows(IllegalArgumentException::class.java) { EncryptedPortable.openResume(bytes.inputStream(), password) }
        assertThrows(IllegalArgumentException::class.java) { open(EncryptedPortable.sealResume(row(0), password)) }
        assertThrows(IllegalArgumentException::class.java) { open(EncryptedPortable.sealBatch(row(0) + row(0), password)) }
        for (index in listOf(0, 8, 24, 36, bytes.lastIndex)) {
            val broken = bytes.clone()
            broken[index] = (broken[index].toInt() xor 1).toByte()
            assertThrows(IllegalArgumentException::class.java) { open(broken) }
        }
        assertThrows(IllegalArgumentException::class.java) { open(bytes.copyOf(bytes.lastIndex)) }
        assertThrows(IllegalArgumentException::class.java) { open(bytes + 0.toByte()) }
        assertThrows(IllegalArgumentException::class.java) { open(ByteArray(8553).also { bytes.copyInto(it) }) }
        assertThrows(IllegalArgumentException::class.java) {
            session().preview("Synthetic-wrong-only-41".toCharArray()) { bytes.inputStream() }
        }
        assertEquals(0, publications)
    }

    @Test fun noPartialStateOrReusableApproval() {
        val bytes = document()
        val rejected = open(bytes)
        rejected.reject()
        assertThrows(IllegalStateException::class.java) { rejected.approve(both) }
        val batch = session()
        val revoked = open(bytes, batch)
        batch.revoke()
        assertThrows(IllegalStateException::class.java) { revoked.approve(both) }
        assertThrows(IllegalArgumentException::class.java) { open(bytes).approve(both - ids[0]) }
        assertThrows(IllegalArgumentException::class.java) { open(bytes).approve(both + (ids[2] to Choice.Keep)) }
        assertThrows(IllegalArgumentException::class.java) { Choice.Import(8) }
        failOn = ids[1]
        val failed = open(bytes)
        assertThrows(IOException::class.java) { failed.approve(both) }
        assertThrows(IllegalStateException::class.java) { failed.approve(both) }
        failOn = null
        var checks = 0
        assertThrows(CancellationException::class.java) {
            open(bytes).approve(both) { if (++checks == 3) throw CancellationException() }
        }
        assertEquals(3, checks)
        assertTrue(data.isEmpty())
        val stale = open(bytes)
        data[ids[1]] = value(1, 120)
        assertThrows(IllegalStateException::class.java) { stale.approve(both) }
        assertEquals(mapOf(ids[1] to value(1, 120)), data)
        val deleted = open(bytes)
        data.clear()
        assertThrows(IllegalStateException::class.java) { deleted.approve(both) }
        assertEquals(0, publications)
        val ready = open(bytes)
        data[ids[2]] = value(2)
        assertEquals(2, ready.approve(both))
        assertEquals(value(2), data[ids[2]])
        assertThrows(IllegalStateException::class.java) { ready.approve(both) }
        assertEquals(0, open(bytes).approve(both))
        assertEquals(1, publications)
    }

    @Test fun nativeMergeProjectsEachFieldIndependentlyAndPreservesLocalChoices() {
        val here = ResumeOptions("pl", "en", false)
        val prior = row(0, 900, here)
        for (send in 0..7) for (receive in 0..7) {
            val incoming = checkNotNull(ResumeNative.project(ids[0], row(0), send))
            val next = checkNotNull(ResumeNative.accept(ids[0], prior, incoming, receive))
            val mask = send and receive
            assertEquals(10L, ResumeNative.position(ids[0], next))
            assertEquals(ResumeOptions(
                if (mask and 1 != 0) "ja" else "pl",
                if (mask and 2 != 0) "off" else "en",
                mask and 4 != 0,
            ), ResumeOptions.fromPoint(next))
            assertArrayEquals(next, ResumeNative.update(ids[0], prior, next, -1))
        }
        assertNull(ResumeNative.accept(ids[0], prior, row(1), 7))
        assertNull(ResumeNative.accept(ids[0], prior, row(0), -1))
    }

    @Test fun failedCommitRestoresOldAndAbsentValuesUnderTheSameLock() {
        val previous = mapOf(ids[0] to "old", ids[1] to null)
        val changes = mapOf(ids[0] to "new", ids[1] to "new")
        for (throws in listOf(false, true)) {
            val state = mutableMapOf(ids[0] to "old", ids[2] to "unrelated")
            var calls = 0
            val error = runCatching {
                commitBatch(previous, changes) { edit ->
                    calls++
                    edit.forEach { (id, value) -> if (value == null) state.remove(id) else state[id] = value }
                    if (calls == 1 && throws) throw IOException()
                    calls > 1
                }
            }.exceptionOrNull()
            assertTrue(if (throws) error is IOException else error is IllegalStateException)
            assertEquals(2, calls)
            assertEquals(mapOf(ids[0] to "old", ids[2] to "unrelated"), state)
        }
    }

    @Test fun hundredItemsThirtyDecisionsInOnePublication() {
        val selection = (0 until 100).associate { ids[it] to it % 8 }
        repeat(100) { data[ids[it]] = value(it) }
        val packet = session().export(selection, password)
        data.clear()
        repeat(30) { data[ids[it]] = value(it, 999) }
        val review = open(packet)
        assertEquals(100, review.items.size)
        assertEquals(30, review.items.count { it.conflict })
        val choices = (0 until 100).associate { ids[it] to if (it < 15) Choice.Keep else Choice.Import(7) }
        assertEquals(85, review.approve(choices))
        assertEquals(1, publications)
        repeat(100) {
            val raw = Base64.getDecoder().decode(data.getValue(ids[it]))
            assertEquals(if (it < 15) 999L else it + 10L, ResumeNative.position(ids[it], raw))
        }
    }
}
