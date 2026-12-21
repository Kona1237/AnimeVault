package pl.jankonkol.animevault

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import pl.jankonkol.animevault.ui.DiscoveryNative
import androidx.activity.ComponentActivity
import androidx.core.content.edit
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.*
import androidx.media3.datasource.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import java.io.IOException
import java.net.URI
import okhttp3.OkHttpClient
import pl.jankonkol.animevault.ui.AnimeVaultTheme

internal fun mediaOrigin(value: String, initial: Boolean = true): String? {
    val uri = try { URI(value) } catch (_: IllegalArgumentException) { return null }
        catch (_: java.net.URISyntaxException) { return null }
    if (uri.scheme != "https" || uri.rawAuthority != uri.host || uri.fragment != null) return null
    if (uri.host !in setOf("storage.googleapis.com", "test-streams.mux.dev")) return null
    if (initial && uri.path.substringAfterLast('.').lowercase() !in setOf("mp4", "m3u8")) return null
    return uri.host
}

@androidx.media3.common.util.UnstableApi
internal fun playbackRetryDelay(error: Throwable, attempt: Int): Int {
    val causes = generateSequence(error) { it.cause }.take(12).toList()
    val network = causes.any {
        it is java.net.UnknownHostException || it is java.net.SocketTimeoutException ||
            it is java.net.SocketException || it is java.io.EOFException ||
            (it is PlaybackException && it.errorCode in setOf(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
    }
    val rejected = causes.any { it is javax.net.ssl.SSLException || it is ParserException ||
        it is HttpDataSource.InvalidResponseCodeException || it is BlockedOrigin }
    return DiscoveryNative.retryDelay(network && !rejected,attempt)
}

private class BlockedOrigin : IOException("Blocked media origin")

@androidx.media3.common.util.UnstableApi
open class PlayerActivity : ComponentActivity() {
    private var view: PlayerView? = null
    protected var player: ExoPlayer? = null
        private set
    private var position = 0L
    private var resume = true
    private var failed by mutableStateOf(false)
    private val handler = Handler(Looper.getMainLooper())
    private var retries = 0
    private var reconnecting by mutableStateOf(false)
    private var startedAt = 0L

    private val preferences by lazy { getSharedPreferences("media-languages", MODE_PRIVATE) }
    private var audio by mutableStateOf("")
    private var captions by mutableStateOf("")
    private var tracks by mutableStateOf(Tracks.EMPTY)

    internal var captionSize by mutableIntStateOf(100)
        private set
    internal var highContrast by mutableStateOf(false)
        private set
    private var playing by mutableStateOf(false)
    private var restoreSound = true
    private var choice = -1
    private var described = false
    private val transfer by lazy {
        ResumeTransfer.authorized(this, intent.getStringExtra(ResumeTransfer.EXTRA_ID),
            intent.getBooleanExtra(ResumeTransfer.EXTRA_CONSENT, false),
            intent.getIntExtra(ResumeTransfer.EXTRA_OPTIONS, 0))
    }
    private var requested: ResumeOptions? = null
    internal var fallback by mutableStateOf<String?>(null)
        private set
    private var alternative: ResumeOptions? = null
    private var applying = false
    private val sourceKey by lazy {
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(intent.getStringExtra("source").orEmpty().toByteArray()).joinToString("") { "%02x".format(it) }
    }

    // Only the digest enters preference keys. Different signed URLs may identify different items.
    private val bookmark by lazy { "media.$sourceKey" }
    private val tick = object : Runnable {
        override fun run() {
            val engine = player ?: return
            if (!engine.isPlaying) return
            checkpoint(engine)
            handler.postDelayed(this, 500L)
        }
    }

    private fun checkpoint(engine: ExoPlayer) {
        if (requested != null || engine !== player || engine.isCurrentMediaItemLive || !engine.isCurrentMediaItemSeekable) return
        val at = when (engine.playbackState) {
            Player.STATE_ENDED -> 0L
            Player.STATE_READY, Player.STATE_BUFFERING -> engine.currentPosition.coerceAtLeast(0L)
            else -> return
        }
        transfer?.let {
            try {
                val current = engine.currentTracks
                val sound = current.sounds().firstOrNull { option -> option.selected }
                val text = current.selectedCaption()
                it.checkpoint(at, ResumeOptions(sound?.language?.portableLanguage(),
                    text?.portableLanguage() ?: "off", sound?.described))
            } catch (_: Exception) {
                // Never fall back to a source bookmark when the private store fails.
                android.widget.Toast.makeText(this, "Nie udało się zapisać pozycji", android.widget.Toast.LENGTH_SHORT).show()
            }
            return
        }
        // Keep a bounded set in the existing private store. Evict only on insertion.
        val oldest = if (preferences.contains("$bookmark.at")) null else {
            val entries = preferences.all.filterKeys { it.startsWith("media.") && it.endsWith(".used") }
            if (entries.size < 64) null else entries.minByOrNull { it.value as Long }?.key?.removeSuffix(".used")
        }
        preferences.edit {
            if (oldest != null) {
                for (field in listOf("at", "used", "audio", "captions", "choice", "described")) {
                    remove("$oldest.$field")
                }
            }
            putLong("$bookmark.at", at)
            putLong("$bookmark.used", System.currentTimeMillis())
            putString("$bookmark.audio", audio)
            putString("$bookmark.captions", captions)
            putInt("$bookmark.choice", choice)
            putBoolean("$bookmark.described", described)
        }
    }

    private fun control(key: String) {
        if (key == "back") return finish()
        if (requested != null) return
        val p = player ?: return
        when (key) {
            "auto" -> return chooseLanguages("",captions)
            "play" -> if (p.playWhenReady) p.pause() else p.play()
            "rewind" -> p.seekTo((p.currentPosition-10000).coerceAtLeast(0))
            "forward" -> p.seekTo((p.currentPosition+10000).coerceAtMost(p.duration.takeIf { it>0 } ?: Long.MAX_VALUE))
            "sound" -> {
                val choices = p.currentTracks.sounds()
                if (choices.isNotEmpty()) {
                    val i = (choices.indexOfFirst { it.selected }+1) % choices.size
                    val option = choices[i]
                    audio = option.language.takeIf { it in p.currentTracks.languages(C.TRACK_TYPE_AUDIO) }.orEmpty()
                    choice = i
                    described = option.described
                    if (transfer == null) preferences.edit {
                        putString("audio",audio)
                        putBoolean("described",option.described)
                        putInt("choice",i)
                        putString("sourceKey",sourceKey)
                    }
                    select(p,option)
                    checkpoint(p)
                }
            }
            "text" -> {
                val options = listOf("", "off") + p.currentTracks.languages(C.TRACK_TYPE_TEXT)
                captions = options[(options.indexOf(captions)+1)%options.size]
                if (transfer == null) preferences.edit { putString("captions",captions) }
                applyLanguages(p,keepAudio = true)
                checkpoint(p)
            }
            "size", "contrast" -> {
                if (key=="size") captionSize = if (captionSize>=200) 100 else captionSize+50
                else highContrast = !highContrast
                preferences.edit { putInt("size",captionSize); putBoolean("contrast",highContrast) }
                view?.captionStyle(captionSize,highContrast)
            }
        }
        Telemetry.hit(Event.PLAYBACK)
    }

    private fun select(p: ExoPlayer, choice: SoundOption) {
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage(audio.ifEmpty { null })
            .setOverrideForType(TrackSelectionOverride(choice.group.mediaTrackGroup,choice.index)).build()
    }

    internal fun chooseLanguages(sound: String, text: String) {
        audio = sound
        captions = text
        choice = -1
        described = false
        if (transfer == null) preferences.edit { putString("audio", sound); putString("captions", text); remove("choice"); remove("described") }
        player?.let {
            applyLanguages(it)
            checkpoint(it)
        }
        Telemetry.hit(Event.PLAYBACK)
    }

    private fun applyLanguages(engine: ExoPlayer, keepAudio: Boolean = false) {
        engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon()
            .apply { if (!keepAudio) clearOverridesOfType(C.TRACK_TYPE_AUDIO) }
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setPreferredAudioLanguage(audio.ifEmpty { null })
            .setPreferredTextLanguage(captions.takeUnless { it.isEmpty() || it == "off" })
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, captions == "off")
            .build()
    }

    protected open fun upstream(): DataSource.Factory = OkHttpDataSource.Factory(
        OkHttpClient.Builder().retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val source = intent.getStringExtra("source")
        if (source == null || mediaOrigin(source) == null) return finish()
        if ((intent.hasExtra(ResumeTransfer.EXTRA_ID) || intent.hasExtra(ResumeTransfer.EXTRA_CONSENT)) &&
            transfer == null) return finish()
        val snapshot = try {
            transfer?.snapshot()
        } catch (_: Exception) {
            android.widget.Toast.makeText(this, "Nie można odczytać pozycji", android.widget.Toast.LENGTH_SHORT).show()
            return finish()
        }
        position = savedInstanceState?.getLong("position") ?: snapshot?.first
            ?: preferences.getLong("$bookmark.at", 0L).coerceAtLeast(0L)
        requested = snapshot?.second?.takeUnless { it == ResumeOptions() }
        resume = savedInstanceState?.getBoolean("play") ?: true
        retries = savedInstanceState?.getInt("retries") ?: 0
        failed = savedInstanceState?.getBoolean("failed") ?: false
        audio = preferences.getString("$bookmark.audio", preferences.getString("audio", "")).orEmpty()
        captions = preferences.getString("$bookmark.captions", preferences.getString("captions", "")).orEmpty()
        described = preferences.getBoolean("$bookmark.described", preferences.getBoolean("described", false))
        val legacyChoice = if (preferences.getString("sourceKey", null) == sourceKey) preferences.getInt("choice", -1) else -1
        choice = preferences.getInt("$bookmark.choice", legacyChoice)
        requested?.let {
            audio = it.audio ?: audio
            captions = it.captions ?: captions
            described = it.described ?: described
            choice = -1
        }
        captionSize = preferences.getInt("size",100).coerceIn(100,200)
        highContrast = preferences.getBoolean("contrast",false)
        setContent {
            AnimeVaultTheme {
                fallback?.let { message ->
                    AlertDialog(
                        onDismissRequest = { finish() },
                        title = { Text("Brak wybranej ścieżki") },
                        text = { Text(message) },
                        confirmButton = { TextButton(onClick = { acceptFallback() }) { Text("Użyj zamiennika") } },
                        dismissButton = { TextButton(onClick = { finish() }) { Text("Anuluj bez zapisu") } },
                    )
                }
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.systemBarsPadding().padding(8.dp)) {
                        AndroidView(factory = { PlayerControls(it).apply { action = ::control } }, update = { bar ->
                            val choices = tracks.sounds()
                            val i = choices.indexOfFirst { it.selected }
                            val label = choices.getOrNull(i)?.label(i+1) ?: "Audio · auto"
                            val text = when (captions) {
                                "off" -> "wyłączone"
                                "" -> "auto"
                                else -> if (captions in tracks.languages(C.TRACK_TYPE_TEXT)) captions.uppercase() else "brak"
                            }
                            bar.bind(label,text,captionSize,highContrast,playing)
                        }, modifier = Modifier.fillMaxWidth())
                        if (reconnecting) Text("Przywracanie połączenia…")
                        if (failed) {
                            Text("Nie można odtworzyć materiału. Sprawdź źródło lub połączenie.")
                            Button(onClick = {
                                retries = 0
                                failed = false
                                player?.seekTo(position)
                                player?.prepare()
                                if (requested == null) player?.play()
                            }) {
                                Text("Spróbuj ponownie")
                            }
                        }
                        AndroidView(factory = { PlayerView(it).also { v -> view = v; v.player = player; v.captionStyle(captionSize,highContrast) } },
                            modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val url = intent.getStringExtra("source") ?: return finish()
        val host = mediaOrigin(url) ?: return finish()
        val subtitles = listOf("pl", "en").associateWith { intent.getStringExtra("vtt-$it").orEmpty() }
        val item = playbackItem(url,subtitles)
        val sidecars = item.localConfiguration?.subtitleConfigurations.orEmpty().map { it.uri }
        val transport = upstream()
        val guarded = DataSource.Factory {
            val source = transport.createDataSource()
            object : DataSource by source {
                private var budget: CaptionBudget? = null
                override fun open(dataSpec: DataSpec): Long {
                    if (mediaOrigin(dataSpec.uri.toString(), false) != host) throw BlockedOrigin()
                    budget = if (dataSpec.uri in sidecars) CaptionBudget() else null
                    return source.open(dataSpec).also { budget?.checkLength(it) }
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    return source.read(buffer,offset,length).also { budget?.consume(it) }
                }
            }
        }
        startedAt = android.os.SystemClock.elapsedRealtime()
        val sourceFactory = DefaultMediaSourceFactory(guarded)
            .setSubtitleParserFactory(SidecarParsers())
            .setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy(0) {
                override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo) = C.TIME_UNSET
            })
        restoreSound = requested == null
        fallback = null
        alternative = null
        applying = false
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(sourceFactory).build().also { engine ->
                view?.player = engine
                applyLanguages(engine)
                engine.addListener(object : Player.Listener {
                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        if (playWhenReady && requested != null) engine.pause()
                        playing = engine.playWhenReady
                    }
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (player !== engine) return
                        handler.removeCallbacks(tick)
                        if (isPlaying) handler.postDelayed(tick, 500L)
                        checkpoint(engine)
                    }
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) resolveTransfer(engine)
                        if (playbackState == Player.STATE_READY || playbackState == Player.STATE_ENDED) checkpoint(engine)
                    }
                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
                    ) {
                        if (reason == Player.DISCONTINUITY_REASON_SEEK) checkpoint(engine)
                    }
                    override fun onTracksChanged(tracks: Tracks) {
                        updateTracks(engine,tracks)
                        resolveTransfer(engine)
                    }
                    override fun onRenderedFirstFrame() {
                        Telemetry.record(Event.PLAYBACK, Failure.NONE, android.os.SystemClock.elapsedRealtime() - startedAt)
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        position = engine.currentPosition.coerceAtLeast(0)
                        val delay = playbackRetryDelay(error, retries)
                        failed = delay < 0
                        reconnecting = !failed
                        if (!failed) {
                            retries++
                            handler.postDelayed({
                                if (player === engine) {
                                    reconnecting = false
                                    engine.seekTo(position)
                                    engine.prepare()
                                }
                            },delay.toLong())
                        }
                        Telemetry.record(Event.PLAYBACK, Failure.IO, android.os.SystemClock.elapsedRealtime() - startedAt)
                    }
                })
                engine.setMediaItem(item, position)
                engine.playWhenReady = resume && requested == null
                if (!failed) engine.prepare()
            }
    }

    private fun resolveTransfer(engine: ExoPlayer) {
        val options = requested ?: return
        if (engine !== player || engine.playbackState != Player.STATE_READY || fallback != null) return
        val available = engine.currentTracks
        val sounds = available.sounds()
        val wantSound = options.audio != null || options.described != null
        val exact = sounds.filter {
            (options.audio == null || options.audio == it.language) &&
                (options.described == null || options.described == it.described)
        }
        val sound = exact.firstOrNull { it.selected } ?: exact.firstOrNull { it.language == audio }
            ?: exact.firstOrNull()
        val missingSound = wantSound && sound == null
        val text = options.captions
        val missingText = text != null && text != "off" && text !in available.languages(C.TRACK_TYPE_TEXT)
        if (missingSound || missingText) {
            val other = sounds.firstOrNull { it.described == options.described }
                ?: sounds.firstOrNull { it.language == options.audio }
                ?: sounds.firstOrNull { it.selected } ?: sounds.firstOrNull()
            alternative = options.copy(
                audio = if (missingSound) other?.language?.portableLanguage() else options.audio,
                described = if (missingSound) other?.described else options.described,
                captions = if (missingText) "off" else text,
            )
            fallback = buildList {
                if (missingSound) {
                    val role = when (options.described) {
                        true -> "z audiodeskrypcją"
                        false -> "bez audiodeskrypcji"
                        null -> ""
                    }
                    val label = other?.label(sounds.indexOf(other) + 1) ?: "brak dźwięku"
                    add("Brak audio ${options.audio.orEmpty().uppercase()} $role. Zamiennik — $label.")
                }
                if (missingText) add("Brak napisów ${text?.uppercase()}. Odtwarzaj bez napisów.")
            }.joinToString("\n")
            return
        }
        val selectSound = wantSound && sound != null && !sound.selected
        val selectText = text != null && ((available.selectedCaption() ?: "off") != text ||
            (text == "off" && C.TRACK_TYPE_TEXT !in engine.trackSelectionParameters.disabledTrackTypes))
        if (selectSound || selectText) {
            if (applying) return
            applying = true
            engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon().apply {
                if (selectSound && sound != null) {
                    setOverrideForType(TrackSelectionOverride(sound.group.mediaTrackGroup, sound.index))
                }
                if (selectText) {
                    clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    setTrackTypeDisabled(C.TRACK_TYPE_TEXT, text == "off")
                    if (text != "off") for (group in available.groups) {
                        if (group.type != C.TRACK_TYPE_TEXT) continue
                        val index = (0 until group.length).firstOrNull {
                            group.isTrackSupported(it) && group.getTrackFormat(it).language == text
                        } ?: continue
                        setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
                        break
                    }
                }
            }.build()
            return
        }
        requested = null
        if (wantSound && sound != null) {
            choice = sounds.indexOf(sound)
            audio = sound.language
            described = sound.described
        }
        if (resume) engine.play()
    }

    internal fun acceptFallback() {
        val engine = player ?: return
        val next = alternative ?: return
        alternative = null
        fallback = null
        requested = next
        applying = false
        next.audio?.let { audio = it }
        next.captions?.let {
            captions = it
            if (it == "off") applyLanguages(engine, keepAudio = true)
        }
        resolveTransfer(engine)
    }

    private fun updateTracks(engine: ExoPlayer, available: Tracks) {
        tracks = available
        if (!restoreSound) return
        val sounds = available.sounds()
        if (sounds.isEmpty()) return
        restoreSound = false
        val exact = sounds.getOrNull(choice)?.takeIf { it.language == audio && it.described == described }
        val target = exact ?: sounds.firstOrNull { described && it.described && it.language == audio }
        if (target!=null && !target.selected) select(engine,target)
    }

    private fun capture() {
        player?.let {
            position = if (it.playbackState == Player.STATE_ENDED) 0L else it.currentPosition.coerceAtLeast(0L)
            if (requested == null) resume = it.playWhenReady
            checkpoint(it)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        capture()
        outState.putInt("retries", retries)
        outState.putBoolean("failed", failed)
        outState.putLong("position", position)
        outState.putBoolean("play", resume)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        capture()
        handler.removeCallbacksAndMessages(null)
        reconnecting = false
        view?.player = null
        val stopped = player
        player = null
        stopped?.release()
        super.onStop()
    }
}


private fun String.portableLanguage() = takeIf {
    it != "und" && it != "off" && it.matches(Regex("[a-z]{2,3}(-[A-Za-z]{4})?(-([A-Za-z]{2}|[0-9]{3}))?"))
}

private fun Tracks.selectedCaption(): String? {
    for (group in groups) if (group.type == C.TRACK_TYPE_TEXT) {
        for (i in 0 until group.length) if (group.isTrackSelected(i)) return group.getTrackFormat(i).language
    }
    return null
}
