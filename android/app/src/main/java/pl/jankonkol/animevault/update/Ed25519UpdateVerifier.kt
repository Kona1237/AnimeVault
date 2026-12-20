package pl.jankonkol.animevault.update

import kotlinx.serialization.Serializable
import org.bouncycastle.math.ec.rfc8032.Ed25519
import pl.jankonkol.animevault.BuildConfig
import pl.jankonkol.animevault.data.vaultJson
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

internal const val UPDATE_APK_NAME = "AnimeVault-android.apk"
internal const val MAX_UPDATE_APK_BYTES = 128L * 1024 * 1024

@Serializable
internal data class UpdateEnvelope(val manifestBase64: String, val signatureHex: String, val publicKeyHex: String)

@Serializable
internal data class UpdateManifest(
    val schemaVersion: Int,
    val version: String,
    val buildNumber: Long,
    val minAllowedBuild: Long,
    val publishedAt: Long,
    val expiresAt: Long,
    val artifacts: Artifacts,
) {
    @Serializable
    data class Artifacts(val androidApk: Apk? = null)

    @Serializable
    data class Apk(
        val filename: String,
        val sha256: String,
        val bytes: Long,
        val buildNumber: Long,
        val version: String,
        val packageName: String,
        val minAllowedBuild: Long,
    )

    val androidVersion: String get() = checkNotNull(artifacts.androidApk).version
}

internal class Ed25519UpdateVerifier(pinnedPublicKeyHex: String) {
    private val pinnedKey = requireNotNull(decodeHex(pinnedPublicKeyHex, 32)) { "Invalid AVU1 release key" }
    init {
        require(Ed25519.validatePublicKeyFull(pinnedKey, 0)) { "Invalid AVU1 release key" }
    }

    class VerifiedManifest internal constructor(val manifest: UpdateManifest)
    class AlreadyInstalled : IOException("This AVU1 build is already installed")
    class NoAndroidRelease : IOException("No Android artifact in AVU1")
    class Rejected(val reason: Reason, cause: Throwable? = null) : IOException("AVU1: $reason", cause)
    enum class Reason { SIGNATURE, MANIFEST, EXPIRED, ROLLBACK, APK }

    fun verifyManifest(envelope: UpdateEnvelope, currentBuildNumber: Long, nowUnix: Long): VerifiedManifest {
        val advertisedKey = decodeHex(envelope.publicKeyHex, 32)
        val signature = decodeHex(envelope.signatureHex, 64)
        val manifestBytes = try {
            Base64.getDecoder().decode(envelope.manifestBase64)
        } catch (error: IllegalArgumentException) {
            throw Rejected(Reason.MANIFEST, error)
        }
        if (manifestBytes.size > MAX_MANIFEST_BYTES) throw Rejected(Reason.MANIFEST)
        if (advertisedKey == null || !MessageDigest.isEqual(pinnedKey, advertisedKey) || signature == null ||
            !verifyWithValidatedKey(pinnedKey, DOMAIN + manifestBytes, signature)
        ) {
            throw Rejected(Reason.SIGNATURE)
        }

        val manifest = try {
            vaultJson.decodeFromString<UpdateManifest>(manifestBytes.decodeToString(throwOnInvalidSequence = true))
        } catch (error: IllegalArgumentException) {
            throw Rejected(Reason.MANIFEST, error)
        } catch (error: java.nio.charset.CharacterCodingException) {
            throw Rejected(Reason.MANIFEST, error)
        }
        val apk = manifest.artifacts.androidApk
        if (manifest.schemaVersion != 1 || manifest.version.isBlank() || manifest.minAllowedBuild < 0 ||
            manifest.publishedAt < 0 || manifest.buildNumber < 0
        ) {
            throw Rejected(Reason.MANIFEST)
        }
        requireFresh(manifest, nowUnix)
        if (apk == null) throw NoAndroidRelease()
        if (apk.filename != UPDATE_APK_NAME || apk.packageName != BuildConfig.APPLICATION_ID ||
            apk.bytes !in 1..MAX_UPDATE_APK_BYTES || decodeHex(apk.sha256, 32) == null ||
            apk.version.isBlank() || apk.buildNumber <= 0 || apk.minAllowedBuild <= 0
        ) throw Rejected(Reason.MANIFEST)
        if (apk.buildNumber < apk.minAllowedBuild || apk.buildNumber < currentBuildNumber) {
            throw Rejected(Reason.ROLLBACK)
        }
        if (apk.buildNumber == currentBuildNumber) throw AlreadyInstalled()
        return VerifiedManifest(manifest)
    }

    fun requireFresh(manifest: UpdateManifest, nowUnix: Long) {
        if (nowUnix >= manifest.expiresAt || manifest.publishedAt >= manifest.expiresAt ||
            manifest.publishedAt - nowUnix.coerceAtLeast(0) > MAX_FUTURE_SKEW_SECONDS
        ) throw Rejected(Reason.EXPIRED)
    }

    fun verifyApk(file: File, verified: VerifiedManifest) {
        val apk = verified.manifest.artifacts.androidApk ?: throw Rejected(Reason.APK)
        val expectedDigest = checkNotNull(decodeHex(apk.sha256, 32))
        if (!file.isFile || file.length() != apk.bytes) throw Rejected(Reason.APK)
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        file.inputStream().use { input ->
            var remaining = apk.bytes
            while (remaining > 0) {
                val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                if (count < 0) throw Rejected(Reason.APK)
                digest.update(buffer, 0, count)
                remaining -= count
            }
            if (input.read() != -1) throw Rejected(Reason.APK)
        }
        if (!MessageDigest.isEqual(digest.digest(), expectedDigest)) throw Rejected(Reason.APK)
    }

    companion object {
        private const val MAX_MANIFEST_BYTES = 64 * 1024
        private const val MAX_FUTURE_SKEW_SECONDS = 300L
        private val DOMAIN = "AVU1-MANIFEST-v1\u0000".encodeToByteArray()

        internal fun verifySignature(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean =
            publicKey.size == 32 && signature.size == 64 && Ed25519.validatePublicKeyFull(publicKey, 0) &&
                verifyWithValidatedKey(publicKey, message, signature)

        private fun verifyWithValidatedKey(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean =
            Ed25519.verify(signature, 0, publicKey, 0, message, 0, message.size)
    }
}

private fun decodeHex(value: String, bytes: Int): ByteArray? {
    if (value.length != bytes * 2 || value.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
    return ByteArray(bytes) { index -> value.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
}
