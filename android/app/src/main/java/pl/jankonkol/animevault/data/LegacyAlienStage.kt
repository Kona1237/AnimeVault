package pl.jankonkol.animevault.data

// 0.6.3 replaced the catalog ID with a local UUID when adding the entry.
private fun LibraryEntry.isLegacyAlienStage() =
    malId == null && title == "Alien Stage" &&
        watchPageURL == "https://www.youtube.com/watch?v=qQlVtAiFARI"

internal fun LibraryEntry.withLegacyAlienStageId(): LibraryEntry =
    if (isLegacyAlienStage()) copy(malId = 55255L) else this

// Work on the outgoing projection only. Never rewrite a queued edit or a sealed envelope.
internal fun ClientDeltaPayload.withLegacyAlienStageId(current: HubBundlePayload): ClientDeltaPayload {
    if (libraryAdditions.isEmpty() && fieldPatches.none { it.malId == null }) return this
    val entries = (current.libraryEntries + libraryAdditions).associateBy { it.id }
    return copy(
        libraryAdditions = libraryAdditions.map { it.withLegacyAlienStageId() },
        fieldPatches = fieldPatches.map { patch ->
            if (patch.malId == null && entries[patch.uuid]?.isLegacyAlienStage() == true)
                patch.copy(malId = 55255L)
            else patch
        },
    )
}
