package com.mitv.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Copia de seguridad: listas (incluidas las importadas), guías, clave de TMDB,
 * favoritos, "seguir viendo", canales recientes, control parental y señales guardadas.
 * Se exporta como un archivo .json y se restaura en cualquier equipo con MiTV.
 */
object Backup {
    /** Todos los archivos de datos de MiTV (incluye los de cada perfil). */
    private fun prefsFiles(ctx: Context): List<String> =
        java.io.File(ctx.applicationInfo.dataDir, "shared_prefs").list().orEmpty()
            .filter { it.startsWith("mitv") && it.endsWith(".xml") }
            .map { it.removeSuffix(".xml") }
            .filter { it != "mitv_watchnext" && it != "mitv_recordings" }
    /** Datos que se recalculan solos y no hace falta copiar. */
    private val SKIP = mapOf("mitv_health" to setOf("status", "last_run"))

    fun export(ctx: Context): String {
        val app = ctx.applicationContext
        val prefs = JSONObject()
        for (name in prefsFiles(app)) {
            val o = JSONObject()
            for ((k, v) in app.getSharedPreferences(name, Context.MODE_PRIVATE).all) {
                if (SKIP[name]?.contains(k) == true) continue
                val t = JSONObject()
                when (v) {
                    is String -> t.put("t", "s").put("v", v)
                    is Boolean -> t.put("t", "b").put("v", v)
                    is Long -> t.put("t", "l").put("v", v)
                    is Int -> t.put("t", "i").put("v", v)
                    is Float -> t.put("t", "f").put("v", v.toDouble())
                    is Set<*> -> t.put("t", "ss").put("v", JSONArray(v.map { it.toString() }))
                    else -> continue
                }
                o.put(k, t)
            }
            prefs.put(name, o)
        }
        val files = JSONObject()
        File(app.filesDir, "playlists").listFiles()?.forEach { files.put(it.name, it.readText()) }
        return JSONObject()
            .put("app", "MiTV")
            .put("version", BuildConfig.VERSION_NAME)
            .put("created", System.currentTimeMillis())
            .put("prefs", prefs)
            .put("playlists", files)
            .toString()
    }

    /** Devuelve un resumen de lo restaurado. */
    fun restore(ctx: Context, json: String): String {
        val app = ctx.applicationContext
        val root = try { JSONObject(json) } catch (_: Exception) { error("El archivo no es una copia de MiTV") }
        if (root.optString("app") != "MiTV") error("El archivo no es una copia de MiTV")
        val prefs = root.getJSONObject("prefs")
        for (name in prefs.keys()) {
            if (!name.startsWith("mitv") || name == "mitv_watchnext") continue
            val o = prefs.getJSONObject(name)
            val ed = app.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            if (name != "mitv_health") ed.clear()
            for (k in o.keys()) {
                val t = o.getJSONObject(k)
                when (t.getString("t")) {
                    "s" -> ed.putString(k, t.getString("v"))
                    "b" -> ed.putBoolean(k, t.getBoolean("v"))
                    "l" -> ed.putLong(k, t.getLong("v"))
                    "i" -> ed.putInt(k, t.getInt("v"))
                    "f" -> ed.putFloat(k, t.getDouble("v").toFloat())
                    "ss" -> {
                        val a = t.getJSONArray("v")
                        ed.putStringSet(k, (0 until a.length()).map { a.getString(it) }.toSet())
                    }
                }
            }
            ed.commit()
        }
        val dir = File(app.filesDir, "playlists").apply { mkdirs() }
        root.optJSONObject("playlists")?.let { f ->
            for (n in f.keys()) if (!n.contains('/') && !n.contains("..")) File(dir, n).writeText(f.getString(n))
        }
        UserData.resetCache()
        Parental.resetCache()
        ChannelPrefs.resetCache()
        Cameras.reset()
        val lists = Sources.getPlaylists(app).size
        val favs = app.getSharedPreferences("mitv_user", Context.MODE_PRIVATE).getStringSet("favorites", emptySet())?.size ?: 0
        return "Copia restaurada: $lists listas y $favs favoritos."
    }

    fun fileName(): String =
        "mitv-copia-" + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) + ".json"
}
