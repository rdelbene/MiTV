package com.mitv.app

/** Una serie con sus episodios agrupados por temporada. */
data class Show(
    val key: String,
    val name: String,
    val category: String,
    val logo: String?,
    val episodes: List<MediaEntry>,
) {
    val seasons: List<Int> get() = episodes.map { season(it) }.distinct().sorted()

    fun episodesOf(season: Int) = episodes.filter { season(it) == season }

    companion object {
        private val sxe = Regex("""(?i)\b(?:s|t)(\d{1,2})\s*[ex](\d{1,3})\b|\b(\d{1,2})x(\d{1,3})\b""")
        private val epOnly = Regex("""(?i)\b(?:e|ep|episodio|cap[ií]tulo|cap)\.?\s*(\d{1,3})\b""")

        fun keyFor(name: String) = "show:" + Text.norm(name)

        /** "Breaking Bad S01E02" → "Breaking Bad"; "Dragnet - The Big Lie" → "Dragnet"; si no, el grupo. */
        fun nameOf(e: MediaEntry): String {
            if (e.url.startsWith(Xtream.SERIES)) return e.name
            val m = sxe.find(e.name)
            if (m != null && m.range.first > 1) {
                val before = e.name.substring(0, m.range.first).trim(' ', '-', '·', '|', ':', '.')
                if (before.length >= 2) return before
            }
            val dash = e.name.indexOf(" - ")
            if (m == null && dash > 1 && Text.norm(e.group).let { "serie" in it || "series" in it }) {
                return e.name.substring(0, dash).trim()
            }
            return e.group
        }

        fun season(e: MediaEntry): Int {
            val m = sxe.find(e.name) ?: return 1
            return (m.groupValues[1].ifEmpty { m.groupValues[3] }).toIntOrNull() ?: 1
        }

        fun episode(e: MediaEntry): Int? {
            sxe.find(e.name)?.let { m ->
                return (m.groupValues[2].ifEmpty { m.groupValues[4] }).toIntOrNull()
            }
            return epOnly.find(e.name)?.groupValues?.get(1)?.toIntOrNull()
        }

        /** Título del episodio sin el nombre de la serie: "T1 E2 · Gato en la bolsa". */
        fun episodeLabel(e: MediaEntry, show: String): String {
            var t = e.name
            if (t.startsWith(show, ignoreCase = true)) t = t.substring(show.length)
            t = t.trim(' ', '-', '·', '|', ':')
            val m = sxe.find(t)
            if (m != null) {
                val rest = (t.substring(0, m.range.first) + t.substring(m.range.last + 1)).trim(' ', '-', '·', '|', ':')
                val s = season(e); val ep = episode(e)
                return "T$s E$ep" + if (rest.isNotEmpty()) " · $rest" else ""
            }
            return t.ifEmpty { e.name }
        }

        fun build(episodes: List<MediaEntry>): List<Show> {
            val groups = LinkedHashMap<String, MutableList<MediaEntry>>()
            val names = HashMap<String, String>()
            for (e in episodes) {
                val n = nameOf(e)
                val k = keyFor(n)
                groups.getOrPut(k) { mutableListOf() } += e
                names.putIfAbsent(k, n)
            }
            return groups.map { (k, eps) ->
                val name = names[k] ?: k
                val first = eps.first()
                val category = if (first.group != name && !first.group.startsWith("TV · ")) first.group else "Series"
                val sorted = eps.withIndex().sortedWith(
                    compareBy<IndexedValue<MediaEntry>>({ season(it.value) }, { episode(it.value) ?: (1000 + it.index) })
                ).map { it.value }
                Show(k, name, category, eps.firstNotNullOfOrNull { it.logo }, sorted)
            }
        }
    }
}
