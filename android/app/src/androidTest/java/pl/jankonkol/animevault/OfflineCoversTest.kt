package pl.jankonkol.animevault

import android.graphics.Bitmap
import android.test.InstrumentationTestCase
import coil3.request.SuccessResult
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import pl.jankonkol.animevault.ui.VaultCoverCache

class OfflineCoversTest : InstrumentationTestCase() {
    fun testSeed() = exercise(false)
    fun testReopen() = exercise(true)

    private fun exercise(offline: Boolean) {
        val ctx = instrumentation.targetContext
        check(ctx.packageName.endsWith(".lab"))
        val calls = AtomicInteger()
        val png = ByteArrayOutputStream().apply {
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()
        val client = OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet()
            Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .sentRequestAtMillis(System.currentTimeMillis()).receivedResponseAtMillis(System.currentTimeMillis())
                .header("Cache-Control", "max-age=3600")
                .body(png.toResponseBody("image/png".toMediaType())).build()
        }.build()
        val loader = VaultCoverCache.create(ctx, ctx.cacheDir.resolve("test-covers"), client)
        val sentinel = ctx.filesDir.resolve("test-library")
        if (!offline) {
            VaultCoverCache.clear(loader)
            sentinel.writeText("synthetic")
        }
        runBlocking {
            for (i in 1..100) {
                val request = VaultCoverCache.request(ctx, "https://cdn.myanimelist.net/$i.png", offline)
                val result = loader.execute(request.newBuilder().size(8, 8).build())
                assertTrue("cover $i", result is SuccessResult)
                if (offline) assertEquals(coil3.decode.DataSource.DISK, (result as SuccessResult).dataSource)
            }
            if (offline) {
                val miss = VaultCoverCache.request(ctx, "https://cdn.myanimelist.net/missing.png", true)
                assertFalse(loader.execute(miss.newBuilder().size(8, 8).build()) is SuccessResult)
            }
        }
        runBlocking {
            val foreign = VaultCoverCache.request(ctx, "https://untrusted.invalid/image.png", false)
            assertFalse(loader.execute(foreign.newBuilder().size(8, 8).build()) is SuccessResult)
        }
        assertEquals(if (offline) 0 else 100, calls.get())
        assertEquals(64L * 1024 * 1024, loader.diskCache!!.maxSize)
        if (offline) {
            VaultCoverCache.clear(loader)
            assertEquals(0L, loader.diskCache!!.size)
            assertEquals("synthetic", sentinel.readText())
        }
        loader.shutdown()
    }
}
