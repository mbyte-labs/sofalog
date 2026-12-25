package ro.mbyte.sofalog

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import ro.mbyte.sofalog.data.BackupRepository
import ro.mbyte.sofalog.data.CatalogRefresher
import ro.mbyte.sofalog.data.ImdbRepository
import ro.mbyte.sofalog.data.RestoreRepository
import ro.mbyte.sofalog.data.SecretKeyStore
import ro.mbyte.sofalog.data.VideoRepository
import ro.mbyte.sofalog.data.db.AppDatabase
import ro.mbyte.sofalog.data.omdb.OmdbClient
import ro.mbyte.sofalog.data.server.ServerClient
import ro.mbyte.sofalog.data.server.ServerLinkService
import ro.mbyte.sofalog.data.server.ServerLinkStore
import ro.mbyte.sofalog.data.server.ServerSyncService
import ro.mbyte.sofalog.data.tmdb.TmdbClient
import ro.mbyte.sofalog.data.tmdb.TmdbKeys
import ro.mbyte.sofalog.data.tmdbaccount.TmdbAccountService
import ro.mbyte.sofalog.data.tmdbaccount.TmdbSessionStore
import ro.mbyte.sofalog.domain.Clock

/** Holds the app's few long-lived objects. Wiring is by hand; there is no DI framework. */
class SofalogApp : Application() {
    /**
     * For work that must outlive a screen — a restore, the TMDB setup's import, the outbox, the
     * catalog refresh. It lives as long as the process and no longer: the app does no background
     * work (SPEC D-040).
     */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val db by lazy { AppDatabase.open(this) }
    private val http by lazy { OkHttpClient() }

    /** The TMDB key in use: the user's own, or the one this build carries (D-047). */
    val tmdbKeys: TmdbKeys by lazy { TmdbKeys(SecretKeyStore.tmdb(this), BuildConfig.TMDB_API_KEY) }
    val tmdb: TmdbClient by lazy { TmdbClient(tmdbKeys, http) }

    val repository: VideoRepository by lazy {
        VideoRepository(db = db, tmdb = tmdb, clock = Clock.System).also { repo ->
            // The user's zone and country are read before anything is shown: every date on the
            // first screen depends on them. Two rows from a local table.
            runBlocking { repo.loadSettings() }
        }
    }

    val tmdbAccount: TmdbAccountService by lazy {
        TmdbAccountService(db, tmdb, repository, TmdbSessionStore(this), Clock.System, appScope).also { service ->
            repository.onSyncWrite = service::kick
            appScope.launch { service.reconcile() }
        }
    }

    /** IMDb scores through the user's own OMDb key (D-041); idle until one is saved. */
    val imdb: ImdbRepository by lazy { ImdbRepository(db.imdbDao(), OmdbClient(http), SecretKeyStore.omdb(this), Clock.System) }

    /** Re-fetches stale snapshots while the app is on screen; started and stopped by the activity. */
    val catalogRefresh: CatalogRefresher by lazy { CatalogRefresher(repository, appScope) }

    val restore: RestoreRepository by lazy {
        // Linked, a file is restored on the server instead (D-040). The link's file read is cached.
        RestoreRepository(contentResolver, repository, Clock.System, appScope, linked = { serverStore.read().token != null })
    }

    private val serverStore by lazy { ServerLinkStore(this) }
    private val serverClient by lazy { ServerClient(http) }

    /**
     * The linked app's push (D-040): sends what every write queued while linked. Started and
     * stopped by the activity; reconciles the database's shadow of the link once at startup.
     */
    val serverSync: ServerSyncService by lazy {
        ServerSyncService(db, serverStore, serverClient, repository, Clock.System, appScope, { restore.isRunning }, repository::loadSettings).also { sync ->
            repository.onServerWrite = sync::kick
            appScope.launch { sync.reconcile() }
        }
    }

    /** The link to the user's own sofalog server (D-040): pairing and unlinking. */
    val server: ServerLinkService by lazy {
        ServerLinkService(serverStore, serverClient, Clock.System, appScope, serverSync, imdb::saveKey)
    }

    val backup: BackupRepository by lazy { BackupRepository(this, repository, restore, Clock.System) }
}
