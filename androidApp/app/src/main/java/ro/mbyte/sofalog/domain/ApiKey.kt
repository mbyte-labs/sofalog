package ro.mbyte.sofalog.domain

/**
 * A provider key as the user pasted it: surrounding whitespace is never part of one, and what is
 * left must be plain printable ASCII — it rides in a URL or a header. Null when it is no key.
 */
fun cleanApiKey(raw: String): String? = raw.trim().takeIf { key -> key.isNotEmpty() && key.all { it in '!'..'~' } }

/** What a settings page shows of a saved key: its last four characters, the rest masked. */
fun maskApiKey(key: String): String = "••••" + key.takeLast(4).takeIf { key.length > 4 }.orEmpty()

/** The TMDB key in use: the user's own when one is saved, otherwise the build's; empty is none. */
fun effectiveTmdbKey(own: String?, builtIn: String): String = own?.takeIf { it.isNotBlank() } ?: builtIn.trim()
