package pl.jankonkol.animevault.ui

import android.content.SharedPreferences
import coil3.disk.DiskCache
import java.io.File
import java.io.IOException
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import pl.jankonkol.animevault.Event
import pl.jankonkol.animevault.Telemetry
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.LibraryStatus
import pl.jankonkol.animevault.data.posterUrl

internal const val COVER_MIB = 1048576L

internal data class CoverPolicy(val mib: Int, val keep: Set<LibraryStatus>) {
    init { require(mib in CoverWorker.budgets) }
    val mask get() = keep.fold(0) { bits, list -> bits or (1 shl list.ordinal) }
    val cap get() = mib * COVER_MIB
}

internal fun SharedPreferences.coverPolicy(): CoverPolicy {
    val names = getStringSet("keptLists", null).orEmpty()
    return CoverPolicy(getInt("budgetMiB", 32).takeIf { it in CoverWorker.budgets } ?: 32,
        LibraryStatus.entries.filterTo(mutableSetOf()) { it.name in names })
}

internal data class CoverPreview(
    val policy: CoverPolicy,
    val release: Boolean,
    val used: Long,
    val reason: Int,
    val total: Int,
    val missing: Int,
    val pinned: Int,
    val protectedMissing: Int,
    val victims: List<String>,
    val bytes: Long,
    val generation: Long,
    val membership: List<Pair<Int, String>>,
) {
    val warning: String? get() = when (reason) {
        1 -> "Za mało miejsca na chronione okładki. Zwiększ limit lub odznacz listę. Nic nie usunięto."
        2 -> "Inne pliki okładek zajmują zbyt dużo miejsca. Zwiększ limit. Nic nie usunięto."
        else -> if (protectedMissing > 0)
            "Brakuje chronionych okładek ($protectedMissing). Nie znamy ich rozmiaru przed pobraniem."
        else null
    }
}

