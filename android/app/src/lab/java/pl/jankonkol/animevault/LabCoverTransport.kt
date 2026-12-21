package pl.jankonkol.animevault

import android.content.Context
import android.graphics.Bitmap
import coil3.ImageLoader
import java.io.ByteArrayOutputStream
import java.io.IOException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import pl.jankonkol.animevault.ui.VaultCoverCache

internal object LabCoverTransport {
    private val ids = 0..500
    private val urls = ids.associateBy { "https://cdn.myanimelist.net/worker/$it.png" }
    private var instance: ImageLoader? = null

    private fun preferences(ctx: Context) =
        ctx.getSharedPreferences("lab-requests", Context.MODE_PRIVATE)

    @Synchronized
    fun loader(ctx: Context): ImageLoader {
        check(ctx.packageName.endsWith(".lab"))
        instance?.let { return it }
        val app = ctx.applicationContext
        val prefs = preferences(app)
        val png = ByteArrayOutputStream().apply {
            check(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                .compress(Bitmap.CompressFormat.PNG, 100, this))
        }.toByteArray()
        return create(app, app.cacheDir.resolve("lab-worker"), png) { id ->
            val key = id.toString()
            synchronized(LabCoverTransport) {
                if (!prefs.edit().putInt(key, prefs.getInt(key, 0) + 1).commit()) {
                    throw IOException("Failed to persist lab count")
                }
            }
        }.also { instance = it }
    }

    fun recoveryLoader(ctx: Context, run: java.util.UUID, onRequest: (Int) -> Unit): ImageLoader {
        check(ctx.packageName.endsWith(".lab"))
        val random = java.util.Random(28)
        val pixels = IntArray(192 * 144) { random.nextInt() or 0xff000000.toInt() }
        val bitmap = Bitmap.createBitmap(pixels, 192, 144, Bitmap.Config.ARGB_8888)
        val png = ByteArrayOutputStream().apply {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, this))
        }.toByteArray()
        bitmap.recycle()
        check(png.size in 71680..117760)
        return create(ctx.applicationContext, ctx.cacheDir.resolve("trip-recovery-$run"), png, onRequest = onRequest)
    }

    fun priorityLoader(ctx: Context, run: java.util.UUID, oversized: () -> Boolean,
                       onRequest: (Int) -> Unit): ImageLoader {
        check(ctx.packageName.endsWith(".lab"))
        val random = java.util.Random(31)
        val pixels = IntArray(144 * 104) { random.nextInt() or 0xff000000.toInt() }
        val bitmap = Bitmap.createBitmap(pixels, 144, 104, Bitmap.Config.ARGB_8888)
        val png = ByteArrayOutputStream().apply {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, this))
        }.toByteArray()
        bitmap.recycle()
        check(png.size in 44000..54000)
        return create(ctx.applicationContext, ctx.cacheDir.resolve("trip-priorities-$run"), png,
            ctx.getSharedPreferences("trip-priorities-$run", 0), oversized, onRequest = onRequest)
    }

    fun integrityLoader(ctx: Context, run: java.util.UUID, onRequest: (Int) -> Unit): ImageLoader {
        check(ctx.packageName == "pl.jankonkol.animevault.lab")
        return create(ctx.applicationContext, ctx.cacheDir.resolve("trip-integrity-$run"), byteArrayOf(),
            ctx.getSharedPreferences("trip-integrity-$run", 0), image = ::integrityImage, onRequest = onRequest)
    }

    fun manifestLoader(ctx: Context, run: java.util.UUID, cache: java.io.File,
                       onRequest: (Int) -> Unit): ImageLoader {
        check(ctx.packageName == "pl.jankonkol.animevault.lab")
        val name = "trip-manifest-$run"
        return create(ctx.applicationContext, cache, byteArrayOf(),
            ctx.getSharedPreferences(name, 0), image = ::integrityImage, manifestName = name,
            onRequest = onRequest)
    }

    fun integrityImage(id: Int): ByteArray {
        val random = java.util.Random(37_000L + id)
        val pixels = IntArray(64 * 48) { random.nextInt() or 0xff000000.toInt() }
        val bitmap = Bitmap.createBitmap(pixels, 64, 48, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().apply {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, this))
            }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun create(app: Context, dir: java.io.File, png: ByteArray,
                       priorities: android.content.SharedPreferences? = null,
                       oversized: () -> Boolean = { false }, image: ((Int) -> ByteArray)? = null,
                       manifestName: String = dir.name,
                       onRequest: (Int) -> Unit): ImageLoader {
        val allowed = if (priorities == null) urls else (0 until 1000).associateBy {
            "https://cdn.myanimelist.net/worker/$it.png"
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val id = allowed[request.url.toString()] ?: throw IOException("Blocked lab URL")
            onRequest(id)
            try {
                Thread.sleep(6)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Lab request interrupted", e)
            }
            val bytes = image?.invoke(id) ?: if (oversized()) png.copyOf(2 * 1024 * 1024) else png
            val now = System.currentTimeMillis()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .sentRequestAtMillis(now).receivedResponseAtMillis(now)
                .header("Cache-Control", "max-age=3600")
                .body(bytes.toResponseBody("image/png".toMediaType())).build()
        }.build()
        return VaultCoverCache.create(app, dir, client, priorities = priorities, manifestName = manifestName)
    }

    @Synchronized
    fun counts(ctx: Context): Map<Int, Int> {
        check(ctx.packageName.endsWith(".lab"))
        val prefs = preferences(ctx)
        return ids.filter { prefs.contains(it.toString()) }
            .associateWith { prefs.getInt(it.toString(), 0) }
    }

    @Synchronized
    fun reset(ctx: Context) {
        VaultCoverCache.clear(loader(ctx))
        val editor = preferences(ctx).edit()
        ids.forEach { editor.remove(it.toString()) }
        check(editor.commit())
    }
}
