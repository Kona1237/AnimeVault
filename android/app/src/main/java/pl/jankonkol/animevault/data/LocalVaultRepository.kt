package pl.jankonkol.animevault.data

import pl.jankonkol.animevault.Event
import pl.jankonkol.animevault.Telemetry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import pl.jankonkol.animevault.data.AntiRollbackStore.AcceptedEnvelope
import pl.jankonkol.animevault.crypto.Avs1Crypto
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID

class LocalVaultRepository(
    private val stateFile: File,
    private val clock: Clock = Clock.systemUTC(),
    deferKnowledge: Boolean = false,
) {
    private var state = readState()
    private val knowledgeFile = stateFile.absoluteFile.resolveSibling("knowledge-pack.json")
    private var knowledge = if (deferKnowledge) null else readKnowledge()
    private var knowledgeLoaded = !deferKnowledge
    private val updates = MutableStateFlow(buildView(clock.instant()))
    private var refreshAt = nextReleaseRefresh(updates.value.bundle, clock.instant())
    val views: StateFlow<VaultView> = updates.asStateFlow()

    data class VaultView(
        val bundle: HubBundlePayload,
        val pendingDeltaCount: Int,
        val quarantinedDeltaCount: Int,
        val lastHubSequence: ULong?,
        val bundleTransfer: BundleTransfer?,
        val macPayload: Boolean,
        val bundleVersion: Int?,
        val migration: MigrationReview? = null,
        val awaitingPairing: Boolean = false,
        val importedLanguage: String? = null,
        val importedWeights: Map<String,Int>? = null,
        internal val knowledgeSequence: ULong? = null,
    ) {
        val hasSendableChanges: Boolean
            get() = pendingDeltaCount > 0 && !awaitingPairing && migration == null
    }


    @Serializable
    data class BundleTransfer(
        val status: Int,
        val downloadedBytes: Long,
        val savedBytes: Long = 0,
        val resumed: Boolean = false,
    )

    @Serializable
    private data class KnowledgeCache(
        val keyFingerprint: String,
        val hubDeviceId: String,
        val receipt: AcceptedEnvelope,
        val transfer: BundleCache,
    )

    @Serializable
    private data class KnowledgeFile(val cache: KnowledgeCache, val payload: HubKnowledgePackPayload)

    private data class CachedKnowledge(val cache: KnowledgeCache, val profiles: Map<Long, LibraryEntry>)

    internal data class EditStamp(val editedAt: Long, val baseHubSequence: ULong)

    @Serializable
    internal data class BundleCache(val url: String, val etag: String?, val bytes: Int)

    @Serializable
    private data class VaultState(
        val deviceId: String = "android-${UUID.randomUUID()}",
        val keyFingerprint: String? = null,
        val bundle: HubBundlePayload = HubBundlePayload(),
        val hubDeviceId: String? = null,
        val rollback: AntiRollbackStore = AntiRollbackStore(),
        val nextSequence: ULong = 1u,
        val pending: List<ClientDeltaPayload> = emptyList(),
        val awaitingBundle: ClientDeltaPayload = ClientDeltaPayload(),
        val acknowledged: List<ClientDeltaPayload> = emptyList(),
        val inFlight: InFlight? = null,
        val quarantined: List<ClientDeltaPayload> = emptyList(),
        val bundleCache: BundleCache? = null,
        val bundleTransfer: BundleTransfer? = null,
        val macPayload: Boolean = false,
        val bundleVersion: Int? = null,
        val hasRecommendationPages: Boolean = false,
        val hasBacklogPages: Boolean = false,
        val reviewingImport: Boolean = false,
        val imported: PortableExtras? = null,
        val approvedTags: Map<String,Set<String>> = emptyMap(),
    ) {
        fun view(now: Instant, profiles: Map<Long, LibraryEntry>): VaultView {
            val overlay = ClientDeltaPayload.coalesce(
                sequenceOf(awaitingBundle) + acknowledged.asSequence() + pending.asSequence(),
            )
            // While reviewing, keep the restored phone editable and the Hub snapshot separate.
            val visible = overlay.applyTo(if (reviewingImport) bundle.copy(libraryEntries=emptyList()) else bundle)
            val review = if (reviewingImport && hubDeviceId != null) MigrationReview(
                visible.libraryEntries, bundle.libraryEntries, rollback.maxSequenceSeen(hubDeviceId),
            ) else null
            val repaired = visible.copy(libraryEntries = visible.libraryEntries.map { it.withLegacyAlienStageId() })
            val projected = repaired.withKnowledge(profiles).withSyncedPosters().withReleaseStatuses(now)
            val tagged = if (approvedTags.isEmpty() && imported?.tags.isNullOrEmpty()) projected else projected.copy(
                libraryEntries = projected.libraryEntries.map { entry ->
                    val transferred = imported?.tags?.get(entry.id).orEmpty()
                    val local = approvedTags[entry.id].orEmpty().map { AnimeTag(it,100) }
                    if (transferred.isEmpty() && local.isEmpty()) entry else entry.copy(
                        tags = (transferred + entry.tags + local).distinctBy { it.name.lowercase() })
                })
            return VaultView(
                tagged,
                pending.size, quarantined.size, hubDeviceId?.let(rollback::maxSequenceSeen),
                bundleTransfer, macPayload, bundleVersion,
                importedLanguage=imported?.language, importedWeights=imported?.weights,
                migration = review, awaitingPairing = reviewingImport && hubDeviceId == null,
            )
        }
    }

    private fun readState(): VaultState = Telemetry.trace(Event.READ) {
        if (!stateFile.isFile) return@trace VaultState()
        val json = stateFile.readText()
        val snapshot = vaultJson.decodeFromString<VaultState>(json)
        if (!json.contains("\"macRecords\"")) return@trace snapshot
        val records = (vaultJson.parseToJsonElement(json) as? JsonObject)?.get("macRecords") as? JsonObject
            ?: return@trace snapshot
        // Previous Android versions retained the Swift record to recover fields
        // absent from the projection. Migrate those fields and discard the copy.
        val migrated = snapshot.copy(macPayload = true, bundle = snapshot.bundle.copy(
            libraryEntries = snapshot.bundle.libraryEntries.map { entry ->
                val record = records[entry.id] as? JsonObject ?: return@map entry
                entry.withMacMetadata(record).withLegacyFields(record).copy(status = macRecordStatus(record.string("status")))
            },
        ))
        try {
            Telemetry.trace(Event.SAVE) {
                writeAtomically(stateFile.absoluteFile, vaultJson.encodeToString(migrated))
            }
        } catch (_: IOException) {
            // Recover the offline view even when storage cannot be rewritten.
        }
        migrated
    }

    private fun readKnowledge(): CachedKnowledge? = try {
        if (!knowledgeFile.isFile) null else {
            val stored = vaultJson.decodeFromString<KnowledgeFile>(KnowledgeCacheCodec.read(knowledgeFile))
            CachedKnowledge(stored.cache, stored.payload.profiles())
        }
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IOException) {
        null
    }

    @Synchronized
    internal fun loadCachedKnowledge() {
        if (knowledgeLoaded) return
        knowledge = readKnowledge()
        knowledgeLoaded = true
        if (activeKnowledge() != null) publishView()
    }

    private fun activeKnowledge(): CachedKnowledge? = knowledge?.takeIf {
        it.cache.hubDeviceId == state.hubDeviceId && it.cache.keyFingerprint == state.keyFingerprint
    }

    private fun buildView(now: Instant): VaultView {
        val enrichment = activeKnowledge()
        return state.view(now, enrichment?.profiles.orEmpty()).copy(knowledgeSequence = enrichment?.cache?.receipt?.sequence)
    }

    @Synchronized
    internal fun enrichDetails(entry: LibraryEntry): LibraryEntry = entry.withKnowledge(activeKnowledge()?.profiles?.get(entry.malId))

    @Synchronized
    internal fun knowledgeCache(url: String, key: ByteArray): BundleCache? {
        loadCachedKnowledge()
        return knowledge?.cache?.takeIf {
            it.transfer.url == url && it.keyFingerprint == key.sha256Hex() &&
                (state.hubDeviceId == null || state.hubDeviceId == it.hubDeviceId)
        }?.transfer
    }

    @Synchronized
    internal fun mergeKnowledgePack(key: ByteArray, envelope: ByteArray, transfer: BundleCache): Boolean {
        checkPairing(key)
        loadCachedKnowledge()
        val header = Avs1Crypto.inspect(envelope)
        val fingerprint = key.sha256Hex()
        if (state.hubDeviceId != null && state.hubDeviceId != header.deviceId) {
            throw Avs1Crypto.InvalidEnvelope("AVS1 knowledge pack Hub device changed")
        }
        val prior = knowledge?.cache?.takeIf { it.hubDeviceId == header.deviceId && it.keyFingerprint == fingerprint }
        val receipt = AcceptedEnvelope(header.sequence, envelope.sha256Hex())
        val same = header.kind == Avs1Crypto.Kind.KNOWLEDGE_PACK && prior?.receipt == receipt
        if (same && prior?.transfer == transfer) return false

        val opened = Avs1Crypto.open(
            key, envelope, Avs1Crypto.Kind.KNOWLEDGE_PACK,
            if (same) 0uL else prior?.receipt?.sequence ?: 0uL,
        )
        val payload = try {
            vaultJson.decodeFromString<HubKnowledgePackPayload>(
                opened.payload.decodeToString(throwOnInvalidSequence = true),
            )
        } catch (error: IllegalArgumentException) {
            throw Avs1Crypto.InvalidEnvelope("Invalid Hub knowledge pack JSON", error)
        } catch (error: java.nio.charset.CharacterCodingException) {
            throw Avs1Crypto.InvalidEnvelope("Invalid Hub knowledge pack UTF-8", error)
        }
        if (payload.hubDeviceID != null && payload.hubDeviceID != header.deviceId) {
            throw Avs1Crypto.InvalidEnvelope("Invalid Hub knowledge pack device")
        }
        val profiles = try {
            if (same) checkNotNull(knowledge).profiles else payload.profiles()
        } catch (error: IllegalArgumentException) {
            throw Avs1Crypto.InvalidEnvelope("Invalid Hub knowledge pack profile index", error)
        }
        val cache = KnowledgeCache(fingerprint, header.deviceId, receipt, transfer)
        writeAtomically(knowledgeFile, KnowledgeCacheCodec.encode(vaultJson.encodeToString(KnowledgeFile(cache, payload))))
        knowledge = CachedKnowledge(cache, profiles)
        if (!same) publishView()
        return !same
    }

    @Serializable
    internal data class InFlight(val sequence: ULong, val editCount: Int, val base64: String) {
        fun envelope(): ByteArray = Base64.getDecoder().decode(base64)

        fun fitsHubLimit(): Boolean {
            val padding = if (base64.endsWith("==")) 2 else if (base64.endsWith("=")) 1 else 0
            return base64.length / 4 * 3 - padding <= HUB_DELTA_UPLOAD_LIMIT
        }
    }

    @Synchronized
    internal fun checkPairing(masterKey: ByteArray) {
        val fingerprint = masterKey.sha256Hex()
        require(state.keyFingerprint == null || state.keyFingerprint == fingerprint) {
            "Ten telefon jest już połączony z innym kluczem sejfu."
        }
    }

    fun search(query: String, status: LibraryStatus? = null): List<LibraryEntry> =
        LibrarySearchEngine(views.value.bundle.libraryEntries)
            .search(query, LibraryFilters(selectedStatuses = setOfNotNull(status))).entries

    @Synchronized
    internal fun refreshReleaseStatuses() {
        val now = clock.instant()
        if (now < refreshAt) return
        val view = updates.value
        val bundle = view.bundle.withReleaseStatuses(now)
        if (bundle !== view.bundle) updates.value = view.copy(bundle = bundle)
        refreshAt = nextReleaseRefresh(bundle, now)
    }

    private fun nextReleaseRefresh(bundle: HubBundlePayload, now: Instant): Instant {
        val midnight = now.atOffset(ZoneOffset.UTC).toLocalDate().plusDays(1)
            .atStartOfDay().toInstant(ZoneOffset.UTC)
        val nextEvent = bundle.airingSchedule.asSequence().filter { it.episode == 1 }
            .map(AiringEntry::airsAt).filter { it > now.epochSecond }.minOrNull()
        val nextRelease = bundle.libraryEntries.asSequence().filter { it.status.isAutomatic }
            .mapNotNull { entry ->
                try {
                    entry.releaseDate?.let(Instant::parse)
                } catch (_: java.time.format.DateTimeParseException) {
                    null
                }
            }.filter { it > now }.minOrNull()
        return minOf(midnight, nextEvent?.let(Instant::ofEpochSecond) ?: midnight, nextRelease ?: midnight)
    }

    internal fun editStamp(): EditStamp = EditStamp(clock.instant().epochSecond, updates.value.lastHubSequence ?: 0uL)

    @Synchronized
    fun incrementEpisode(animeId: String): Boolean = editEntry(animeId, episodeChange = 1)

    @Synchronized
    fun decrementEpisode(animeId: String): Boolean = editEntry(animeId, episodeChange = -1)

    @Synchronized
    internal fun addUpcoming(recommendation: Recommendation, stamp: EditStamp = editStamp()): Boolean {
        return addEntry(recommendation.asLibraryEntry(recommendation.id), stamp)
    }

    @Synchronized
    internal fun addCatalogEntry(entry: LibraryEntry, stamp: EditStamp = editStamp()): Boolean =
        addEntry(entry, stamp)

    private fun addEntry(candidate: LibraryEntry, stamp: EditStamp): Boolean {
        return addCatalogEntries(listOf(candidate), stamp) > 0
    }

    @Synchronized
    internal fun addCatalogEntries(candidates: List<LibraryEntry>, stamp: EditStamp = editStamp()): Int {
        val current = views.value.bundle
        val selected = mutableListOf<LibraryEntry>()
        for (item in candidates) {
            if (current.detailMatch(item) == null &&
                findLibraryEntry(selected, item.id, item.malId, item.title) == null
            ) selected += item
        }
        if (selected.isEmpty()) return 0
        val now = Instant.ofEpochSecond(stamp.editedAt)
        // One durable write, separate queue entries so large batches can split during sync.
        val additions = selected.map { item ->
            val entry = item.copy(
                id = UUID.randomUUID().toString().uppercase(java.util.Locale.ROOT),
                lastModified = stamp.editedAt.toDouble(),
            ).withReleaseStatus(now)
            ClientDeltaPayload(libraryAdditions = listOf(entry))
        }
        commit(state.copy(pending = state.pending + additions))
        return additions.size
    }

    @Synchronized
    internal fun editDetails(
        anime: LibraryEntry,
        score: Int? = null,
        status: LibraryStatus? = null,
        episodeChange: Int = 0,
        comments: String? = null,
        stamp: EditStamp = editStamp(),
    ): Boolean {
        require(score == null || score in 0..10)
        require(episodeChange in -1..1)
        val current = views.value.bundle.detailMatch(anime)
        val baseline = current ?: anime.withReleaseStatus(clock.instant())
        val update = baseline.detailMutation(score, status, episodeChange, isNew = current == null, comments = comments)
        if (current != null) return enqueueIfChanged(update, current.malId, stamp)
        if (update.isEmpty()) return false
        // A detail card can contain hydrated enrichment. Persist only the
        // catalog fields needed to create the entry and the actual user edit.
        val addition = LibraryEntry(
            id = UUID.randomUUID().toString().uppercase(java.util.Locale.ROOT),
            title = baseline.title, malId = baseline.malId, status = baseline.status,
            totalEpisodes = baseline.totalEpisodes, synopsisPl = baseline.synopsisPl,
            trailerUrl = baseline.trailerUrl, coverUrl = baseline.coverUrl, year = baseline.year, genres = baseline.genres,
            englishTitle = baseline.englishTitle, romajiTitle = baseline.romajiTitle,
            releaseDate = baseline.releaseDate, catalogStatus = baseline.catalogStatus, isUnreleased = baseline.isUnreleased,
            airedEpisodes = baseline.airedEpisodes, season = baseline.season, lastModified = stamp.editedAt.toDouble(),
        )
        val added = update.applyTo(addition)
        return enqueue(ClientDeltaPayload(libraryAdditions = listOf(added)))
    }

    @Synchronized
    internal fun setScore(animeId: String, score: Int, stamp: EditStamp = editStamp()): Boolean {
        require(score in 0..10)
        return editEntry(animeId, score = score, stamp = stamp)
    }

    @Synchronized
    fun setStatus(animeId: String, status: LibraryStatus): Boolean = editEntry(animeId, status = status)

    @Synchronized
    internal fun recordOpinion(
        recommendation: Recommendation,
        sentiment: FeedbackSentiment?,
        reason: FeedbackReason? = null,
        stamp: EditStamp = editStamp(),
    ): Boolean {
        require(sentiment == FeedbackSentiment.DISLIKE || reason == null)
        val seed = FeedbackSignal(recommendation.malId, recommendation.title, recommendationReason = recommendation.reason)
        val previous = views.value.bundle.feedbackSignals.find { it.identity() == seed.identity() }
        if (sentiment == null && (previous == null || previous.deleted)) return false
        if (previous != null && !previous.deleted && previous.sentiment == sentiment && previous.reason == reason) return false
        val signal = (previous ?: seed).copy(
            sentiment = sentiment, reason = reason, deleted = sentiment == null, updatedAt = stamp.editedAt,
        )
        return enqueue(ClientDeltaPayload(feedbackSignals = listOf(signal)))
    }

    private fun editEntry(
        animeId: String, score: Int? = null, status: LibraryStatus? = null, episodeChange: Int = 0,
        stamp: EditStamp = editStamp(),
    ): Boolean {
        val entry = views.value.bundle.libraryEntries.find { it.id == animeId } ?: return false
        return enqueueIfChanged(entry.detailMutation(score, status, episodeChange), entry.malId, stamp)
    }

    private fun enqueueIfChanged(mutation: LibraryMutation, malId: Long?, stamp: EditStamp): Boolean {
        if (mutation.isEmpty()) return false
        val patch = LibraryFieldPatch(
            mutation.animeId, malId, stamp.baseHubSequence, stamp.editedAt, mutation.status,
            mutation.episodesWatched, mutation.score, mutation.comments, mutation.allowEpisodeDecrease,
        )
        return enqueue(ClientDeltaPayload(libraryMutations = listOf(mutation), fieldPatches = listOf(patch)))
    }

    private fun enqueue(delta: ClientDeltaPayload): Boolean {
        val frozen = state.inFlight?.editCount ?: 0
        val mutation = delta.libraryMutations.singleOrNull()
        val signal = delta.feedbackSignals.singleOrNull()
        val index = state.pending.indexOfLast { queued ->
            mutation != null && queued.libraryMutations.any { it.animeId == mutation.animeId } ||
                signal != null && queued.feedbackSignals.any { it.identity() == signal.identity() }
        }
        val pending = if (index >= frozen && state.pending[index].fieldPatches.size < MAX_EDITS_PER_DELTA) {
            state.pending.toMutableList().apply {
                this[index] = ClientDeltaPayload.coalesce(sequenceOf(this[index], delta))
            }
        } else {
            state.pending + delta
        }
        commit(state.copy(pending = pending))
        return true
    }

    @Synchronized
    internal fun bundleCache(url: String): BundleCache? =
        state.bundleCache?.takeIf { it.url == url && state.hasRecommendationPages && state.hasBacklogPages }

    @Synchronized
    internal fun recordTransfer(transfer: BundleTransfer) {
        if (state.bundleTransfer != transfer) commit(state.copy(bundleTransfer = transfer), refreshView = false)
    }

    @Synchronized
    internal fun mergeBundle(
        masterKey: ByteArray,
        envelope: ByteArray,
        cache: BundleCache? = null,
        transfer: BundleTransfer? = null,
    ): Boolean {
        checkPairing(masterKey)
        val header = Avs1Crypto.inspect(envelope)
        val hash = envelope.sha256Hex()
        val acceptedCopy = header.kind == Avs1Crypto.Kind.HUB_BUNDLE && state.rollback.isAcceptedCopy(header, hash)
        if (acceptedCopy && state.hasRecommendationPages && state.hasBacklogPages) {
            if (cache != null && (cache != state.bundleCache || transfer != state.bundleTransfer)) {
                commit(state.copy(bundleCache = cache, bundleTransfer = transfer), refreshView = false)
            }
            return false
        }
        val opened = Avs1Crypto.open(
            masterKey, envelope, Avs1Crypto.Kind.HUB_BUNDLE,
            if (acceptedCopy) 0uL else state.rollback.maxSequenceSeen(header.deviceId),
        )
        if (state.hubDeviceId != null && state.hubDeviceId != header.deviceId) {
            throw Avs1Crypto.InvalidEnvelope("AVS1 Hub device changed")
        }
        val bundle = try {
            val wirePayload = opened.payload
            // AVS1 v1 has no compression flag. A zlib CMF byte cannot start a JSON object or its whitespace.
            val payload = if (opened.version == Avs1Crypto.VERSION_V1 &&
                wirePayload.firstOrNull()?.toInt()?.and(0x0f) == 8
            ) Avs1Crypto.inflate(wirePayload) else wirePayload
            decodeHubPayload(payload.decodeToString(throwOnInvalidSequence = true), header.deviceId)
        } catch (error: Avs1Crypto.InvalidEnvelope) {
            throw error
        } catch (error: IllegalArgumentException) {
            throw Avs1Crypto.InvalidEnvelope("Invalid Hub bundle JSON", error)
        } catch (error: java.nio.charset.CharacterCodingException) {
            throw Avs1Crypto.InvalidEnvelope("Invalid Hub bundle UTF-8", error)
        }
        val latest = bundle.payload.validated().let {
            it.copy(recommendations = it.recommendations.take(SYNCED_RECOMMENDATION_LIMIT))
        }
        // A pre-pagination cache discarded everything after item 20. Recover only the
        // array from the exact accepted envelope without reapplying its sync receipts.
        if (acceptedCopy) {
            val changed = latest.recommendations != state.bundle.recommendations ||
                latest.seasonalCatalogs != state.bundle.seasonalCatalogs ||
                latest.backlogRecommendations != state.bundle.backlogRecommendations ||
                latest.backlogReserve != state.bundle.backlogReserve
            commit(state.copy(
                bundle = state.bundle.copy(
                    recommendations = latest.recommendations,
                    seasonalCatalogs = latest.seasonalCatalogs,
                    backlogRecommendations = latest.backlogRecommendations,
                    backlogReserve = latest.backlogReserve,
                ),
                bundleCache = cache ?: state.bundleCache,
                bundleTransfer = transfer ?: state.bundleTransfer,
                hasRecommendationPages = true, hasBacklogPages = true,
            ), refreshView = changed)
            return changed
        }
        val applied = latest.appliedClientSequences?.get(state.deviceId)
        val flight = state.inFlight?.takeIf { applied != null && it.sequence <= applied }
        val legacyAwaiting = if (applied != null && applied >= state.nextSequence - 1u) {
            ClientDeltaPayload()
        } else state.awaitingBundle.afterObserving(latest)
        val unobserved = state.acknowledged.filterNot { delta ->
            applied != null && delta.sequence?.let { it <= applied } == true
        }
        val observed = if (latest.appliedClientSequences != null) unobserved else {
            unobserved.afterObservingLegacyBundle(latest)
        }
        commit(state.copy(
            keyFingerprint = state.keyFingerprint ?: masterKey.sha256Hex(),
            bundle = latest,
            hubDeviceId = opened.header.deviceId,
            rollback = state.rollback.accepting(opened.header, hash),
            awaitingBundle = legacyAwaiting,
            acknowledged = observed,
            pending = state.pending.drop(flight?.editCount ?: 0),
            inFlight = state.inFlight.takeIf { flight == null },
            nextSequence = if (applied != null && applied >= state.nextSequence) {
                if (applied == ULong.MAX_VALUE) applied else applied + 1u
            } else state.nextSequence,
            bundleCache = cache,
            bundleTransfer = transfer,
            macPayload = bundle.macPayload,
            bundleVersion = opened.version,
            hasRecommendationPages = true, hasBacklogPages = true,
        ))
        return true
    }

    @Synchronized
    internal fun prepareDelta(masterKey: ByteArray): InFlight? {
        checkPairing(masterKey)
        if (state.reviewingImport) return null
        state.inFlight?.let { if (it.fitsHubLimit()) return it }
        if (state.pending.isEmpty()) return null
        check(state.nextSequence != ULong.MAX_VALUE) { "Android delta sequence exhausted" }
        val now = clock.instant()
        val header = Avs1Crypto.Header(
            Avs1Crypto.Kind.CLIENT_DELTA, state.nextSequence, now.epochSecond.toULong(), state.deviceId,
        )
        val current = if (state.macPayload || state.pending.any { edit -> edit.fieldPatches.any { it.malId == null } }) {
            ClientDeltaPayload.coalesce(sequenceOf(state.awaitingBundle) + state.acknowledged.asSequence())
                .applyTo(state.bundle)
        } else state.bundle
        val quarantined = mutableListOf<ClientDeltaPayload>()
        var editCount = minOf(state.pending.size, state.inFlight?.editCount ?: MAX_EDITS_PER_DELTA)
        while (quarantined.size < state.pending.size) {
            val edits = state.pending.subList(quarantined.size, quarantined.size + editCount)
            val payload = ClientDeltaPayload.coalesce(edits.asSequence())
            val wirePayload = if (!state.macPayload) vaultJson.encodeToString(payload.withLegacyAlienStageId(current))
                else encodeMacDelta(payload, current, header.deviceId, now)
            val sealed = try {
                Avs1Crypto.seal(masterKey, header, wirePayload.encodeToByteArray())
            } catch (_: Avs1Crypto.PayloadTooLarge) {
                null
            }
            if (sealed != null && sealed.size <= HUB_DELTA_UPLOAD_LIMIT) {
                val flight = InFlight(header.sequence, editCount, Base64.getEncoder().encodeToString(sealed))
                commit(state.copy(
                    pending = edits.map { it.copy(sequence = flight.sequence) } +
                        state.pending.drop(quarantined.size + editCount),
                    quarantined = state.quarantined + quarantined,
                    inFlight = flight,
                    nextSequence = state.nextSequence + 1u,
                ), refreshView = quarantined.isNotEmpty())
                return flight
            }
            if (editCount > 1) {
                editCount /= 2
            } else {
                quarantined.add(edits.single())
                editCount = minOf(MAX_EDITS_PER_DELTA, state.pending.size - quarantined.size)
            }
        }
        commit(state.copy(pending = emptyList(), quarantined = state.quarantined + quarantined, inFlight = null))
        return null
    }

    @Synchronized
    internal fun acknowledge(sequence: ULong) {
        val flight = checkNotNull(state.inFlight)
        check(flight.sequence == sequence)
        val applied = state.bundle.appliedClientSequences?.get(state.deviceId)
        val sent = ClientDeltaPayload.coalesce(state.pending.asSequence().take(flight.editCount))
            .copy(sequence = sequence, fieldPatches = emptyList())
        commit(state.copy(
            pending = state.pending.drop(flight.editCount),
            acknowledged = if (applied != null && applied >= sequence) state.acknowledged else state.acknowledged + sent,
            inFlight = null,
        ), refreshView = applied != null && applied >= sequence)
    }

    @Synchronized
    internal fun approveTag(id: String, tag: SuggestedTag) {
        val entry = checkNotNull(views.value.bundle.libraryEntries.find { it.id == id })
        if (entry.tags.any { it.name.equals(tag.label,true) }) return
        val names = state.approvedTags[id].orEmpty() + tag.label
        commit(state.copy(approvedTags = state.approvedTags + (id to names)))
    }

    @Synchronized
    internal fun exportWithPreferences(weights: Map<String,Int>, language: String): ByteArray {
        val entries = views.value.bundle.libraryEntries
        val tags = entries.filter { it.tags.isNotEmpty() }.associate { it.id to it.tags.distinctBy { t -> t.name.lowercase() } }
        return PortableLibrary.encode(entries,PortableExtras(tags=tags,weights=weights,language=language))
    }

    internal fun exportPortable(): ByteArray =
        PortableLibrary.encode(views.value.bundle.libraryEntries)

    @Synchronized
    internal fun restorePortable(preview: PortableLibrary.Preview) {
        check(!stateFile.exists() && state.keyFingerprint == null && state.hubDeviceId == null &&
            state.pending.isEmpty() && views.value.bundle.libraryEntries.isEmpty())
        val additions = preview.rows.map { ClientDeltaPayload(libraryAdditions = listOf(it)) }
        val next = state.copy(pending = additions, reviewingImport = true, imported = preview.extras)
        // Validate the full projected view before the atomic file replacement.
        check(next.view(clock.instant(),emptyMap()).bundle.libraryEntries.size == preview.count)
        commit(next)
    }

    @Synchronized
    internal fun resolveMigration(review: MigrationReview, local: Set<Int>) = Telemetry.trace(Event.IMPORT) {
        check(state.reviewingImport && views.value.migration === review && state.inFlight == null)
        val edits = review.resolve(local,clock.instant().epochSecond)
        val signals = state.pending.filter { it.feedbackSignals.isNotEmpty() }
        val tags = buildMap {
            review.rows.forEachIndexed { i, row ->
                state.approvedTags[row.id]?.let { put(review.targetId(i),it) }
            }
        }
        val imported = state.imported?.let { extras ->
            extras.copy(tags = buildMap {
                review.rows.forEachIndexed { i,row ->
                    extras.tags[row.id]?.let { put(review.targetId(i),it) }
                }
            })
        }
        commit(state.copy(reviewingImport=false, pending=edits+signals, approvedTags=tags, imported=imported))
    }

    private fun publishView() {
        val now = clock.instant()
        val snapshot = buildView(now)
        updates.value = snapshot
        refreshAt = nextReleaseRefresh(snapshot.bundle, now)
    }

    @Throws(IOException::class)
    private fun commit(next: VaultState, refreshView: Boolean = true) {
        Telemetry.trace(Event.SAVE) {
            writeAtomically(stateFile.absoluteFile, vaultJson.encodeToString(next))
        }
        state = next
        if (refreshView) publishView() else updates.value = updates.value.copy(
            bundleTransfer = next.bundleTransfer, pendingDeltaCount = next.pending.size,
        )
    }

    private fun writeAtomically(destination: File, json: String) =
        writeAtomically(destination, json.encodeToByteArray())

    private fun writeAtomically(destination: File, bytes: ByteArray) {
        val parent = checkNotNull(destination.parentFile)
        if (!parent.mkdirs() && !parent.isDirectory) throw IOException("Cannot create vault directory")
        val temporary = File.createTempFile("vault-", ".tmp", parent)
        try {
            FileOutputStream(temporary).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            Files.move(
                temporary.toPath(), destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
            )
            try {
                FileChannel.open(parent.toPath(), StandardOpenOption.READ).use { it.force(true) }
            } catch (_: IOException) {
                // Some filesystems disallow opening or syncing a directory.
            } catch (_: UnsupportedOperationException) {
                // The provider does not support directory channels.
            }
        } finally {
            temporary.delete()
        }
    }

    private companion object {
        const val MAX_EDITS_PER_DELTA = 100
    }
}
