package pl.jankonkol.animevault

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.content.SharedPreferences
import java.io.InputStream
import java.util.Base64
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import pl.jankonkol.animevault.data.EncryptedPortable

internal object ResumeNative {
    init { System.loadLibrary("vault_discovery") }
    @JvmStatic external fun project(id: String, data: ByteArray, mask: Int): ByteArray?
    @JvmStatic external fun checkpoint(id: String, local: ByteArray?, ms: Long, options: ByteArray): ByteArray?
    @JvmStatic external fun valid(id: String): Boolean
    @JvmStatic external fun batchEnds(data: ByteArray): IntArray?
    @JvmStatic external fun accept(id: String, local: ByteArray?, incoming: ByteArray, mask: Int): ByteArray?
    @JvmStatic external fun position(id: String, data: ByteArray): Long
    @JvmStatic external fun update(id: String, local: ByteArray?, incoming: ByteArray?, ms: Long): ByteArray?
}

internal data class ResumeOptions(
    val audio: String? = null,
    val captions: String? = null,
    val described: Boolean? = null,
) {
    companion object {
        const val AUDIO = 1
        const val TEXT = 2
        const val DESCRIPTION = 4
        const val ALL = 7

        // Only called on a projected, native-validated record.
        fun fromPoint(row: ByteArray): ResumeOptions {
            if (row.size == EncryptedPortable.RESUME_SIZE) return ResumeOptions()
            require(row.size == EncryptedPortable.ACCESSIBLE_SIZE)
            fun slot(start: Int) = row.decodeToString(start, start + 12).trimEnd('\u0000').ifEmpty { null }
            return ResumeOptions(slot(60), slot(72), when (row[84].toInt()) {
                1 -> false
                2 -> true
                else -> null
            })
        }
    }

    fun encode(mask: Int) = ByteArray(25).also { out ->
        fun slot(bit: Int, start: Int, value: String?) {
            if (mask and bit == 0 || value == null) return
            val bytes = value.encodeToByteArray()
            require(bytes.size in 1..12 && '\u0000' !in value)
            bytes.copyInto(out, start)
        }
        slot(AUDIO, 0, audio)
        slot(TEXT, 12, captions)
        if (mask and DESCRIPTION != 0) out[24] = when (described) {
            null -> 0
            false -> 1
            true -> 2
        }
    }
}

// The same lock protects consent, the snapshot comparison and the preferences edit.
internal class ResumeConsent(private val lock: Any) {
    private var active = true

    fun revoke() = synchronized(lock) { active = false }
    fun <T> allowed(action: () -> T): T = synchronized(lock) {
        check(active)
        action()
    }

    class Review internal constructor(
        val localMs: Long?,
        val incomingMs: Long?,
        val resultMs: Long?,
        val changes: Boolean,
        private val consent: ResumeConsent,
        private var applyOnce: (() -> Boolean)?,
    ) {
        fun reject() = synchronized(consent.lock) { applyOnce = null }
        fun approve(): Boolean = consent.allowed {
            val action = checkNotNull(applyOnce)
            applyOnce = null
            action()
        }
    }

    fun review(
        localMs: Long?, incomingMs: Long?, resultMs: Long?,
        expected: String?, replacement: String?,
        snapshot: () -> String?, persist: (String?) -> Unit,
    ): Review = allowed {
        val changes = expected != replacement
        Review(localMs, incomingMs, resultMs, changes, this) {
            check(snapshot() == expected)
            if (changes) persist(replacement)
            changes
        }
    }
}

