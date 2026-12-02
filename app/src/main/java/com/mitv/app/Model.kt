package com.mitv.app

import java.text.Normalizer

enum class Kind { LIVE, MOVIE, SERIES }

/** Un canal, película o episodio. */
data class MediaEntry(
    val name: String,
    /** Primera URL = señal principal; el resto son alternativas (de canales duplicados). */
    val urls: List<String>,
    val logo: String?,
    val group: String,
    val tvgId: String?,
    val kind: Kind,
    /** Si el usuario renombró el canal, conserva la identidad original. */
    val fixedKey: String? = null,
) {
    val url: String get() = urls.first()
    val isLive: Boolean get() = kind == Kind.LIVE

    /** Identidad para favoritos y para detectar duplicados. */
    val key: String = fixedKey ?: when (kind) {
        Kind.LIVE -> "live:" + Text.norm(name)
        Kind.MOVIE -> "movie:" + Text.norm(name)
        Kind.SERIES -> "series:" + Text.norm(group) + "/" + Text.norm(name)
    }

    val title: String get() = if (kind == Kind.SERIES) "$group · $name" else name
}

object Text {
    private val tags = Regex("""\s*[\[(][^\])]*[\])]""")
    private val quality = Regex("""\b(hd|fhd|uhd|sd|4k|hevc|h\.?265|1080p|720p|576p|480p|360p)\b""")
    private val marks = Regex("""\p{Mn}+""")
    private val spaces = Regex("""\s+""")
    private val nonAlnum = Regex("""[^a-z0-9+]""")

    /** "Telefe (1080p) [Not 24/7]" → "Telefe" */
    fun clean(name: String): String =
        name.replace(tags, "").replace(spaces, " ").trim().ifEmpty { name.trim() }

    /** Forma normalizada para comparar: sin acentos, mayúsculas, calidad ni símbolos. */
    fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(marks, "")
            .replace(tags, " ")
            .replace(quality, " ")
            .replace(nonAlnum, "")

    fun time(ms: Long): String {
        val totalSec = ms / 1000
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}
