package com.mitv.app

import android.content.Context
import org.json.JSONObject

/** Favoritos y "continuar viendo". */
object UserData {
    private const val PREFS = "mitv_user"
    private const val KEY_FAVS = "favorites"
    private const val KEY_PROGRESS = "progress"
    private const val MAX_PROGRESS = 60
    private const val KEY_RECENT = "recent_channels"
    private const val MAX_RECENT = 15

    data class Progress(
        val pos: Long,
        val duration: Long,
        val updated: Long,
        val entry: MediaEntry,
    ) {
        val percent: Int get() =
            if (duration <= 0) 0 else ((pos * 100) / duration).toInt().coerceIn(0, 100)
    }

    private var favs: MutableSet<String>? = null
    private var progress: LinkedHashMap<String, Progress>? = null

    /** Después de restaurar una copia: volver a leer todo. */
    @Synchronized
    fun resetCache() { favs = null; progress = null }

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(Profiles.prefsName(ctx, PREFS), Context.MODE_PRIVATE)

    // ---------- Favoritos ----------

    @Synchronized
    private fun favSet(ctx: Context): MutableSet<String> =
        favs ?: HashSet(prefs(ctx).getStringSet(KEY_FAVS, emptySet()) ?: emptySet()).also { favs = it }

    @Synchronized
    fun isFav(ctx: Context, key: String) = key in favSet(ctx)

    /** Devuelve true si quedó como favorito. */
    @Synchronized
    fun toggleFav(ctx: Context, key: String): Boolean {
        val set = favSet(ctx)
        val now = if (key in set) { set.remove(key); false } else { set.add(key); true }
        prefs(ctx).edit().putStringSet(KEY_FAVS, HashSet(set)).apply()
        return now
    }

    fun favorites(ctx: Context, entries: List<MediaEntry>): List<MediaEntry> =
        ChannelPrefs.sortFavorites(ctx, entries.filter { isFav(ctx, it.key) })

    // ---------- Historial (para "Para vos") ----------

    /** Guarda qué categorías mirás (películas y series). */
    @Synchronized
    fun addHistory(ctx: Context, e: MediaEntry) {
        if (e.isLive) return
        val p = prefs(ctx)
        val list = (p.getString("history", "") ?: "").lines().filter { it.isNotBlank() }.toMutableList()
        val cat = (if (e.kind == Kind.SERIES) Library.showOf(e)?.category else null) ?: e.group
        list.add(0, e.kind.name + "|" + cat + "|" + (Library.showOf(e)?.key ?: e.key))
        p.edit().putString("history", list.take(120).joinToString("\n")).apply()
    }

    /** (tipo, categoría, clave) de lo último que miraste. */
    fun history(ctx: Context): List<Triple<String, String, String>> =
        (prefs(ctx).getString("history", "") ?: "").lines().mapNotNull { l ->
            l.split("|").takeIf { it.size == 3 }?.let { Triple(it[0], it[1], it[2]) }
        }

    // ---------- Canales recientes ----------

    @Synchronized
    fun addRecentChannel(ctx: Context, e: MediaEntry) {
        if (!e.isLive) return
        val list = recentKeys(ctx).toMutableList()
        list.remove(e.key)
        list.add(0, e.key)
        prefs(ctx).edit().putString(KEY_RECENT, list.take(MAX_RECENT).joinToString("\n")).apply()
    }

    @Synchronized
    fun recentKeys(ctx: Context): List<String> =
        (prefs(ctx).getString(KEY_RECENT, "") ?: "").lines().filter { it.isNotBlank() }

    fun recentChannels(ctx: Context): List<MediaEntry> {
        val byKey = Library.visibleLive(ctx).associateBy { it.key }
        return recentKeys(ctx).mapNotNull { byKey[it] }
    }

    fun lastChannel(ctx: Context): MediaEntry? = recentChannels(ctx).firstOrNull()

    // ---------- Continuar viendo ----------

    @Synchronized
    private fun progressMap(ctx: Context): LinkedHashMap<String, Progress> {
        progress?.let { return it }
        val map = LinkedHashMap<String, Progress>()
        try {
            val o = JSONObject(prefs(ctx).getString(KEY_PROGRESS, "{}") ?: "{}")
            for (url in o.keys()) {
                val p = o.getJSONObject(url)
                val entry = MediaEntry(
                    name = p.optString("name"),
                    urls = listOf(url),
                    logo = p.optString("logo").takeIf { it.isNotBlank() },
                    group = p.optString("group"),
                    tvgId = null,
                    kind = runCatching { Kind.valueOf(p.optString("kind")) }.getOrDefault(Kind.MOVIE),
                )
                map[url] = Progress(p.optLong("pos"), p.optLong("dur"), p.optLong("t"), entry)
            }
        } catch (_: Exception) {
        }
        progress = map
        return map
    }

    private fun persist(ctx: Context, map: Map<String, Progress>) {
        val o = JSONObject()
        map.forEach { (url, p) ->
            o.put(
                url, JSONObject()
                    .put("pos", p.pos).put("dur", p.duration).put("t", p.updated)
                    .put("name", p.entry.name).put("logo", p.entry.logo ?: "")
                    .put("group", p.entry.group).put("kind", p.entry.kind.name)
            )
        }
        prefs(ctx).edit().putString(KEY_PROGRESS, o.toString()).apply()
    }

    @Synchronized
    fun getProgress(ctx: Context, url: String): Progress? = progressMap(ctx)[url]

    /** Guarda dónde quedaste. Si viste casi todo, se considera terminada y se borra. */
    @Synchronized
    fun saveProgress(ctx: Context, e: MediaEntry, pos: Long, duration: Long) {
        if (e.isLive) return
        val map = progressMap(ctx)
        if (pos < 15_000 || (duration > 0 && pos > duration - 60_000)) {
            if (map.remove(e.url) != null) persist(ctx, map)
            WatchNext.remove(ctx, e.url)
            return
        }
        map.remove(e.url)
        map[e.url] = Progress(pos, duration, System.currentTimeMillis(), e.copy(urls = listOf(e.url)))
        while (map.size > MAX_PROGRESS) map.remove(map.keys.first())
        persist(ctx, map)
        WatchNext.update(ctx, e, pos, duration)
    }

    @Synchronized
    fun clearProgress(ctx: Context, url: String) {
        val map = progressMap(ctx)
        if (map.remove(url) != null) persist(ctx, map)
        WatchNext.remove(ctx, url)
    }

    /** Lo último que viste primero. Usa los datos actuales de la lista si sigue existiendo. */
    @Synchronized
    fun continueWatching(ctx: Context): List<MediaEntry> {
        val byUrl = Library.vod.associateBy { it.url }
        return progressMap(ctx).values.sortedByDescending { it.updated }
            .map { byUrl[it.entry.url] ?: it.entry }
    }
}
