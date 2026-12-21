package pl.jankonkol.animevault

import java.io.ByteArrayInputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.EncryptedPortable
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.PortableLibrary

class EncryptedPortableTest {
    private val password = "synthetic-łąka-47-山".toCharArray()
    private val row = LibraryEntry("test-id", "fixture-title", score = 8, notes = "fixture-note")
    private fun plain() = PortableLibrary.encode(listOf(row))

    @Test fun roundTripWithShortReadsAndNoPlaintext() {
        val bytes = plain()
        val sealed = EncryptedPortable.seal(bytes, password)
        val again = EncryptedPortable.seal(bytes, password)
        assertEquals("AVLIB02\n", sealed.decodeToString(0, 8))
        assertEquals(bytes.size + 36 + 16, sealed.size)
        assertFalse(sealed.copyOfRange(8, 24).contentEquals(again.copyOfRange(8, 24)))
        assertFalse(sealed.copyOfRange(24, 36).contentEquals(again.copyOfRange(24, 36)))
        for (marker in listOf("AVLIB01", "fixture-title", "fixture-note", password.concatToString())) {
            assertFalse(sealed.decodeToString().contains(marker))
        }
        val stream = object : ByteArrayInputStream(sealed) {
            override fun available() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(3, len))
        }
        val preview = EncryptedPortable.open(stream, password)
        assertEquals(listOf(row), preview.rows)
        assertEquals(1, preview.rated)
    }

    @Test fun wireParametersAndEntireHeaderAsAad() {
        val bytes = plain()
        val file = EncryptedPortable.seal(bytes, password)
        val spec = PBEKeySpec(password, file.copyOfRange(8, 24), 600_000, 256)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec)
        spec.clearPassword()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key.encoded, "AES"), GCMParameterSpec(128, file, 24, 12))
        cipher.updateAAD(file, 0, 36)
        assertArrayEquals(bytes, cipher.doFinal(file, 36, file.size - 36))
    }

    @Test fun rejectsWrongPasswordPlaintextCorruptionAndTruncation() {
        val bytes = plain()
        val file = EncryptedPortable.seal(bytes, password)
        fun reject(data: ByteArray, secret: CharArray = password) {
            assertThrows(IllegalArgumentException::class.java) {
                EncryptedPortable.open(data.inputStream(), secret)
            }
        }
        reject(file, "different-synthetic-47".toCharArray())
        reject(bytes)
        for (index in listOf(0, 8, 24, 36, file.lastIndex)) {
            reject(file.clone().apply { this[index]++ })
        }
        reject(file.copyOf(35))
        reject(file.copyOf(file.lastIndex))
        reject(file + 1.toByte())
    }

    @Test fun boundsBeforeKeyDerivation() {
        val max = 8 * 1024 * 1024 + 40
        val bytes = plain()
        for (weak in listOf("", "short", " ".repeat(20), "a".repeat(20), "0123456789".repeat(13))) {
            assertThrows(IllegalArgumentException::class.java) {
                EncryptedPortable.seal(bytes, weak.toCharArray())
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            EncryptedPortable.seal(ByteArray(max + 1), password)
        }
        val oversized = ByteArray(36 + max + 16 + 2)
        "AVLIB02\n".encodeToByteArray().copyInto(oversized)
        val stream = oversized.inputStream()
        assertThrows(IllegalArgumentException::class.java) { EncryptedPortable.open(stream, password) }
        assertEquals(1, stream.available())
    }
}
