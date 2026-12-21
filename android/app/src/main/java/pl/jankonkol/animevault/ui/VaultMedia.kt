package pl.jankonkol.animevault.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import pl.jankonkol.animevault.data.alternatePosters
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import coil3.ImageLoader
import okio.Path.Companion.toOkioPath
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import coil3.compose.AsyncImage
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import pl.jankonkol.animevault.data.posterHttpClient
import pl.jankonkol.animevault.data.posterUrl

@Composable
internal fun Cover(url: String?, modifier: Modifier = Modifier, fit: Boolean = false, malId: Long? = null) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val offline = VaultCoverCache.offline(context).value
    val primary = remember(url) { posterUrl(url) }
    var failed by remember(primary, malId, offline) { mutableStateOf(primary == null) }
    var alternate by remember(primary, malId, offline) { mutableStateOf<String?>(null) }
    if (!offline && failed && malId != null && malId > 0) {
        LaunchedEffect(primary, malId) {
            alternate = alternatePosters.resolve(malId)?.takeUnless { it == primary }
        }
    }
    val source = if (failed) alternate else primary
    val shape = remember { RoundedCornerShape(14.dp) }
    val scale = if (fit) ContentScale.Fit else ContentScale.Crop
    if (source != null && offline) {
        val bitmap = remember(source, context) {
            val cache = VaultCoverCache.loader(context).memoryCache
            (cache?.get(MemoryCache.Key(source))?.image as? coil3.BitmapImage)?.bitmap
        }
        if (bitmap != null) {
            Image(bitmap.asImageBitmap(), null, modifier.clip(shape).fillMaxSize(), contentScale = scale)
            return
        }
    }
    Box(
        modifier.clip(shape)
            .background(Brush.linearGradient(listOf(colors.primaryContainer, colors.surfaceContainerHigh))),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Default.Star, contentDescription = null, tint = colors.primary.copy(alpha = 0.62f))
        if (source != null) {
            AsyncImage(
                model = remember(source, offline, context) { VaultCoverCache.request(context, source, offline) },
                onError = { failed = true },
                imageLoader = remember(context) { VaultCoverCache.loader(context) },
                contentDescription = null,
                contentScale = scale,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

internal object VaultCoverCache {
    private var mode: androidx.compose.runtime.MutableState<Boolean>? = null

    @Synchronized fun offline(context: android.content.Context) = mode ?: mutableStateOf(
        context.getSharedPreferences("covers", 0).getBoolean("offline", false)
    ).also { mode = it }

    fun request(context: android.content.Context, url: String, offline: Boolean) =
        coil3.request.ImageRequest.Builder(context).data(url)
            .networkCachePolicy(if (offline) coil3.request.CachePolicy.DISABLED else coil3.request.CachePolicy.ENABLED)
            .build()

    fun clear(loader: ImageLoader) {
        loader.memoryCache?.clear()
        loader.diskCache?.clear()
    }

    private var imageLoader: ImageLoader? = null

    @Synchronized internal fun useForLab(context: android.content.Context, dir: java.io.File) {
        check(context.packageName.endsWith(".lab"))
        offline(context).value = true
        imageLoader = create(context.applicationContext, dir, posterHttpClient())
    }

    @Synchronized
    fun loader(context: android.content.Context): ImageLoader {
        val app = context.applicationContext
        return imageLoader ?: create(app, app.cacheDir.resolve("covers-v3"), posterHttpClient(),
            priorities = app.getSharedPreferences("covers", 0)).also { imageLoader = it }
    }

    fun create(app: android.content.Context, directory: java.io.File, client: okhttp3.OkHttpClient,
               capacity: Long = 64L * 1024 * 1024,
               priorities: android.content.SharedPreferences? = null,
               manifestName: String = "covers"): ImageLoader {
        val raw = DiskCache.Builder().directory(directory.toOkioPath()).maxSizeBytes(capacity).build()
        val disk = priorities?.let { TripCoverDisk(raw, it,
            CoverManifest(app.noBackupFilesDir.resolve("cover-manifest-v1").resolve(manifestName))) } ?: raw
        return ImageLoader.Builder(app)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = client))
                add(coil3.intercept.Interceptor { chain ->
                    val request = chain.request
                    if (posterUrl(request.data.toString()) != request.data.toString())
                        throw java.io.IOException("Blocked cover")
                    if (request.networkCachePolicy.readEnabled) chain.proceed()
                    else withContext(Dispatchers.IO) {
                        val key = request.data.toString()
                        val snapshot = disk.openSnapshot(key) ?: throw java.io.IOException("Cover not cached")
                        snapshot.use {
                            chain.withRequest(request.newBuilder().data(it.data.toFile()).memoryCacheKey(key).build()).proceed()
                        }
                    }
                })
            }
            .memoryCache { MemoryCache.Builder().maxSizeBytes(24L * 1024 * 1024).build() }
            .diskCache(disk)
            .build()
    }
}

@Composable
internal fun TrailerButton(url: String?) {
    val uri = remember(url) { url?.toUri()?.takeIf(::isYouTube) } ?: return
    val context = LocalContext.current
    var unavailable by remember(uri) { mutableStateOf(false) }
    TextButton(onClick = {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: ActivityNotFoundException) {
            unavailable = true
        }
    }) {
        Icon(Icons.Default.PlayArrow, contentDescription = null)
        Text("Zwiastun · YouTube")
    }
    if (unavailable) Text("Brak aplikacji do otwarcia zwiastuna.")
}

private fun isYouTube(uri: Uri): Boolean =
    uri.scheme == "https" && uri.userInfo == null && uri.host in setOf("www.youtube.com", "youtube.com", "m.youtube.com", "youtu.be")
