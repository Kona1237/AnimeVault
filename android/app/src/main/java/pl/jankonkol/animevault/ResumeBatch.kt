package pl.jankonkol.animevault

import java.io.InputStream
import pl.jankonkol.animevault.data.EncryptedPortable

internal class ResumeBatch(
    lock: Any,
    private val keys: () -> Set<String>,
    private val read: (String) -> String?,
    private val decrypt: (String, String) -> ByteArray,
    private val encrypt: (String, ByteArray) -> String,
    private val publish: (Map<String, String?>, Map<String, String>) -> Unit,
) {
    private val consent = ResumeConsent(lock)
    @Volatile private var revoked = false
    fun revoke() {
        revoked = true
        consent.revoke()
    }

    data class Point(val ms: Long, val options: ResumeOptions)
    data class Item(val id: String, val local: Point?, val incoming: Point) {
        val conflict get() = local != null && local != incoming
    }

    sealed interface Choice {
        data object Keep : Choice
        data class Import(val mask: Int) : Choice {
            init { require(mask in 0..ResumeOptions.ALL) }
        }
    }

    private fun point(id: String, data: ByteArray) =
        Point(ResumeNative.position(id, data).also { require(it >= 0) }, ResumeOptions.fromPoint(data))

    fun available(): List<String> = consent.allowed { keys().filter(ResumeNative::valid).sorted() }

    fun export(selection: Map<String, Int>, password: CharArray): ByteArray = Telemetry.trace(Event.EXPORT) {
        require(selection.size in 1..100)
        val plain = ByteArray(EncryptedPortable.BATCH_LIMIT)
        try {
            var end = 0
            consent.allowed {
                for ((id, mask) in selection) {
                    require(ResumeNative.valid(id))
                    val raw = decrypt(id, checkNotNull(read(id)))
                    try {
                        val row = requireNotNull(ResumeNative.project(id, raw, mask))
                        try {
                            row.copyInto(plain, end)
                            end += row.size
                        } finally { row.fill(0) }
                    } finally { raw.fill(0) }
                }
            }
            val body = plain.copyOf(end)
            try {
                requireNotNull(ResumeNative.batchEnds(body))
                val sealed = EncryptedPortable.sealBatch(body, password)
                consent.allowed { sealed }
            } finally { body.fill(0) }
        } finally { plain.fill(0) }
    }

    class Review internal constructor(
        val items: List<Item>,
        private val action: (Map<String, Choice>, () -> Unit) -> Int,
        private val dispose: () -> Unit,
    ) {
        private var closed = false
        @Synchronized fun reject() {
            if (!closed) {
                closed = true
                dispose()
            }
        }
        @Synchronized fun approve(choices: Map<String, Choice>, ensureActive: () -> Unit = {}): Int {
            check(!closed)
            closed = true
            return try { action(choices.toMap(), ensureActive) } finally { dispose() }
        }
    }

    fun preview(password: CharArray, open: () -> InputStream): Review = Telemetry.trace(Event.IMPORT) {
        consent.allowed { Unit }
        val rows = linkedMapOf<String, ByteArray>()
        fun wipe() { rows.values.forEach { it.fill(0) }; rows.clear() }
        try {
            open().use { input ->
                val body = EncryptedPortable.openBatch(input, password)
                try {
                    var start = 0
                    for (end in requireNotNull(ResumeNative.batchEnds(body))) {
                        val id = body.decodeToString(start + 8, start + 44)
                        rows[id] = body.copyOfRange(start, end)
                        start = end
                    }
                } finally { body.fill(0) }
            }
            consent.allowed {
                val expected = rows.keys.associateWith(read)
                val items = rows.map { (id, row) ->
                    val prior = expected[id]?.let { decrypt(id, it) }
                    try { Item(id, prior?.let { point(id, it) }, point(id, row)) }
                    finally { prior?.fill(0) }
                }
                Review(items, { choices, active ->
                    Telemetry.trace(Event.SAVE) {
                        consent.allowed { applyAll(expected, rows, choices, active) }
                    }
                }, ::wipe)
            }
        } catch (failure: Throwable) {
            wipe()
            throw failure
        }
    }

    // Same lock as playback, deletion and single-point imports. No editor or
    // persistent writes until every choice and the complete read set pass.
    private fun applyAll(
        expected: Map<String, String?>,
        rows: Map<String, ByteArray>,
        choices: Map<String, Choice>,
        active: () -> Unit,
    ): Int {
        require(choices.keys == expected.keys)
        check(expected.all { (id, value) -> read(id) == value })
        val changes = linkedMapOf<String, String>()
        for ((id, choice) in choices) {
            if (choice !is Choice.Import) continue
            active()
            val old = expected[id]?.let { decrypt(id, it) }
            try {
                val next = requireNotNull(ResumeNative.accept(id, old, rows.getValue(id), choice.mask))
                try {
                    if (!next.contentEquals(old)) changes[id] = encrypt(id, next)
                } finally { next.fill(0) }
            } finally { old?.fill(0) }
        }
        active()
        check(!revoked)
        if (changes.isNotEmpty()) publish(expected, changes)
        return changes.size
    }
}

// A failed SharedPreferences commit may already be visible in memory. Keep the
// playback lock until all touched keys are restored and propagate any failure.
internal fun commitBatch(
    previous: Map<String, String?>,
    changes: Map<String, String>,
    commit: (Map<String, String?>) -> Boolean,
) {
    val restore = changes.keys.associateWith { previous.getValue(it) }
    try {
        check(commit(changes))
    } catch (failure: Throwable) {
        try {
            check(commit(restore))
        } catch (rollback: Throwable) {
            if (rollback !== failure) failure.addSuppressed(rollback)
        }
        throw failure
    }
}
