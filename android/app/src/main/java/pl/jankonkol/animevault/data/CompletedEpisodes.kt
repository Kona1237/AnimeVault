package pl.jankonkol.animevault.data

internal val LibraryEntry.knownEpisodeTotal: Int?
    get() = totalEpisodes?.takeIf { it > 0 }

internal val LibraryEntry.canIncrement: Boolean
    get() = episodesWatched < (knownEpisodeTotal ?: Int.MAX_VALUE)

internal fun LibraryEntry.detailMutation(
    score: Int? = null,
    status: LibraryStatus? = null,
    episodeChange: Int = 0,
    isNew: Boolean = false,
    comments: String? = null,
): LibraryMutation {
    val total = knownEpisodeTotal
    val progress = when {
        status == LibraryStatus.COMPLETED && total != null -> total
        episodeChange == 1 && canIncrement -> episodesWatched + 1
        episodeChange == -1 && episodesWatched > 0 -> episodesWatched - 1
        else -> episodesWatched
    }
    val nextStatus = status ?: LibraryStatus.COMPLETED.takeIf {
        episodeChange == 1 && progress > episodesWatched && progress == total &&
            (this.status.isAutomatic || this.status == LibraryStatus.WATCHING || this.status == LibraryStatus.ON_HOLD)
    }
    return LibraryMutation(
        animeId = id,
        score = score?.takeUnless { it == (this.score ?: 0) },
        comments = comments?.takeUnless { it == notes.orEmpty() },
        status = nextStatus?.takeUnless { !isNew && it == this.status },
        episodesWatched = progress.takeUnless { it == episodesWatched },
        allowEpisodeDecrease = progress < episodesWatched,
    )
}
