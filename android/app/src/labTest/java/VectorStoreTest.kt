package pl.jankonkol.animevault
import android.test.InstrumentationTestCase
import pl.jankonkol.animevault.ui.DiscoveryNative as Native
import pl.jankonkol.animevault.ui.VectorStore

class VectorStoreTest : InstrumentationTestCase() {
    private val dir get() = instrumentation.targetContext.also {
        check(it.packageName.endsWith(".lab"))
    }.noBackupFilesDir.resolve("vector-lab").apply { mkdirs() }
    private val v get() = FloatArray(384) { (it+1).toFloat() }

    fun testSave() {
        val name = java.util.UUID.randomUUID().toString()
        val root = dir.resolve(name).apply { mkdirs() }
        VectorStore.open(root,"fixture-1")
        repeat(128) { check(Native.indexRow("row$it","private-fixture-$it",v)) }
        check(Native.indexFlush(null))
        check(Native.indexRow("partial","pending",v))
        dir.resolve("last").writeText(name+"\n"+android.os.Process.myPid())
    }

    fun testResume() {
        val (name,pid) = dir.resolve("last").readLines()
        check(android.os.Process.myPid()!=pid.toInt())
        val root = dir.resolve(java.util.UUID.fromString(name).toString())
        check(root.resolve("vectors.key").length()==60L)
        check(root.walk().filter { it.isFile }.none { it.readBytes().decodeToString().contains("private-fixture-") })
        VectorStore.open(root,"fixture-1")
        repeat(128) { check(Native.indexRow("row$it","private-fixture-$it",null)) }
        if (!Native.indexRow("partial","pending",null)) check(Native.indexRow("partial","pending",v))
        check(Native.indexFlush(null))
        VectorStore.close()
        VectorStore.open(root,"fixture-1")
        check(Native.indexRow("partial","pending",null))
        check(!Native.indexRow("row1","new",null))
        check(Native.indexRow("row1","new",v))
        check(Native.indexFlush(null))
        VectorStore.close()
        VectorStore.open(root,"fixture-1")
        check(Native.indexRow("row1","new",null))
        VectorStore.open(root,"fixture-2")
        check(!Native.indexRow("row1","new",null))
        VectorStore.close()
    }
}
