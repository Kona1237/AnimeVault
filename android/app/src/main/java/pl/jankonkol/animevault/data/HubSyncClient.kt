package pl.jankonkol.animevault.data

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.decodeToSequence
import pl.jankonkol.animevault.crypto.Avs1Crypto
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder
import java.net.URL
import java.net.URLConnection

internal const val HUB_DELTA_UPLOAD_LIMIT = 8 * 1024 * 1024

class HubConnection private constructor(
    val baseUrl: String,
    internal val token: String,
    internal val masterKey: ByteArray,
) {
    companion object {
        fun fromInput(baseUrl: String, token: String, key: String): HubConnection {
            val text = baseUrl.trim().trimEnd('/')
            val uri = try {
                URI(text)
            } catch (_: URISyntaxException) {
                throw IllegalArgumentException("Wpisz poprawny adres Hub, łącznie z https://.")
            }
            if (uri.scheme.equals("http", ignoreCase = true)) throw HubHttpsRequired()
            require(uri.scheme.equals("https", ignoreCase = true) && uri.host != null &&
                uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
                uri.rawPath.isEmpty() && uri.port in -1..65535 && uri.port != 0
            ) { "Wpisz adres HTTPS Hubu bez ścieżki, parametrów i danych logowania." }
            val bearer = token.trim()
            require(bearer.length in 1..1024 && bearer.all { it in '!'..'~' }) {
                "Wpisz poprawny token parowania."
            }
            val hex = key.trim()
            require(hex.length == 64 && hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                "Klucz sejfu musi mieć 64 znaki szesnastkowe."
            }
            val master = ByteArray(32) { index -> hex.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
            return HubConnection(text, bearer, master)
        }
    }
}

internal class HubHttpsRequired : IllegalArgumentException("Zmień zapisany adres Hubu na zaufany adres HTTPS.")

internal fun openDirectHubConnection(url: URL): URLConnection = url.openConnection(Proxy.NO_PROXY)

class HubSyncClient internal constructor(
    private val repository: LocalVaultRepository,
    private val connect: (URL) -> URLConnection = ::openDirectHubConnection,
    private val backoff: (Long) -> Unit = Thread::sleep,
) {
    constructor(repository: LocalVaultRepository) : this(repository, ::openDirectHubConnection)

    @Serializable
    data class Health(
        val status: String,
        val role: String,
        val latestSequence: ULong,
        val bundleBytes: Long = 0,
        val deltaCount: Long = 0,
        val avkBytes: Long = 0,
    )

    @Serializable
    private data class DeltaIndex(val deltas: List<DeltaReceipt>)

    @Serializable
    private data class DeltaReceipt(
        val sequence: ULong,
        @SerialName("deviceID") val deviceId: String,
        val envelopeBase64: String,
    )

    data class SyncResult(
        val updatedBundle: Boolean,
        val uploadedBatches: Int,
        val bundleTransfer: LocalVaultRepository.BundleTransfer? = null,
        val knowledgeTransfer: LocalVaultRepository.BundleTransfer? = null,
    )

    class HttpFailure(val status: Int) : IOException("Hub HTTP $status") {
        val retryable: Boolean get() = status == 408 || status == 429 || status in 500..599
    }

    class InvalidHealth(cause: Throwable? = null) : IOException("Unexpected Hub health response", cause)

    fun health(connection: HubConnection): Health {
        val bytes = request(connection, "GET", "/v1/health", responseLimit = HEALTH_LIMIT)
        val health = try {
            vaultJson.decodeFromString<Health>(bytes.decodeToString())
        } catch (error: SerializationException) {
            throw InvalidHealth(error)
        }
        if (health.status != "ok" || health.role != "hub") throw InvalidHealth()
        return health
    }

    @Synchronized
    internal fun refreshRanking(connection: HubConnection): LocalVaultRepository.BundleTransfer {
        repository.checkPairing(connection.masterKey)
        return pullBundle(connection).second
    }

    /** Serialize pull, reservation and acknowledgement across foreground and background sync. */
    @Synchronized
    fun sync(connection: HubConnection, pullBundle: Boolean = true): SyncResult {
        repository.checkPairing(connection.masterKey)
        val pull = if (pullBundle) pullBundle(connection) else null
        var batches = 0
        while (batches < MAX_BATCHES_PER_SYNC) {
            val pending = repository.prepareDelta(connection.masterKey) ?: break
            val body = pending.envelope()
            try {
                request(
                    connection, "POST", "/v1/delta", body, responseLimit = 0,
                    expectedStatus = HttpURLConnection.HTTP_CREATED,
                )
            } catch (error: HttpFailure) {
                if (error.status != HttpURLConnection.HTTP_CONFLICT || !hasExactReceipt(connection, pending, body)) {
                    throw error
                }
            }
            repository.acknowledge(pending.sequence)
            batches++
        }
        val knowledge = if (pullBundle) pullKnowledgePack(connection) else null
        return SyncResult(pull?.first ?: false, batches, pull?.second, knowledge)
    }

    @Synchronized
    internal fun pullKnowledgePack(credentials: HubConnection): LocalVaultRepository.BundleTransfer {
        repository.checkPairing(credentials.masterKey)
        val cache = repository.knowledgeCache(credentials.baseUrl, credentials.masterKey)
        val validator = cache?.etag
        val connection = open(credentials, "GET", "/v1/avk")
        validator?.let { connection.setRequestProperty("If-None-Match", it) }
        try {
            val status = connection.responseCode
            val rawTag = connection.getHeaderField("ETag")
            val tag = rawTag?.takeIf(::isHubETag)
            when (status) {
                HttpURLConnection.HTTP_NOT_MODIFIED -> {
                    if (validator == null || rawTag != null && tag?.removePrefix("W/") != validator.removePrefix("W/")) {
                        throw InvalidTransfer("Unexpected Hub knowledge pack 304")
                    }
                    return LocalVaultRepository.BundleTransfer(status, 0, cache.bytes.toLong())
                }
                HttpURLConnection.HTTP_NOT_FOUND -> return LocalVaultRepository.BundleTransfer(status, 0)
                HttpURLConnection.HTTP_OK -> Unit
                else -> throw HttpFailure(status)
            }
            val encoding = connection.contentEncoding
            if (encoding != null && !encoding.equals("identity", ignoreCase = true)) {
                throw InvalidTransfer("Unexpected Hub knowledge pack content encoding")
            }
            val length = connection.contentLengthLong
            if (length > Avs1Crypto.MAX_ENVELOPE_BYTES) throw ResponseTooLarge()
            val wire = connection.inputStream.use { it.readBounded(Avs1Crypto.MAX_ENVELOPE_BYTES) }
            if (length >= 0 && length != wire.size.toLong()) throw EOFException("Hub knowledge pack ended early")
            repository.mergeKnowledgePack(
                credentials.masterKey, wire, LocalVaultRepository.BundleCache(credentials.baseUrl, tag, wire.size),
            )
            return LocalVaultRepository.BundleTransfer(status, wire.size.toLong())
        } finally {
            connection.disconnect()
        }
    }

    private fun pullBundle(
        credentials: HubConnection,
    ): Pair<Boolean, LocalVaultRepository.BundleTransfer> {
        val cache = repository.bundleCache(credentials.baseUrl)
        val validator = cache?.etag
        if (validator == null) health(credentials)
        val body = ByteArrayOutputStream()
        val buffer = ByteArray(CHUNK_BYTES)
        var etag: String? = null
        var expectedSize: Int? = null
        var retries = 0
        var downloaded = 0L
        var saved = 0L
        while (true) {
            val offset = body.size()
            val connection = open(credentials, "GET", "/v1/bundle")
            if (offset > 0) {
                connection.setRequestProperty("Range", "bytes=$offset-")
                connection.setRequestProperty("If-Range", checkNotNull(etag))
            } else if (validator != null) {
                connection.setRequestProperty("If-None-Match", validator)
            }
            try {
                val status = connection.responseCode
                val rawTag = connection.getHeaderField("ETag")
                val responseTag = rawTag?.takeIf(::isHubETag)
                when (status) {
                    HttpURLConnection.HTTP_NOT_MODIFIED -> {
                        if (offset > 0 || cache?.etag == null ||
                            rawTag != null && responseTag?.removePrefix("W/") != validator?.removePrefix("W/")
                        ) {
                            throw InvalidTransfer("Unexpected Hub 304")
                        }
                        val transfer = LocalVaultRepository.BundleTransfer(status, downloaded, cache.bytes.toLong())
                        repository.recordTransfer(transfer)
                        return false to transfer
                    }
                    HttpURLConnection.HTTP_NOT_FOUND -> {
                        val transfer = LocalVaultRepository.BundleTransfer(status, downloaded)
                        repository.recordTransfer(transfer)
                        return false to transfer
                    }
                    HttpURLConnection.HTTP_OK, HttpURLConnection.HTTP_PARTIAL -> Unit
                    else -> throw HttpFailure(status)
                }
                val encoding = connection.contentEncoding
                if (encoding != null && !encoding.equals("identity", ignoreCase = true)) {
                    throw InvalidTransfer("Unexpected Hub content encoding")
                }
                val length = connection.contentLengthLong
                if (length > Avs1Crypto.MAX_ENVELOPE_BYTES) throw InvalidTransfer("Hub bundle exceeds the size limit")
                val end: Int?
                if (status == HttpURLConnection.HTTP_PARTIAL) {
                    val range = parseRange(connection.getHeaderField("Content-Range"))
                    if (offset == 0 || range.start != offset || expectedSize?.let { it != range.total } == true ||
                        rawTag != null && responseTag != etag || length >= 0 && length != range.length.toLong()
                    ) {
                        throw InvalidTransfer("Unexpected Hub Content-Range")
                    }
                    saved = maxOf(saved, offset.toLong())
                    expectedSize = range.total
                    end = range.endExclusive
                } else {
                    body.reset()
                    saved = 0
                    etag = responseTag?.takeUnless { it.startsWith("W/") }
                    expectedSize = length.takeIf { it >= 0 }?.toInt()
                    end = expectedSize
                }

                connection.inputStream.use { input ->
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        downloaded += count
                        if (count > (end ?: Avs1Crypto.MAX_ENVELOPE_BYTES) - body.size()) {
                            throw InvalidTransfer("Hub bundle exceeds the declared size")
                        }
                        body.write(buffer, 0, count)
                    }
                }
                if (end != null && body.size() != end) throw EOFException("Hub bundle transfer ended early")
                if (expectedSize != null && body.size() < expectedSize) continue
                val transfer = LocalVaultRepository.BundleTransfer(status, downloaded, saved, resumed = saved > 0)
                val updated = repository.mergeBundle(
                    credentials.masterKey, body.toByteArray(),
                    LocalVaultRepository.BundleCache(credentials.baseUrl, responseTag ?: etag, body.size()), transfer,
                )
                return updated to transfer
            } catch (error: IOException) {
                if (error is InvalidTransfer || (error is HttpFailure && !error.retryable) || retries == MAX_RETRIES) {
                    throw error
                }
                if (etag == null || body.size() == expectedSize) {
                    body.reset()
                    etag = null
                    expectedSize = null
                    saved = 0
                }
            } finally {
                connection.disconnect()
            }
            backoff(200L shl retries++)
        }
    }

    private class InvalidTransfer(message: String) : IOException(message)

    private data class ContentRange(val start: Int, val endExclusive: Int, val total: Int) {
        val length: Int get() = endExclusive - start
    }

    private fun parseRange(header: String?): ContentRange {
        val values = header?.let(CONTENT_RANGE::matchEntire)?.groupValues?.drop(1)?.map(String::toIntOrNull)
        val start = values?.get(0)
        val end = values?.get(1)
        val total = values?.get(2)
        if (start == null || end == null || total == null || start > end ||
            end >= total || total > Avs1Crypto.MAX_ENVELOPE_BYTES
        ) {
            throw InvalidTransfer("Invalid Hub Content-Range")
        }
        return ContentRange(start, end + 1, total)
    }

    // A previous POST may have committed while its response was lost. A bare 409
    // also covers other conflicts, so acknowledge only an exact stored envelope.
    private fun hasExactReceipt(
        connection: HubConnection,
        pending: LocalVaultRepository.InFlight,
        envelope: ByteArray,
    ): Boolean {
        val deviceId = Avs1Crypto.inspect(envelope).deviceId
        val encodedDevice = URLEncoder.encode(deviceId, Charsets.UTF_8.name()).replace("+", "%20")
        val matches: (DeltaReceipt) -> Boolean = {
            it.deviceId == deviceId && it.sequence == pending.sequence && it.envelopeBase64 == pending.base64
        }
        try {
            val response = request(
                connection, "GET", "/v1/deltas?device=$encodedDevice&sequence=${pending.sequence}",
                responseLimit = DELTA_RECEIPT_LIMIT,
            )
            return vaultJson.decodeFromString<DeltaIndex>(response.decodeToString()).deltas.any(matches)
        } catch (_: SerializationException) {
            return false
        } catch (error: HttpFailure) {
            if (!error.unsupportedReceiptQuery()) throw error
        } catch (_: ResponseTooLarge) {
            // Older Hubs can ignore the filter and return their entire history.
        }

        return try {
            scanLegacyReceipts(connection, "/v1/deltas?after=${pending.sequence - 1u}", matches)
        } catch (error: HttpFailure) {
            if (!error.unsupportedReceiptQuery()) throw error
            scanLegacyReceipts(connection, "/v1/deltas", matches)
        }
    }

    private fun HttpFailure.unsupportedReceiptQuery(): Boolean =
        status == HttpURLConnection.HTTP_BAD_REQUEST || status == HttpURLConnection.HTTP_NOT_FOUND

    @OptIn(ExperimentalSerializationApi::class)
    private fun scanLegacyReceipts(
        credentials: HubConnection,
        path: String,
        matches: (DeltaReceipt) -> Boolean,
    ): Boolean {
        val connection = open(credentials, "GET", path)
        try {
            val status = connection.responseCode
            if (status !in 200..299) throw HttpFailure(status)
            return ReceiptInput(connection.inputStream.buffered()).use { input ->
                // The legacy index wraps the receipt array in a single "deltas" field.
                for (token in listOf("{", "\"deltas\"", ":")) {
                    var first = input.read()
                    while (first in JSON_WHITESPACE) first = input.read()
                    if (first != token.first().code || token.drop(1).any { input.read() != it.code }) return false
                }
                val receipts = vaultJson.decodeToSequence<DeltaReceipt>(input, DecodeSequenceMode.ARRAY_WRAPPED)
                    .iterator()
                while (receipts.hasNext()) {
                    if (matches(receipts.next())) return true
                    input.resetLimit()
                }
                false
            }
        } catch (_: SerializationException) {
            return false
        } catch (_: ResponseTooLarge) {
            return false
        } finally {
            connection.disconnect()
        }
    }

    // Limit each receipt while allowing the legacy index itself to exceed the cap.
    private class ReceiptInput(input: BufferedInputStream) : FilterInputStream(input) {
        private var remaining = DELTA_RECEIPT_LIMIT

        fun resetLimit() {
            remaining = DELTA_RECEIPT_LIMIT
        }

        override fun read(): Int {
            if (remaining == 0) throw ResponseTooLarge()
            return super.read().also { if (it >= 0) remaining-- }
        }

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining == 0) throw ResponseTooLarge()
            return super.read(bytes, offset, minOf(length, remaining)).also { if (it > 0) remaining -= it }
        }
    }

    private class ResponseTooLarge : IOException("Hub response exceeds the size limit")

    private fun request(
        credentials: HubConnection,
        method: String,
        path: String,
        body: ByteArray? = null,
        responseLimit: Int,
        expectedStatus: Int? = null,
    ): ByteArray {
        val connection = open(credentials, method, path)
        try {
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/octet-stream")
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            if (status !in 200..299) throw HttpFailure(status)
            if (expectedStatus != null && status != expectedStatus) {
                throw IOException("Hub response did not confirm the upload")
            }
            if (responseLimit == 0) return ByteArray(0)
            if (connection.contentLengthLong > responseLimit) throw ResponseTooLarge()
            return connection.inputStream.use { it.readBounded(responseLimit) }
        } finally {
            connection.disconnect()
        }
    }

    private fun open(credentials: HubConnection, method: String, path: String): HttpURLConnection =
        openHubRequest(credentials, method, path, connect)

    private fun InputStream.readBounded(limit: Int): ByteArray {
        val result = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val read = read(buffer)
            if (read < 0) return result.toByteArray()
            if (read > limit - result.size()) throw ResponseTooLarge()
            result.write(buffer, 0, read)
        }
    }

    private companion object {
        const val CHUNK_BYTES = 64 * 1024
        const val MAX_RETRIES = 3
        val CONTENT_RANGE = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")
        const val HEALTH_LIMIT = 16 * 1024
        val JSON_WHITESPACE = setOf(' '.code, '\t'.code, '\r'.code, '\n'.code)
        const val DELTA_RECEIPT_LIMIT = 16 * 1024 * 1024
        const val MAX_BATCHES_PER_SYNC = 10
    }
}

internal fun openHubRequest(
    credentials: HubConnection,
    method: String,
    path: String,
    connect: (URL) -> URLConnection = ::openDirectHubConnection,
): HttpURLConnection = (connect(URI(credentials.baseUrl + path).toURL()) as HttpURLConnection).apply {
    requestMethod = method
    instanceFollowRedirects = false
    useCaches = false
    connectTimeout = 5_000
    readTimeout = 10_000
    setRequestProperty("Authorization", "Bearer ${credentials.token}")
    setRequestProperty("Accept-Encoding", "identity")
}

internal fun isHubETag(value: String): Boolean {
    val quoted = value.removePrefix("W/")
    return quoted.length in 2..512 && quoted.first() == '"' && quoted.last() == '"' &&
        quoted.substring(1, quoted.lastIndex).all { it == '!' || it in '#'..'~' || it in '\u0080'..'\u00ff' }
}