// Both the foreground loader and WorkManager share this disk. Only editor
// commits, inventory reads and policy changes need serialization, never HTTP.
internal class TripCoverDisk(
    private val raw: DiskCache,
    private val prefs: SharedPreferences,
    private val manifest: CoverManifest,
) : DiskCache by raw {
    private var generation = 0L
    private var epoch = 0L
    private var managed = prefs.getBoolean("tripBudget", false)
    private var cap = if (managed) prefs.coverPolicy().cap.coerceAtMost(raw.maxSize) else raw.maxSize
    private val readers = mutableMapOf<String, Int>()
    @Volatile var rejected = 0L
        private set

    override val size: Long
        @Synchronized get() = Math.addExact(raw.size, manifest.size)

    fun pinMask() = prefs.coverPolicy().mask

    private var batchCap: Long? = null
    private val limit get() = minOf(batchCap ?: raw.maxSize, cap)

    @Synchronized fun beginBatch(budget: Long) {
        check(batchCap == null)
        batchCap = budget
    }

    @Synchronized fun endBatch() { batchCap = null }

    // Coil 3.2 removes both files when one is absent. Restore an empty metadata
    // slot before lookup so a surviving image can be validated locally.
    private fun lookup(key: String): DiskCache.Snapshot? {
        val name = key.encodeUtf8().sha256().hex()
        val dir = raw.directory.toFile()
        val metadata = dir.resolve("$name.0")
        if (!metadata.exists() && dir.resolve("$name.1").isFile) metadata.createNewFile()
        return raw.openSnapshot(key)
    }

    // Only validated snapshots may reach Coil. Inventory still needs to
    // distinguish a failed check from an evicted item.
    @Synchronized override fun openSnapshot(key: String): DiskCache.Snapshot? =
        checked(key)?.let { track(key, it) }

    @Synchronized fun health(key: String): CoverHealth {
        var result = CoverHealth.MISSING
        checked(key) { result = it }?.close()
        return result
    }

    private fun checked(key: String, report: (CoverHealth) -> Unit = {}): DiskCache.Snapshot? {
        val snapshot = lookup(key) ?: return null
        var release = true
        try {
            val file = snapshot.data.toFile()
            val meta = snapshot.metadata.toFile()
            val digest = file.coverDigest(key)
            if (digest == null) {
                report(CoverHealth.CORRUPT)
                return null
            }
            val trusted = coverSeal(digest, true)
            val provisional = coverSeal(digest, false)
            val current = if (meta.length() == SEAL_SIZE) meta.readBytes() else null
            val coil = when {
                current.contentEquals(trusted) -> 2
                current.contentEquals(provisional) || meta.isLegacyCover() -> 1
                else -> 0
            }
            val expected = manifest.read(key)
            val verified = when (CoverAdmission.coverTrust(digest, expected, coil)) {
                2 -> true
                1 -> false
                0 -> {
                    report(CoverHealth.CORRUPT)
                    return null
                }
                else -> throw IOException("Cover verification failed")
            }
            val seal = if (verified) trusted else provisional
            val matches = current.contentEquals(seal)
            if (!verified && !matches && !file.decodesCover()) {
                report(CoverHealth.CORRUPT)
                return null
            }
            report(if (verified) CoverHealth.READY else CoverHealth.UNVERIFIED)
            val backfill = verified && expected.isEmpty()
            if (matches && !backfill) {
                release = false
                return snapshot
            }
            val growth = seal.size - meta.length() +
                (if (backfill) CoverManifest.BYTES - manifest.bytes(key) else 0L)
            if (growth > 0 && !CoverAdmission.fitsWrite(size, growth, limit)) {
                throw CoverMigrationFull()
            }
            if (CoverAdmission.checkSpace(0, limit, android.os.StatFs(file.parent!!).availableBytes) == 2) {
                throw IOException("ENOSPC")
            }
            if (backfill) {
                manifest.put(key, digest)
                generation++
                release = false
                return snapshot
            }
            release = false
            val editor = snapshot.closeAndOpenEditor() ?: throw IOException("Cover in use")
            try {
                editor.metadata.toFile().writeBytes(seal)
            } catch (e: IOException) {
                editor.abort()
                throw e
            }
            generation++
            return editor.commitAndOpenSnapshot() ?: throw IOException("Cover migration interrupted")
        } finally {
            if (release) snapshot.close()
        }
    }

    private fun track(key: String, snapshot: DiskCache.Snapshot): DiskCache.Snapshot {
        readers[key] = readers.getOrDefault(key, 0) + 1
        return object : DiskCache.Snapshot by snapshot {
            private var closed = false
            private fun release() {
                closed = true
                val count = readers.getValue(key)
                if (count == 1) readers.remove(key) else readers[key] = count - 1
            }
            override fun close() = synchronized(this@TripCoverDisk) {
                if (!closed) {
                    release()
                    snapshot.close()
                }
            }
            override fun closeAndOpenEditor(): DiskCache.Editor? = synchronized(this@TripCoverDisk) {
                if (closed) return@synchronized null
                release()
                if (managed) {
                    snapshot.close()
                    null
                } else snapshot.closeAndOpenEditor()?.let { guard(key, it) }
            }
        }
    }

    @Synchronized override fun openEditor(key: String): DiskCache.Editor? {
        if (managed && (size >= limit || lookup(key)?.use { true } == true)) return null
        return raw.openEditor(key)?.let { guard(key, it) }
    }

    private fun guard(key: String, editor: DiskCache.Editor, allowed: () -> Boolean = { true }): DiskCache.Editor {
        val opened = epoch
        return object : DiskCache.Editor by editor {
            private var closed = false
            private lateinit var digest: ByteArray
            private fun admit(): Boolean {
                check(!closed)
                if (opened != epoch) return reject()
                val file = data.toFile()
                val guarded = managed || batchCap != null
                try {
                    val incoming = file.length() + SEAL_SIZE + CoverManifest.BYTES - manifest.bytes(key)
                    if (guarded && !CoverAdmission.fitsWrite(size, incoming, limit)) {
                        return reject()
                    }
                    digest = file.coverDigest(key) ?: throw IOException("Invalid cover")
                    if (!file.decodesCover()) throw IOException("Invalid cover")
                    metadata.toFile().writeBytes(coverSeal(digest, true))
                    if (!allowed()) {
                        abort()
                        return false
                    }
                    // If interrupted between publications, either the old or the
                    // new Coil seal can repopulate the independent record.
                    manifest.remove(key)
                } catch (e: Exception) {
                    abort()
                    throw e
                }
                closed = true
                generation++
                return true
            }
            private fun reject(): Boolean {
                rejected++
                abort()
                return false
            }
            override fun commit() = synchronized(this@TripCoverDisk) {
                if (admit()) {
                    editor.commit()
                    manifest.put(key, digest)
                }
            }
            override fun commitAndOpenSnapshot(): DiskCache.Snapshot? = synchronized(this@TripCoverDisk) {
                if (!admit()) throw java.io.IOException("Cover budget changed")
                editor.commitAndOpenSnapshot()?.let { snapshot ->
                    try {
                        manifest.put(key, digest)
                        track(key, snapshot)
                    } catch (e: Exception) {
                        snapshot.close()
                        throw e
                    }
                }
            }
            override fun abort() = synchronized(this@TripCoverDisk) {
                if (!closed) {
                    closed = true
                    editor.abort()
                }
            }
        }
    }

    @Synchronized fun unverifiedBytes(key: String): Long? {
        var state = CoverHealth.MISSING
        return checked(key) { state = it }?.use {
            if (state == CoverHealth.UNVERIFIED) it.data.toFile().length() else null
        }
    }

    // Only the explicit Wi-Fi action may edit a readable, provisional entry.
    // Charge the entire staged copy (including both seals) while the old
    // image is still live. The normal guard validates, seals and commits it.
    @Synchronized fun confirmCover(
        key: String, bytes: ByteArray, usable: Long, allowed: () -> Boolean,
    ): CoverOutcome {
        check(batchCap != null)
        when (health(key)) {
            CoverHealth.READY -> return CoverOutcome.COMPLETE
            CoverHealth.UNVERIFIED -> Unit
            else -> return CoverOutcome.FAILED
        }
        val staged = bytes.size + SEAL_SIZE + CoverManifest.BYTES
        if (!CoverAdmission.fitsWrite(size, staged, limit)) return CoverOutcome.BUDGET
        if (usable < staged || CoverAdmission.checkSpace(0, limit, usable - staged) == 2) {
            return CoverOutcome.SPACE
        }
        if (key in readers || !allowed()) return CoverOutcome.PAUSED
        val editor = raw.openEditor(key)?.let { guard(key, it, allowed) } ?: return CoverOutcome.PAUSED
        try {
            editor.data.toFile().outputStream().use {
                it.write(bytes)
                it.fd.sync()
            }
            if (!allowed()) return CoverOutcome.PAUSED
            editor.commit()
        } finally {
            editor.abort() // no-op after publication
        }
        return when {
            health(key) == CoverHealth.READY -> CoverOutcome.COMPLETE
            !allowed() -> CoverOutcome.PAUSED
            else -> CoverOutcome.FAILED
        }
    }

    // A managed cache forbids general eviction. Revalidate under the editor
    // lock so a concurrent successful replacement cannot be evicted by repair.
    @Synchronized internal fun discardCorrupt(key: String): Boolean {
        if (key in readers) return false
        if (health(key) != CoverHealth.CORRUPT) return true
        if (!raw.remove(key)) return false
        manifest.remove(key)
        generation++
        return true
    }

    @Synchronized override fun remove(key: String): Boolean {
        if (managed) return false
        generation++
        return raw.remove(key).also { if (it) manifest.remove(key) }
    }

    @Synchronized override fun clear() {
        check(!managed || prefs.coverPolicy().keep.isEmpty())
        epoch++
        generation++
        raw.clear()
        manifest.clear()
    }

    suspend fun preview(entries: List<LibraryEntry>, policy: CoverPolicy, release: Boolean = false) =
        withContext(Dispatchers.IO) {
            Telemetry.trace(Event.COVER_CACHE) {
                val rows = membership(entries)
                synchronized(this@TripCoverDisk) { inventory(rows, policy, release) }
            }
        }

    private fun membership(entries: List<LibraryEntry>) = entries.mapNotNull { item ->
        posterUrl(item.coverUrl)?.let { item.status.ordinal to it }
    }

    private fun inventory(rows: List<Pair<Int, String>>, policy: CoverPolicy, release: Boolean): CoverPreview {
        require(policy.cap <= raw.maxSize)
        val keys = rows.map { it.second }.distinct()
        val offsets = keys.withIndex().associate { it.value to it.index }
        val sizes = keys.map { key ->
            lookup(key)?.use {
                Math.addExact(it.data.toFile().length(), it.metadata.toFile().length()) + manifest.bytes(key)
            } ?: -1L
        }
        val input = buildJsonArray {
            rows.forEach { (list, key) ->
                val i = offsets.getValue(key)
                addJsonArray { add(list); add(i); add(sizes[i]) }
            }
        }
        val used = size
        val plan = checkNotNull(CoverAdmission.retentionPlan(input.toString(), policy.mask, used, policy.cap, release))
        val victims = plan.drop(5)
        return CoverPreview(policy, release, used, plan[0], plan[1], plan[2], plan[3], plan[4],
            victims.map { keys[it] }, victims.sumOf { sizes[it] }, generation, rows)
    }

    suspend fun applyPreview(entries: List<LibraryEntry>, preview: CoverPreview) =
        withContext(Dispatchers.IO) {
            Telemetry.trace(Event.COVER_CACHE) {
                val rows = membership(entries)
                synchronized(this@TripCoverDisk) {
                    val policy = preview.policy
                    check(preview.reason == 0 && preview == inventory(rows, policy, preview.release))
                    check(preview.victims.none { it in readers })
                    // Refuse stale editors even if an interrupted write is larger than the new cap.
                    epoch++
                    generation++
                    managed = true
                    cap = policy.cap
                    check(prefs.edit().putBoolean("tripBudget", true).putInt("budgetMiB", policy.mib)
                        .putStringSet("keptLists", policy.keep.map { it.name }.toSet()).commit())
                    preview.victims.forEach {
                        check(raw.remove(it))
                        manifest.remove(it)
                    }
                    check(size <= cap)
                }
            }
        }
}

