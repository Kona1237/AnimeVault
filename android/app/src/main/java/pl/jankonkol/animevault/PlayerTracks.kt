package pl.jankonkol.animevault

import android.net.Uri
import androidx.media3.common.*
import java.net.URI

internal fun allowedSubtitle(source: String, subtitle: String): Boolean {
    val host = mediaOrigin(source) ?: return false
    return mediaOrigin(subtitle, false) == host && URI(subtitle).path.endsWith(".vtt", true)
}

internal fun playbackItem(source: String, captions: Map<String,String>): MediaItem {
    require(mediaOrigin(source) != null)
    val subs = captions.mapNotNull { (language, url) ->
        if (!allowedSubtitle(source, url)) return@mapNotNull null
        MediaItem.SubtitleConfiguration.Builder(Uri.parse(url))
            .setId("vault-sidecar-$language").setMimeType(MimeTypes.TEXT_VTT).setLanguage(language).build()
    }
    return MediaItem.Builder().setUri(source).setSubtitleConfigurations(subs).build()
}

internal fun Tracks.languages(type: Int) = groups.filter { it.type == type }.flatMap { group ->
    (0 until group.length).mapNotNull { i ->
        group.getTrackFormat(i).language?.takeIf { group.isTrackSupported(i) && it.matches(Regex("[a-z]{2,3}(-[A-Za-z0-9]{2,8})*")) }
    }
}.distinct()

// Bound full-timeline WebVTT even when the response has no Content-Length.
internal class CaptionBudget {
    private var remaining = 4L * 1024 * 1024
    fun checkLength(bytes: Long) {
        if (bytes > remaining) throw java.io.IOException("Caption size limit")
    }
    fun consume(bytes: Int) {
        if (bytes > 0) {
            checkLength(bytes.toLong())
            remaining -= bytes
        }
    }
}
