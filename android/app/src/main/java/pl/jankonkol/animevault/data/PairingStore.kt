package pl.jankonkol.animevault.data

import pl.jankonkol.animevault.BuildConfig
import kotlinx.serialization.encodeToString
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.serialization.Serializable
import java.io.IOException
import java.security.KeyStore
import java.security.KeyStoreException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class PairingStore(context: Context) {
    private val preferences = context.getSharedPreferences("hub_pairing", Context.MODE_PRIVATE)

    @Serializable
    private data class StoredPairing(val url: String, val token: String, val key: String)

    @Synchronized
    fun publicUrl(): String = read()?.url.orEmpty()

    @Synchronized
    fun load(): HubConnection? = read()?.let { HubConnection.fromInput(it.url, it.token, it.key) }

    private fun read(): StoredPairing? {
        val stored = preferences.getString(RECORD, null) ?: return null
        val encrypted = Base64.getDecoder().decode(stored)
        require(encrypted.size > IV_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(create = false), GCMParameterSpec(128, encrypted, 0, IV_BYTES))
        cipher.updateAAD(RECORD.encodeToByteArray())
        val plain = cipher.doFinal(encrypted, IV_BYTES, encrypted.size - IV_BYTES)
        return try {
            val saved = vaultJson.decodeFromString<StoredPairing>(plain.decodeToString())
            saved.copy(url = migratedHubUrl(saved.url, BuildConfig.LEGACY_HUB_ORIGIN, BuildConfig.SECURE_HUB_HOST))
        } finally {
            plain.fill(0)
        }
    }

    @Synchronized
    fun save(connection: HubConnection) {
        val pairing = StoredPairing(
            connection.baseUrl, connection.token,
            connection.masterKey.joinToString("") { "%02x".format(it) },
        )
        val plain = vaultJson.encodeToString(pairing).encodeToByteArray()
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey(create = true))
            require(cipher.iv.size == IV_BYTES)
            cipher.updateAAD(RECORD.encodeToByteArray())
            val stored = Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(plain))
            if (!preferences.edit().putString(RECORD, stored).commit()) throw IOException("Cannot save Hub pairing")
        } finally {
            plain.fill(0)
        }
    }

    private fun secretKey(create: Boolean): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) throw KeyStoreException("Hub pairing key is unavailable")
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "AnimeVault.HubPairing.v1"
        const val RECORD = "encrypted_pairing_v1"
        const val IV_BYTES = 12
    }
}
