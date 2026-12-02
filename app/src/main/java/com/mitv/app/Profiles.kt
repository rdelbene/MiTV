package com.mitv.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Perfiles: cada uno tiene sus favoritos, "seguir viendo", canales recientes,
 * personalización de canales y control parental. El perfil principal usa los datos de siempre.
 */
object Profiles {
    private const val PREFS = "mitv_profiles"

    data class Profile(val id: String, val name: String, val color: Int)

    val COLORS = listOf(0xFF4C8DFF.toInt(), 0xFFFF8A3D.toInt(), 0xFF2FCB7A.toInt(), 0xFF9B6BFF.toInt(), 0xFFFF4D6A.toInt(), 0xFF22C3C9.toInt())

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(ctx: Context): List<Profile> {
        val raw = prefs(ctx).getString("list", null)
        val list = try {
            raw?.let { JSONArray(it) }?.let { a ->
                (0 until a.length()).map { i ->
                    val o = a.getJSONObject(i)
                    Profile(o.getString("id"), o.getString("name"), o.optInt("color", COLORS[0]))
                }
            }
        } catch (_: Exception) { null }
        return if (list.isNullOrEmpty()) listOf(Profile("", "Principal", COLORS[0])) else list
    }

    private fun save(ctx: Context, list: List<Profile>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("color", it.color)) }
        prefs(ctx).edit().putString("list", a.toString()).apply()
    }

    fun activeId(ctx: Context): String = prefs(ctx).getString("active", "") ?: ""
    fun active(ctx: Context): Profile = all(ctx).firstOrNull { it.id == activeId(ctx) } ?: all(ctx).first()

    fun setActive(ctx: Context, id: String) {
        prefs(ctx).edit().putString("active", id).apply()
        UserData.resetCache(); Parental.resetCache(); ChannelPrefs.resetCache()
    }

    fun add(ctx: Context, name: String): Profile {
        val list = all(ctx).toMutableList()
        val p = Profile("p" + System.currentTimeMillis().toString(36), name.ifBlank { "Perfil ${list.size + 1}" }, COLORS[list.size % COLORS.size])
        list += p
        save(ctx, list)
        return p
    }

    fun rename(ctx: Context, id: String, name: String) =
        save(ctx, all(ctx).map { if (it.id == id) it.copy(name = name) else it })

    fun delete(ctx: Context, id: String) {
        if (id.isEmpty()) return   // el principal no se borra
        save(ctx, all(ctx).filter { it.id != id })
        for (base in listOf("mitv_user", "mitv_parental", "mitv_channels")) {
            ctx.applicationContext.deleteSharedPreferences(base + "_" + id)
        }
        if (activeId(ctx) == id) setActive(ctx, "")
    }

    /** Nombre del archivo de datos de este perfil ("mitv_user", "mitv_user_p123"…). */
    fun prefsName(ctx: Context, base: String): String {
        val id = activeId(ctx)
        return if (id.isEmpty()) base else base + "_" + id
    }
}
