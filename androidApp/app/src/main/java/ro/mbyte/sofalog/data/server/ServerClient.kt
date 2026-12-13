package ro.mbyte.sofalog.data.server

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import ro.mbyte.sofalog.domain.MintedToken
import ro.mbyte.sofalog.domain.PushResults
import ro.mbyte.sofalog.domain.RestoreJob
import ro.mbyte.sofalog.domain.ServerRestoreKind
import ro.mbyte.sofalog.domain.parsePushResults
import ro.mbyte.sofalog.domain.parseServerRestoreJob
import ro.mbyte.sofalog.domain.ServerConfig
import ro.mbyte.sofalog.domain.ServerSyncKinds
import ro.mbyte.sofalog.domain.ServerTmdbLink
import ro.mbyte.sofalog.domain.encodeServerSyncKinds
import ro.mbyte.sofalog.domain.parseServerTmdbLinkStatus
import ro.mbyte.sofalog.domain.SyncSnapshot
import ro.mbyte.sofalog.domain.parseServerConfig
import ro.mbyte.sofalog.domain.parseSyncSnapshot
import ro.mbyte.sofalog.domain.serverJson
import java.io.IOException
import java.net.URLEncoder
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

class ServerException(val reason: Reason) : Exception(reason.name) {
    enum class Reason {
        /** No answer: offline, wrong address, server down. */
        UNREACHABLE,
        /** 401: the token is revoked, or the pairing code is spent or expired. */
        UNAUTHORIZED,
        /** 403: the server refused this credential for this route. */
        FORBIDDEN,
        /** A redirect: this is not the address the server answers at (http for an https server, say). */
        REDIRECTED,
        /** The secure connection failed: a certificate this app does not trust, or one for another name. */
        CERTIFICATE,
        /** 409: the server is busy with this account — a file import already runs for the user. */
        CONFLICT,
        /** Any other non-success, or a body this app cannot read. */
        REFUSED,
    }
}

/**
 * The calls to the user's own sofalog server (SPEC D-040). The address is the paired one and may
 * be plain http; the token rides the Authorization header and is never logged, never in a URL,
 * and never in an error — an OkHttp transport error names the request, so none is chained.
 *
 * Redirects are not followed. Followed, a 301 would turn the code exchange into a GET, and a
 * redirect from http to https would lose the Authorization header on the way — the first reads as
 * a refused pairing and the second as a revoked phone, when the fault is the address. The paired
 * address is the one the user typed and nothing rewrites it (D-040), so a redirect is reported as
 * what it is.
 */
class ServerClient(http: OkHttpClient) {
    private val http = http.newBuilder().followRedirects(false).followSslRedirects(false).build()

    /** Exchanges the approval page's code and this app's verifier for an API token. Public route. */
    suspend fun redeemPairing(address: String, code: String, verifier: String): MintedToken {
        val body = buildJsonObject {
            put("code", code)
            put("code_verifier", verifier)
        }.toString()
        val text = send(address, "api/v1/token", "POST", token = null, body = body.toByteArray())
            ?: throw ServerException(ServerException.Reason.REFUSED)
        return runCatching { serverJson.decodeFromString(MintedToken.serializer(), text) }
            .getOrElse { throw ServerException(ServerException.Reason.REFUSED) }
    }

    /** The configuration read: answers a device token only. */
    suspend fun config(address: String, token: String): ServerConfig {
        val text = send(address, "api/v1/video/sync/config", "GET", token)
            ?: throw ServerException(ServerException.Reason.REFUSED)
        return runCatching { parseServerConfig(text) }.getOrElse { throw ServerException(ServerException.Reason.REFUSED) }
    }

    /**
     * The push: one ordered batch of queued commands, answered per command. A well-formed batch is
     * always a 200, whatever became of its commands.
     */
    suspend fun pushCommands(address: String, token: String, body: String): PushResults {
        val text = send(address, "api/v1/video/sync/commands", "POST", token, body.toByteArray())
            ?: throw ServerException(ServerException.Reason.REFUSED)
        return runCatching { parsePushResults(text) }.getOrElse { throw ServerException(ServerException.Reason.REFUSED) }
    }

    /**
     * The pull: the user's whole video state, or null when it still matches [revision] — the 204
     * the server answers instead of a body. A revision is opaque; one the server does not know is
     * answered in full.
     */
    suspend fun snapshot(address: String, token: String, revision: String?): SyncSnapshot? {
        val query = revision?.let { "?revision=" + URLEncoder.encode(it, Charsets.UTF_8.name()) }.orEmpty()
        val text = send(address, "api/v1/video/sync/snapshot$query", "GET", token) ?: return null
        return runCatching { parseSyncSnapshot(text) }.getOrElse { throw ServerException(ServerException.Reason.REFUSED) }
    }

    /**
     * The first link's upload: the app's backup document, run on the server as a job that wins
     * per title. Answers the job's first snapshot (a 202); a 409 is [ServerException.Reason.CONFLICT]
     * — a file import already runs for this user.
     */
    suspend fun startBackupImport(address: String, token: String, body: String): RestoreJob =
        startImport(address, token, ServerRestoreKind.SOFALOG, body.toByteArray())

    /**
     * The user's running or most recent backup import, or null when the server holds none — it
     * has started none since it booted, which is also what a restart leaves behind.
     */
    suspend fun backupImport(address: String, token: String): RestoreJob? = importJob(address, token, ServerRestoreKind.SOFALOG)

