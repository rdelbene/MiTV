package com.mitv.app

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Guarda las listas configuradas y las descarga. */
object Sources {
    const val DEMO = "demo"
    private const val PREFS = "mitv"
    private const val KEY_SOURCES = "sources"
    private const val KEY_POS = "pos_"

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Una lista por línea. La palabra "demo" carga los videos de prueba incluidos en la app. */
    fun getList(ctx: Context): List<String> =
        (prefs(ctx).getString(KEY_SOURCES, DEMO) ?: DEMO)
            .lines().map { it.trim() }.filter { it.isNotEmpty() }

    fun saveList(ctx: Context, text: String) {
        prefs(ctx).edit().putString(KEY_SOURCES, text.trim()).apply()
    }

    data class LoadResult(val entries: List<MediaEntry>, val errors: List<String>)

    /** Se llama desde un hilo de fondo. */
    fun loadAll(ctx: Context): LoadResult {
        val entries = mutableListOf<MediaEntry>()
        val errors = mutableListOf<String>()
        for (src in getList(ctx)) {
            try {
                val text = if (src.equals(DEMO, ignoreCase = true)) {
                    ctx.assets.open("demo.m3u").bufferedReader().use { it.readText() }
                } else {
                    val req = Request.Builder().url(src)
                        .header("User-Agent", "MiTV/1.0 (Android TV)")
                        .build()
                    http.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        resp.body?.string().orEmpty()
                    }
                }
                entries += M3uParser.parse(text)
            } catch (e: Exception) {
                errors += "$src → ${e.message ?: e.javaClass.simpleName}"
            }
        }
        return LoadResult(entries, errors)
    }

    // --- "Continuar viendo": posición guardada para películas y episodios ---
    fun savePosition(ctx: Context, url: String, ms: Long) {
        prefs(ctx).edit().putLong(KEY_POS + url.hashCode(), ms).apply()
    }

    fun getPosition(ctx: Context, url: String): Long =
        prefs(ctx).getLong(KEY_POS + url.hashCode(), 0L)

    fun clearPosition(ctx: Context, url: String) {
        prefs(ctx).edit().remove(KEY_POS + url.hashCode()).apply()
    }
}
