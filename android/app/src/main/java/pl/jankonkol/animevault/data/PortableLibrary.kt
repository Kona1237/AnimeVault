package pl.jankonkol.animevault.data

import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import pl.jankonkol.animevault.Event
import pl.jankonkol.animevault.Telemetry
import pl.jankonkol.animevault.ui.DiscoveryNative

@Serializable
internal data class PortableExtras(
    val tags: Map<String, List<AnimeTag>> = emptyMap(),
    val weights: Map<String, Int> = emptyMap(),
    val language: String = "ENGLISH",
)

internal object PortableLibrary {
    private const val LIMIT = 8 * 1024 * 1024 + 40

    // Deliberately independent of the evolving sync envelope and cached provider fields.
    @Serializable
    private data class Row(
        val id: String, val title: String, val malId: Long?, val status: LibraryStatus,
        val episodesWatched: Int, val totalEpisodes: Int?, val score: Int?, val notes: String?,
        val year: Int?, val lastModified: Double?,
        val releaseDate: String?, val season: String?, val isUnreleased: Boolean?, val airedEpisodes: Int?,
    ) {
        fun entry() = LibraryEntry(id, title, malId, status, episodesWatched, totalEpisodes, score,
            notes = notes, year = year, lastModified = lastModified, releaseDate = releaseDate,
            season = season, isUnreleased = isUnreleased, airedEpisodes = airedEpisodes)
    }

    @Serializable
    private data class Backup(val rows: List<Row>, val extras: PortableExtras)

    class Preview internal constructor(entries: List<LibraryEntry>, extras: PortableExtras? = null) {
        val extras = extras?.copy(
            tags = java.util.Collections.unmodifiableMap(extras.tags.mapValues { (_, tags) ->
                java.util.Collections.unmodifiableList(tags.toList())
            }),
            weights = java.util.Collections.unmodifiableMap(extras.weights.toMap()),
        )
        internal val rows = java.util.Collections.unmodifiableList(entries.toList())
        val count = rows.size
        val rated = rows.count { (it.score ?: 0) > 0 }
    }

    internal fun encode(entries: List<LibraryEntry>, extras: PortableExtras? = null): ByteArray = Telemetry.trace(Event.EXPORT) {
        require(entries.size in 1..10000)
        val rows = entries.map {
            Row(it.id,it.title,it.malId,it.status,it.episodesWatched,it.totalEpisodes,it.score,
                it.notes,it.year,it.lastModified,it.releaseDate,it.season,it.isUnreleased,it.airedEpisodes)
        }
        // Keep the original AVLIB01 array byte-for-byte when no extras were supplied.
        val json = if (extras == null) Json.encodeToString(rows) else Json.encodeToString(Backup(rows, extras))
        val payload = json.encodeToByteArray(throwOnInvalidSequence = true)
        require(payload.size <= LIMIT - 40)
        requireNotNull(DiscoveryNative.portable(payload,true))
    }

    fun preview(input: InputStream): Preview = Telemetry.trace(Event.IMPORT) {
        val data = ByteArrayOutputStream()
        val block = ByteArray(16384)
        while (true) {
            val n = input.read(block)
            if (n < 0) break
            require(n > 0 && data.size() + n <= LIMIT)
            data.write(block,0,n)
        }
        val body = requireNotNull(DiscoveryNative.portable(data.toByteArray(),false))
        val json = body.decodeToString(throwOnInvalidSequence = true)
        if (json.first { !it.isWhitespace() } == '[') {
            Preview(Json.decodeFromString<List<Row>>(json).map { it.entry() })
        } else {
            val backup = Json.decodeFromString<Backup>(json)
            Preview(backup.rows.map { it.entry() }, backup.extras)
        }
    }
}