// A grant belongs to one UUID and one explicit UI action or playback session.
// No persistent permission, URL fallback, device identifier or automatic sync.
internal class ResumeTransfer private constructor(
    private val store: SharedPreferences,
    private val id: String,
    private val mask: Int,
) {
    companion object {
        const val EXTRA_OPTIONS = "resume-options"
        const val EXTRA_ID = "resume-material"
        const val EXTRA_CONSENT = "resume-consent"
        const val STORE = "resume-v1"
        private val lock = Any()
        private const val ALIAS = "AnimeVault.Resume.v1"
        private val key by lazy {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(ALIAS, null) as? SecretKey
                ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                    init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                }.generateKey()
        }

        fun batch(context: Context, consent: Boolean): ResumeBatch? {
            if (!consent) return null
            val store = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
            fun session(id: String) = ResumeTransfer(store, id, ResumeOptions.ALL)
            return ResumeBatch(
                lock,
                keys = { store.all.keys },
                read = { store.getString(it, null) },
                decrypt = { id, value -> session(id).unseal(value, key) },
                encrypt = { id, value -> session(id).seal(value) },
                publish = { previous, changes ->
                    commitBatch(previous, changes) { values ->
                        val edit = store.edit()
                        values.forEach { (id, value) -> edit.putString(id, value) }
                        edit.commit()
                    }
                },
            )
        }

        fun authorized(context: Context, id: String?, consent: Boolean, mask: Int = 0): ResumeTransfer? {
            if (!consent || mask !in 0..ResumeOptions.ALL || id == null || !ResumeNative.valid(id)) return null
            return ResumeTransfer(context.getSharedPreferences(STORE, Context.MODE_PRIVATE), id, mask)
        }
    }

    private val consent = ResumeConsent(lock)

    fun revoke() = consent.revoke()

    fun selected(uri: Uri?): Uri? = consent.allowed {
        uri?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }
    }

    private fun seal(bytes: ByteArray, secret: SecretKey = key): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret)
        cipher.updateAAD(id.encodeToByteArray())
        check(cipher.iv.size == 12)
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(bytes))
    }

    private fun current(): ByteArray? = store.getString(id, null)?.let { unseal(it, key) }

    private fun unseal(value: String, secret: SecretKey): ByteArray {
        val data = Base64.getDecoder().decode(value)
        require(data.size == 88 || data.size == EncryptedPortable.ACCESSIBLE_SIZE + 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, data, 0, 12))
        cipher.updateAAD(id.encodeToByteArray())
        return cipher.doFinal(data, 12, data.size - 12).also { bytes -> require(ResumeNative.position(id, bytes) >= 0) }
    }

    private fun projected(bytes: ByteArray): ByteArray =
        requireNotNull(ResumeNative.project(id, bytes, mask))

    fun snapshot(): Pair<Long, ResumeOptions> = consent.allowed {
        val raw = current() ?: return@allowed 0L to ResumeOptions()
        try {
            val row = projected(raw)
            try {
                ResumeNative.position(id, row) to ResumeOptions.fromPoint(row)
            } finally { row.fill(0) }
        } finally { raw.fill(0) }
    }

    fun position(): Long = snapshot().first

    fun checkpoint(ms: Long, options: ResumeOptions = ResumeOptions()): Unit = consent.allowed {
        val prior = current()
        try {
            val fields = options.encode(mask)
            val next = try {
                requireNotNull(ResumeNative.checkpoint(id, prior, ms, fields))
            } finally { fields.fill(0) }
            try {
                if (!next.contentEquals(prior)) store.edit().putString(id, seal(next)).apply()
            } finally { next.fill(0) }
        } finally { prior?.fill(0) }
    }

    fun export(password: CharArray): ByteArray = Telemetry.trace(Event.EXPORT) {
        val bytes = consent.allowed {
            val raw = requireNotNull(current())
            try { projected(raw) } finally { raw.fill(0) }
        }
        try {
            val packet = EncryptedPortable.sealResume(bytes, password)
            consent.allowed { packet }
        } finally {
            bytes.fill(0)
        }
    }

    // Do not hold the preferences lock during provider I/O or password derivation.
    fun preview(password: CharArray, open: () -> InputStream): ResumeConsent.Review =
        Telemetry.trace(Event.IMPORT) {
            consent.allowed { Unit }
            val incoming = open().use { EncryptedPortable.openResume(it, password) }
            try {
                val filtered = projected(incoming)
                try { review(filtered) } finally { filtered.fill(0) }
            } finally {
                incoming.fill(0)
            }
        }

    fun previewDelete(): ResumeConsent.Review = Telemetry.trace(Event.READ) { review(null) }

    private fun review(incoming: ByteArray?): ResumeConsent.Review = consent.allowed {
        val expected = store.getString(id, null)
        val prior = current()
        try {
            val next = if (incoming == null) {
                requireNotNull(prior)
                null
            } else requireNotNull(ResumeNative.update(id, prior, incoming, -1L))
            try {
                // First preview must not create even a persistent Keystore entry before approval.
                val temporary = if (prior == null) {
                    KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                } else null
                consent.review(
                    prior?.let { ResumeNative.position(id, it) },
                    incoming?.let { ResumeNative.position(id, it) },
                    next?.let { ResumeNative.position(id, it) },
                    expected,
                    if (next.contentEquals(prior)) expected else next?.let { seal(it, temporary ?: key) },
                    snapshot = { store.getString(id, null) },
                    persist = { value ->
                        Telemetry.trace(Event.SAVE) {
                            val edit = store.edit()
                            when {
                                value == null -> edit.remove(id)
                                temporary == null -> edit.putString(id, value)
                                else -> {
                                    val raw = unseal(value, temporary)
                                    try { edit.putString(id, seal(raw)) } finally { raw.fill(0) }
                                }
                            }
                            check(edit.commit())
                        }
                    },
                )
            } finally {
                next?.fill(0)
            }
        } finally {
            prior?.fill(0)
        }
    }
}
