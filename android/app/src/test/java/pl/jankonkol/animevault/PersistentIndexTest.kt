package pl.jankonkol.animevault
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.ui.DiscoveryNative as Native

class PersistentIndexTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun reopenInvalidateAndRestrictCandidatesAcrossJni() {
        val root = folder.root
        val key = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        fun open(version: String) = assertTrue(Native.indexOpen(root.path,version,key))
        val vector = FloatArray(384).apply { this[0]=1f }
        try {
            open("a")
            assertTrue(Native.indexRow("id1","synthetic-marker",vector))
            assertTrue(Native.indexRow("id2","second",FloatArray(384).apply { this[1]=1f }))
            assertTrue(Native.indexFlush(null))
            assertTrue(root.walk().filter { it.isFile }.none { it.readBytes().decodeToString().contains("synthetic-marker") })
            open("a")
            assertTrue(Native.indexRow("id1","synthetic-marker",null))
            assertFalse(Native.indexRow("id1","changed",null))
            assertArrayEquals(intArrayOf(1,0), Native.indexTop("""["id2","id1"]""",vector))
            assertArrayEquals(intArrayOf(0), Native.indexTop("""["id2"]""",vector))
            assertTrue(Native.indexFlush("""["id1"]"""))
            open("a")
            assertFalse(Native.indexRow("id2","second",null))
            open("b")
            assertFalse(Native.indexRow("id1","synthetic-marker",null))
        } finally { Native.indexOpen("","",byteArrayOf()); key.fill(0) }
    }

    @Test fun bestPassagePerAllowedEntryAndRemovalAfterShortening() {
        val key=ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val high=FloatArray(384).apply { this[0]=1f }
        val low=FloatArray(384).apply { this[1]=1f }
        val ids="""["a:b","b"]"""
        try {
            assertTrue(Native.indexOpen(folder.root.path,"passage-test",key))
            assertTrue(Native.indexRow("0:a:b","one",low))
            assertTrue(Native.indexRow("1:a:b","two",high))
            assertTrue(Native.indexRow("2:a:b","three",high))
            assertTrue(Native.indexRow("0:blocked","blocked",high))
            assertTrue(Native.indexRow("0:b","other",low))
            assertTrue(Native.indexFlush(null))
            assertArrayEquals(intArrayOf(0,1), Native.indexTop(ids,high,true))
            assertArrayEquals(intArrayOf(0),Native.indexTop("""["b"]""",high,true))
            assertTrue(Native.indexFlush("""["0:a:b","0:b"]"""))
            assertTrue(Native.indexOpen(folder.root.path,"passage-test",key))
            assertFalse(Native.indexRow("1:a:b","two",null))
            assertArrayEquals(intArrayOf(0,1), Native.indexTop(ids,high,true))
        } finally { Native.indexOpen("","",byteArrayOf()); key.fill(0) }
    }
}
