package pl.jankonkol.animevault

import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.ui.*

class TripManifestPolicyTest {
    @Test fun survivesReopenWithoutAddressesAndRejectsMisplacedOrTornRecords() {
        val dir = Files.createTempDirectory("manifest").toFile()
        try {
            val a = "https://example.invalid/a"
            val b = "https://example.invalid/b"
            val digest = ByteArray(32) { it.toByte() }
            val store = CoverManifest(dir)
            store.put(a, digest)
            val file = dir.listFiles()!!.single()
            val sha = MessageDigest.getInstance("SHA-256")
            assertEquals(sha.digest(a.toByteArray()).joinToString("") { "%02x".format(it) }, file.name)
            assertArrayEquals(digest + sha.digest(file.name.toByteArray() + digest), file.readBytes())
            dir.resolve("pending").writeBytes(byteArrayOf(1))
            val reopened = CoverManifest(dir)
            assertEquals(64L, reopened.size)
            assertFalse(dir.resolve("pending").exists())
            assertArrayEquals(digest, reopened.read(a))
            assertTrue(reopened.read(b).isEmpty())
            reopened.put(b, digest)
            val other = dir.listFiles()!!.single { it != file }
            other.writeBytes(file.readBytes())
            assertTrue(reopened.read(b).isEmpty())
            other.writeBytes(digest)
            assertTrue(CoverManifest(dir).read(b).isEmpty())
            val next = CoverManifest(dir)
            assertEquals(96L, next.size)
            next.put(b, digest)
            assertEquals(128L, next.size)
            next.remove(a)
            assertEquals(64L, next.size)
            next.clear()
            assertEquals(0L, CoverManifest(dir).size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun nativeTrustNeverPromotesMissingEvidenceOrOverridesAnIndependentMismatch() {
        val original = ByteArray(32) { 1 }
        val foreign = ByteArray(32) { 2 }
        for (coil in 0..2) {
            assertEquals(0, CoverAdmission.coverTrust(foreign, original, coil))
            assertEquals(2, CoverAdmission.coverTrust(original, original, coil))
        }
        assertEquals(1, CoverAdmission.coverTrust(foreign, byteArrayOf(), 1))
        assertEquals(2, CoverAdmission.coverTrust(original, byteArrayOf(), 2))
        assertEquals(0, CoverAdmission.coverTrust(original, byteArrayOf(), 0))
        assertEquals(-1, CoverAdmission.coverTrust(original, ByteArray(1), 2))
        assertTrue(CoverAdmission.fitsWrite(1, CoverManifest.BYTES, 65))
        assertFalse(CoverAdmission.fitsWrite(1, CoverManifest.BYTES, 64))
    }

    @Test fun readableUnknownIsListedButNeverQueuedForRepair() = runBlocking {
        val plan = CoverHealth.entries.map { PlannedCover(it.name, "") }
        val inspection = coverFaults(plan) { CoverHealth.valueOf(it) }
        val repairs = repairFaults(plan) { CoverHealth.valueOf(it) }
        assertEquals(setOf(CoverHealth.MISSING, CoverHealth.CORRUPT, CoverHealth.UNVERIFIED),
            inspection.map { it.health }.toSet())
        assertEquals(setOf(CoverHealth.MISSING, CoverHealth.CORRUPT), repairs.map { it.health }.toSet())
    }
}
