package ro.mbyte.sofalog.data.omdb

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The user's own OMDb key (SPEC D-041). A secret, so it is kept as the TMDB session id is
 * (TmdbSessionStore): outside the database, in one file in the no-backup directory — which no
 * device backup or transfer includes — encrypted with a key that never leaves this device's
 * keystore. It is never logged and never written to the app's backup file. A file that cannot be
 * read reads as "no key saved".
 */
class OmdbKeyStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "omdb_key"))
    private val held = MutableStateFlow(load())

    /** The saved key, or null. */
    val key: StateFlow<String?> get() = held

    /** Saves [value]; null removes the key. */
    @Synchronized
    fun write(value: String?) {
        held.value = value
        runCatching {
            if (value == null) {
                file.delete()
                return
            }
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, secret()) }
            val sealed = cipher.doFinal(value.toByteArray())
            val out = file.startWrite()
            try {
                out.write(cipher.iv.size)
                out.write(cipher.iv)
                out.write(sealed)
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
            }
        }
    }

    private fun load(): String? = runCatching {
        val bytes = file.readFully()
        val ivSize = bytes[0].toInt()
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, bytes, 1, ivSize))
        }
        String(cipher.doFinal(bytes, 1 + ivSize, bytes.size - 1 - ivSize)).takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun secret(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
        }.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "sofalog_omdb_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
