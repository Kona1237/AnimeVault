package pl.jankonkol.animevault.data

import java.io.InputStream
import java.security.SecureRandom
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal object EncryptedPortable {
    // AVLIB02 fixes all parameters. The entire header (magic, salt, nonce) is AAD.
    private val magic = "AVLIB02\n".encodeToByteArray()
    private val resumeMagic = "AVPOS02\n".encodeToByteArray()
    private val accessibleMagic = "AVPOS03\n".encodeToByteArray()
    const val ACCESSIBLE_SIZE = 85
    const val ACCESSIBLE_WIRE_SIZE = ACCESSIBLE_SIZE + 36 + 16
    const val RESUME_SIZE = 60
    const val RESUME_WIRE_SIZE = RESUME_SIZE + 36 + 16
    private const val SALT = 16
    private const val NONCE = 12
    private const val TAG = 16
    private const val HEADER = 8 + SALT + NONCE
    private const val INNER_HEADER = 40
    private const val MAX_INNER = INNER_HEADER + 8 * 1024 * 1024
    const val MAX_PASSWORD = 128
    private val random = SecureRandom()

    fun strong(password: CharArray): Boolean {
        if (password.size !in 15..MAX_PASSWORD) return false
        var count = 0
        var index = 0
        while (index < password.size) {
            val point = Character.codePointAt(password, index)
            if (point in 0xD800..0xDFFF || Character.isISOControl(point)) return false
            if (!Character.isWhitespace(point) && !Character.isSpaceChar(point)) count++
            index += Character.charCount(point)
        }
        if (count < 15) return false
        var distinct = 0
        for (i in password.indices) {
            if (!password[i].isWhitespace() && (0 until i).none { password[it] == password[i] }) distinct++
            if (distinct >= 6) return true
        }
        return false
    }

    private fun cipher(mode: Int, header: ByteArray, password: CharArray): Cipher {
        val salt = header.copyOfRange(magic.size, magic.size + SALT)
        val spec = PBEKeySpec(password, salt, 600_000, 256)
        try {
            val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            try {
                return Cipher.getInstance("AES/GCM/NoPadding").apply {
                    init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG * 8, header, HEADER - NONCE, NONCE))
                    updateAAD(header)
                }
            } finally {
                key.fill(0)
            }
        } finally {
            spec.clearPassword()
        }
    }

    // Callers own and wipe the input arrays, including on failure.
    fun seal(bytes: ByteArray, password: CharArray): ByteArray {
        require(bytes.size in (INNER_HEADER + 1)..MAX_INNER && strong(password))
        return encrypt(bytes, password, magic)
    }

    fun sealResume(bytes: ByteArray, password: CharArray): ByteArray {
        require(strong(password))
        val domain = when (bytes.size) {
            RESUME_SIZE -> resumeMagic
            ACCESSIBLE_SIZE -> accessibleMagic
            else -> throw IllegalArgumentException()
        }
        return encrypt(bytes, password, domain)
    }

    private val batchMagic = "AVBAT01\n".encodeToByteArray()
    const val BATCH_LIMIT = 100 * ACCESSIBLE_SIZE

    fun sealBatch(bytes: ByteArray, password: CharArray): ByteArray {
        require(bytes.size in RESUME_SIZE..BATCH_LIMIT && strong(password))
        return encrypt(bytes, password, batchMagic)
    }

    fun openBatch(input: InputStream, password: CharArray): ByteArray =
        decrypt(input, password, batchMagic, RESUME_SIZE, BATCH_LIMIT)

    private fun encrypt(bytes: ByteArray, password: CharArray, domain: ByteArray): ByteArray {
        val header = ByteArray(HEADER).also(random::nextBytes)
        domain.copyInto(header)
        return header + cipher(Cipher.ENCRYPT_MODE, header, password).doFinal(bytes)
    }

    fun open(input: InputStream, password: CharArray): PortableLibrary.Preview {
        val plain = decrypt(input, password, magic, INNER_HEADER + 1, MAX_INNER)
        return try {
            PortableLibrary.preview(plain.inputStream())
        } finally {
            plain.fill(0)
        }
    }

    fun openResume(input: InputStream, password: CharArray): ByteArray =
        decrypt(input, password, resumeMagic, RESUME_SIZE, RESUME_SIZE)

    private fun decrypt(input: InputStream, password: CharArray, domain: ByteArray, min: Int, max: Int): ByteArray {
        require(strong(password))
        val header = ByteArray(HEADER)
        var offset = 0
        while (offset < HEADER) {
            val read = input.read(header, offset, HEADER - offset)
            require(read in 1..(HEADER - offset))
            offset += read
        }
        val extended = domain === resumeMagic && accessibleMagic.indices.all { header[it] == accessibleMagic[it] }
        require(extended || domain.indices.all { header[it] == domain[it] })
        val upper = if (extended) ACCESSIBLE_SIZE else max
        val lower = if (extended) ACCESSIBLE_SIZE else min

        // Never trust a provider's length or available(). Read at most one excess byte.
        val encrypted = ByteArray(upper + TAG + 1)
        var size = 0
        while (true) {
            val read = input.read(encrypted, size, encrypted.size - size)
            if (read < 0) break
            require(read in 1 until (encrypted.size - size))
            size += read
        }
        require(size >= lower + TAG)
        return try {
            cipher(Cipher.DECRYPT_MODE, header, password).doFinal(encrypted, 0, size)
        } catch (_: BadPaddingException) {
            throw IllegalArgumentException("Invalid backup or password")
        }
    }
}
