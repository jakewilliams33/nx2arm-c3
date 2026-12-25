package com.nx.android.domain

/**
 * What the system file picker's answer means as a path (pure, so the JVM tests cover it).
 *
 * The picker answers with a content URI. The porter is a program of its own that opens files by path, and it
 * looks for the update beside the base game, so a real path is worth finding: the alternative is a copy of
 * several gigabytes. Everything here only proposes paths; the caller checks that a proposal can be read.
 */
object PickedPaths {
    const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
    const val DOWNLOADS = "com.android.providers.downloads.documents"

    /** The paths a document may have, the likeliest first. [primary] is the internal storage's root. */
    fun candidates(authority: String?, documentId: String?, primary: String, volumes: Map<String, String> = emptyMap(),
                   allowRoot: Boolean = false): List<String> {
        val id = documentId ?: return emptyList()
        return when (authority) {
            DOWNLOADS -> if (id.startsWith("raw:/")) listOf(id.removePrefix("raw:")) else emptyList()
            EXTERNAL_STORAGE -> {
                val volume = id.substringBefore(':', "")
                val rest = id.substringAfter(':', "").trim('/')
                if (volume.isEmpty() || (rest.isEmpty() && !allowRoot) || rest.split('/').any { it == ".." }) return emptyList()
                val roots = when (volume) {
                    "primary" -> listOf(primary)
                    "home" -> listOf("$primary/Documents")
                    // an SD card is under /storage; a USB drive is often only under /mnt/media_rw, which the
                    // all-files access opens
                    else -> listOfNotNull(volumes[volume.lowercase()], "/storage/$volume", "/mnt/media_rw/$volume")
                }
                roots.map { "${it.trimEnd('/')}/$rest".trimEnd('/') }.distinct()
            }
            else -> emptyList()
        }
    }

    /** The paths behind an open descriptor's /proc link: a provider's own view of the storage, put back in ours. */
    fun fromLink(link: String?): List<String> {
        if (link == null || !link.startsWith("/") || link.endsWith(" (deleted)")) return emptyList()
        val shared = Regex("^/mnt/(?:user|pass_through|androidwritable|installer)/\\d+/(.+)$").find(link)?.groupValues?.get(1)
        return listOfNotNull(shared?.let { "/storage/$it" }, link)
    }

    /** A provider's display name as a plain file name: never a path */
    fun safeName(name: String?, fallback: String = "picked.bin"): String {
        val n = name.orEmpty().substringAfterLast('/').substringAfterLast('\\').filter { it >= ' ' }.trim()
        return if (n.isEmpty() || n == "." || n == "..") fallback else n
    }

    private val TITLE = Regex("\\[(0100[0-9A-Fa-f]{12})]")

    /** The title ID in a dump's name, upper case; null when it has none */
    fun titleId(name: String): String? = TITLE.find(name)?.groupValues?.get(1)?.uppercase()

    /** Of several dumps, the base game: a title ID ending in 000 (an update's ends in 800), else the largest unnamed one. */
    fun baseOf(files: List<Pair<String, Long>>): Int {
        val named = files.indexOfFirst { titleId(it.first)?.endsWith("000") == true }
        if (named >= 0) return named
        return files.indices.filter { titleId(files[it].first) == null }.maxByOrNull { files[it].second } ?: -1
    }
}
