package com.mitv.app

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Una lista M3U guardada en la app. */
data class Playlist(
    val id: String,
    val name: String,
    /** http(s)://…  ·  asset:demo.m3u (incluida)  ·  file:<id> (importada a la app) */
    val url: String,
    val enabled: Boolean = true,
    /** "auto" | "live" | "movies" | "series" */
    val type: String = "auto",
) {
    val isLocal get() = url.startsWith("file:")
    val displayUrl get() = when {
        isLocal -> "Archivo importado"
        url.startsWith("asset:") -> "Incluida en la app"
        url == Archive.URL -> "Internet Archive · dominio público"
        Xtream.isXtream(url) -> Xtream.describe(url)
        else -> url
    }
}

/** Administra las listas guardadas y las descarga. */
object Sources {
    const val DEMO_URL = "asset:demo.m3u"
    private const val PREFS = "mitv"
    private const val KEY_PLAYLISTS = "playlists"
    private const val KEY_OLD_SOURCES = "sources"   // formato de la versión 1
    private const val KEY_EPG = "epg_urls"

    /** Guía gratuita de canales argentinos (epgshare01), cargada por defecto. */
    const val DEFAULT_EPG = "https://epgshare01.online/epgshare01/epg_ripper_AR1.xml.gz"

    val TYPES = listOf(
        "auto" to "Automático (detectar)",
        "live" to "Canales de TV",
        "movies" to "Películas",
        "series" to "Series",
    )

    /** Listas sugeridas (legales y gratuitas). */
    val PRESETS = listOf(
        "Películas y series clásicas (Internet Archive)" to Archive.URL,
        "Demo (videos de prueba)" to DEMO_URL,
        "Canales de Argentina (iptv-org)" to "https://iptv-org.github.io/iptv/countries/ar.m3u",
        "Canales en español (iptv-org)" to "https://iptv-org.github.io/iptv/languages/spa.m3u",
        "Canales del mundo por categoría (iptv-org)" to "https://iptv-org.github.io/iptv/index.category.m3u",
    )

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val lock = Any()

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun localFile(ctx: Context, id: String) =
        File(File(ctx.filesDir, "playlists").apply { mkdirs() }, "$id.m3u")

    private fun newId() = UUID.randomUUID().toString().replace("-", "").take(12)

    fun nameFromUrl(url: String): String =
        url.substringBefore('?').trimEnd('/').substringAfterLast('/')
            .substringBeforeLast('.').ifBlank { "Lista" }

    // ---------- Guardado ----------

    fun getPlaylists(ctx: Context): List<Playlist> = synchronized(lock) {
        val p = prefs(ctx)
        val json = p.getString(KEY_PLAYLISTS, null)
        if (json == null) {
            // Primera vez (o migración desde la versión 1)
            val old = p.getString(KEY_OLD_SOURCES, null) ?: "demo"
            val list = old.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { u ->
                if (u.equals("demo", ignoreCase = true)) Playlist(newId(), "Demo (videos de prueba)", DEMO_URL)
                else Playlist(newId(), nameFromUrl(u), u)
            }
            write(ctx, list)
            return list
        }
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Playlist(
                    id = o.getString("id"),
                    name = o.optString("name", "Lista"),
                    url = o.getString("url"),
                    enabled = o.optBoolean("enabled", true),
                    type = o.optString("type", "auto"),
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun write(ctx: Context, list: List<Playlist>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject().put("id", it.id).put("name", it.name)
                    .put("url", it.url).put("enabled", it.enabled).put("type", it.type)
            )
        }
        prefs(ctx).edit().putString(KEY_PLAYLISTS, arr.toString()).apply()
    }

    private fun modify(ctx: Context, block: (MutableList<Playlist>) -> Unit) = synchronized(lock) {
        val list = getPlaylists(ctx).toMutableList()
        block(list)
        write(ctx, list)
    }

    fun addUrl(ctx: Context, name: String, url: String): Playlist {
        val pl = Playlist(newId(), name.ifBlank { nameFromUrl(url) }, url.trim())
        modify(ctx) { it += pl }
        return pl
    }

    /** Guarda el contenido de un .m3u dentro de la app (importado desde archivo o desde el celular). */
    fun addContent(ctx: Context, name: String, content: String): Playlist {
        val id = newId()
        localFile(ctx, id).writeText(content)
        val pl = Playlist(id, name.ifBlank { "Lista importada" }, "file:$id")
        modify(ctx) { it += pl }
        return pl
    }

    fun update(ctx: Context, id: String, name: String, url: String?) = modify(ctx) { list ->
        val i = list.indexOfFirst { it.id == id }
        if (i >= 0) list[i] = list[i].copy(name = name, url = url ?: list[i].url)
    }

    fun toggle(ctx: Context, id: String) = modify(ctx) { list ->
        val i = list.indexOfFirst { it.id == id }
        if (i >= 0) list[i] = list[i].copy(enabled = !list[i].enabled)
    }

    fun setType(ctx: Context, id: String, type: String) = modify(ctx) { list ->
        val i = list.indexOfFirst { it.id == id }
        if (i >= 0) list[i] = list[i].copy(type = type)
    }

    fun moveUp(ctx: Context, id: String) = modify(ctx) { list ->
        val i = list.indexOfFirst { it.id == id }
        if (i > 0) list.add(i - 1, list.removeAt(i))
    }

    fun delete(ctx: Context, id: String) = modify(ctx) { list ->
        list.firstOrNull { it.id == id }?.let { if (it.isLocal) localFile(ctx, id).delete() }
        list.removeAll { it.id == id }
    }

    /** Cambia cuando cambia qué listas hay que mostrar (para saber si recargar). */
    fun signature(ctx: Context): String =
        getPlaylists(ctx).filter { it.enabled }.joinToString("|") { it.id + it.url + it.type } +
            "#" + getEpgUrls(ctx).joinToString(",")

    // ---------- Guías de programación (EPG / XMLTV) extra ----------

    fun getEpgUrls(ctx: Context): List<String> =
        (prefs(ctx).getString(KEY_EPG, DEFAULT_EPG) ?: "").lines().map { it.trim() }
            .filter { it.startsWith("http") }

    fun saveEpgUrls(ctx: Context, text: String) {
        prefs(ctx).edit().putString(KEY_EPG, text.trim()).apply()
    }

    // ---------- Carga ----------

    fun read(ctx: Context, pl: Playlist, force: Boolean = false): String = when {
        pl.url.startsWith("asset:") ->
            ctx.assets.open(pl.url.removePrefix("asset:")).bufferedReader().use { it.readText() }
        pl.isLocal -> localFile(ctx, pl.url.removePrefix("file:")).readText()
        pl.url == Archive.URL -> Archive.buildM3u(ctx, force)
        Xtream.isXtream(pl.url) -> Xtream.buildM3u(ctx, pl.url, force)
        else -> {
            val req = Request.Builder().url(pl.url)
                .header("User-Agent", "MiTV/${BuildConfig.VERSION_NAME} (Android TV)")
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
        }
    }
}
