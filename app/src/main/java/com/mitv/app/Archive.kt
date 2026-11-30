package com.mitv.app

import android.content.Context
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Películas y series clásicas de dominio público de Internet Archive (archive.org).
 * El catálogo se arma consultando la API de archive.org desde el equipo, y cada
 * título se resuelve al archivo MP4 recién cuando lo vas a ver.
 */
object Archive {
    const val URL = "archive:clasicos"
    private const val MOVIE = "archive-movie:"
    private const val TV = "archive-tv:"
    private const val CACHE_HOURS = 24L

    private data class Collection(val id: String, val label: String, val rows: Int, val tv: Boolean = false)

    private val COLLECTIONS = listOf(
        Collection("feature_films", "Clásicos más vistos", 150),
        Collection("Film_Noir", "Cine negro", 120),
        Collection("SciFi_Horror", "Ciencia ficción y terror", 120),
        Collection("Comedy_Films", "Comedias clásicas", 120),
        Collection("silent_films", "Cine mudo", 80),
        Collection("classic_cartoons", "Dibujos animados clásicos", 100),
        Collection("classic_tv", "Series clásicas", 250, tv = true),
    )

    /** Filtro para dejar afuera contenido para adultos. */
    private const val EXCLUDE =
        " AND NOT subject:(erotic OR erotica OR sex OR sexy OR adult OR adults OR xxx OR nude OR nudity OR porn OR softcore)" +
            " AND NOT title:(erotic OR sexy OR xxx OR porn)"

    private val resolved = ConcurrentHashMap<String, String>()

    fun isArchive(url: String) = url.startsWith(MOVIE) || url.startsWith(TV)
    fun isSeries(url: String) = url.startsWith(TV)

    /** Arma una lista M3U con el catálogo (guardada 24 h para no consultar de más). */
    fun buildM3u(ctx: Context): String {
        val cache = File(ctx.filesDir, "archive_catalog.m3u")
        if (cache.exists() && System.currentTimeMillis() - cache.lastModified() < CACHE_HOURS * 3_600_000) {
            return cache.readText()
        }
        val sb = StringBuilder("#EXTM3U\n")
        var ok = 0
        var lastError: Exception? = null
        for (c in COLLECTIONS) {
            try {
                for (doc in search(c)) {
                    val id = doc.first
                    val rawTitle = doc.second.replace("\"", "'").replace("\n", " ").trim()
                    val year = doc.third
                    val logo = "https://archive.org/services/img/$id"
                    if (c.tv) {
                        // "Dragnet - The Big Lie" → serie "Dragnet", episodio "The Big Lie"
                        val show = rawTitle.substringBefore(" - ", "").trim()
                        val group = if (show.isNotEmpty() && show.length < 40) "TV · $show" else c.label
                        val ep = if (show.isNotEmpty()) rawTitle.substringAfter(" - ").trim() else rawTitle
                        sb.append("#EXTINF:-1 tvg-logo=\"$logo\" group-title=\"$group\",$ep\n$TV$id\n")
                    } else {
                        val name = Text.clean(rawTitle) + (if (year.isNotEmpty()) " · $year" else "")
                        sb.append("#EXTINF:-1 tvg-logo=\"$logo\" group-title=\"${c.label}\",$name\n$MOVIE$id\n")
                    }
                }
                ok++
            } catch (e: Exception) {
                lastError = e
            }
        }
        if (ok == 0 || sb.length < 20) {
            // Sin conexión: uso la copia vieja si hay
            if (cache.exists()) return cache.readText()
            throw lastError ?: IllegalStateException("archive.org no devolvió resultados")
        }
        val text = sb.toString()
        cache.writeText(text)
        return text
    }

    /** Devuelve (identificador, título, año) de los más vistos de la colección. */
    private fun search(c: Collection): List<Triple<String, String, String>> {
        val url = "https://archive.org/advancedsearch.php".toHttpUrl().newBuilder()
            .addQueryParameter("q", "collection:(${c.id}) AND mediatype:(movies)$EXCLUDE")
            .addQueryParameter("fl[]", "identifier")
            .addQueryParameter("fl[]", "title")
            .addQueryParameter("fl[]", "year")
            .addQueryParameter("sort[]", "downloads desc")
            .addQueryParameter("rows", c.rows.toString())
            .addQueryParameter("page", "1")
            .addQueryParameter("output", "json")
            .build()
        val json = try { get(url.toString()) } catch (e: Exception) {
            Thread.sleep(1500); get(url.toString())   // un reintento
        }
        val docs = JSONObject(json).getJSONObject("response").getJSONArray("docs")
        return (0 until docs.length()).mapNotNull { i ->
            val d = docs.getJSONObject(i)
            val id = d.optString("identifier").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Triple(id, firstString(d.opt("title")) ?: id, firstString(d.opt("year")).orEmpty().take(4))
        }
    }

    /** Convierte "archive-movie:ID" en la URL del MP4 (se llama en segundo plano). */
    fun resolve(url: String): String {
        val id = url.substringAfter(':')
        resolved[id]?.let { return it }
        val files = JSONObject(get("https://archive.org/metadata/$id")).optJSONArray("files")
            ?: error("Título no disponible")
        data class F(val name: String, val size: Long)
        val list = (0 until files.length()).map { files.getJSONObject(it) }
            .map { F(it.optString("name"), it.optString("size").toLongOrNull() ?: 0L) }
        fun pick(ext: String) = list.filter { it.name.lowercase().endsWith(ext) && it.size < 4_000_000_000L }
            .maxByOrNull { it.size }
        val file = pick(".mp4") ?: pick(".m4v") ?: pick(".mkv") ?: pick(".webm")
            ?: error("Este título no tiene un formato compatible")
        val path = file.name.split('/').joinToString("/") {
            URLEncoder.encode(it, "UTF-8").replace("+", "%20")
        }
        return "https://archive.org/download/$id/$path".also { resolved[id] = it }
    }

    private fun get(url: String): String {
        val req = Request.Builder().url(url).header("User-Agent", "MiTV (Android TV)").build()
        return Sources.http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("archive.org respondió ${resp.code}")
            resp.body?.string().orEmpty()
        }
    }

    private fun firstString(v: Any?): String? = when (v) {
        null, JSONObject.NULL -> null
        is JSONArray -> if (v.length() > 0) v.optString(0) else null
        else -> v.toString()
    }
}
