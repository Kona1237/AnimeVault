package pl.jankonkol.animevault.update

import pl.jankonkol.animevault.data.HubConnection
import pl.jankonkol.animevault.data.HubSyncClient
import pl.jankonkol.animevault.data.isHubETag
import pl.jankonkol.animevault.data.openDirectHubConnection
import pl.jankonkol.animevault.data.openHubRequest
import pl.jankonkol.animevault.data.vaultJson
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import javax.net.ssl.SSLException

internal class HomeWifiUpdateClient(
    private val verifier: Ed25519UpdateVerifier,
    private val currentBuildNumber: Long,
    private val validateApkIdentity: (File, UpdateManifest.Apk) -> Unit,
    private val connect: (URL) -> URLConnection = ::openDirectHubConnection,
    private val nowUnix: () -> Long = { Instant.now().epochSecond },
    private val backoff: (Long) -> Unit = Thread::sleep,
) {
    sealed interface CheckResult {
        val statusCode: Int
        val downloadedBytes: Int
        val availableUpdate: AvailableUpdate?

        data class Available(override val availableUpdate: AvailableUpdate, override val downloadedBytes: Int) :
            CheckResult {
            override val statusCode = HttpURLConnection.HTTP_OK
        }

        data class UpToDate(
            override val statusCode: Int,
            override val downloadedBytes: Int,
        ) : CheckResult {
            override val availableUpdate: AvailableUpdate? = null
        }

        data class NoRelease(
            override val statusCode: Int,
            override val downloadedBytes: Int = 0,
        ) : CheckResult {
            override val availableUpdate: AvailableUpdate? = null
        }
    }

    class AvailableUpdate internal constructor(
        internal val pairingIdentity: ByteArray,
        internal val verified: Ed25519UpdateVerifier.VerifiedManifest,
    ) {
        val manifest: UpdateManifest get() = verified.manifest
    }

    class VerifiedApk internal constructor(internal val file: File)
    class InvalidTransfer(message: String) : IOException(message)

    @Synchronized
    fun checkForUpdate(hub: HubConnection): CheckResult {
        val connection = openHubRequest(hub, "GET", MANIFEST_PATH, connect)
        connection.setRequestProperty("Cache-Control", "no-store")
        try {
            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_NOT_FOUND) return CheckResult.NoRelease(status)
            if (status == HttpURLConnection.HTTP_NOT_MODIFIED) throw InvalidTransfer("Unexpected AVU1 manifest 304")
            if (status != HttpURLConnection.HTTP_OK) throw HubSyncClient.HttpFailure(status)
            requireIdentityEncoding(connection)
            val bytes = readManifest(connection)
            val envelope = try {
                vaultJson.decodeFromString<UpdateEnvelope>(bytes.decodeToString(throwOnInvalidSequence = true))
            } catch (error: IllegalArgumentException) {
                throw Ed25519UpdateVerifier.Rejected(Ed25519UpdateVerifier.Reason.MANIFEST, error)
            } catch (error: java.nio.charset.CharacterCodingException) {
                throw Ed25519UpdateVerifier.Rejected(Ed25519UpdateVerifier.Reason.MANIFEST, error)
            }
            val verified = try {
                verifier.verifyManifest(envelope, currentBuildNumber, nowUnix())
            } catch (_: Ed25519UpdateVerifier.AlreadyInstalled) {
                return CheckResult.UpToDate(status, bytes.size)
            } catch (_: Ed25519UpdateVerifier.NoAndroidRelease) {
                return CheckResult.NoRelease(status, bytes.size)
            }
            return CheckResult.Available(AvailableUpdate(pairingIdentity(hub), verified), bytes.size)
        } finally {
            connection.disconnect()
        }
    }

    @Synchronized
    fun downloadVerifiedApk(hub: HubConnection, update: AvailableUpdate, cacheDir: File): VerifiedApk {
        if (!MessageDigest.isEqual(update.pairingIdentity, pairingIdentity(hub))) {
            throw InvalidTransfer("AVU1 Hub pairing has changed")
        }
        verifier.requireFresh(update.manifest, nowUnix())
        val directory = cacheDir.resolve("updates")
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Could not create update cache")
        }
        pruneUpdateCache(directory)
        val apk = checkNotNull(update.manifest.artifacts.androidApk)
        if (apk.bytes > directory.usableSpace) throw IOException("Insufficient space for AVU1 artifact")
        val partial = File.createTempFile("avu1-", ".part.apk", directory)
        val destination = directory.resolve("avu1-${UUID.randomUUID()}.apk")
        try {
            RandomAccessFile(partial, "rw").use { receiveApk(hub, update.manifest, it) }
            verifier.verifyApk(partial, update.verified)
            validateApkIdentity(partial, apk)
            verifier.requireFresh(update.manifest, nowUnix())
            Files.move(partial.toPath(), destination.toPath(), ATOMIC_MOVE)
            return VerifiedApk(destination)
        } finally {
            Files.deleteIfExists(partial.toPath())
        }
    }

    private fun pairingIdentity(hub: HubConnection): ByteArray = MessageDigest.getInstance("SHA-256").run {
        update(hub.baseUrl.encodeToByteArray())
        update(0.toByte())
        update(hub.token.encodeToByteArray())
        update(0.toByte())
        digest(hub.masterKey)
    }

    private fun pruneUpdateCache(directory: File) {
        val cutoff = System.currentTimeMillis() - APK_CACHE_TTL_MILLIS
        directory.listFiles().orEmpty().filter { file ->
            val updateFile = file.name.startsWith("avu1-")
            (updateFile && (file.name.endsWith(".part") || file.name.endsWith(".part.apk"))) ||
                ((file.name == UPDATE_APK_NAME || (updateFile && file.name.endsWith(".apk"))) &&
                    file.lastModified() < cutoff)
        }.forEach { Files.deleteIfExists(it.toPath()) }
    }

    private fun receiveApk(hub: HubConnection, manifest: UpdateManifest, output: RandomAccessFile) {
        val size = checkNotNull(manifest.artifacts.androidApk).bytes
        val buffer = ByteArray(CHUNK_BYTES)
        var etag: String? = null
        var retries = 0
        while (output.filePointer < size) {
            verifier.requireFresh(manifest, nowUnix())
            val start = output.filePointer
            val connection = openHubRequest(hub, "GET", ARTIFACT_PATH, connect)
            if (start > 0) {
                connection.setRequestProperty("Range", "bytes=$start-")
                connection.setRequestProperty("If-Range", checkNotNull(etag))
            }
            try {
                val status = connection.responseCode
                requireIdentityEncoding(connection)
                val tag = connection.getHeaderField("ETag")
                val count = when (status) {
                    HttpURLConnection.HTTP_OK -> {
                        output.setLength(0)
                        output.seek(0)
                        etag = tag?.takeIf { isHubETag(it) && !it.startsWith("W/") }
                        size
                    }
                    HttpURLConnection.HTTP_PARTIAL -> {
                        if (start == 0L || connection.getHeaderField("Content-Range") != "bytes $start-${size - 1}/$size" ||
                            tag != null && tag != etag
                        ) throw InvalidTransfer("Unexpected AVU1 Content-Range or ETag")
                        size - start
                    }
                    else -> throw HubSyncClient.HttpFailure(status)
                }
                val length = connection.contentLengthLong
                if (length >= 0 && length != count) throw InvalidTransfer("Unexpected AVU1 artifact length")
                connection.inputStream.use { input ->
                    var remaining = count
                    while (remaining > 0) {
                        val read = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                        if (read < 0) throw EOFException("AVU1 artifact ended early")
                        output.write(buffer, 0, read)
                        remaining -= read
                    }
                    if (length < 0 && input.read() != -1) throw InvalidTransfer("AVU1 artifact exceeds its length")
                }
                break
            } catch (error: IOException) {
                if (error is InvalidTransfer || error is SSLException ||
                    error is HubSyncClient.HttpFailure && !error.retryable ||
                    retries == MAX_RETRIES
                ) throw error
                if (etag == null || output.filePointer == size) {
                    output.setLength(0)
                    output.seek(0)
                }
            } finally {
                connection.disconnect()
            }
            backoff(200L shl retries++)
        }
        output.fd.sync()
    }

    private fun requireIdentityEncoding(connection: HttpURLConnection) {
        val encoding = connection.contentEncoding
        if (encoding != null && !encoding.equals("identity", ignoreCase = true)) {
            throw InvalidTransfer("Unexpected AVU1 content encoding")
        }
    }

    private fun readManifest(connection: HttpURLConnection): ByteArray {
        val declared = connection.contentLengthLong
        if (declared > MANIFEST_ENVELOPE_LIMIT) throw InvalidTransfer("AVU1 manifest exceeds its limit")
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        connection.inputStream.use { input ->
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (bytes.size() + count > MANIFEST_ENVELOPE_LIMIT) throw InvalidTransfer("AVU1 manifest exceeds its limit")
                bytes.write(buffer, 0, count)
            }
        }
        if (declared >= 0 && declared != bytes.size().toLong()) throw EOFException("AVU1 manifest ended early")
        return bytes.toByteArray()
    }

    private companion object {
        const val MANIFEST_PATH = "/v1/updates/manifest"
        const val ARTIFACT_PATH = "/v1/updates/artifacts/$UPDATE_APK_NAME"
        const val MANIFEST_ENVELOPE_LIMIT = 96 * 1024
        const val CHUNK_BYTES = 64 * 1024
        const val MAX_RETRIES = 3
        const val APK_CACHE_TTL_MILLIS = 24 * 60 * 60 * 1000L
    }
}
