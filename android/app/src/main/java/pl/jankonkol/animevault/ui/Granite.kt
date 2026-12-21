package pl.jankonkol.animevault.ui

import ai.onnxruntime.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import android.content.Context
import java.io.*
import java.nio.LongBuffer
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import pl.jankonkol.animevault.*
import pl.jankonkol.animevault.data.*

private const val MODEL = "704c1ebca5fbb7cd83ced41827658ac4c9990c64f7f2874d22b78044e5022e22"
private const val VOCAB = "51947676cae1f991fa51c6b9a24e14ee5460e5f0b9f692f13bb3159829d1592a"
private const val E5 = "f80102d3f2a1229f387d3c81909990d8945513e347b0eab049f7de3c6f98c193"
private const val E5_VOCAB = "0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39"
private const val MINI = "66fc00f5f29afcaff34092e1bdd20008ca3918265a82fb9695a551e510cc4ebc"
private const val MINI_VOCAB = "b60b6b43406a48bf3638526314f3d232d97058bc93472ff2de930d43686fa441"
internal fun matchingModel(model: String, tokenizer: String) =
    (model == MINI && tokenizer == MINI_VOCAB) ||
    (model == E5 && tokenizer == E5_VOCAB) || (model == MODEL && tokenizer == VOCAB)

private const val REQUIRED = 97858099L + 25301671L

internal fun canInstallGranite(space: Long) = space >= REQUIRED + 32L * 1024 * 1024

