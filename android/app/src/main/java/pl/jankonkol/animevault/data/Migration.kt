package pl.jankonkol.animevault.data

import kotlinx.serialization.json.*
import pl.jankonkol.animevault.ui.DiscoveryNative

class MigrationReview internal constructor(
    val rows: List<LibraryEntry>, hub: List<LibraryEntry>, val revision: ULong,
) {
    private fun keys(entries: List<LibraryEntry>) = buildJsonArray {
        entries.forEach { row -> addJsonArray { add(row.id); add(JsonPrimitive(row.malId)) } }
    }
    private val matches = DiscoveryNative.migration(JsonArray(listOf(keys(rows),keys(hub))).toString())
    val ambiguous = matches == null
    private val remote = rows.indices.map { i -> matches?.let { hub.getOrNull(it[i]) } }
    val additions = remote.count { it == null }
    val conflicts = rows.indices.filter { i ->
        val other = remote[i] ?: return@filter false
        val row = rows[i]
        row.status != other.status || row.episodesWatched != other.episodesWatched ||
            row.score != other.score || row.notes.orEmpty() != other.notes.orEmpty()
    }
    fun hubAt(i: Int) = checkNotNull(remote[i])

    internal fun targetId(i: Int) = remote[i]?.id ?: rows[i].id

    internal fun resolve(local: Set<Int>, time: Long): List<ClientDeltaPayload> {
        check(!ambiguous)
        require(conflicts.toSet().containsAll(local))
        return rows.mapIndexedNotNull { i, row ->
            val other = remote[i] ?: return@mapIndexedNotNull ClientDeltaPayload(libraryAdditions=listOf(row))
            val selected = if (i in local) row else other
            val rating = selected.score?.takeIf { it > 0 } ?: row.score?.takeIf { it > 0 }
            val change = LibraryMutation(
                other.id, rating?.takeIf { it != other.score },
                selected.status.takeIf { it != other.status },
                selected.episodesWatched.takeIf { it != other.episodesWatched },
                selected.episodesWatched < other.episodesWatched,
                selected.notes.orEmpty().takeIf { it != other.notes.orEmpty() },
            )
            if (change.isEmpty()) return@mapIndexedNotNull null
            val patch = LibraryFieldPatch(other.id, other.malId, revision, time, change.status,
                change.episodesWatched, change.score, change.comments, change.allowEpisodeDecrease)
            ClientDeltaPayload(libraryMutations=listOf(change),fieldPatches=listOf(patch))
        }
    }
}
