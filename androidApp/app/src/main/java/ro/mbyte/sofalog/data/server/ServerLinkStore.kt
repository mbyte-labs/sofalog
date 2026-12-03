package ro.mbyte.sofalog.data.server

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A pairing waiting for the browser to come back. The verifier is a secret; so is the state. */
@Serializable
data class PendingPairing(
    val address: String,
    val deviceName: String,
    val verifier: String,
    val state: String,
    val startedAt: String,
)

/** The link to a sofalog server, and a pairing in progress. None of it is ever logged. */
@Serializable
data class ServerLinkSecrets(
    /** The server's address as the user typed it (normalised): the one the browser reached. */
    val address: String? = null,
    /** The API token (`sfl_…`) — the credential for the user's library on that server. */
    val token: String? = null,
    /** The token's name on the server's Devices page. */
    val deviceName: String? = null,
    val linkedAt: String? = null,
    val pending: PendingPairing? = null,
)

/**
 * The server token never expires, so it is kept like the TMDB session id (`TmdbSessionStore`):
 * one file in the no-backup directory — which no device backup or transfer includes — encrypted
 * with a key that never leaves this device's keystore. A file that cannot be read reads as "not
 * linked", and the user pairs again.
 */
class ServerLinkStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "server_link"))
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile private var cached: ServerLinkSecrets? = null

    @Synchronized
    fun read(): ServerLinkSecrets = cached ?: load().also { cached = it }

    /** False when the file could not be written: the value is then held in memory only. */
    @Synchronized
    fun write(secrets: ServerLinkSecrets): Boolean {
        cached = secrets
        return runCatching {
            if (secrets == ServerLinkSecrets()) {
                file.delete()
                return true
            }
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
            val sealed = cipher.doFinal(json.encodeToString(ServerLinkSecrets.serializer(), secrets).toByteArray())
            val out = file.startWrite()
            try {
                out.write(cipher.iv.size)
                out.write(cipher.iv)
                out.write(sealed)
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
        }.isSuccess
    }

    @Synchronized
    fun update(change: (ServerLinkSecrets) -> ServerLinkSecrets) = write(change(read()))

    private fun load(): ServerLinkSecrets = runCatching {
        val bytes = file.readFully()
        val ivSize = bytes[0].toInt()
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 1, ivSize))
        }
        val plain = cipher.doFinal(bytes, 1 + ivSize, bytes.size - 1 - ivSize)
        json.decodeFromString(ServerLinkSecrets.serializer(), String(plain))
    }.getOrDefault(ServerLinkSecrets())

    private fun key(): SecretKey {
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
        const val ALIAS = "sofalog_server_link"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