    /**
     * A file restored while linked: [file] is posted exactly as picked to that kind's importer —
     * the Ticket Box route the web uses, the backup route, or the Trakt route. Answers the job's
     * first snapshot (a 202); a 409 is [ServerException.Reason.CONFLICT] — a file import already
     * runs for this user. [overwrite] is the Trakt restore's mode (D-045) — the server deletes the
     * whole library before it imports — and is read for that kind alone.
     */
    suspend fun startImport(address: String, token: String, kind: ServerRestoreKind, file: ByteArray, overwrite: Boolean = false): RestoreJob {
        val trakt = kind == ServerRestoreKind.TRAKT
        val path = if (trakt) "${importPath(kind)}?mode=${if (overwrite) "overwrite" else "merge"}" else importPath(kind)
        val text = send(address, path, "POST", token, file, type = if (trakt) ZIP_TYPE else JSON_TYPE)
            ?: throw ServerException(ServerException.Reason.REFUSED)
        return runCatching { parseServerRestoreJob(text, kind.wire) }.getOrElse { throw ServerException(ServerException.Reason.REFUSED) }
    }

    /** That kind's running or most recent import for this user, or null when the server holds none (a 404). */
    suspend fun importJob(address: String, token: String, kind: ServerRestoreKind): RestoreJob? {
        val text = send(address, importPath(kind), "GET", token, notFoundIsNull = true) ?: return null
        return runCatching { parseServerRestoreJob(text, kind.wire) }.getOrElse { throw ServerException(ServerException.Reason.REFUSED) }
    }

    private fun importPath(kind: ServerRestoreKind) = when (kind) {
        ServerRestoreKind.TICKET_BOX -> "api/v1/video/restore/ticket-box"
        ServerRestoreKind.SOFALOG -> "api/v1/video/sync/backup"
        ServerRestoreKind.TRAKT -> "api/v1/video/restore/trakt"
    }

    /**
     * The server's OMDb key, read only on the user's yes (D-040); null when the server has none
     * (a 404). The answer is a secret: it is handed straight to the key store and never logged.
     */
    suspend fun omdbKey(address: String, token: String): String? {
        val text = send(address, "api/v1/video/sync/omdb-key", "GET", token, notFoundIsNull = true) ?: return null
        return runCatching { serverJson.decodeFromString(OmdbKeyBody.serializer(), text).apiKey }
            .getOrElse { throw ServerException(ServerException.Reason.REFUSED) }
    }

    @Serializable
    private data class OmdbKeyBody(val apiKey: String)

    /**
     * Sets the server's TMDB "keep in sync" switches through the web's own route — a setting, so
     * a direct request and never a queued command (D-040). Answers the server's link as it now
     * stands, or null when the server holds no TMDB link for this user (a 404).
     */
    suspend fun setTmdbSync(address: String, token: String, kinds: ServerSyncKinds): ServerTmdbLink? {
        val text = send(address, "api/v1/video/tmdb/link/sync", "PUT", token, encodeServerSyncKinds(kinds).toByteArray(), notFoundIsNull = true)
            ?: return null
        return runCatching { parseServerTmdbLinkStatus(text) }.getOrElse { throw ServerException(ServerException.Reason.REFUSED) }
    }

    /** Ends the token this request presents — the unlink. */
    suspend fun revokeSelf(address: String, token: String) {
        send(address, "api/v1/token", "DELETE", token)
    }

    private suspend fun send(
        address: String,
        path: String,
        method: String,
        token: String?,
        body: ByteArray? = null,
        notFoundIsNull: Boolean = false,
        type: MediaType = JSON_TYPE,
    ): String? {
        val url = runCatching { "$address/$path".toHttpUrl() }.getOrElse { throw ServerException(ServerException.Reason.UNREACHABLE) }
        return withContext(Dispatchers.IO) {
            try {
                // Built in here: a header value OkHttp cannot send throws, and must not reach the caller raw.
                val request = Request.Builder().url(url).apply {
                    header("Accept", "application/json")
                    if (token != null) header("Authorization", "Bearer $token")
                    method(method, body?.toRequestBody(type))
                }.build()
                http.newCall(request).execute().use { response ->
                    when {
                        response.code == 204 -> null
                        response.isSuccessful -> response.body.string()
                        response.code in 300..399 -> throw ServerException(ServerException.Reason.REDIRECTED)
                        response.code == 401 -> throw ServerException(ServerException.Reason.UNAUTHORIZED)
                        response.code == 403 -> throw ServerException(ServerException.Reason.FORBIDDEN)
                        response.code == 404 && notFoundIsNull -> null
                        response.code == 409 -> throw ServerException(ServerException.Reason.CONFLICT)
                        else -> throw ServerException(ServerException.Reason.REFUSED)
                    }
                }
            } catch (e: SSLPeerUnverifiedException) {
                throw ServerException(ServerException.Reason.CERTIFICATE)
            } catch (e: SSLHandshakeException) {
                // Also what a handshake cut by the network, or https typed for a plain-http port,
                // throws: only one the platform refused over the certificate is the certificate's fault.
                throw ServerException(if (refusedCertificate(e)) ServerException.Reason.CERTIFICATE else ServerException.Reason.UNREACHABLE)
            } catch (e: IOException) {
                throw ServerException(ServerException.Reason.UNREACHABLE)
            } catch (e: IllegalArgumentException) {
                throw ServerException(ServerException.Reason.REFUSED)
            }
        }
    }

    /** Whether the handshake failed on the certificate itself: untrusted, expired, or not yet valid. */
    private fun refusedCertificate(e: Throwable): Boolean =
        generateSequence(e.cause) { it.cause }.take(8).any { it is CertificateException || it is CertPathValidatorException }

    private companion object {
        val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        val ZIP_TYPE = "application/zip".toMediaType()
    }
}
