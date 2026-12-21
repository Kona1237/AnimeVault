package pl.jankonkol.animevault.ui

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** All calls are serialized by Granite's model lock. Only the wrapped data key is persisted. */
internal object VectorStore {
    private const val ALIAS = "AnimeVault.Semantic.v1"
    private var opened: Pair<File,String>? = null

    private fun dataKey(root: File): ByteArray {
        val wrapped = AtomicFile(root.resolve("vectors.key"))
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = store.getKey(ALIAS,null) as? SecretKey ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            }.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (wrapped.baseFile.exists()) {
            check(wrapped.baseFile.length() == 60L)
            val blob = wrapped.readFully()
            cipher.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,blob,0,12))
            cipher.updateAAD(ALIAS.encodeToByteArray())
            return cipher.doFinal(blob,12,blob.size-12)
        }
        cipher.init(Cipher.ENCRYPT_MODE,key)
        cipher.updateAAD(ALIAS.encodeToByteArray())
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val stream = wrapped.startWrite()
        try {
            check(cipher.iv.size == 12)
            stream.write(cipher.iv + cipher.doFinal(bytes))
            wrapped.finishWrite(stream)
            return bytes
        } catch (e: Exception) {
            bytes.fill(0)
            wrapped.failWrite(stream)
            throw e
        }
    }

    fun open(root: File, model: String) {
        if (opened == (root to model)) return
        close()
        val bytes = dataKey(root)
        try {
            val dir = root.resolve("vectors")
            check(dir.mkdirs() || dir.isDirectory)
            check(DiscoveryNative.indexOpen(dir.path,model,bytes))
            opened = root to model
        } finally { bytes.fill(0) }
    }

    fun close() {
        if (opened != null) {
            DiscoveryNative.indexOpen("","",byteArrayOf())
            opened = null
        }
    }
}
