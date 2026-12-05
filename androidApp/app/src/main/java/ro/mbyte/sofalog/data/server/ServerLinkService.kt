package ro.mbyte.sofalog.data.server

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ro.mbyte.sofalog.data.omdb.OmdbException
import ro.mbyte.sofalog.domain.Clock
import ro.mbyte.sofalog.domain.OmdbFailure
import ro.mbyte.sofalog.domain.PairDecision
import ro.mbyte.sofalog.domain.PairReturn
import ro.mbyte.sofalog.domain.ServerConfig
import ro.mbyte.sofalog.domain.parsePairReturn
import ro.mbyte.sofalog.domain.pairReturnDecision
import ro.mbyte.sofalog.domain.pairingExpired
import ro.mbyte.sofalog.domain.pairingPageUrl
import ro.mbyte.sofalog.domain.pkceChallenge
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Base64

/** What the Server screen shows. Holds no secret. */
data class ServerLinkStatus(
    /**
     * False until the stored link has been read. That read is a keystore decrypt and a file read,
     * so it runs on the service's scope rather than in whatever thread first touches the service.
     */
    val loaded: Boolean = false,
    val address: String? = null,
    val deviceName: String? = null,
    val linkedAt: String? = null,
    /** A pairing is waiting for the browser; its address. */
    val pendingAddress: String? = null,
    /** The last configuration read, while linked (kept by [ServerSyncService.config]). */
    val config: ServerConfig? = null,
    /** Why the last configuration read failed, while linked; null after a good one. */
    val configError: ServerException.Reason? = null,
    /** The phone's clock minus the server's at the last good read; positive = phone ahead. */
    val clockSkew: Duration? = null,
) {
    val linked: Boolean get() = address != null
    val awaiting: Boolean get() = pendingAddress != null && !linked
}

/**
 * Pairing with a sofalog server — through the browser, or with an access code entered by hand —
 * and unlinking (SPEC D-040). Linking marks the database's shadow of the link through [sync], which
 * from then on queues every write as a command and pushes it, and pulls the server's snapshot once
 * at linking and each time the app comes on screen — gated until the link's first pull is settled.
 */
