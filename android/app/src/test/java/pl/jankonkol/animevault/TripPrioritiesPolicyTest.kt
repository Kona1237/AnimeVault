package pl.jankonkol.animevault

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.LibraryStatus
import pl.jankonkol.animevault.ui.*

class TripPrioritiesPolicyTest {
    @Test fun pinnedListsGoFirstWithoutChangingAnExplicitSelection() {
        val a = "https://cdn.myanimelist.net/a.png"
        val b = "https://cdn.myanimelist.net/b.png"
        val watching = LibraryStatus.WATCHING
        val other = LibraryStatus.ON_HOLD
        val rows = listOf(
            LibraryEntry("0", "Other", status = other, coverUrl = b),
            LibraryEntry("1", "Alias", status = other, coverUrl = a),
            LibraryEntry("2", "Kept", status = watching, coverUrl = a),
        )
        val pins = CoverPolicy(16, setOf(watching)).mask
        assertEquals(listOf(PlannedCover(a, "Kept"), PlannedCover(b, "Other")), plannedCovers(rows, null, pins))
        assertEquals(listOf(b, a), plannedCovers(rows, other, pins).map { it.url })
    }

    @Test fun repairKeepsPriorityAcrossFaultKindsAndSkipsHealthyAliases() = runBlocking {
        val pinned = LibraryStatus.WATCHING
        val other = LibraryStatus.ON_HOLD
        fun row(id: String, status: LibraryStatus, key: String) =
            LibraryEntry(id, id, status = status, coverUrl = "https://cdn.myanimelist.net/$key.png")
        val rows = listOf(
            row("a", other, "missing"), row("alias", other, "bad"),
            row("b", pinned, "bad"), row("c", pinned, "healthy"),
            row("d", pinned, "missing2"), row("e", other, "bad2"),
        )
        val plan = plannedCovers(rows, null, CoverPolicy(64, setOf(pinned)).mask)
        val checked = mutableSetOf<String>()
        val faults = coverFaults(plan) { url ->
            assertTrue(checked.add(url))
            when (url) {
                rows[0].coverUrl, rows[4].coverUrl -> CoverHealth.MISSING
                rows[2].coverUrl, rows[5].coverUrl -> CoverHealth.CORRUPT
                else -> CoverHealth.READY
            }
        }
        assertEquals(5, checked.size)
        assertEquals(listOf("b", "d", "a", "e"), faults.map { it.cover.title })
        assertEquals(listOf(CoverHealth.CORRUPT, CoverHealth.MISSING, CoverHealth.MISSING, CoverHealth.CORRUPT),
            faults.map { it.health })
        assertTrue(coverFaults(plan) { CoverHealth.READY }.isEmpty())
    }

    @Test fun previewHandlesSharedKeysExistingMissesAndUntrackedBytes() {
        val rows = "[[0,0,9],[1,0,9],[1,1,-1],[2,2,6],[2,3,4]]"
        fun plan(used: Long, cap: Long, release: Boolean = false) =
            CoverAdmission.retentionPlan(rows, 2, used, cap, release)
        assertArrayEquals(intArrayOf(0, 4, 2, 2, 1, 2), plan(19, 13))
        assertArrayEquals(intArrayOf(0, 4, 3, 2, 1, 2, 3), plan(19, 19, true))
        assertArrayEquals(intArrayOf(1, 4, 1, 2, 1), plan(19, 8))
        assertArrayEquals(intArrayOf(2, 4, 1, 2, 1), plan(20, 9))
        assertNull(plan(18, 19))
        assertNull(CoverAdmission.retentionPlan("[[0,0,-2]]", 1, 1, 1, false))
    }

    @Test fun exactWriteSizeIsCheckedWithNoOverflow() {
        assertTrue(CoverAdmission.fitsWrite(1, 15, 16))
        assertFalse(CoverAdmission.fitsWrite(1, 16, 16))
        assertFalse(CoverAdmission.fitsWrite(1, Long.MAX_VALUE, 16))
    }
}
