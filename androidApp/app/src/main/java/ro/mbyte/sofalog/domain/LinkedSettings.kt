package ro.mbyte.sofalog.domain

/*
 * What the server's configuration read decides on a linked phone (SPEC D-040): the zone the day
 * is measured in — the device's choice, asked at the first link — the where-to-watch country,
 * which is the server's while linked, whether the server's OMDb key is offered, and whether the
 * `jellyfin` copy kind is the server's scan's rather than the user's.
 */

/** Which zone a linked phone measures its day in. Absent until the first link's question is answered. */
enum class ZoneMode(val stored: String) {
    /** The user's zone on the server, set on the web; shown read-only here. */
    SERVER("server"),

    /** The phone's own zone setting, the standalone one; never sent to the server. */
    DEVICE("device"),
}

fun parseZoneMode(stored: String?): ZoneMode? = ZoneMode.entries.firstOrNull { it.stored == stored }

/**
 * The zone the app measures its day in, as a name — null follows the device. The server's zone
 * only while linked, following it was chosen, and this phone knows the name; otherwise the phone's
 * own setting. An unanswered question keeps the phone's own: nothing moves by surprise.
 */
fun effectiveZone(own: String?, linked: Boolean, mode: ZoneMode?, serverZone: String?): String? =
    if (linked && mode == ZoneMode.SERVER && resolveZone(serverZone) != null) serverZone!!.trim()
    else own?.takeIf { resolveZone(it) != null }

/**
 * The where-to-watch country: the server's while linked — not editable on the phone — and the
 * phone's own otherwise, or while no configuration has been read yet.
 */
fun effectiveRegion(own: String?, linked: Boolean, serverRegion: String?): String =
    if (serverRegionApplies(linked, serverRegion)) serverRegion!!.trim().uppercase() else resolveRegion(own)

/** The server's country stands in for the phone's: linked, and the configuration names one. */
fun serverRegionApplies(linked: Boolean, serverRegion: String?): Boolean =
    linked && serverRegion != null && serverRegion.trim().let { it.length == 2 && it.all(Char::isLetter) }

/**
 * Whether the server's OMDb key may be offered on this phone: linked, the server has one, and the
 * phone has no key of its own — nothing replaces a key the user saved.
 */
fun serverOmdbKeyOffered(linked: Boolean, config: ServerConfig?, hasOwnKey: Boolean): Boolean =
    linked && config?.omdbAvailable == true && !hasOwnKey

/**
 * The server's Jellyfin scan owns the `jellyfin` copy kind (D-033): linked, and the stored
 * configuration says so. The phone then neither shows nor writes that kind — the server refuses
 * it and its snapshot leaves it out, and the scan's own answer stays on the web, so a tile here
 * could only be wrong. No configuration read yet is not managed: a write then is refused by the
 * server and undone by the next pull, as any refused command is.
 */
fun jellyfinManaged(linked: Boolean, config: ServerConfig?): Boolean = linked && config?.jellyfinSynced == true

/**
 * The first link's questions still open: the zone until it is answered, the OMDb key while it is
 * offered and not yet answered at the link. Asked only once a configuration has been read, since
 * the zone question names the server's zone.
 */
data class LinkQuestions(val zone: Boolean, val omdb: Boolean) {
    val any: Boolean get() = zone || omdb
}

fun linkQuestions(linked: Boolean, config: ServerConfig?, mode: ZoneMode?, hasOwnKey: Boolean, omdbAnswered: Boolean): LinkQuestions {
    if (!linked || config == null) return LinkQuestions(zone = false, omdb = false)
    return LinkQuestions(
        zone = mode == null,
        omdb = !omdbAnswered && serverOmdbKeyOffered(linked, config, hasOwnKey),
    )
}

fun encodeServerConfig(config: ServerConfig): String = serverJson.encodeToString(ServerConfig.serializer(), config)

/** A stored configuration, or null when there is none or it no longer reads. */
fun decodeServerConfig(stored: String?): ServerConfig? = stored?.let { runCatching { parseServerConfig(it) }.getOrNull() }
