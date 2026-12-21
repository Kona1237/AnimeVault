package pl.jankonkol.animevault

import android.test.InstrumentationTestCase
import pl.jankonkol.animevault.ui.*
import pl.jankonkol.animevault.data.*

class DiscoveryRestartTest : InstrumentationTestCase() {
    private val prefs get() = instrumentation.targetContext.getSharedPreferences("discovery-fixture", 0)

    fun testSave() {
        assertTrue(prefs.edit().putString("weights", """{"G · Action":2}""")
            .putInt("pid", android.os.Process.myPid()).commit())
    }

    fun testRead() {
        assertTrue(prefs.getInt("pid", -1) != android.os.Process.myPid())
        val weights = readWeights(prefs.getString("weights", null)!!)
        val rows = listOf(Recommendation("a","A",80), Recommendation("b","B",75,genres = listOf("Action")))
        assertEquals("b",personalize(rows,weights).first().item.id)
        assertEquals("a",personalize(rows,emptyMap()).first().item.id)
    }
}
