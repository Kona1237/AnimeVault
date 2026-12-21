package pl.jankonkol.animevault.ui

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import pl.jankonkol.animevault.data.LibraryEntry
import java.io.IOException

internal class IndexSpaceException : IOException()

private const val RESERVE = 32L * 1024 * 1024

/** The caller owns the Granite mutex. Advance progress only after a durable block. */
internal suspend fun indexPass(
    rows: List<LibraryEntry>,
    freeBytes: () -> Long,
    progress: suspend (Int, Int) -> Unit,
    encode: (String) -> FloatArray,
) {
    indexPassages(rows,freeBytes,progress,{ listOf(indexDocument(it)) },encode)
}

private data class MissingPassage(val row: Int, val key: String, val text: String)

internal fun passagePlan(id: String, texts: List<String>): IntArray =
    checkNotNull(DiscoveryNative.indexPlan(id, Json.encodeToString(texts))).also {
        check(it.size == texts.size + 1 && it[0] >= 0)
    }

internal suspend fun indexPassages(
    rows: List<LibraryEntry>,
    freeBytes: () -> Long,
    progress: suspend (Int, Int) -> Unit,
    split: (LibraryEntry) -> List<String>,
    encode: (String) -> FloatArray,
): Int {
    fun flush(live: String?) {
        if (!DiscoveryNative.indexFlush(live)) {
            if (freeBytes() < RESERVE) throw IndexSpaceException()
            throw IOException("Index commit failed")
        }
    }
    val job = currentCoroutineContext()
    val missing = ArrayList<MissingPassage>()
    val retained = ArrayList<String>(rows.size)
    val owners = HashSet<String>(rows.size)
    progress(0,rows.size)
    for ((i,row) in rows.withIndex()) {
        job.ensureActive()
        require(owners.add(row.id)) { "Duplicate index owner" }
        val texts = split(row)
        val plan = passagePlan(row.id, texts)
        for ((n,text) in texts.withIndex()) {
            val slot = plan[n+1]
            if (slot >= 0) retained.add("$slot:${row.id}")
            else missing.add(MissingPassage(i, "${slot.inv()}:${row.id}", text))
        }
    }
    job.ensureActive()
    if (missing.isNotEmpty() && freeBytes() < RESERVE) throw IndexSpaceException()
    // Publish invalidations first. Every subsequent checkpoint is a subset
    // of this library, even when a replacement reuses an obsolete slot.
    flush(Json.encodeToString(retained))
    var next = 0
    var done = 0
    while (done < rows.size) {
        job.ensureActive()
        val end = minOf(done + 128, rows.size)
        val first = next
        while (next < missing.size && missing[next].row < end) {
            job.ensureActive()
            if (next == first && freeBytes() < RESERVE) throw IndexSpaceException()
            val item = missing[next++]
            check(DiscoveryNative.indexRow(item.key,item.text,encode(item.text)))
        }
        job.ensureActive()
        if (next != first) flush(null)
        done = end
        progress(done,rows.size)
    }
    return next
}

internal fun indexDocument(row: LibraryEntry): String {
    val aliases = (listOfNotNull(row.englishTitle,row.romajiTitle) + row.alternateTitles)
        .filter { it != row.title }.distinct().joinToString(" ")
    val tags = (row.genres + row.tags.map { it.name }).joinToString(" ")
    return checkNotNull(DiscoveryNative.document(Json.encodeToString(listOf(row.title,
        row.synopsisPl.orEmpty(),row.englishSynopsis.orEmpty(),aliases,tags))))
}
