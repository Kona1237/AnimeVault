package pl.jankonkol.animevault

import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.ui.DiscoveryNative

class MultiTagTest {
    @Test fun thresholdAndLimitThroughJni() {
        val text="mecz koncert kosmos kuchnia zagadka"
        assertArrayEquals(intArrayOf(2,1,3), DiscoveryNative.topics(text,floatArrayOf(.2f,.7f,.9f,.6f,.4f)))
        assertTrue(DiscoveryNative.topics(text,FloatArray(5){.29f})!!.isEmpty())
        assertNull(DiscoveryNative.topics(text,FloatArray(4)))
        assertTrue(DiscoveryNative.topics("las",FloatArray(5){.8f})!!.isEmpty())
    }
}
