package pl.jankonkol.animevault.data

import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import pl.jankonkol.animevault.ui.DiscoveryNative

/** Ephemeral, per immutable library. No queries or titles written to disk. */
internal class TitleFts(private val rows: List<LibraryEntry>) : AutoCloseable {
    private var db: SQLiteDatabase? = null
    private var closed = false

    private fun names(row: LibraryEntry) =
        (listOfNotNull(row.title,row.englishTitle,row.romajiTitle) + row.alternateTitles)
            .map(::normalizeSearch).distinct()

    @Synchronized fun ready(job: Job? = null): Boolean {
        job?.ensureActive()
        if (closed) return false
        if (db!=null) return true
        try {
            val memory=SQLiteDatabase.create(null as SQLiteDatabase.CursorFactory?)
            db=memory
            memory.execSQL("PRAGMA temp_store=MEMORY")
            memory.execSQL("CREATE VIRTUAL TABLE titles USING fts4(words, tokenize=unicode61)")
            memory.beginTransaction()
            try {
                memory.compileStatement("INSERT INTO titles(docid,words) VALUES (?,?)").use { insert ->
                    for ((i,row) in rows.withIndex()) {
                        if (i % 128 == 0) job?.ensureActive()
                        insert.bindLong(1,i+1L)
                        insert.bindString(2,names(row).joinToString(" "))
                        insert.executeInsert()
                    }
                }
                memory.setTransactionSuccessful()
            } finally { memory.endTransaction() }
            return true
        } catch (cancelled: CancellationException) {
            // The interrupted transaction rolled back. Let the next request rebuild.
            db?.close()
            db = null
            throw cancelled
        } catch (_: RuntimeException) { close(); return false }
    }

    @Synchronized fun rerank(query: String, result: LibrarySearchResult, job: Job? = null): LibrarySearchResult {
        job?.ensureActive()
        val normalized=normalizeSearch(query)
        if (normalized.isEmpty() || normalized.length>512 || result.entries.isEmpty() || !ready(job)) return result
        // Normalization leaves only letters, digits and spaces. Bind the entire expression.
        val expression=normalized.split(' ').joinToString(" ") { "$it*" }
        return try {
            val hits=HashSet<String>()
            db!!.rawQuery("SELECT docid FROM titles WHERE titles MATCH ?",arrayOf(expression)).use { cursor ->
                while (cursor.moveToNext()) {
                    job?.ensureActive()
                    hits.add(rows[cursor.getInt(0)-1].id)
                }
            }
            val flags=IntArray(result.entries.size) { i ->
                if (i % 128 == 0) job?.ensureActive()
                val row=result.entries[i]
                when {
                    normalized in names(row) -> 2
                    row.id in hits -> 1
                    else -> 0
                }
            }
            job?.ensureActive()
            val order=DiscoveryNative.hybridOrder(flags) ?: return result
            job?.ensureActive()
            result.copy(entries=order.map { result.entries[it] }, reasons=result.entries.indices.associate {
                result.entries[it].id to when (flags[it]) {
                    2 -> MatchReason.EXACT
                    1 -> MatchReason.PREFIX
                    else -> MatchReason.FRAGMENT
                }
            })
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: RuntimeException) { close(); result }
        catch (_: LinkageError) { close(); result }
    }

    @Synchronized override fun close() {
        closed=true
        db?.close()
        db=null
    }
}
