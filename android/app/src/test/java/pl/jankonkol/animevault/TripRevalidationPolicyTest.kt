package pl.jankonkol.animevault

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.LibraryStatus
import pl.jankonkol.animevault.ui.*

class TripRevalidationPolicyTest {
    private val base = "https://cdn.myanimelist.net/worker/"
    private val rows = (0 until 1000).map { id ->
        LibraryEntry("$id", "Synthetic", status = when (id) {
            in 0..59 -> LibraryStatus.WATCHING
            in 60..119 -> LibraryStatus.PLANNED
            in 120..199 -> LibraryStatus.COMPLETED
            else -> LibraryStatus.WATCHING
        }, coverUrl = "$base$id.png")
    }
    private val mask = CoverPolicy(16, setOf(LibraryStatus.WATCHING, LibraryStatus.PLANNED)).mask

    @Test fun selectedUnionOnlyCountsReadableUnknownsAndResumeSkipsCommitted() = runBlocking {
        val aliases = listOf(rows[120].copy(coverUrl = rows[0].coverUrl), rows[60].copy(coverUrl = rows[0].coverUrl))
        val data = aliases + rows + rows[0].copy(coverUrl = "https://example.invalid/a")
        val pending = rows.take(200).map { it.coverUrl!! }.toMutableSet()
        suspend fun preview() = revalidationPlan(data, mask) { if (it in pending) 103L else null }
        val first = preview()
        assertEquals(120, first.keys.size)
        assertEquals(rows.take(120).map { it.coverUrl }.toSet(), first.keys.toSet())
        assertEquals(12360L, first.estimate)
        pending.removeAll(first.keys.take(40).toSet())
        assertEquals(RevalidationPlan(first.keys.drop(40), 8240L), preview())
        pending.removeAll(first.keys.toSet())
        assertTrue(preview().keys.isEmpty())
        assertEquals(80, pending.size)
        assertTrue(revalidationPlan(data, 0) { error("No consent") }.keys.isEmpty())
        assertNull(CoverAdmission.revalidationQueue("[[0,\"a\"]]", -1))
        assertNull(CoverAdmission.revalidationQueue("[[-1,\"a\"]]", mask))
    }

    @Test fun acceptsOnlyCompleteBoundedNetworkResponses() = runBlocking {
        val invoked = AtomicBoolean()
        suspend fun fetch(code: Int, bytes: ByteArray): ByteArray {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                invoked.set(chain.request().cacheControl.noCache)
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(code).message("fixture").body(bytes.toResponseBody()).build()
            }.build()
            return freshCover(client, base + "0.png")
        }
        assertArrayEquals(byteArrayOf(1), fetch(200, byteArrayOf(1)))
        assertTrue(invoked.get())
        for ((code, bytes) in listOf(206 to byteArrayOf(1), 200 to byteArrayOf(),
            200 to ByteArray(MAX_REVALIDATION_BYTES.toInt() + 1), 500 to byteArrayOf(1))) {
            try {
                fetch(code, bytes)
                fail("Incomplete or oversized response accepted")
            } catch (_: IOException) { }
        }
    }

    @Test fun cancellingAnInflightRequestCancelsTheCall() = runBlocking {
        val entered = CompletableDeferred<Call>()
        val release = java.util.concurrent.CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            entered.complete(chain.call())
            release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            throw IOException("Stopped")
        }.build()
        try {
            val job = launch { freshCover(client, base + "0.png") }
            val call = withTimeout(5000L) { entered.await() }
            job.cancelAndJoin()
            assertTrue(call.isCanceled())
        } finally {
            release.countDown()
        }
    }
}
