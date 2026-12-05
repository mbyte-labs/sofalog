package ro.mbyte.sofalog.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.Base64

// Pairing with a sofalog server through the browser (SPEC D-040). The app opens the server's
// approval page with a device name, an S256 challenge and a state; the signed-in user allows the
// device there; the page hands back a one-time code through `sofalog://pair`; the app exchanges
// the code and the verifier only it holds for an API token. The token never travels in a link.

/** The linked protocol's version this app speaks (`protocolVersion` in the configuration read). */
const val SYNC_PROTOCOL_VERSION = 1

/** Where the approval page sends the user back. The host matches the manifest's intent filter. */
const val PAIR_REDIRECT = "sofalog://pair"

/**
 * How long a started pairing waits for the browser to come back. The server's code lives five
 * minutes from the moment it is approved; this covers signing in first.
 */
val PAIRING_TTL: Duration = Duration.ofMinutes(30)

/**
 * The server address as typed, made into the one form the app keeps: http(s), a host, no query or
 * fragment, no trailing slash. A bare host is taken as https. Null when it cannot be an address.
 */
fun normalizeServerAddress(input: String): String? {
    val trimmed = input.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
    val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
    val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return null
    if (uri.rawQuery != null || uri.rawFragment != null || uri.rawUserInfo != null) return null
    val authority = hostAndPort(uri) ?: return null
    val path = (uri.rawPath ?: "").trimEnd('/')
    return "$scheme://$authority$path"
}

/** A host name as home networks write them: letters, digits, dots, hyphens and underscores. */
private val LAX_AUTHORITY = Regex("^([A-Za-z0-9](?:[A-Za-z0-9._-]*[A-Za-z0-9])?)(?::([0-9]{1,5}))?$")

/**
 * `host[:port]`, lowercased. `java.net.URI` reads no host out of a name it does not consider a
 * strict host name — `my_nas`, a compose-style `sofalog_app` — though a browser opens it and
 * OkHttp calls it, so such an authority is read by hand. Anything else it could not read (user
 * info included: the pattern has no `@`) is not an address.
 */
private fun hostAndPort(uri: URI): String? {
    val host = uri.host
    if (!host.isNullOrEmpty()) return host.lowercase() + if (uri.port == -1) "" else ":${uri.port}"
    val match = LAX_AUTHORITY.matchEntire(uri.rawAuthority ?: return null) ?: return null
    val port = match.groupValues[2]
    if (port.isNotEmpty() && port.toInt() !in 1..65535) return null
    return match.groupValues[1].lowercase() + if (port.isEmpty()) "" else ":$port"
}

/** What every sofalog API token starts with. */
const val ACCESS_CODE_PREFIX = "sfl_"

/**
 * An access code as pasted from the server's Devices page — pairing by hand, the fallback when the
 * browser cannot hand the app its code. Surrounding whitespace is never part of one; null when
 * what is left cannot be a sofalog token. A token is base64url, so anything else — a space, or an
 * invisible character a copy picked up, which no HTTP header can carry — is refused here.
 */
fun normalizeAccessCode(input: String): String? = input.trim().takeIf(ACCESS_CODE::matches)

private val ACCESS_CODE = Regex("${ACCESS_CODE_PREFIX}[A-Za-z0-9_-]+")

/** A server reached over plain http: the token and the library cross the network unencrypted. */
fun isCleartext(address: String): Boolean = address.startsWith("http://")

/** The server's approval page for this attempt. */
fun pairingPageUrl(address: String, deviceName: String, challenge: String, state: String): String =
    "$address/settings/devices/pair?name=${enc(deviceName)}&challenge=${enc(challenge)}&state=${enc(state)}"

/** RFC 7636's S256: the unpadded base64url SHA-256 of the verifier. */
fun pkceChallenge(verifier: String): String =
    Base64.getUrlEncoder().withoutPadding()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

/** What the approval page sent back: a code, or the user's Cancel. */
data class PairReturn(val state: String?, val code: String?, val denied: Boolean)

/** Whether [uri] is addressed to the pairing return at all — cheap, and reads no value. */
fun isPairReturn(uri: String?): Boolean = uri != null && (uri == PAIR_REDIRECT || uri.startsWith("$PAIR_REDIRECT?"))

/**
 * The return's values, or null when [uri] is not a pairing return or cannot be read. Any page can
 * open the app's link, so a malformed one (a bad `%` escape, which `URLDecoder` throws on) is
 * ignored like a foreign one — never thrown into the activity that received it.
 */
fun parsePairReturn(uri: String?): PairReturn? {
    if (!isPairReturn(uri)) return null
    val params = runCatching {
        uri!!.substringAfter('?', "").substringBefore('#').split('&')
            .filter { it.isNotEmpty() }
            .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
    }.getOrNull() ?: return null
    return PairReturn(
        state = params["state"]?.takeIf { it.isNotEmpty() },
        code = params["code"]?.takeIf { it.isNotEmpty() },
        denied = params["error"] == "denied",
    )
}

