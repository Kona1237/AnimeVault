package pl.jankonkol.animevault
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.*

class CoverQueueTest {
    @Test fun listAndAllowedUrlsAreAppliedBeforeDeduplication() {
        val base="https://cdn.myanimelist.net/"
        val rows=listOf("a","b","a","a",null,"other").mapIndexed { i,name ->
            LibraryEntry("id$i","Item",status=if(i==0) LibraryStatus.COMPLETED else LibraryStatus.WATCHING,
                coverUrl=if(name=="other") "https://foreign.invalid/blocked" else name?.let { base+it })
        }
        assertEquals(listOf(base+"b",base+"a"),coverQueue(rows,LibraryStatus.WATCHING))
        assertEquals(listOf(base+"a",base+"b"),coverQueue(rows,null))
        assertTrue(coverQueue(rows,LibraryStatus.PLANNED).isEmpty())
    }
}
