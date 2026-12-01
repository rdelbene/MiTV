package com.mitv.app

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.JsonReader
import android.util.JsonToken
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

fun Context.isTv(): Boolean = packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

/**
 * Busca señales nuevas para los canales caídos en la base pública de iptv-org
 * (https://iptv-org.github.io/api/streams.json). Sólo a pedido y con límites de tiempo:
 * 3 minutos en total, 20 segundos por canal y 8 segundos por señal. Se puede detener.
 * Las señales que funcionan quedan guardadas como respaldo del canal.
 */
object AltFinder {
    private const val STREAMS_URL = "https://iptv-org.github.io/api/streams.json"
    private const val TOTAL_LIMIT = 3 * 60_000L
    private const val PER_CHANNEL = 20_000L
    private const val MAX_PER_CHANNEL = 6
    private const val PREFS = "mitv_alts"
    private const val KEY = "alts"

    private val running = AtomicBoolean(false)
    @Volatile private var cancelled = false
    @Volatile var progress = ""; private set
    @Volatile var result = ""; private set

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun notifyChanged() = main.post { listeners.forEach { it() } }

    val isRunning get() = running.get()
    fun cancel() { cancelled = true }

    private val client by lazy {
        Sources.http.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    // ---------- Señales guardadas (canal → URLs extra) ----------

    fun saved(ctx: Context): Map<String, List<String>> = try {
        val o = JSONObject(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "{}") ?: "{}")
        o.keys().asSequence().associateWith { k ->
            val a = o.getJSONArray(k); (0 until a.length()).map { a.getString(it) }
        }
    } catch (_: Exception) { emptyMap() }

    private fun save(ctx: Context, map: Map<String, List<String>>) {
        val o = JSONObject()
        map.forEach { (k, v) -> o.put(k, JSONArray(v)) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, o.toString()).apply()
    }

    // ---------- Búsqueda ----------

    /** only = un canal puntual (aunque no figure caído); null = todos los caídos. */
    fun start(ctx: Context, only: MediaEntry? = null) {
        val app = ctx.applicationContext
        if (!running.compareAndSet(false, true)) return
        cancelled = false
        result = ""
        thread(isDaemon = true, name = "mitv-altfinder") {
            val deadline = System.currentTimeMillis() + if (only != null) 45_000L else TOTAL_LIMIT
            var fixed = 0
            var dead: List<MediaEntry> = emptyList()
            try {
                dead = if (only != null) listOf(only) else Library.live.filter { Health.isDead(it) }
                    .sortedByDescending { UserData.isFav(app, it.key) }   // favoritos primero
                if (dead.isEmpty()) {
                    result = "No hay canales caídos. Si no revisaste hace poco, usá \"Revisar todos los canales\"."
                    return@thread
                }
                progress = "Descargando la base de señales…"
                notifyChanged()
                val candidates = loadCandidates(app, dead, deadline)
                val saved = saved(app).toMutableMap()

                for ((i, ch) in dead.withIndex()) {
                    if (cancelled || System.currentTimeMillis() > deadline) break
                    progress = "Canal ${i + 1} de ${dead.size}: ${ch.name}"
                    notifyChanged()
                    val chDeadline = minOf(deadline, System.currentTimeMillis() + PER_CHANNEL)
                    val found = mutableListOf<String>()
                    for (url in candidates[ch.key].orEmpty().take(MAX_PER_CHANNEL)) {
                        if (cancelled || System.currentTimeMillis() > chDeadline) break
                        if (Health.probeNow(client, url)) { found += url; if (found.size >= 2) break }
                    }
                    if (found.isNotEmpty()) {
                        fixed++
                        saved[ch.key] = (found + saved[ch.key].orEmpty()).distinct().take(4)
                    }
                }
                save(app, saved)
                Library.applyAlternatives(app)
                val pending = dead.size - fixed
                result = if (only != null) {
                    if (fixed > 0) "✓ Se encontró una señal nueva para ${only.name}. Ya quedó guardada: probá abrir el canal."
                    else if (cancelled) "Búsqueda detenida."
                    else "No se encontró otra señal pública que funcione para ${only.name} en este momento."
                } else buildString {
                    append("✓ Se encontró señal para $fixed de ${dead.size} canales caídos.")
                    if (cancelled) append("\nBúsqueda detenida.")
                    else if (System.currentTimeMillis() > deadline) append("\nSe cortó al llegar a los 3 minutos; podés repetirla para seguir.")
                    if (pending > 0) append("\nLos demás no tienen otra señal pública que funcione ahora.")
                }
            } catch (e: Exception) {
                result = "No se pudo completar la búsqueda: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                progress = ""
                running.set(false)
                notifyChanged()
            }
        }
    }

    /** Lee streams.json (guardado 24 h) y junta URLs candidatas para cada canal caído. */
    private fun loadCandidates(ctx: Context, dead: List<MediaEntry>, deadline: Long): Map<String, List<String>> {
        val byId = HashMap<String, String>()     // "telefe.ar" → clave del canal
        val byName = HashMap<String, String>()   // "telefe" → clave del canal
        dead.forEach { e ->
            e.tvgId?.let { byId[it.substringBefore('@').lowercase()] = e.key }
            byName[Text.norm(e.name)] = e.key
        }
        val known = dead.flatMap { it.urls }.toHashSet()
        val out = HashMap<String, MutableList<String>>()

        val file = File(ctx.cacheDir, "iptv_streams.json")
        if (!file.exists() || System.currentTimeMillis() - file.lastModified() > 24 * 3_600_000L) {
            val dl = Sources.http.newBuilder().callTimeout(60, TimeUnit.SECONDS).build()
            val tmp = File(ctx.cacheDir, "iptv_streams.tmp")
            dl.newCall(Request.Builder().url(STREAMS_URL).build()).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                tmp.outputStream().use { o -> r.body!!.byteStream().copyTo(o) }
            }
            tmp.renameTo(file)
        }
        if (System.currentTimeMillis() > deadline) return out

        JsonReader(file.bufferedReader()).use { jr ->
            jr.beginArray()
            while (jr.hasNext()) {
                var channel: String? = null
                var title: String? = null
                var url: String? = null
                var needsHeaders = false
                jr.beginObject()
                while (jr.hasNext()) {
                    val name = jr.nextName()
                    if (jr.peek() == JsonToken.NULL) { jr.nextNull(); continue }
                    when (name) {
                        "channel" -> channel = jr.nextString()
                        "title" -> title = jr.nextString()
                        "url" -> url = jr.nextString()
                        "referrer", "user_agent" -> { jr.nextString(); needsHeaders = true }
                        else -> jr.skipValue()
                    }
                }
                jr.endObject()
                val u = url ?: continue
                if (needsHeaders || u in known || !u.startsWith("http")) continue
                val key = channel?.lowercase()?.let { byId[it] }
                    ?: title?.let { byName[Text.norm(it)] }
                    ?: continue
                out.getOrPut(key) { mutableListOf() } += u
            }
            jr.endArray()
        }
        return out
    }
}
