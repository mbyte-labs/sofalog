package ro.mbyte.sofalog.data.server

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import ro.mbyte.sofalog.domain.MintedToken
import ro.mbyte.sofalog.domain.ServerConfig
import ro.mbyte.sofalog.domain.parseServerConfig
import ro.mbyte.sofalog.domain.serverJson
import java.io.IOException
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
        val text = send(address, "api/v1/token", "POST", token = null, body = body)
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

    /** Ends the token this request presents — the unlink. */
    suspend fun revokeSelf(address: String, token: String) {
        send(address, "api/v1/token", "DELETE", token)
    }

    private suspend fun send(address: String, path: String, method: String, token: String?, body: String? = null): String? {
        val url = runCatching { "$address/$path".toHttpUrl() }.getOrElse { throw ServerException(ServerException.Reason.UNREACHABLE) }
        return withContext(Dispatchers.IO) {
            try {
                // Built in here: a header value OkHttp cannot send throws, and must not reach the caller raw.
                val request = Request.Builder().url(url).apply {
                    header("Accept", "application/json")
                    if (token != null) header("Authorization", "Bearer $token")
                    method(method, body?.toRequestBody(JSON_TYPE))
                }.build()
                http.newCall(request).execute().use { response ->
                    when {
                        response.code == 204 -> null
                        response.isSuccessful -> response.body.string()
                        response.code in 300..399 -> throw ServerException(ServerException.Reason.REDIRECTED)
                        response.code == 401 -> throw ServerException(ServerException.Reason.UNAUTHORIZED)
                        response.code == 403 -> throw ServerException(ServerException.Reason.FORBIDDEN)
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
    }
}