private fun verified(input: InputStream, target: File?): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val output = target?.outputStream()
    output.use {
        val chunk = ByteArray(65536)
        var size = 0L
        while (true) {
            val n = input.read(chunk)
            if (n < 0) break
            size += n
            require(size <= 118308185L)
            digest.update(chunk,0,n)
            it?.write(chunk,0,n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun semanticExtras(exact: List<LibraryEntry>, candidates: List<LibraryEntry>): List<LibraryEntry> {
    if (exact.isEmpty()) return candidates
    val seen = exact.mapTo(hashSetOf()) { it.id }
    return candidates.filter { seen.add(it.id) }
}

internal fun mergeFusion(text: LibrarySearchResult, combined: List<LibraryEntry>): LibrarySearchResult {
    if (combined === text.entries) return text
    val reasons = text.reasons.toMutableMap()
    val flags = IntArray(combined.size) { i ->
        val row = combined[i]
        if (i >= text.entries.size) reasons[row.id] = MatchReason.SEMANTIC
        when (reasons[row.id]) {
            MatchReason.PREFIX, MatchReason.EXACT -> 2
            MatchReason.SEMANTIC -> 1
            else -> 0
        }
    }
    val order = DiscoveryNative.hybridOrder(flags) ?: return text
    return text.copy(entries = order.map { combined[it] }, reasons = reasons)
}

internal object Granite {
    private val lock = Mutex()
    private var indexedSnapshot: List<LibraryEntry>? = null
    private var session: OrtSession? = null
    private fun root(ctx: Context) = ctx.noBackupFilesDir.resolve("granite-r2")
    fun installed(ctx: Context) = root(ctx).isDirectory

    suspend fun install(ctx: Context, inputs: List<() -> InputStream>) = withContext(Dispatchers.IO) {
        lock.withLock {
            require(inputs.size == 2 && !installed(ctx))
            check(canInstallGranite(android.os.StatFs(ctx.noBackupFilesDir.path).availableBytes))
            val stage = ctx.noBackupFilesDir.resolve("granite-stage")
            stage.deleteRecursively()
            check(stage.mkdir())
            try {
                val parts = mutableMapOf<String,String>()
                for (open in inputs) {
                    val tmp = stage.resolve("part")
                    val digest = open().use { verified(it,tmp) }
                    val name = when (digest) {
                        MODEL, E5, MINI -> "model.onnx"
                        VOCAB, E5_VOCAB, MINI_VOCAB -> "tokenizer.json"
                        else -> error("Invalid model")
                    }
                    parts[name] = digest
                    val out = stage.resolve(name)
                    check(!out.exists() && tmp.renameTo(out))
                }
                require(matchingModel(parts.getValue("model.onnx"),parts.getValue("tokenizer.json")))
                check(android.os.StatFs(stage.path).availableBytes >= 32L*1024*1024)
                check(stage.renameTo(root(ctx)))
            } finally { stage.deleteRecursively() }
        }
    }

    suspend fun release(ctx: Context, remove: Boolean) = withContext(Dispatchers.IO) {
        lock.withLock {
            indexedSnapshot = null
            VectorStore.close()
            session?.close()
            session = null
            DiscoveryNative.tokens("","")
            if (remove) check(root(ctx).deleteRecursively())
        }
    }

    fun mini(ctx: Context) = root(ctx).resolve("model.onnx").length() == 118308126L
    fun e5(ctx: Context) = root(ctx).resolve("model.onnx").length() == 118308185L

    private fun encode(ctx: Context, text: String, passage: Boolean = false): FloatArray {
        val env = OrtEnvironment.getEnvironment()
        val dir = root(ctx)
        val e5Model = e5(ctx)
        val multilingual = e5Model || mini(ctx)
        val model = session ?: OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            val file = dir.resolve("model.onnx")
            check(file.inputStream().use { verified(it,null) } == (if (e5Model) E5 else if (multilingual) MINI else MODEL))
            check(dir.resolve("tokenizer.json").inputStream().use { verified(it,null) } == (if (e5Model) E5_VOCAB else if (multilingual) MINI_VOCAB else VOCAB))
            env.createSession(file.path, options).also { session = it }
        }
        val prefix = if (!e5Model) "" else if (passage) "passage: " else "query: "
        val ids = checkNotNull(DiscoveryNative.tokens(dir.resolve("tokenizer.json").path,prefix + text.take(512)))
        fun tensor(data: LongArray) = OnnxTensor.createTensor(env,LongBuffer.wrap(data),longArrayOf(1,ids.size.toLong()))
        tensor(ids).use { tokens ->
            tensor(LongArray(ids.size) { 1L }).use { mask ->
                val inputs = mutableMapOf("input_ids" to tokens, "attention_mask" to mask)
                val types = if (multilingual) tensor(LongArray(ids.size)) else null
                types.use {
                    if (types != null) inputs["token_type_ids"] = types
                    model.run(inputs).use { result ->
                        val values = (result[0] as OnnxTensor).floatBuffer
                        if (!multilingual) return FloatArray(384).also { values.get(it) }
                        check(values.remaining() == ids.size * 384)
                        val mean = FloatArray(384)
                        repeat(ids.size) { for (i in mean.indices) mean[i] += values.get() }
                        for (i in mean.indices) mean[i] /= ids.size.toFloat()
                        return mean
                    }
                }
            }
        }
    }

    suspend fun suggest(ctx: Context, description: String) = proposals(ctx,description,true).firstOrNull()

    suspend fun proposals(ctx: Context, description: String, single: Boolean = false): List<SuggestedTag> = withContext(Dispatchers.Default) {
        lock.withLock {
            if (description.isBlank() || !installed(ctx)) return@withLock emptyList<SuggestedTag>()
            Telemetry.trace(Event.SEMANTIC) {
                val query = encode(ctx,description)
                val choices = SuggestedTag.entries
                val scores = FloatArray(choices.size) { i ->
                    val text = choices[i].prompt
                    val cached = DiscoveryNative.cachedScore(query,text,null)
                    if (cached.isNaN()) DiscoveryNative.cachedScore(query,text,encode(ctx,text,passage=true)) else cached
                }
                val indices = if (single) DiscoveryNative.top(scores).take(1)
                    else checkNotNull(DiscoveryNative.topics(description.take(2048),scores)).toList()
                indices.map { choices[it] }
            }
        }
    }

    private fun openVectors(ctx: Context) {
        VectorStore.open(root(ctx),if (mini(ctx)) "v4:$MINI:$MINI_VOCAB:mean96" else if (e5(ctx)) "v4:$E5:$E5_VOCAB:mean96-passage" else "v4:$MODEL:$VOCAB:cls96-synopsis")
    }

    private fun passages(ctx: Context, row: LibraryEntry): List<String> {
        val fields = listOfNotNull(row.synopsisPl, row.englishSynopsis).filter(String::isNotBlank).distinct()
            .ifEmpty { listOf(indexDocument(row)) }
        val raw = checkNotNull(DiscoveryNative.passages(root(ctx).resolve("tokenizer.json").path,
            Json.encodeToString(fields)))
        return Json.decodeFromString<List<String>>(raw).also { check(it.isNotEmpty()) }
    }

    internal suspend fun indexedCount(ctx: Context, rows: List<LibraryEntry>): Int? = lock.withLock {
        if (!installed(ctx)) return@withLock null
        openVectors(ctx)
        val job = currentCoroutineContext()
        rows.count {
            job.ensureActive()
            val texts = passages(ctx,it)
            val plan = passagePlan(it.id,texts)
            plan[0] == texts.size && (1..texts.size).all { n -> plan[n] >= 0 }
        }
    }

    private suspend fun buildLocked(ctx: Context, library: List<LibraryEntry>, progress: suspend (Int,Int) -> Unit): Int {
        if (indexedSnapshot === library) {
            progress(library.size,library.size)
            return 0
        }
        indexedSnapshot = null
        val folder = root(ctx)
        fun available() = android.os.StatFs(folder.path).availableBytes
        if (available() < 32L*1024*1024 && !folder.resolve("vectors.key").exists()) throw IndexSpaceException()
        openVectors(ctx)
        // Shared descriptions have identical model input. Bound reuse to this pass.
        val recent = object : LinkedHashMap<String, FloatArray>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?) = size > 128
        }
        try {
            val written = indexPassages(library,::available,progress,{ passages(ctx,it) }) { text ->
                recent.getOrPut(text) { encode(ctx,text,passage=true) }
            }
            indexedSnapshot = library
            return written
        } finally {
            // Discard any uncommitted in-memory batch on cancellation or I/O failure.
            if (indexedSnapshot == null) VectorStore.close()
        }
    }

    suspend fun backgroundIndex(ctx: Context, library: List<LibraryEntry>, progress: suspend (Int,Int) -> Unit) =
        withContext(Dispatchers.Default) {
            lock.withLock {
                check(installed(ctx))
                Telemetry.trace(Event.SEMANTIC) { buildLocked(ctx,library,progress) }
            }
        }

    // A paired measurement holds the same snapshot and one ONNX output for both calls.
    internal suspend fun <T> measureQuery(ctx: Context, library: List<LibraryEntry>, query: String,
                                         measure: (FloatArray) -> T): T = withContext(Dispatchers.Default) {
        lock.withLock {
            check(ctx.packageName == "pl.jankonkol.animevault.lab" && indexedSnapshot === library && mini(ctx))
            measure(encode(ctx,query))
        }
    }

    suspend fun fuse(ctx: Context, query: String, text: LibrarySearchResult,
                     library: List<LibraryEntry>, candidates: () -> List<LibraryEntry>): LibrarySearchResult =
        withContext(Dispatchers.Default) {
            if (query.isBlank() || MatchReason.EXACT in text.reasons.values || !installed(ctx)) return@withContext text
            val combined = search(ctx, query, text.entries, candidates(), library)
            mergeFusion(text, combined)
        }

    suspend fun search(ctx: Context, query: String, exact: List<LibraryEntry>,
                       filtered: List<LibraryEntry>, library: List<LibraryEntry> = filtered): List<LibraryEntry> = withContext(Dispatchers.Default) {
        lock.withLock {
            if (query.isBlank() || !installed(ctx)) return@withLock exact
            try {
                Telemetry.trace(Event.SEMANTIC) {
                    val q = encode(ctx,query)
                    val extras = semanticExtras(exact,filtered)
                    buildLocked(ctx,library) { _,_ -> }
                    val top = checkNotNull(DiscoveryNative.indexTop(Json.encodeToString(extras.map { it.id }),q,grouped=true))
                    exact + top.map { extras[it] }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { exact }
            catch (_: LinkageError) { exact }
        }
    }
}
