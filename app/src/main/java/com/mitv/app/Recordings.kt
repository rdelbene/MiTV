package com.mitv.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Calidades de grabación (sólo se puede elegir si la señal ofrece varias). */
enum class RecQuality(val label: String, val maxBitrate: Long, val gbPerHour: Double) {
    HIGH("Alta (la mejor disponible)", Long.MAX_VALUE, 2.5),
    MEDIUM("Media (~720p)", 3_200_000, 1.3),
    LOW("Baja (~480p)", 1_400_000, 0.6),
    MIN("Mínima (la más liviana)", 0, 0.3);

    fun estimate(hours: Double) = gbPerHour * hours
}

data class Recording(
    val id: String,
    val title: String,
    val source: String,          // canal o categoría
    val sourceUrl: String,
    val logo: String?,
    val live: Boolean,
    val quality: RecQuality,
    val state: String,           // scheduled | recording | done | stopped | failed
    val start: Long,
    val end: Long,               // fin planificado (0 = hasta completar / detener)
    val file: String,
    val bytes: Long = 0,
    val error: String? = null,
    val created: Long = System.currentTimeMillis(),
    val paused: Boolean = false,
) {
    val isActive get() = state == "recording"
    val isScheduled get() = state == "scheduled"
    val playable get() = File(file).let { it.exists() && it.length() > 0 }

    fun asEntry() = MediaEntry(
        name = title, urls = listOf(android.net.Uri.fromFile(File(file)).toString()), logo = logo,
        group = "Grabaciones", tvgId = null, kind = Kind.MOVIE, fixedKey = "rec:$id",
    )
}

/**
 * Grabaciones: lista, espacio disponible, dónde se guardan, límite total y programación.
 * Los archivos quedan en la carpeta privada de la app (o en un pendrive USB si se elige).
 */
object Recordings {
    private const val PREFS = "mitv_recordings"
    /** Nunca dejar el equipo con menos de esto libre. */
    const val MIN_FREE = 400L * 1024 * 1024

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    fun notifyChanged() = main.post { listeners.forEach { it() } }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------- Lista ----------

