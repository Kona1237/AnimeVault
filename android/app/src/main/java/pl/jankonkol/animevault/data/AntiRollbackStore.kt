package pl.jankonkol.animevault.data

import kotlinx.serialization.Serializable
import pl.jankonkol.animevault.crypto.Avs1Crypto
import java.security.MessageDigest

/** This immutable ledger is persisted in the same transaction as the authenticated bundle. */
@Serializable
internal data class AntiRollbackStore(
    private val byDevice: Map<String, AcceptedEnvelope> = emptyMap(),
) {
    @Serializable
    internal data class AcceptedEnvelope(val sequence: ULong, val envelopeHash: String)

    fun maxSequenceSeen(deviceId: String): ULong = byDevice[deviceId]?.sequence ?: 0uL

    fun isAcceptedCopy(header: Avs1Crypto.Header, envelopeHash: String): Boolean =
        byDevice[header.deviceId] == AcceptedEnvelope(header.sequence, envelopeHash)

    fun accepting(header: Avs1Crypto.Header, envelopeHash: String): AntiRollbackStore {
        val previous = maxSequenceSeen(header.deviceId)
        if (header.sequence <= previous) throw Avs1Crypto.Rollback(header.sequence, previous)
        return copy(byDevice = byDevice + (header.deviceId to AcceptedEnvelope(header.sequence, envelopeHash)))
    }
}

internal fun ByteArray.sha256Hex(): String = MessageDigest.getInstance("SHA-256")
    .digest(this).joinToString("") { "%02x".format(it) }