class ServerLinkService(
    private val store: ServerLinkStore,
    private val client: ServerClient,
    private val clock: Clock,
    private val scope: CoroutineScope,
    private val sync: ServerSyncService,
    /** Checks a key with OMDb and saves it as this phone's own (`ImdbRepository.saveKey`). */
    private val saveOmdbKey: suspend (String) -> Unit = {},
) {
    private val lock = Mutex()
    private val random = SecureRandom()

    private val _status = MutableStateFlow(ServerLinkStatus())

    /** The link, with the configuration read the sync service keeps — read on every foreground. */
    val status: StateFlow<ServerLinkStatus> = combine(_status, sync.config) { s, read ->
        if (s.linked) s.copy(config = read.config, configError = read.error, clockSkew = read.clockSkew) else s
    }.stateIn(scope, SharingStarted.Eagerly, ServerLinkStatus())
    val message = MutableStateFlow<String?>(null)

    /** An access code entered by hand is being tried against the server. */
    private val _linking = MutableStateFlow(false)
    val linking: StateFlow<Boolean> = _linking.asStateFlow()

    init {
        scope.launch { publish() }
    }

    /** Starts a pairing and returns the approval page to open in the browser. */
    fun startPairing(address: String, deviceName: String): String {
        val verifier = randomToken()
        val state = randomToken()
        store.update {
            it.copy(pending = PendingPairing(address, deviceName.trim(), verifier, state, clock.read().now))
        }
        publish()
        return pairingPageUrl(address, deviceName.trim(), pkceChallenge(verifier), state)
    }

    /**
     * The pending attempt's approval page again, or null when none is pending. An attempt past its
     * time is started over, same address and name: its own page would be refused on the way back,
     * after the user had signed in and allowed it.
     */
    fun approvalUrl(): String? {
        val pending = store.read().pending ?: return null
        if (pairingExpired(pending.startedAt, Instant.parse(clock.read().now))) {
            return startPairing(pending.address, pending.deviceName)
        }
        return pairingPageUrl(pending.address, pending.deviceName, pkceChallenge(pending.verifier), pending.state)
    }

    fun cancelPairing() {
        store.update { it.copy(pending = null) }
        publish()
    }

    /** Ends the attempt with [state], if it is still the pending one. */
    private fun clearPending(state: String) {
        store.update { if (it.pending?.state == state) it.copy(pending = null) else it }
        publish()
    }

    /** The browser handed `sofalog://pair?…` back. Called from the activity. */
    fun onPairReturn(uri: String?) {
        val returned = parsePairReturn(uri) ?: return
        scope.launch { finish(returned) }
    }

    private suspend fun finish(returned: PairReturn) = lock.withLock {
        val pending = store.read().pending
        when (pairReturnDecision(pending?.state, pending?.startedAt, Instant.parse(clock.read().now), returned)) {
            PairDecision.IGNORE -> return@withLock
            PairDecision.EXPIRED -> {
                cancelPairing()
                message.value = "That pairing took too long. Start again."
                return@withLock
            }
            PairDecision.DENIED -> {
                cancelPairing()
                message.value = "Pairing cancelled."
                return@withLock
            }
            PairDecision.EXCHANGE -> Unit
        }
        pending!!
        val minted = try {
            client.redeemPairing(pending.address, returned.code!!, pending.verifier)
        } catch (e: ServerException) {
            // No answer: the attempt is still good, so it is kept. Allowing the phone again from
            // the waiting card yields a fresh code for the same verifier and state.
            // A cut connection reads the same when the answer was lost on its way back, the code
            // spent and a token minted that nobody holds — hence the second sentence.
            if (e.reason == ServerException.Reason.UNREACHABLE) {
                message.value = "Couldn't reach the server. Check the connection, then open the browser again. " +
                    "If this phone then appears twice on the server's Devices page, revoke the one never used."
                return@withLock
            }
            // The server answered: the code is spent by this one attempt, so the pairing goes too —
            // unless it was cancelled or replaced while the exchange ran, when the attempt now
            // pending is another one and is left alone.
            clearPending(pending.state)
            message.value = when (e.reason) {
                ServerException.Reason.UNAUTHORIZED -> "The server refused the pairing code. Start again."
                ServerException.Reason.REDIRECTED -> REDIRECTED_MESSAGE
                // No retry can succeed until the certificate does, so the attempt ends here too.
                ServerException.Reason.CERTIFICATE -> CERTIFICATE_MESSAGE
                else -> "The server refused the pairing. Start again."
            }
            return@withLock
        }
        // The waiting card offered Cancel all through the exchange. An attempt cancelled or
        // replaced meanwhile must not link: the token just minted is ended, and nothing is kept.
        if (store.read().pending?.state != pending.state) {
            try {
                client.revokeSelf(pending.address, minted.secret)
            } catch (e: ServerException) {
                message.value = "Pairing was cancelled, but the server could not be told: revoke " +
                    "“${minted.token.name}” on its Devices page."
            }
            return@withLock
        }
        val stored = store.write(
            store.read().copy(
                address = pending.address,
                token = minted.secret,
                deviceName = minted.token.name,
                linkedAt = clock.read().now,
                pending = null,
            ),
        )
        // A token held in memory only would be gone with the process and stay good on the server.
        if (!stored) {
            store.write(ServerLinkSecrets())
            publish()
            message.value = try {
                client.revokeSelf(pending.address, minted.secret)
                "This phone could not store the link, so it is not paired. Try again."
            } catch (e: ServerException) {
                "This phone could not store the link, so it is not paired: revoke " +
                    "“${minted.token.name}” on the server's Devices page."
            }
            return@withLock
        }
        sync.linked(clock.read().now)
        publish()
        message.value = "Paired with ${pending.address}."
        readConfig()
    }

    /**
     * Links with an access code created on the server's Devices page: the fallback when the
     * browser cannot hand the app its code. The code is tried against the configuration read —
     * which answers a device token only — and kept only once the server has accepted it.
     */
    fun linkByHand(address: String, token: String) {
        // Set before the coroutine starts, so a second tap finds an attempt already under way.
        if (!_linking.compareAndSet(expect = false, update = true)) return
        scope.launch {
            try {
                lock.withLock {
                    if (store.read().token != null) return@withLock
                    val config = try {
                        client.config(address, token)
                    } catch (e: ServerException) {
                        message.value = when (e.reason) {
                            ServerException.Reason.UNREACHABLE -> "Couldn't reach the server. Check the address and try again."
                            ServerException.Reason.UNAUTHORIZED ->
                                "The server did not accept that access code. Check it, or create a new one."
                            ServerException.Reason.REDIRECTED -> REDIRECTED_MESSAGE
                            ServerException.Reason.CERTIFICATE -> CERTIFICATE_MESSAGE
                            else -> "The server answered, but not as this app expects. Check the address."
                        }
                        return@withLock
                    }
                    // The code's name was given on the server and is not this app's to know.
                    if (!store.write(ServerLinkSecrets(address = address, token = token, linkedAt = clock.read().now))) {
                        // Not revoked: the code is still the user's to enter again.
                        store.write(ServerLinkSecrets())
                        publish()
                        message.value = "This phone could not store the access code, so it is not linked. Try again."
                        return@withLock
                    }
                    sync.linked(clock.read().now)
                    sync.acceptConfig(config)
                    publish()
                    message.value = "Linked with $address."
                }
            } finally {
                _linking.value = false
            }
        }
    }

    /** Re-reads the server's configuration; quiet, the screen shows the outcome. */
    fun refresh() {
        scope.launch { lock.withLock { readConfig() } }
    }

    private suspend fun readConfig() {
        sync.readConfig()
    }

    /**
     * Takes the server's OMDb key as this phone's own (D-040: offered, never imposed — the caller
     * asks first, and only where the phone has no key). It is checked with OMDb and saved like a
     * typed one: encrypted, masked on screen, replaced or cleared the same way, and kept when the
     * phone is unlinked. Returns why it was not saved, or null when it was.
     */
    suspend fun useServerOmdbKey(): String? {
        val key = lock.withLock {
            val link = store.read()
            val address = link.address ?: return "This phone is not linked to a server."
            val token = link.token ?: return "This phone is not linked to a server."
            try {
                client.omdbKey(address, token) ?: return "The server no longer has an OMDb key."
            } catch (e: ServerException) {
                return when (e.reason) {
                    ServerException.Reason.UNREACHABLE -> "Couldn't reach the server. Try again."
                    ServerException.Reason.UNAUTHORIZED -> "The server no longer accepts this phone. Unlink and pair again."
                    else -> "The server did not hand over its OMDb key. Is it up to date?"
                }
            }
        }
        return try {
            saveOmdbKey(key)
            null
        } catch (e: OmdbException) {
            when (e.reason) {
                OmdbFailure.UNAVAILABLE -> "Couldn't reach OMDb to check the server's key. Try again."
                else -> "OMDb did not accept the server's key. Ask whoever runs the server to check it."
            }
        }
    }

    /**
     * Ends the link: what is still queued is pushed one last time, the server is asked to revoke
     * this device's token, and the token is forgotten whatever it answers. What is on this device
     * stays; a command the server never received is dropped with the link, and the message says so.
     */
    fun unlink() {
        scope.launch {
            lock.withLock {
                val link = store.read()
                val address = link.address ?: return@withLock
                val token = link.token
                if (token != null) sync.push()
                val reached = if (token == null) true else try {
                    client.revokeSelf(address, token)
                    true
                } catch (e: ServerException) {
                    // A 401 is a token already revoked from the web: the wish is met.
                    e.reason == ServerException.Reason.UNAUTHORIZED
                }
                store.write(ServerLinkSecrets())
                val dropped = sync.unlinked()
                _status.value = ServerLinkStatus(loaded = true)
                val unsent = when (dropped) {
                    0 -> ""
                    1 -> " One change made here had not reached the server and stays on this phone only."
                    else -> " $dropped changes made here had not reached the server and stay on this phone only."
                }
                message.value = if (reached) {
                    "Unlinked. What is on this phone stays.$unsent"
                } else {
                    "Unlinked here, but the server could not be reached: this phone is still listed on " +
                        "its Devices page. Revoke it there.$unsent"
                }
            }
        }
    }

    private fun publish() {
        _status.value = project(store.read())
    }

    private fun project(s: ServerLinkSecrets) =
        if (s.address != null && s.token != null) {
            ServerLinkStatus(true, s.address, s.deviceName, s.linkedAt)
        } else {
            ServerLinkStatus(loaded = true, pendingAddress = s.pending?.address)
        }

    /** 32 random bytes, base64url: a verifier RFC 7636 accepts, and an unguessable state. */
    private fun randomToken(): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))

    private companion object {
        const val REDIRECTED_MESSAGE = "That address redirects to another one — usually http:// to https://. " +
            "Use the address your browser ends up at."
        const val CERTIFICATE_MESSAGE = "The secure connection to the server failed — usually a certificate this " +
            "app does not trust (a self-signed or private one). The app accepts only certificates Android itself trusts."
    }
}
