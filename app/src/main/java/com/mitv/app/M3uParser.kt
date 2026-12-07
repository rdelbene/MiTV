package com.mitv.app

data class ParsedPlaylist(val entries: List<MediaEntry>, val epgUrls: List<String>)

/**
 * Lee listas M3U / M3U8 "extendidas":
 *
 *   #EXTM3U url-tvg="https://…/guia.xml.gz"
 *   #EXTINF:-1 tvg-id="Telefe.ar" tvg-logo="https://…/logo.png" group-title="Noticias",Canal 1
 *   https://servidor/canal1.m3u8
 */
object M3uParser {
    private const val NO_GROUP = "Sin categoría"

    /** Categorías de iptv-org (en inglés) → castellano. "Undefined" = sin categoría asignada. */
    private val GROUPS = mapOf(
        "undefined" to NO_GROUP, "general" to "General", "news" to "Noticias", "sports" to "Deportes",
        "movies" to "Cine", "series" to "Series", "kids" to "Infantiles", "animation" to "Animación",
        "music" to "Música", "entertainment" to "Entretenimiento", "documentary" to "Documentales",
        "education" to "Educación", "culture" to "Cultura", "comedy" to "Comedia", "cooking" to "Cocina",
        "lifestyle" to "Estilo de vida", "travel" to "Viajes", "outdoor" to "Aire libre", "auto" to "Autos",
        "business" to "Negocios", "classic" to "Clásicos", "family" to "Familia", "legislative" to "Legislativos",
        "religious" to "Religión", "science" to "Ciencia", "shop" to "Compras", "weather" to "Clima",
        "relax" to "Relax", "public" to "Públicos", "interactive" to "Interactivos", "xxx" to "Adultos",
    )

    /** "News;Sports" → "Noticias" (la primera); traduce si es una categoría conocida. */
    private fun group(raw: String?): String {
        val g = raw?.substringBefore(';')?.trim().orEmpty()
        if (g.isEmpty()) return NO_GROUP
        return GROUPS[g.lowercase()] ?: g
    }
    private val attrRegex = Regex("""([\w-]+)="([^"]*)"""")
    private val episodeRegex =
        Regex("""(?i)\b[st]\d{1,2}\s*[ex]\d{1,3}\b|\b\d{1,2}x\d{1,3}\b|temporada|cap[ií]tulo|episod""")
    private val videoExt = setOf("mp4", "mkv", "avi", "mov", "webm", "m4v", "wmv", "flv", "mpg", "mpeg")

    /** type: "auto" | "live" | "movies" | "series" (se elige por lista en "Mis listas"). */
    fun parse(text: String, type: String = "auto"): ParsedPlaylist {
        val out = mutableListOf<MediaEntry>()
        val epg = mutableListOf<String>()
        var name: String? = null
        var logo: String? = null
        var tvgId: String? = null
        var duration = -1.0
        var group = NO_GROUP

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXTM3U", ignoreCase = true) -> {
                    attrRegex.findAll(line).forEach {
                        val k = it.groupValues[1].lowercase()
                        if (k == "url-tvg" || k == "x-tvg-url" || k == "tvg-url") {
                            epg += it.groupValues[2].split(',').map { u -> u.trim() }
                                .filter { u -> u.startsWith("http") }
                        }
                    }
                }
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    val attrs = attrRegex.findAll(line)
                        .associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    duration = line.substringAfter(':').takeWhile { it == '-' || it == '.' || it.isDigit() }
                        .toDoubleOrNull() ?: -1.0
                    logo = attrs["tvg-logo"]?.takeIf { it.isNotBlank() }
                    tvgId = attrs["tvg-id"]?.takeIf { it.isNotBlank() }
                    group = group(attrs["group-title"])
                    val afterAttrs = line.lastIndexOf('"').coerceAtLeast(0)
                    val comma = line.indexOf(',', afterAttrs)
                    name = (if (comma >= 0) line.substring(comma + 1).trim() else "")
                        .ifEmpty { attrs["tvg-name"] ?: "Sin nombre" }
                }
                line.startsWith("#EXTGRP:", ignoreCase = true) -> {
                    group = group(line.substringAfter(':'))
                }
                line.isEmpty() || line.startsWith("#") -> Unit
                // Líneas sueltas que no son un link (separadores como "____Star Wars____")
                !line.contains("://") && !line.startsWith("ttps") && !line.contains(":/") -> Unit
                else -> {
                    val line = Players.fixUrl(line)
                    val rawName = name ?: line.substringBefore('?').substringAfterLast('/')
                    out += MediaEntry(
                        name = Text.clean(rawName),
                        urls = listOf(line),
                        logo = logo,
                        group = group,
                        tvgId = tvgId,
                        kind = classify(line, group, rawName, duration, type),
                    )
                    name = null; logo = null; tvgId = null; duration = -1.0; group = NO_GROUP
                }
            }
        }
        return ParsedPlaylist(out, epg.distinct())
    }

    /** Decide si es canal en vivo, película o episodio de serie. */
    private fun classify(url: String, group: String, name: String, duration: Double, type: String): Kind {
        when (type) {
            "live" -> return Kind.LIVE
            "movies" -> return Kind.MOVIE
            "series" -> return Kind.SERIES
        }
        if (Archive.isArchive(url)) return if (Archive.isSeries(url)) Kind.SERIES else Kind.MOVIE
        if (url.startsWith(Xtream.SERIES)) return Kind.SERIES
        val u = url.lowercase().substringBefore('?')
        val g = group.lowercase()
        val looksEpisode = episodeRegex.containsMatchIn(name) || "serie" in g || "temporada" in g
        if ("/series/" in u) return Kind.SERIES
        if ("/movie/" in u) return Kind.MOVIE
        val ext = u.substringAfterLast('/').substringAfterLast('.', "")
        if (ext in videoExt || duration > 0) return if (looksEpisode) Kind.SERIES else Kind.MOVIE
        return Kind.LIVE
    }
}
