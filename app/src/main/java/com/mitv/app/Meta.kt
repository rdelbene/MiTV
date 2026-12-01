package com.mitv.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Datos de una película o serie: póster, fondo, sinopsis, año y puntaje. */
data class MetaInfo(
    val poster: String?,
    val backdrop: String?,
    val overview: String?,
    val year: String?,
    val rating: Double?,
    val source: String,
) {
    /** "1946 · ★ 7.4" */
    fun line(): String? = listOfNotNull(
        year?.takeIf { it.isNotBlank() },
        rating?.takeIf { it > 0 }?.let { "%.1f / 10".format(it) },
    ).joinToString("  ·  ").ifEmpty { null }
}

/**
 * Busca pósters y sinopsis:
 *  - Películas y series en TMDB (themoviedb.org), con la clave gratuita del usuario, en castellano.
 *  - Series en TVmaze (sin clave) si no hay clave de TMDB o TMDB no la encontró.
 * Todo queda guardado en caché para no volver a buscar.
 */
object Meta {
    private const val PREFS = "mitv_meta"
    private const val KEY_TMDB = "tmdb_key"
    private const val NONE = "none"
    private const val MAX_MOVIES = 800
    private const val MAX_SHOWS = 400

    private val cache = ConcurrentHashMap<String, MetaInfo>()
    @Volatile private var loaded = false
    private val running = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile var status: String = ""; private set

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun notifyChanged() = main.post { listeners.forEach { it() } }