enum class PairDecision { IGNORE, EXPIRED, DENIED, EXCHANGE }

/** Whether an attempt started at [startedAt] is past [PAIRING_TTL]. A start that cannot be read is. */
fun pairingExpired(startedAt: String?, now: Instant): Boolean {
    val started = startedAt?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return true
    return !now.isBefore(started.plus(PAIRING_TTL))
}

/**
 * What to do with a return. Any page can open the app's link, so one whose state is not the
 * pending attempt's is ignored — the state is the app's own, never the page's.
 */
fun pairReturnDecision(pendingState: String?, startedAt: String?, now: Instant, returned: PairReturn): PairDecision {
    if (pendingState == null || returned.state != pendingState) return PairDecision.IGNORE
    if (pairingExpired(startedAt, now)) return PairDecision.EXPIRED
    if (returned.denied) return PairDecision.DENIED
    if (returned.code == null) return PairDecision.IGNORE
    return PairDecision.EXCHANGE
}

/** The answer to the code exchange — the server's mint. Only the secret and the row's id are kept. */
@Serializable
data class MintedToken(val token: MintedTokenRow, val secret: String, val base_url: String)

@Serializable
data class MintedTokenRow(val id: Long, val name: String)

/**
 * The configuration read (`GET /video/sync/config`): settings, every field always present and
 * null where there is none. Its shared cases are `fixtures/video-rules/sync-config.json`.
 */
@Serializable
data class ServerConfig(
    val protocolVersion: Int,
    val timezone: String,
    val serverTime: String,
    val watchRegion: String,
    /** The server has an OMDb key the user may choose to use; the key itself is a separate read. */
    val omdbAvailable: Boolean,
    val jellyfinSynced: Boolean,
    val tmdbLink: ServerTmdbLink,
)

@Serializable
data class ServerTmdbLink(
    val linked: Boolean,
    val broken: Boolean,
    val username: String?,
    val setupDone: Boolean,
    val sync: ServerSyncKinds,
)

@Serializable
data class ServerSyncKinds(val ratings: Boolean, val watchlist: Boolean, val favorites: Boolean)

/** Lenient on purpose: a newer server's extra field must not break an older app. */
val serverJson = Json { ignoreUnknownKeys = true }

fun parseServerConfig(body: String): ServerConfig = serverJson.decodeFromString(ServerConfig.serializer(), body)

/**
 * The answer of the web's own `PUT /video/tmdb/link/sync` — its `TMDBLinkStatus`, snake_case like
 * the rest of the web API, unlike the linked protocol's camelCase — read into the configuration's
 * shape, so the TMDB screen keeps one description of the server's link.
 */
fun parseServerTmdbLinkStatus(body: String): ServerTmdbLink =
    serverJson.decodeFromString(TmdbLinkStatusBody.serializer(), body).let {
        ServerTmdbLink(linked = it.linked, broken = it.broken, username = it.username, setupDone = it.setupDone, sync = it.sync)
    }

@Serializable
private data class TmdbLinkStatusBody(
    val linked: Boolean,
    val broken: Boolean,
    val username: String? = null,
    @SerialName("setup_done") val setupDone: Boolean,
    val sync: ServerSyncKinds,
)

/** The switches as the request body: all three, since one left out is read as off. */
fun encodeServerSyncKinds(kinds: ServerSyncKinds): String = serverJson.encodeToString(ServerSyncKinds.serializer(), kinds)

/** What the TMDB account screen shows while the app is linked to a server (D-040). */
enum class ServerTmdbCard {
    /** No configuration read yet: nothing is known about the server's link. */
    UNKNOWN,
    /** The server has no TMDB account linked for this user. */
    NONE,
    /** TMDB refused the server's session: it is linked again on the web. */
    BROKEN,
    /** Linked, but the one-time setup is not done: it is done on the web. */
    SETUP_PENDING,
    /** A working link, set up: its three switches are offered. */
    READY,
}

/** The switches are offered only for a working link whose setup is done (D-036). */
fun serverTmdbCard(link: ServerTmdbLink?): ServerTmdbCard = when {
    link == null -> ServerTmdbCard.UNKNOWN
    !link.linked -> ServerTmdbCard.NONE
    link.broken -> ServerTmdbCard.BROKEN
    !link.setupDone -> ServerTmdbCard.SETUP_PENDING
    else -> ServerTmdbCard.READY
}

/**
 * How far the phone's clock is from the server's, signed (positive: the phone is ahead). The app
 * warns past a few minutes; an upload waits past ten (D-040).
 */
fun clockSkew(serverTime: String, phoneNow: Instant): Duration? =
    runCatching { Duration.between(Instant.parse(serverTime), phoneNow) }.getOrNull()

private fun enc(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
