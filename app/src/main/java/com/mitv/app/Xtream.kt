package com.mitv.app

import android.content.Context
import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.StringReader
import java.util.concurrent.TimeUnit

/**
 * Servicios Xtream Codes (servidor + usuario + contraseña): TV en vivo, películas y series,
 * con categorías, logos, pósters y guía. Se convierte a una lista M3U interna.
 * Las series se cargan con su lista de episodios recién cuando abrís la ficha.
 */
object Xtream {
    private const val PREFIX = "xtream:"
    const val SERIES = "xtream-series:"
    private const val CACHE_HOURS = 6L

    data class Account(val server: String, val user: String, val pass: String) {
        val host get() = server.substringAfter("//").substringBefore('/')
    }

    fun isXtream(url: String) = url.startsWith(PREFIX)

    fun encode(a: Account): String {
        val j = JSONObject().put("s", a.server.trimEnd('/')).put("u", a.user).put("p", a.pass).toString()
        return PREFIX + Base64.encodeToString(j.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE)
    }

    fun decode(url: String): Account? = try {
        val j = JSONObject(String(Base64.decode(url.removePrefix(PREFIX).substringBefore(':'), Base64.NO_WRAP or Base64.URL_SAFE)))
        Account(j.getString("s"), j.getString("u"), j.getString("p"))
    } catch (_: Exception) { null }

    fun describe(url: String) = decode(url)?.let { "Xtream · ${it.host} (${it.user})" } ?: "Xtream"

    private val client by lazy { Sources.http.newBuilder().readTimeout(90, TimeUnit.SECONDS).build() }

