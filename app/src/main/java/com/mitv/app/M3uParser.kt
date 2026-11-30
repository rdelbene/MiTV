package com.mitv.app

/** Un elemento reproducible: canal de TV, película o episodio. */
data class MediaEntry(
    val name: String,
    val url: String,
    val logo: String?,
    val group: String,
)

/**
 * Lee listas M3U / M3U8 "extendidas":
 *
 *   #EXTM3U
 *   #EXTINF:-1 tvg-logo="https://.../logo.png" group-title="Noticias",Canal 1
 *   https://servidor/canal1.m3u8
 */
object M3uParser {
    private const val NO_GROUP = "Sin categoría"
    private val attrRegex = Regex("""([\w-]+)="([^"]*)"""")

    fun parse(text: String): List<MediaEntry> {
        val out = mutableListOf<MediaEntry>()
        var name: String? = null
        var logo: String? = null
        var group = NO_GROUP

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    val attrs = attrRegex.findAll(line)
                        .associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    logo = attrs["tvg-logo"]?.takeIf { it.isNotBlank() }
                    group = attrs["group-title"]?.takeIf { it.isNotBlank() } ?: NO_GROUP
                    // El título va después de la primera coma que sigue a los atributos
                    val afterAttrs = line.lastIndexOf('"').coerceAtLeast(0)
                    val comma = line.indexOf(',', afterAttrs)
                    name = (if (comma >= 0) line.substring(comma + 1).trim() else "")
                        .ifEmpty { attrs["tvg-name"] ?: "Sin nombre" }
                }
                line.startsWith("#EXTGRP:", ignoreCase = true) -> {
                    group = line.substringAfter(':').trim().ifEmpty { NO_GROUP }
                }
                line.isEmpty() || line.startsWith("#") -> Unit
                else -> {
                    out += MediaEntry(
                        name = name ?: line.substringAfterLast('/'),
                        url = line,
                        logo = logo,
                        group = group,
                    )
                    name = null; logo = null; group = NO_GROUP
                }
            }
        }
        return out
    }
}