    @Synchronized
    fun all(ctx: Context): List<Recording> = try {
        val a = JSONArray(prefs(ctx).getString("list", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            Recording(
                o.getString("id"), o.getString("title"), o.optString("source"), o.getString("url"),
                o.optString("logo").ifBlank { null }, o.optBoolean("live"),
                runCatching { RecQuality.valueOf(o.optString("q")) }.getOrDefault(RecQuality.HIGH),
                o.optString("state", "done"), o.optLong("start"), o.optLong("end"), o.getString("file"),
                o.optLong("bytes"), o.optString("error").ifBlank { null }, o.optLong("created"),
                o.optBoolean("paused"),
            )
        }.sortedByDescending { it.start }.also { cache = it }
    } catch (_: Exception) { emptyList() }

    @Volatile private var cache: List<Recording>? = null

    /** Lista en memoria (rápida, para marcar canales en pantalla). */
    fun cached(ctx: Context): List<Recording> = cache ?: all(ctx)

    /** La grabación en curso de este canal (si hay). */
    fun activeFor(ctx: Context, e: MediaEntry): Recording? {
        if (!e.isLive) return null
        return cached(ctx).firstOrNull { it.isActive && it.live && (it.sourceUrl in e.urls || it.source == e.name) }
    }

    fun isRecording(ctx: Context, e: MediaEntry) = activeFor(ctx, e) != null

    @Synchronized
    private fun save(ctx: Context, list: List<Recording>) {
        val a = JSONArray()
        list.forEach { r ->
            a.put(JSONObject().put("id", r.id).put("title", r.title).put("source", r.source).put("url", r.sourceUrl)
                .put("logo", r.logo ?: "").put("live", r.live).put("q", r.quality.name).put("state", r.state)
                .put("start", r.start).put("end", r.end).put("file", r.file).put("bytes", r.bytes)
                .put("error", r.error ?: "").put("created", r.created).put("paused", r.paused))
        }
        prefs(ctx).edit().putString("list", a.toString()).apply()
        cache = list.sortedByDescending { it.start }
        notifyChanged()
    }

    @Synchronized
    fun put(ctx: Context, r: Recording) = save(ctx, all(ctx).filter { it.id != r.id } + r)

    fun get(ctx: Context, id: String) = all(ctx).firstOrNull { it.id == id }

    @Synchronized
    fun update(ctx: Context, id: String, f: (Recording) -> Recording) {
        val list = all(ctx)
        val r = list.firstOrNull { it.id == id } ?: return
        save(ctx, list.map { if (it.id == id) f(r) else it })
    }

    fun delete(ctx: Context, id: String) {
        val r = get(ctx, id) ?: return
        if (r.isActive) RecordService.stop(ctx, id)
        if (r.isScheduled) cancelAlarm(ctx, r)
        File(r.file).delete()
        save(ctx, all(ctx).filter { it.id != id })
    }

    /** Al abrir la app: grabaciones que quedaron "grabando" por un corte pasan a detenidas. */
    fun fixInterrupted(ctx: Context) {
        all(ctx).filter { it.isActive && !RecordService.isRunning(it.id) }.forEach { r ->
            update(ctx, r.id) { it.copy(state = "stopped", bytes = File(it.file).length()) }
        }
    }

    // ---------- Dónde se guardan y espacio ----------

    /** Carpetas posibles: [0] memoria del equipo; las demás, pendrive o tarjeta. */
    fun volumes(ctx: Context): List<File> =
        ctx.getExternalFilesDirs(Environment.DIRECTORY_MOVIES).filterNotNull()
            .ifEmpty { listOf(File(ctx.filesDir, "recordings")) }

    fun volumeLabel(ctx: Context, f: File): String =
        if (volumes(ctx).indexOf(f) <= 0) "Memoria del equipo" else "Pendrive / tarjeta"

    /** Guardar en la carpeta pública Películas/MiTV (no se borra al desinstalar). */
    fun isPublic(ctx: Context) = prefs(ctx).getBoolean("public", false)
    fun setPublic(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("public", on).apply()

    fun publicDir(): File = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "MiTV")

    /** Android 10 no deja escribir directo en carpetas públicas: se graba en la privada y se copia al terminar. */
    fun publicNeedsCopy() = Build.VERSION.SDK_INT == 29

    fun whereLabel(ctx: Context): String =
        if (isPublic(ctx)) "Carpeta Películas/MiTV (pública)"
        else volumeLabel(ctx, volumes(ctx)[volumeIndex(ctx)]) + " (privada de MiTV)"

    fun privateDir(ctx: Context): File {
        val vols = volumes(ctx)
        val i = prefs(ctx).getInt("volume", 0).coerceIn(0, vols.size - 1)
        return File(vols[i], "MiTV").apply { mkdirs() }
    }

    fun dir(ctx: Context): File =
        if (isPublic(ctx) && !publicNeedsCopy()) publicDir().apply { mkdirs() }.takeIf { it.canWrite() } ?: privateDir(ctx)
        else privateDir(ctx)

    /**
     * Al terminar una grabación o edición: si se eligió la carpeta pública, la deja visible
     * para otras apps (en Android 10 la copia ahí). Devuelve la ruta final.
     */
    fun publish(ctx: Context, path: String): String {
        val f = File(path)
        if (!f.exists() || !isPublic(ctx)) return path
        val mime = if (path.endsWith(".mp4")) "video/mp4" else if (path.endsWith(".mkv")) "video/x-matroska" else "video/mp2t"
        if (publicNeedsCopy()) {
            try {
                if (freeBytes(ctx) < f.length() + MIN_FREE) return path   // no entra la copia: queda en la privada
                val r = ctx.contentResolver
                val v = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                    put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MiTV")
                    put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = r.insert(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v) ?: return path
                r.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out, 1 shl 20) } }
                v.clear(); v.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                r.update(uri, v, null, null)
                val dest = File(publicDir(), f.name)
                f.delete()
                return dest.path
            } catch (_: Exception) { return path }
        }
        // Android 11+ (o 9 con permiso): ya está en la carpeta pública; avisar a la galería
        android.media.MediaScannerConnection.scanFile(ctx.applicationContext, arrayOf(path), arrayOf(mime), null)
        return path
    }

    fun setVolume(ctx: Context, i: Int) = prefs(ctx).edit().putInt("volume", i).apply()
    fun volumeIndex(ctx: Context) = prefs(ctx).getInt("volume", 0).coerceIn(0, volumes(ctx).size - 1)

    fun freeBytes(ctx: Context): Long = try { StatFs(dir(ctx).path).availableBytes } catch (_: Exception) {
        try { StatFs(privateDir(ctx).path).availableBytes } catch (_: Exception) { 0 }
    }

    fun usedBytes(ctx: Context): Long = all(ctx).sumOf { File(it.file).length() }

    /** Límite total para grabaciones (0 = sin límite). */
    fun limitBytes(ctx: Context) = prefs(ctx).getLong("limit", 0)
    fun setLimitBytes(ctx: Context, b: Long) = prefs(ctx).edit().putLong("limit", b).apply()

    fun defaultQuality(ctx: Context) =
        runCatching { RecQuality.valueOf(prefs(ctx).getString("quality", "MEDIUM")!!) }.getOrDefault(RecQuality.MEDIUM)
    fun setDefaultQuality(ctx: Context, q: RecQuality) = prefs(ctx).edit().putString("quality", q.name).apply()

    /** Cuánto se puede grabar todavía (respeta espacio mínimo y límite). */
    fun availableForRecording(ctx: Context): Long {
        val byDisk = freeBytes(ctx) - MIN_FREE
        val limit = limitBytes(ctx)
        val byLimit = if (limit > 0) limit - usedBytes(ctx) else Long.MAX_VALUE
        return minOf(byDisk, byLimit).coerceAtLeast(0)
    }

    fun gb(bytes: Long): String = when {
        bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
        bytes >= 1L shl 20 -> "%d MB".format(bytes / (1L shl 20))
        else -> "%d KB".format((bytes / 1024).coerceAtLeast(0))
    }

    fun newId() = "r" + System.currentTimeMillis().toString(36)

    fun fileFor(ctx: Context, id: String, title: String): String {
        val safe = title.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(40).ifEmpty { "grabacion" }
        return File(dir(ctx), "$safe-$id.ts").path
    }

    // ---------- Programadas (desde la guía) ----------

    private fun pending(ctx: Context, r: Recording) = PendingIntent.getForegroundService(
        ctx.applicationContext, r.id.hashCode(),
        Intent(ctx.applicationContext, RecordService::class.java).setAction(RecordService.ACTION_START).putExtra("id", r.id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun schedule(ctx: Context, r: Recording) {
        put(ctx, r)
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val canExact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        try {
            if (canExact) {
                val show = PendingIntent.getActivity(ctx, 0, Intent(ctx, SplashActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                am.setAlarmClock(AlarmManager.AlarmClockInfo(r.start - 30_000, show), pending(ctx, r))
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.start - 30_000, pending(ctx, r))
            }
        } catch (_: Exception) {
        }
    }

    fun cancelAlarm(ctx: Context, r: Recording) {
        (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pending(ctx, r))
    }

    /** Red de seguridad: si la app está abierta y una programada ya debería haber empezado, la arranca. */
    fun startDue(ctx: Context) {
        val now = System.currentTimeMillis()
        all(ctx).filter { it.isScheduled && it.start <= now + 15_000 && (it.end == 0L || it.end > now) }
            .forEach { RecordService.start(ctx, it.id) }
    }
}
