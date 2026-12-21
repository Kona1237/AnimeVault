package pl.jankonkol.animevault

import android.graphics.Bitmap
import android.test.InstrumentationTestCase
import coil3.decode.DataSource
import coil3.request.SuccessResult
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.*

class CoverPrefetchTest : InstrumentationTestCase() {
    fun testSeed() = exercise(false)
    fun testReopen() = exercise(true)

    private fun exercise(offline: Boolean) {
        val ctx=instrumentation.targetContext
        check(ctx.packageName.endsWith(".lab"))
        val marker=ctx.filesDir.resolve("cover-batch-pid")
        val calls=AtomicInteger()
        val png=ByteArrayOutputStream().apply {
            Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG,100,this)
        }.toByteArray()
        val client=OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet()
            Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .sentRequestAtMillis(System.currentTimeMillis()).receivedResponseAtMillis(System.currentTimeMillis())
                .header("Cache-Control","max-age=3600")
                .body(png.toResponseBody("image/png".toMediaType())).build()
        }.build()
        val loader=VaultCoverCache.create(ctx,ctx.cacheDir.resolve("prefetch-lab"),client)
        val rows=List(501) { i -> LibraryEntry("row$i","Item $i",
            status=if (i==500) LibraryStatus.COMPLETED else LibraryStatus.WATCHING,
            coverUrl="https://cdn.myanimelist.net/$i.png") }
        val state=ctx.filesDir.resolve("cover-batch-state")
        val pid=android.os.Process.myPid()
        val status=LibraryStatus.WATCHING
        VaultCoverCache.offline(ctx).value=offline
        try {
            runBlocking {
                if (!offline) {
                    VaultCoverCache.clear(loader)
                    marker.writeText(pid.toString())
                    val fresh=ctx.filesDir.resolve(java.util.UUID.randomUUID().toString())
                    LocalVaultRepository(fresh).addCatalogEntries(rows)
                    fresh.copyTo(state,overwrite=true)
                    val before=state.readBytes()
                    val low=prefetchCovers(ctx,loader,rows,status,1024L,{true}) { _,_-> }
                    check(low==CoverOutcome.BUDGET && loader.diskCache!!.size<=1024L)
                    check(state.readBytes().contentEquals(before))
                    // Force actual LRU eviction in a second cache with a tiny capacity.
                    val tiny=VaultCoverCache.create(ctx,ctx.cacheDir.resolve("prefetch-tiny"),client,2048L)
                    try {
                        val cache=checkNotNull(tiny.diskCache)
                        VaultCoverCache.clear(tiny)
                        for (row in rows.take(60)) {
                            val req=VaultCoverCache.request(ctx,row.coverUrl!!,false).newBuilder().size(8,8).build()
                            check(tiny.execute(req) is SuccessResult)
                        }
                        kotlinx.coroutines.withTimeout(5000) {
                            while(cache.size>cache.maxSize) kotlinx.coroutines.delay(25)
                        }
                        check(cache.openSnapshot(rows.first().coverUrl!!)==null)
                        check(cache.openSnapshot(rows[59].coverUrl!!)?.use { true }==true)
                    } finally { tiny.shutdown() }
                    check(state.readBytes().contentEquals(before))
                    VaultCoverCache.clear(loader)
                    calls.set(0)
                    val stopped=prefetchCovers(ctx,loader,rows,status,16777216L,{calls.get()<71}) { _,_-> }
                    check(stopped==CoverOutcome.PAUSED && calls.get()==71)
                    val done=prefetchCovers(ctx,loader,rows,status,16777216L,{ true }) { _,_-> }
                    check(done==CoverOutcome.COMPLETE && calls.get()==500)
                    check(state.readBytes().contentEquals(before))
                } else {
                    check(marker.readText()!=pid.toString())
                    check(LocalVaultRepository(state).views.value.bundle.libraryEntries.size==501)
                    val blocked=prefetchCovers(ctx,loader,rows,null,16777216L,{true}) { _,_-> }
                    check(blocked==CoverOutcome.PAUSED)
                    rows.forEachIndexed { i,row ->
                        val result=loader.execute(VaultCoverCache.request(ctx,row.coverUrl!!,true).newBuilder().size(8,8).build())
                        if (i<500) check(result is SuccessResult && result.dataSource==DataSource.DISK)
                        else check(result !is SuccessResult)
                    }
                    check(calls.get()==0)
                }
            }
            instrumentation.sendStatus(2,android.os.Bundle().apply {
                putString("stream","prefetch=PASS offline=$offline covers=500 requests=${calls.get()} bytes=${loader.diskCache!!.size}\n")
            })
        } finally { loader.shutdown() }
    }
}
