package pl.jankonkol.animevault

import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.LibraryStatus
import pl.jankonkol.animevault.ui.*

class TripRecoveryPolicyTest {
    @Test fun selectedListOwnsTheDisplayedTitleAndQueueOrder() {
        val a = "https://cdn.myanimelist.net/a.png"
        val b = "https://cdn.myanimelist.net/b.png"
        val list = LibraryStatus.WATCHING
        val rows = listOf(
            LibraryEntry("0", "Other", status = LibraryStatus.COMPLETED, coverUrl = a),
            LibraryEntry("1", "First", status = list, coverUrl = b),
            LibraryEntry("2", "Second", status = list, coverUrl = a),
            LibraryEntry("3", "Alias", status = list, coverUrl = a),
            LibraryEntry("4", "Empty", status = list),
            LibraryEntry("5", "Blocked", status = list, coverUrl = "https://invalid.invalid/a"),
        )
        assertEquals(listOf(PlannedCover(b, "First"), PlannedCover(a, "Second")), plannedCovers(rows, list))
        assertEquals(listOf(b, a), coverQueue(rows, list))
        assertTrue(plannedCovers(rows, LibraryStatus.PLANNED).isEmpty())
    }

    @Test fun onlyValidatedWifiWithoutCellularCanFetch() {
        assertTrue(coverWifiAllowed(true, false, true, true))
        assertFalse(coverWifiAllowed(false, true, true, true))
        assertFalse(coverWifiAllowed(true, true, true, true))
        assertFalse(coverWifiAllowed(true, false, true, false))
        assertFalse(coverWifiAllowed(true, false, false, true))
        assertFalse(coverWifiAllowed(false, false, true, true))
    }

    @Test fun admissionSeparatesCacheBudgetFromDeviceStorageThroughJni() {
        val margin = 128L * 1024
        val minimum = 8L * 1024 * 1024 + margin
        for (mib in listOf(16, 32, 64)) {
            val cap = mib * 1024L * 1024
            assertEquals(0, CoverAdmission.checkSpace(cap - margin, cap, minimum))
            assertEquals(1, CoverAdmission.checkSpace(cap - margin + 1, cap, minimum))
            assertEquals(1, CoverAdmission.checkSpace(cap + 1, cap, Long.MAX_VALUE))
            assertEquals(2, CoverAdmission.checkSpace(0, cap, minimum - 1))
            assertEquals(2, CoverAdmission.checkSpace(0, cap, 0))
        }
    }
}