// Coil 3.2 CacheNetworkResponse (status, timestamps, header count and headers).
// Its default strategy always reuses a saved response. Keep no remote headers,
// addresses or identities. The editor accounts for this record in the same LRU.
private const val SEAL_PREFIX = "200\n0\n0\n1\nx-av37: "
private val SEAL_SIZE = SEAL_PREFIX.length + 44L + 1L
internal class CoverMigrationFull : IOException("Cover budget exhausted")

private fun File.coverDigest(key: String): ByteArray? {
    val digest = CoverAdmission.digest(key, path) ?: throw IOException("Cover read failed")
    if (digest.isEmpty()) return null
    check(digest.size == 32)
    return digest
}

private fun coverSeal(digest: ByteArray, verified: Boolean): ByteArray {
    val prefix = if (verified) SEAL_PREFIX else SEAL_PREFIX.replace("x-av37", "x-av40")
    return (prefix + digest.toByteString().base64() + "\n").toByteArray()
}

private fun File.isLegacyCover(): Boolean {
    if (length() == 0L) return true
    if (length() > 256 * 1024) return false
    val lines = readLines()
    if (lines.size < 4 || lines[0] != "200" || lines[1].toLongOrNull() == null ||
        lines[2].toLongOrNull() == null || lines[3].toIntOrNull() != lines.size - 4) return false
    if (lines[1] == "0" && lines[2] == "0" && lines.size > 4) return false
    return lines.drop(4).all { ':' in it && !it.startsWith("x-av37:", ignoreCase = true) &&
        !it.startsWith("x-av40:", ignoreCase = true) }
}
