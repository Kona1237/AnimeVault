package pl.jankonkol.animevault.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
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
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.disk.DiskCache
import coil.memory.MemoryCache
import pl.jankonkol.animevault.data.posterHttpClient
import pl.jankonkol.animevault.data.posterUrl

@Composable
internal fun Cover(url: String?, modifier: Modifier = Modifier, fit: Boolean = false, malId: Long? = null) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val primary = remember(url) { posterUrl(url) }
    var failed by remember(primary, malId) { mutableStateOf(primary == null) }
    var alternate by remember(primary, malId) { mutableStateOf<String?>(null) }
    if (failed && malId != null && malId > 0) {
        LaunchedEffect(primary, malId) {
            alternate = alternatePosters.resolve(malId)?.takeUnless { it == primary }
        }
    }
    val source = if (failed) alternate else primary
    Box(
        modifier.clip(RoundedCornerShape(14.dp))
            .background(Brush.linearGradient(listOf(colors.primaryContainer, colors.surfaceContainerHigh))),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Default.Star, contentDescription = null, tint = colors.primary.copy(alpha = 0.62f))
        if (source != null) {
            AsyncImage(
                model = source,
                onError = { failed = true },
                imageLoader = remember(context) { VaultCoverCache.loader(context) },
                contentDescription = null,
                contentScale = if (fit) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private object VaultCoverCache {
    private var imageLoader: ImageLoader? = null

    @Synchronized
    fun loader(context: android.content.Context): ImageLoader {
        val app = context.applicationContext
        return imageLoader ?: ImageLoader.Builder(app)
            .okHttpClient { posterHttpClient() }
            .memoryCache { MemoryCache.Builder(app).maxSizeBytes(24 * 1024 * 1024).build() }
            .diskCache {
                DiskCache.Builder().directory(app.cacheDir.resolve("covers"))
                    .maxSizeBytes(64L * 1024 * 1024).build()
            }
            .build().also { imageLoader = it }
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
