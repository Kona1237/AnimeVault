package pl.jankonkol.animevault

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.EncryptedPortable

class ResumeTransferTest {
    private val id = UUID.randomUUID().toString()
    private val password = "test-only-random-567-łąka".toCharArray()
    private val point = requireNotNull(ResumeNative.update(id, null, null, 5432L))

    @Test fun exactSchemaAndBoundaries() {
        assertTrue(ResumeNative.valid(id))
        val expected = ByteBuffer.allocate(60).put("AVPOS01\n".encodeToByteArray())
            .put(id.encodeToByteArray()).putLong(1L).putLong(5432L).array()
        assertArrayEquals(expected, point)
        assertEquals(5432L, ResumeNative.position(id, point))
        for (invalid in listOf("", "https://example.invalid", id + "\u0000", id + "?x", id.replaceRange(14,15,"1"))) {
            assertFalse(ResumeNative.valid(invalid))
            assertNull(ResumeNative.update(invalid, null, null, 1))
        }
        assertNull(ResumeNative.update(UUID.randomUUID().toString(), null, point, -1))
        for (bad in listOf(ByteArray(0), point.copyOf(59), point.copyOf(61),
            point.clone().also { it[0]++ }, point.clone().also { it[52] = -1 })) {
            assertNull(ResumeNative.update(id, null, bad, -1))
            assertNull(ResumeNative.update(id, bad, null, 2))
            assertEquals(-1L, ResumeNative.position(id, bad))
        }
        assertNull(ResumeNative.update(id, null, null, Long.MAX_VALUE))
        assertNull(ResumeNative.update(id, null, point, 0))
    }

    @Test fun mergeIsCommutativeAndReplaysCannotUndoRewinds() {
        repeat(100) { n ->
            val other = requireNotNull(ResumeNative.update(id, null, null, 6000L + n))
            val local = if (n % 2 == 0) point else requireNotNull(ResumeNative.update(id, point, null, 0))
            val expected = if (n % 2 == 0) other else local
            val left = requireNotNull(ResumeNative.update(id, local, other, -1))
            assertArrayEquals(expected, left)
            assertArrayEquals(expected, ResumeNative.update(id, other, local, -1))
            assertArrayEquals(expected, ResumeNative.update(id, left, other, -1))
            assertArrayEquals(expected, ResumeNative.update(id, left, null, ResumeNative.position(id, left)))
        }
    }

    @Test fun encryptedShortReadsAndDomainSeparation() {
        val wire = EncryptedPortable.sealResume(point, password)
        val again = EncryptedPortable.sealResume(point, password)
        assertEquals(112, wire.size)
        assertEquals("AVPOS02\n", wire.decodeToString(0, 8))
        assertFalse(wire.copyOfRange(8, 24).contentEquals(again.copyOfRange(8, 24)))
        assertFalse(wire.copyOfRange(24, 36).contentEquals(again.copyOfRange(24, 36)))
        for (marker in listOf(id, "AVPOS01", password.concatToString(), "https://")) {
            assertFalse(wire.decodeToString().contains(marker))
        }
        val short = object : ByteArrayInputStream(wire) {
            override fun available() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(3, len))
        }
        assertArrayEquals(point, EncryptedPortable.openResume(short, password))
        assertThrows(IllegalArgumentException::class.java) { EncryptedPortable.open(wire.inputStream(), password) }
        fun reject(data: ByteArray, pass: CharArray = password) {
            assertThrows(IllegalArgumentException::class.java) { EncryptedPortable.openResume(data.inputStream(), pass) }
        }
        reject(EncryptedPortable.seal(point, password))
        reject(point)
        reject(wire, "another-test-only-890".toCharArray())
        reject(wire.copyOf(111))
        reject(wire.copyOf(113))
        for (i in listOf(0, 8, 24, 36, 111)) reject(wire.clone().also { it[i]++ })
        assertThrows(IllegalArgumentException::class.java) { EncryptedPortable.sealResume(point, "weak".toCharArray()) }
        assertThrows(IllegalArgumentException::class.java) { EncryptedPortable.sealResume(point.copyOf(61), password) }
        val oversized = wire.copyOf(1024).inputStream()
        assertThrows(IllegalArgumentException::class.java) { EncryptedPortable.openResume(oversized, password) }
        assertEquals(1024 - 113, oversized.available())
    }

    @Test fun optionsAreIndependentCanonicalAndAuthenticated() {
        val options = ResumeOptions("zh-Hant-TW", "off", false)
        val full = requireNotNull(ResumeNative.checkpoint(id, point, 5432, options.encode(7)))
        assertEquals(85, full.size)
        assertEquals(5432, ResumeNative.position(id, full))
        assertEquals(2L, ByteBuffer.wrap(full).getLong(44))
        for (mask in 0..7) {
            val row = requireNotNull(ResumeNative.project(id, full, mask))
            val want = ResumeOptions(
                options.audio.takeIf { mask and 1 != 0 },
                options.captions.takeIf { mask and 2 != 0 },
                options.described.takeIf { mask and 4 != 0 },
            )
            assertEquals(want, ResumeOptions.fromPoint(row))
            assertArrayEquals(row, ResumeNative.checkpoint(id, full, 5432, options.encode(mask))?.let {
                // Checkpointing a changed choice advances the clock, projection does not.
                assertEquals(if (mask == 7) 2L else 3L, ByteBuffer.wrap(it).getLong(44))
                ByteBuffer.wrap(it).putLong(44, 2L).array()
            })
            assertArrayEquals(row, ResumeNative.update(id, point, row, -1))
        }
        assertNull(ResumeNative.project(id, full, -1))
        assertNull(ResumeNative.project(id, full, 8))
        assertNull(ResumeNative.checkpoint(id, null, 1, ByteArray(26)))
        assertNull(ResumeNative.checkpoint(id, null, 1, ResumeOptions("https://x").encode(1)))
        assertNull(ResumeNative.project(id, full.clone().also { it[84] = 3 }, 0))
        assertNull(ResumeNative.project(id, full.clone().also { it[71] = 9 }, 7))
        val wire = EncryptedPortable.sealResume(full, password)
        assertEquals(137, wire.size)
        assertEquals("AVPOS03\n", wire.decodeToString(0, 8))
        assertArrayEquals(full, EncryptedPortable.openResume(wire.inputStream(), password))
        for (bad in listOf(wire.copyOf(136), wire.copyOf(138), wire.clone().also { it[6]-- },
            wire.clone().also { it[36]++ }, wire.clone().also { it[136]++ })) {
            assertThrows(IllegalArgumentException::class.java) {
                EncryptedPortable.openResume(bad.inputStream(), password)
            }
        }
        assertThrows(IllegalArgumentException::class.java) { EncryptedPortable.open(wire.inputStream(), password) }
        assertThrows(IllegalArgumentException::class.java) {
            EncryptedPortable.openResume(wire.inputStream(), "different-password-938".toCharArray())
        }
    }
}
