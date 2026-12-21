package pl.jankonkol.animevault

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.ui.CoverAdmission

class TripIntegrityPolicyTest {
    @Test fun streamMatchesIndependentDigestAndDistinguishesReadErrors() {
        val file = File.createTempFile("cover", ".img")
        try {
            val bytes = ByteArray(32769) { it.toByte() }
            file.writeBytes(bytes)
            val sha = MessageDigest.getInstance("SHA-256")
            val keyHash = sha.digest("a".toByteArray())
            sha.update("av-cover-v1\u0000".toByteArray())
            sha.update(keyHash)
            val expected = sha.digest(bytes)
            assertArrayEquals(expected, CoverAdmission.digest("a", file.path))
            assertFalse(expected.contentEquals(CoverAdmission.digest("b", file.path)))
            file.writeBytes(byteArrayOf(-1, -40, 0, -1))
            assertEquals(0, CoverAdmission.digest("a", file.path)?.size)
            check(file.delete())
            assertNull(CoverAdmission.digest("a", file.path))
        } finally {
            file.delete()
        }
    }
}
