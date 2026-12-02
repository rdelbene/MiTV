package com.mitv.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Por perfil: canales ocultos, nombres y números propios, y orden de favoritos. */
object ChannelPrefs {
    private const val PREFS = "mitv_channels"

    private class State(
        val hidden: MutableSet<String>,
        val names: MutableMap<String, String>,
        val numbers: MutableMap<String, Int>,
        val favOrder: MutableList<String>,
    )

    @Volatile private var state: State? = null

    fun resetCache() { state = null }

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(Profiles.prefsName(ctx, PREFS), Context.MODE_PRIVATE)

    @Synchronized
    private fun st(ctx: Context): State {
        state?.let { return it }
        val p = prefs(ctx)
        fun obj(k: String) = try { JSONObject(p.getString(k, "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
        val names = obj("names").let { o -> o.keys().asSequence().associateWith { o.getString(it) }.toMutableMap() }
        val numbers = obj("numbers").let { o -> o.keys().asSequence().associateWith { o.getInt(it) }.toMutableMap() }
        val order = try { JSONArray(p.getString("fav_order", "[]")).let { a -> (0 until a.length()).map { a.getString(it) } } } catch (_: Exception) { emptyList() }
        return State(HashSet(p.getStringSet("hidden", emptySet()) ?: emptySet()), names, numbers, order.toMutableList()).also { state = it }
    }

    @Synchronized
    private fun save(ctx: Context) {
        val s = st(ctx)
        prefs(ctx).edit()
            .putStringSet("hidden", HashSet(s.hidden))
            .putString("names", JSONObject(s.names as Map<*, *>).toString())
            .putString("numbers", JSONObject(s.numbers as Map<*, *>).toString())
            .putString("fav_order", JSONArray(s.favOrder).toString())
            .apply()
    }

    // ----- Consultas -----
    fun isHidden(ctx: Context, key: String) = key in st(ctx).hidden
    fun hiddenCount(ctx: Context) = st(ctx).hidden.size
    fun hiddenKeys(ctx: Context): Set<String> = st(ctx).hidden.toSet()
    fun number(ctx: Context, key: String): Int? = st(ctx).numbers[key]
    fun customName(ctx: Context, key: String): String? = st(ctx).names[key]

    /** Aplica nombres propios, quita los ocultos y pone primero los que tienen número. */
    fun apply(ctx: Context, list: List<MediaEntry>): List<MediaEntry> {
        val s = st(ctx)
        if (s.hidden.isEmpty() && s.names.isEmpty() && s.numbers.isEmpty()) return list
        val out = list.asSequence()
            .filter { it.key !in s.hidden }
            .map { e -> s.names[e.key]?.let { e.copy(name = it, fixedKey = e.key) } ?: e }
            .toList()
        if (s.numbers.isEmpty()) return out
        val (numbered, rest) = out.partition { s.numbers.containsKey(it.key) }
        return numbered.sortedBy { s.numbers[it.key] } + rest
    }

    /** Ordena favoritos según el orden elegido. */
    fun sortFavorites(ctx: Context, favs: List<MediaEntry>): List<MediaEntry> {
        val order = st(ctx).favOrder
        if (order.isEmpty()) return favs
        return favs.withIndex().sortedBy { (i, e) -> order.indexOf(e.key).let { if (it < 0) 10_000 + i else it } }.map { it.value }
    }

    // ----- Cambios -----
    fun setHidden(ctx: Context, key: String, hidden: Boolean) { if (hidden) st(ctx).hidden += key else st(ctx).hidden -= key; save(ctx) }
    fun unhideAll(ctx: Context) { st(ctx).hidden.clear(); save(ctx) }

    fun rename(ctx: Context, key: String, name: String?) {
        if (name.isNullOrBlank()) st(ctx).names.remove(key) else st(ctx).names[key] = name.trim()
        save(ctx)
    }

    fun setNumber(ctx: Context, key: String, n: Int?) {
        val s = st(ctx)
        if (n == null) s.numbers.remove(key) else {
            s.numbers.entries.removeIf { it.value == n && it.key != key }   // un número, un canal
            s.numbers[key] = n
        }
        save(ctx)
    }

    fun clearCustom(ctx: Context) { st(ctx).names.clear(); st(ctx).numbers.clear(); save(ctx) }

    /** Mueve un favorito dentro de la lista (delta -1 = subir, +1 = bajar). */
    fun moveFavorite(ctx: Context, favsInOrder: List<MediaEntry>, key: String, delta: Int) {
        val keys = favsInOrder.map { it.key }.toMutableList()
        val i = keys.indexOf(key)
        val j = i + delta
        if (i < 0 || j !in keys.indices) return
        keys.add(j, keys.removeAt(i))
        st(ctx).favOrder.apply { clear(); addAll(keys) }
        save(ctx)
    }
}
