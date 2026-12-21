package pl.jankonkol.animevault

import org.junit.Assert.*
import org.junit.Test

class MediaOriginTest {
    @Test fun onlyDirectTrustedMedia() {
        val host = "storage.googleapis.com"
        for (path in listOf("a.mp4", "b.m3u8?x=1")) assertEquals(host, mediaOrigin("https://$host/$path"))
        for (url in listOf("http://$host/a.mp4", "https://$host.evil.invalid/a.mp4", "https://$host:444/a.mp4",
            "https://x@$host/a.mp4", "file:///a.mp4", "https://$host/a.ts", "https://youtube.com/a.mp4",
            "https://$host/a.m3u8#x", "https://$host/unsafe path.mp4")) assertNull(mediaOrigin(url))
        assertEquals(host, mediaOrigin("https://$host/segment.ts", false))
    }

    @Test fun captionsMustBeSameHostWebVtt() {
        val root = "https://storage.googleapis.com/"
        for (media in listOf("video.mp4", "master.m3u8")) {
            assertTrue(allowedSubtitle(root + media, root + "a.vtt?v=1"))
            for (bad in listOf("", "http://storage.googleapis.com/a.vtt", "https://test-streams.mux.dev/a.vtt",
                "https://foreign.invalid/a.vtt", root + "a.vtt#f", root + "a.ts?name=a.vtt")) {
                assertFalse(allowedSubtitle(root + media, bad))
            }
        }
        assertFalse(allowedSubtitle("", root + "a.vtt"))
    }

    @Test fun captionsBoundBothKnownAndUnknownLength() {
        val budget = CaptionBudget()
        val limit = 4 * 1024 * 1024
        assertThrows(java.io.IOException::class.java) { budget.checkLength(limit + 1L) }
        budget.checkLength(-1)
        budget.consume(limit - 1)
        budget.consume(-1)
        budget.consume(1)
        assertThrows(java.io.IOException::class.java) { budget.consume(1) }
    }
}