    fun tmdbKey(ctx: Context): String =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TMDB, "") ?: ""

    fun setTmdbKey(ctx: Context, key: String) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_TMDB, key.trim()).apply()
        // Lo que no se encontró sin clave se vuelve a buscar
        cache.entries.removeIf { it.value.source == NONE }
        save(ctx)
    }

    fun get(key: String): MetaInfo? = cache[key]?.takeIf { it.source != NONE }

    // ---------- Caché en disco ----------

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "meta_cache.json")

    @Synchronized
    private fun ensureLoaded(ctx: Context) {
        if (loaded) return
        loaded = true
        try {
            val f = file(ctx)
            if (!f.exists()) return
            val o = JSONObject(f.readText())
            for (k in o.keys()) {
                val m = o.getJSONObject(k)
                cache[k] = MetaInfo(
                    m.optString("p").ifEmpty { null }, m.optString("b").ifEmpty { null },
                    m.optString("o").ifEmpty { null }, m.optString("y").ifEmpty { null },
                    m.optDouble("r").takeIf { !it.isNaN() }, m.optString("s", NONE),
                )
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized
    private fun save(ctx: Context) {
        val o = JSONObject()
        cache.forEach { (k, m) ->
            val j = JSONObject().put("p", m.poster ?: "").put("b", m.backdrop ?: "")
                .put("o", m.overview ?: "").put("y", m.year ?: "").put("s", m.source)
            m.rating?.let { j.put("r", it) }
            o.put(k, j)
        }
        try { file(ctx).writeText(o.toString()) } catch (_: Exception) {}
    }

    // ---------- Búsqueda en segundo plano ----------

    fun enrich(ctx: Context) {
        val app = ctx.applicationContext
        if (!running.compareAndSet(false, true)) return
        thread(isDaemon = true, name = "mitv-meta") {
            try {
                ensureLoaded(app)
                notifyChanged()
                val key = tmdbKey(app)
                val shows = Library.shows.take(MAX_SHOWS).filter { !cache.containsKey(it.key) }
                val movies = if (key.isNotEmpty()) Library.movies.take(MAX_MOVIES).filter { !cache.containsKey(it.key) } else emptyList()
                val total = shows.size + movies.size
                if (total == 0) {
                    status = if (key.isEmpty() && Library.movies.isNotEmpty())
                        "Cargá tu clave de TMDB para ver pósters y sinopsis de las películas." else ""
                    notifyChanged(); return@thread
                }
                var done = 0
                for (s in shows) {
                    cache[s.key] = (if (key.isNotEmpty()) tmdb(key, "tv", s.name, null) else null)
                        ?: tvmaze(s.name) ?: MetaInfo(null, null, null, null, null, NONE)
                    done++
                    if (done % 10 == 0) { status = "Buscando pósters… $done de $total"; save(app); notifyChanged() }
                    Thread.sleep(if (key.isNotEmpty()) 120 else 550)   // TVmaze permite ~20 por cada 10 s
                }
                for (m in movies) {
                    val (title, year) = splitYear(m.name)
                    cache[m.key] = tmdb(key, "movie", title, year)
                        ?: (if (year != null) tmdb(key, "movie", title, null) else null)
                        ?: MetaInfo(null, null, null, year, null, NONE)
                    done++
                    if (done % 10 == 0) { status = "Buscando pósters… $done de $total"; save(app); notifyChanged() }
                    Thread.sleep(120)
                }
                save(app)
                status = "Pósters y sinopsis actualizados."
                notifyChanged()
            } catch (_: Exception) {
            } finally {
                running.set(false)
            }
        }
    }

    /** "Detour · 1945" → ("Detour", "1945") */
    private fun splitYear(name: String): Pair<String, String?> {
        val y = Regex("""(?:·|\(|\s)\s*((?:19|20)\d{2})\)?\s*$""").find(name)
        return if (y != null) name.substring(0, y.range.first).trim(' ', '·', '-') to y.groupValues[1]
        else name to null
    }

    private fun httpGet(url: String, bearer: String? = null): String? {
        val b = Request.Builder().url(url).header("Accept", "application/json")
        if (bearer != null) b.header("Authorization", "Bearer $bearer")
        return try {
            Sources.http.newCall(b.build()).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
        } catch (_: Exception) { null }
    }

    /** type = "movie" | "tv". Acepta la clave v3 (api_key) o el token v4 (Bearer). */
    private fun tmdb(key: String, type: String, title: String, year: String?): MetaInfo? {
        if (key.isEmpty() || title.isBlank()) return null
        val isToken = key.length > 40
        val u = "https://api.themoviedb.org/3/search/$type".toHttpUrl().newBuilder()
            .addQueryParameter("query", title)
            .addQueryParameter("language", "es-AR")
            .addQueryParameter("include_adult", "false")
        if (year != null) u.addQueryParameter(if (type == "movie") "year" else "first_air_date_year", year)
        if (!isToken) u.addQueryParameter("api_key", key)
        val json = httpGet(u.build().toString(), if (isToken) key else null) ?: return null
        val r = JSONObject(json).optJSONArray("results")?.optJSONObject(0) ?: return null
        val img = "https://image.tmdb.org/t/p/"
        val date = r.optString(if (type == "movie") "release_date" else "first_air_date")
        return MetaInfo(
            poster = r.optString("poster_path").takeIf { it.startsWith("/") }?.let { img + "w342" + it },
            backdrop = r.optString("backdrop_path").takeIf { it.startsWith("/") }?.let { img + "w780" + it },
            overview = r.optString("overview").ifBlank { null },
            year = date.take(4).ifBlank { year },
            rating = r.optDouble("vote_average").takeIf { !it.isNaN() && it > 0 },
            source = "tmdb",
        )
    }

    private fun tvmaze(name: String): MetaInfo? {
        val u = "https://api.tvmaze.com/singlesearch/shows".toHttpUrl().newBuilder()
            .addQueryParameter("q", name).build()
        val json = httpGet(u.toString()) ?: return null
        val o = JSONObject(json)
        val image = o.optJSONObject("image")
        return MetaInfo(
            poster = image?.optString("medium")?.ifBlank { null },
            backdrop = image?.optString("original")?.ifBlank { null },
            overview = o.optString("summary").replace(Regex("<[^>]+>"), "").trim().ifBlank { null },
            year = o.optString("premiered").take(4).ifBlank { null },
            rating = o.optJSONObject("rating")?.optDouble("average")?.takeIf { !it.isNaN() },
            source = "tvmaze",
        )
    }
}
