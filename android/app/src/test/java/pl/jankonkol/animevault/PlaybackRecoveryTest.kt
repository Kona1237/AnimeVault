package pl.jankonkol.animevault

import java.net.*
import java.io.IOException
import javax.net.ssl.SSLException
import org.junit.Assert.*
import org.junit.Test

@androidx.media3.common.util.UnstableApi
class PlaybackRecoveryTest {
    @Test fun connectionErrorsHaveBoundedRetries() {
        for (error in listOf(UnknownHostException(), SocketTimeoutException(), ConnectException())) {
            assertEquals(listOf(300,800,-1,-1),(0..3).map { playbackRetryDelay(IOException(error),it) })
        }
    }

    @Test fun invalidInputAndTlsAreTerminal() {
        assertEquals(-1, playbackRetryDelay(IOException("Blocked media origin"),0))
        assertEquals(-1, playbackRetryDelay(SSLException("test",SocketException()),0))
        assertEquals(-1, playbackRetryDelay(IllegalStateException(),0))
    }
}