    private fun api(a: Account, action: String?, extra: Map<String, String> = emptyMap()): String {
        val b = (a.server.trimEnd('/') + "/player_api.php").toHttpUrl().newBuilder()
            .addQueryParameter("username", a.user).addQueryParameter("password", a.pass)
        if (action != null) b.addQueryParameter("action", action)
        extra.forEach { (k, v) -> b.addQueryParameter(k, v) }
        val req = Request.Builder().url(b.build()).header("User-Agent", "MiTV (Android TV)").build()
        return client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) error("el servidor respondió ${r.code}")
            r.body?.string().orEmpty()
        }
    }

    /** Verifica usuario y contraseña. */
    fun check(a: Account): String {
        val o = JSONObject(api(a, null))
        val ui = o.optJSONObject("user_info") ?: error("respuesta inválida")
        if (ui.optInt("auth", 0) != 1) error("usuario o contraseña incorrectos")
        return ui.optString("status", "Active")
    }

    /** Lee un arreglo JSON de objetos quedándose sólo con algunos campos (sin cargar todo en memoria). */
    private fun objects(json: String, fields: Set<String>): List<Map<String, String>> {
        val out = ArrayList<Map<String, String>>()
        JsonReader(StringReader(json)).use { r ->
            if (r.peek() != JsonToken.BEGIN_ARRAY) return out
            r.beginArray()
            while (r.hasNext()) {
                val m = HashMap<String, String>()
                r.beginObject()
                while (r.hasNext()) {
                    val n = r.nextName()
                    when {
                        n !in fields -> r.skipValue()
                        r.peek() == JsonToken.NULL -> r.nextNull()
                        r.peek() == JsonToken.STRING || r.peek() == JsonToken.NUMBER -> m[n] = r.nextString()
                        r.peek() == JsonToken.BOOLEAN -> m[n] = r.nextBoolean().toString()
                        else -> r.skipValue()
                    }
                }
                r.endObject()
                out += m
            }
            r.endArray()
        }
        return out
    }

    private fun cats(a: Account, action: String) =
        objects(api(a, action), setOf("category_id", "category_name")).associate { it["category_id"].orEmpty() to it["category_name"].orEmpty() }

    private fun clean(s: String?) = (s ?: "").replace("\"", "'").replace("\n", " ").trim()

    /** Arma la lista M3U del servicio (guardada 6 horas). */
    fun buildM3u(ctx: Context, url: String, force: Boolean = false): String {
        val a = decode(url) ?: error("datos de Xtream inválidos")
        val cache = File(ctx.filesDir, "xtream_" + url.hashCode().toUInt() + ".m3u")
        if (!force && cache.exists() && System.currentTimeMillis() - cache.lastModified() < CACHE_HOURS * 3_600_000) return cache.readText()
        check(a)
        val s = a.server.trimEnd('/')
        val u = a.user
        val p = a.pass
        val epg = "$s/xmltv.php?username=$u&password=$p"
        val sb = StringBuilder("#EXTM3U url-tvg=\"$epg\"\n")

        // TV en vivo (HLS primero; la señal .ts queda de respaldo)
        val liveCats = cats(a, "get_live_categories")
        for (m in objects(api(a, "get_live_streams"), setOf("name", "stream_id", "stream_icon", "epg_channel_id", "category_id"))) {
            val id = m["stream_id"] ?: continue
            val head = "#EXTINF:-1 tvg-id=\"${clean(m["epg_channel_id"])}\" tvg-logo=\"${clean(m["stream_icon"])}\" group-title=\"${clean(liveCats[m["category_id"]] ?: "TV")}\",${clean(m["name"])}\n"
            sb.append(head).append("$s/live/$u/$p/$id.m3u8\n")
            sb.append(head).append("$s/live/$u/$p/$id.ts\n")
        }
        // Películas
        val vodCats = cats(a, "get_vod_categories")
        for (m in objects(api(a, "get_vod_streams"), setOf("name", "stream_id", "stream_icon", "category_id", "container_extension"))) {
            val id = m["stream_id"] ?: continue
            val ext = m["container_extension"]?.takeIf { it.isNotBlank() } ?: "mp4"
            sb.append("#EXTINF:-1 tvg-logo=\"${clean(m["stream_icon"])}\" group-title=\"${clean(vodCats[m["category_id"]] ?: "Películas")}\",${clean(m["name"])}\n")
                .append("$s/movie/$u/$p/$id.$ext\n")
        }
        // Series (los episodios se piden al abrir la ficha)
        val serCats = cats(a, "get_series_categories")
        for (m in objects(api(a, "get_series"), setOf("name", "series_id", "cover", "category_id"))) {
            val id = m["series_id"] ?: continue
            sb.append("#EXTINF:-1 tvg-logo=\"${clean(m["cover"])}\" group-title=\"${clean(serCats[m["category_id"]] ?: "Series")}\",${clean(m["name"])}\n")
                .append(SERIES + url.removePrefix(PREFIX) + ":" + id + "\n")
        }
        val text = sb.toString()
        cache.writeText(text)
        return text
    }

    /** Episodios de una serie de Xtream (placeholder "xtream-series:<cuenta>:<id>"). */
    fun episodes(placeholder: MediaEntry): List<MediaEntry> {
        val rest = placeholder.url.removePrefix(SERIES)
        val acc = decode(PREFIX + rest.substringBeforeLast(':')) ?: error("datos de Xtream inválidos")
        val id = rest.substringAfterLast(':')
        val o = JSONObject(api(acc, "get_series_info", mapOf("series_id" to id)))
        val eps = o.optJSONObject("episodes") ?: return emptyList()
        val s = acc.server.trimEnd('/')
        val out = mutableListOf<MediaEntry>()
        for (season in eps.keys().asSequence().sortedBy { it.toIntOrNull() ?: 0 }) {
            val arr = eps.optJSONArray(season) ?: continue
            for (i in 0 until arr.length()) {
                val ep = arr.getJSONObject(i)
                val num = ep.optString("episode_num", (i + 1).toString())
                val ext = ep.optString("container_extension").ifBlank { "mp4" }
                val title = ep.optString("title").substringAfterLast(" - ").ifBlank { "Episodio $num" }
                val img = ep.optJSONObject("info")?.optString("movie_image")?.ifBlank { null }
                out += MediaEntry(
                    name = "${placeholder.name} S${season.padStart(2, '0')}E${num.padStart(2, '0')} - $title",
                    urls = listOf("$s/series/${acc.user}/${acc.pass}/${ep.optString("id")}.$ext"),
                    logo = img ?: placeholder.logo,
                    group = placeholder.group,
                    tvgId = null,
                    kind = Kind.SERIES,
                )
            }
        }
        return out
    }
}
