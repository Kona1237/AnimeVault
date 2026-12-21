package pl.jankonkol.animevault

import java.io.IOException
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.posterHttpClient

class CoverPolicyTest {
    @Test fun onlyTrustedRequestsReachTransport() {
        var calls = 0
        val client = posterHttpClient().newBuilder()
            .dns(object : okhttp3.Dns { override fun lookup(hostname: String): Nothing = error("Unexpected DNS") })
            .addInterceptor { chain ->
                calls++
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(302).message("Found").header("Location", "https://outside.invalid/x")
                    .body("".toResponseBody()).build()
            }.build()
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        fun execute(url: String) = client.newCall(Request.Builder().url(url).build()).execute()
        for (url in listOf(
            "http://cdn.myanimelist.net/x", "https://cdn.myanimelist.net:444/x",
            "https://cdn.myanimelist.net.outside.invalid/x", "https://outside.invalid/x",
            "https://${testAuthority("fixture", "cdn.myanimelist.net")}/x"
        )) {
            assertThrows(IOException::class.java) { execute(url).close() }
        }
        assertEquals(0, calls)
        execute("https://cdn.myanimelist.net/x").use { assertEquals(302, it.code) }
        assertEquals(1, calls)
    }
}
