package pl.jankonkol.animevault

import android.content.Context
import android.graphics.Color
import android.view.View
import android.view.KeyEvent
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.media3.common.*
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView

internal data class SoundOption(val group: Tracks.Group, val index: Int) {
    val format get() = group.getTrackFormat(index)
    val described get() = format.roleFlags and C.ROLE_FLAG_DESCRIBES_VIDEO != 0
    val selected get() = group.isTrackSelected(index)
    val language get() = format.language.orEmpty()
    fun label(number: Int): String {
        val role = when {
            described -> "Audiodeskrypcja"
            format.roleFlags and C.ROLE_FLAG_COMMENTARY != 0 -> "Komentarz"
            else -> "Audio"
        }
        return "$role $number ${language.uppercase()}".trim()
    }
}

internal fun Tracks.sounds() = groups.filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { group ->
    (0 until group.length).filter { group.isTrackSupported(it) }.map { SoundOption(group,it) }
}

@androidx.media3.common.util.UnstableApi
internal fun PlayerView.captionStyle(scale: Int, contrast: Boolean) {
    subtitleView?.apply {
        setApplyEmbeddedStyles(!contrast)
        setApplyEmbeddedFontSizes(false)
        setUserDefaultStyle()
        if (contrast) setStyle(CaptionStyleCompat(Color.WHITE,Color.BLACK,Color.TRANSPARENT,
            CaptionStyleCompat.EDGE_TYPE_NONE,Color.BLACK,null))
        setFractionalTextSize(0.0533f * resources.configuration.fontScale * scale / 100f)
    }
}

// Stable native focus targets survive track changes and keep the focused control in view.
internal class PlayerControls(context: Context) : HorizontalScrollView(context) {
    lateinit var action: (String) -> Unit

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_TAB &&
            moveFocus(event.isShiftPressed)) return true
        return super.dispatchKeyEvent(event)
    }
    private val strip = LinearLayout(context)
    private val keys = listOf("back","play","rewind","forward","sound","text","size","contrast")
    private val buttons = keys.associateWith { key ->
        Button(context).apply {
            id = View.generateViewId()
            tag = key
            isAllCaps = false
            isFocusableInTouchMode = false
            isFocusable = true
            setOnClickListener { action(key) }
            if (key == "sound") setOnLongClickListener { action("auto"); true }
            strip.addView(this)
        }
    }
    init {
        isFocusable = false
        addView(strip)
        for ((a,b) in keys.zipWithNext()) {
            buttons.getValue(a).nextFocusRightId = buttons.getValue(b).id
            buttons.getValue(a).nextFocusForwardId = buttons.getValue(b).id
            buttons.getValue(b).nextFocusLeftId = buttons.getValue(a).id
        }
    }

    fun moveFocus(backwards: Boolean): Boolean {
        val current = keys.indexOfFirst { buttons.getValue(it).isFocused }
        if (current < 0 && rootView.findFocus() != null) return false
        val destination = when {
            current < 0 -> if (backwards) keys.lastIndex else 0
            backwards -> current-1
            else -> current+1
        }
        if (destination !in keys.indices) return false
        val target = buttons.getValue(keys[destination])
        if (!target.requestFocusFromTouch()) return false
        scrollTo((target.left + target.right - width) / 2,0)
        return true
    }

    fun bind(sound: String, text: String, size: Int, contrast: Boolean, playing: Boolean) {
        val labels = listOf("Wróć", if (playing) "Pauza" else "Odtwórz", "Cofnij 10 s", "Dalej 10 s",
            sound, "Napisy · $text", "Rozmiar · $size%", if (contrast) "Kontrast · wysoki" else "Kontrast · system")
        keys.forEachIndexed { i,k ->
            val b = buttons.getValue(k)
            if (b.text.toString() != labels[i]) b.text = labels[i]
        }
    }
}
