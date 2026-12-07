package com.mitv.app

import android.Manifest
import android.app.AlarmManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Locale

/** Ventanas para grabar: canal en vivo, programar desde la guía y descargar películas/episodios. */
object RecordUi {

    private fun hhmm(t: Long) = SimpleDateFormat("HH:mm", Locale.getDefault()).format(t)
    private fun toast(a: AppCompatActivity, m: String) = Toast.makeText(a, m, Toast.LENGTH_LONG).show()

    /** Grabar un canal ahora: elegir hasta cuándo y la calidad. */
    /** Pausar / continuar / detener la grabación en curso. */
    fun controlOptions(act: AppCompatActivity, r: Recording, onDone: () -> Unit = {}): List<Pair<String, () -> Unit>> = listOf(
        (if (r.paused) "Continuar la grabación" else "Pausar la grabación") to {
            RecordService.pause(act, r.id, !r.paused)
            android.widget.Toast.makeText(act, if (r.paused) "Grabación continuada" else "Grabación en pausa (no se guarda nada hasta que la continúes)", android.widget.Toast.LENGTH_SHORT).show()
            onDone()
        },
        "Detener la grabación" to {
            RecordService.stop(act, r.id)
            android.widget.Toast.makeText(act, "Grabación detenida. Está en Grabaciones.", android.widget.Toast.LENGTH_SHORT).show()
            onDone()
        },
    )

    /** Botón de grabar del canal: si ya se está grabando, ofrece pausar/continuar/detener. */
    fun recordButton(act: AppCompatActivity, e: MediaEntry, onDone: () -> Unit = {}) {
        val r = Recordings.activeFor(act, e) ?: return recordLive(act, e)
        val opts = controlOptions(act, r, onDone)
        val elapsed = Text.time(System.currentTimeMillis() - r.start)
        AlertDialog.Builder(act)
            .setCustomTitle(menuTitle(act, if (r.paused) "Grabación en pausa" else "Grabando ${e.name}",
                "$elapsed  ·  ${Recordings.gb(r.bytes)}" + if (r.end > 0) "  ·  hasta ${hhmm(r.end)}" else ""))
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .show()
    }

    fun recordLive(act: AppCompatActivity, e: MediaEntry) {
        if (Cameras.isCamera(e.url)) { recordCamera(act, e); return }
        val now = Epg.nowNext(e).first
        val nowMs = System.currentTimeMillis()
        val opts = mutableListOf<Pair<String, Long>>()
        if (now != null && now.stop > nowMs) opts += "Hasta que termine \"${now.title}\" (${hhmm(now.stop)})" to now.stop + 2 * 60_000
        opts += "30 minutos" to nowMs + 30 * 60_000
        opts += "1 hora" to nowMs + 60 * 60_000
        opts += "2 horas" to nowMs + 2 * 60 * 60_000
        opts += "Hasta que la detenga (máximo 4 horas)" to nowMs + 4 * 60 * 60_000
        AlertDialog.Builder(act)
            .setCustomTitle(menuTitle(act, "Grabar ${e.name}", "Libre para grabar: ${Recordings.gb(Recordings.availableForRecording(act))}"))
            .setItems(opts.map { it.first }.toTypedArray()) { _, w ->
                val end = opts[w].second
                val hours = (end - nowMs) / 3_600_000.0
                chooseQuality(act, hours) { q ->
                    val title = now?.takeIf { w == 0 }?.let { "${it.title} (${e.name})" } ?: "${e.name} · ${SimpleDateFormat("d/M HH:mm", Locale.getDefault()).format(nowMs)}"
                    start(act, title, e.name, e.urls[Health.bestIndex(e)], e.logo, live = true, q = q, startAt = nowMs, end = end)
                }
            }.show()
    }

    /** Grabar una cámara: duración y calidad (alta = stream1, estándar = stream2). */
    private fun recordCamera(act: AppCompatActivity, e: MediaEntry) {
        val nowMs = System.currentTimeMillis()
        val opts = listOf(
            "15 minutos" to 15 * 60_000L, "30 minutos" to 30 * 60_000L, "1 hora" to 60 * 60_000L,
            "3 horas" to 3 * 60 * 60_000L, "8 horas (toda la noche)" to 8 * 60 * 60_000L,
            "Hasta que la detenga (máximo 12 horas)" to 12 * 60 * 60_000L,
        )
        AlertDialog.Builder(act)
            .setCustomTitle(menuTitle(act, "Grabar ${e.name}", "Libre para grabar: ${Recordings.gb(Recordings.availableForRecording(act))}"))
            .setItems(opts.map { it.first }.toTypedArray()) { _, w ->
                val end = nowMs + opts[w].second
                val hours = opts[w].second / 3_600_000.0
                val qs = listOf(
                    Triple("Alta (la de la cámara)", RecQuality.HIGH, 0.8),
                    Triple("Estándar (ocupa mucho menos)", RecQuality.LOW, 0.15),
                )
                AlertDialog.Builder(act)
                    .setCustomTitle(menuTitle(act, "Calidad de la grabación", "Libre: ${Recordings.gb(Recordings.availableForRecording(act))}"))
                    .setItems(qs.map { "${it.first}   ≈ ${Recordings.gb((it.third * hours * (1L shl 30)).toLong())}" }.toTypedArray()) { _, k ->
                        val q = qs[k].second
                        val raw = e.urls.first()
                        val url = if (q == RecQuality.HIGH) raw.replace("/stream2", "/stream1") else Cameras.light(raw)
                        val title = "${e.name} · ${SimpleDateFormat("d/M HH:mm", Locale.getDefault()).format(nowMs)}"
                        start(act, title, e.name, url, e.logo, live = true, q = q, startAt = nowMs, end = end)
                    }.show()
            }.show()
    }

    /**
     * Elegir calidad mostrando cuánto ocuparía cada una y el espacio libre.
     * Si la señal ofrece una sola calidad, se graba esa.
     */
    fun chooseQuality(act: AppCompatActivity, hours: Double, onPick: (RecQuality) -> Unit) {
        val free = Recordings.availableForRecording(act)
        val qs = RecQuality.entries
        val labels = qs.map { q -> "${q.label}   ≈ ${Recordings.gb((q.estimate(hours) * (1L shl 30)).toLong())}" }.toTypedArray()
        AlertDialog.Builder(act)
            .setCustomTitle(menuTitle(act, "Calidad de la grabación", "Libre: ${Recordings.gb(free)}  ·  Si el canal tiene una sola calidad, se graba en esa"))
            .setSingleChoiceItems(labels, qs.indexOf(Recordings.defaultQuality(act))) { d, i ->
                d.dismiss()
                val q = qs[i]
                val need = (q.estimate(hours) * (1L shl 30)).toLong()
                if (need > free) {
                    AlertDialog.Builder(act)
                        .setCustomTitle(menuTitle(act, "Puede que no entre", "Ocuparía ≈ ${Recordings.gb(need)} y hay ${Recordings.gb(free)} libres. Si se llena, la grabación se detiene sola y lo grabado se guarda."))
                        .setPositiveButton("Grabar igual") { _, _ -> onPick(q) }
                        .setNegativeButton("Elegir otra calidad") { _, _ -> chooseQuality(act, hours, onPick) }
                        .show()
                } else onPick(q)
            }.show()
    }

    private fun askNotifications(act: AppCompatActivity) {
        if (Build.VERSION.SDK_INT >= 33) act.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9)
    }

    fun start(act: AppCompatActivity, title: String, source: String, url: String, logo: String?, live: Boolean, q: RecQuality, startAt: Long, end: Long) {
        if (Recordings.availableForRecording(act) <= 50L * 1024 * 1024) {
            toast(act, "No hay espacio libre para grabar. Borrá grabaciones o cambiá dónde se guardan en Grabaciones → Ajustes.")
            return
        }
        val id = Recordings.newId()
        val rec = Recording(id, title, source, url, logo, live, q, "recording", startAt, end, Recordings.fileFor(act, id, title))
        Recordings.put(act, rec)
        askNotifications(act)
        RecordService.start(act, id)
        toast(act, if (live) "Grabando ${source}. Lo ves en la pestaña Grabaciones." else "Descargando. Lo ves en la pestaña Grabaciones.")
    }

    /** Programar la grabación de un programa de la guía. */
    fun scheduleProgramme(act: AppCompatActivity, ch: MediaEntry, p: Programme) {
        val hours = (p.stop - p.start) / 3_600_000.0 + 0.1
        chooseQuality(act, hours) { q ->
            val id = Recordings.newId()
            val title = "${p.title} (${ch.name})"
            val r = Recording(id, title, ch.name, ch.urls[Health.bestIndex(ch)], ch.logo, true, q, "scheduled",
                p.start - 60_000, p.stop + 3 * 60_000, Recordings.fileFor(act, id, title))
            Recordings.schedule(act, r)
            askNotifications(act)
            val am = act.getSystemService(AlarmManager::class.java)
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                AlertDialog.Builder(act)
                    .setCustomTitle(menuTitle(act, "Grabación programada", "Para que empiece justo a horario con la app cerrada, MiTV necesita permiso de \"alarmas exactas\"."))
                    .setPositiveButton("Dar permiso") { _, _ ->
                        try { act.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)) } catch (_: Exception) {}
                    }
                    .setNegativeButton("Después", null).show()
            } else toast(act, "Se va a grabar \"${p.title}\" a las ${hhmm(p.start)}")
        }
    }

    /** Descargar una película o episodio para ver sin conexión. */
    fun download(act: AppCompatActivity, e: MediaEntry) {
        if (e.url.startsWith(Xtream.SERIES)) { toast(act, "Esperá a que carguen los episodios"); return }
        act.lifecycleScope.launch {
            val url = withContext(Dispatchers.IO) { runCatching { if (Archive.isArchive(e.url)) Archive.resolve(e.url) else e.url }.getOrNull() }
                ?: run { toast(act, "No se pudo obtener el archivo"); return@launch }
            val isHls = "m3u8" in url.lowercase()
            val size = if (isHls) -1L else withContext(Dispatchers.IO) {
                runCatching {
                    Sources.http.newCall(Request.Builder().url(url).head().build()).execute().use { it.header("Content-Length")?.toLongOrNull() ?: -1L }
                }.getOrDefault(-1L)
            }
            val free = Recordings.availableForRecording(act)
            val title = e.title
            val go = { q: RecQuality -> start(act, title, e.group, url, Meta.get(e.key)?.poster ?: e.logo, live = false, q = q, startAt = System.currentTimeMillis(), end = 0) }
            if (isHls) {
                chooseQuality(act, 1.7) { q -> go(q) }
            } else {
                val sub = (if (size > 0) "Ocupa ${Recordings.gb(size)}  ·  " else "") + "Libre: ${Recordings.gb(free)}"
                if (size > 0 && size > free) {
                    AlertDialog.Builder(act).setCustomTitle(menuTitle(act, "No hay espacio", sub)).setPositiveButton("Entendido", null).show()
                    return@launch
                }
                AlertDialog.Builder(act)
                    .setCustomTitle(menuTitle(act, "Descargar \"$title\"", "$sub  ·  Calidad original (este archivo viene en una sola calidad)"))
                    .setPositiveButton("Descargar") { _, _ -> go(RecQuality.HIGH) }
                    .setNegativeButton("Cancelar", null)
                    .show()
            }
        }
    }

    /** Ajustes: calidad por defecto, dónde guardar y límite de espacio. */
    fun settings(act: AppCompatActivity, onChanged: () -> Unit) {
        val vols = Recordings.volumes(act)
        val vol = Recordings.volumeIndex(act)
        val limit = Recordings.limitBytes(act)
        val opts = arrayOf(
            "Calidad por defecto: " + Recordings.defaultQuality(act).label,
            "Guardar en: " + Recordings.whereLabel(act),
            "Límite para grabaciones: " + if (limit == 0L) "sin límite" else Recordings.gb(limit),
        )
        AlertDialog.Builder(act)
            .setCustomTitle(menuTitle(act, "Ajustes de grabación", "Libre: ${Recordings.gb(Recordings.freeBytes(act))}  ·  Usado: ${Recordings.gb(Recordings.usedBytes(act))}"))
            .setItems(opts) { _, w ->
                when (w) {
                    0 -> {
                        val qs = RecQuality.entries
                        AlertDialog.Builder(act).setTitle("Calidad por defecto")
                            .setSingleChoiceItems(qs.map { "${it.label}  ·  ≈ ${"%.1f".format(it.gbPerHour)} GB por hora" }.toTypedArray(), qs.indexOf(Recordings.defaultQuality(act))) { d, i ->
                                Recordings.setDefaultQuality(act, qs[i]); d.dismiss(); onChanged()
                            }.show()
                    }
                    1 -> {
                        val labels = vols.mapIndexed { i, f ->
                            val free = try { android.os.StatFs(f.path).availableBytes } catch (_: Exception) { 0L }
                            (if (i == 0) "Memoria del equipo (privada: se borra al desinstalar)" else "Pendrive / tarjeta $i (privada)") + "  ·  libre ${Recordings.gb(free)}"
                        } + "Carpeta Películas/MiTV (pública: la ven otras apps y no se borra al desinstalar)"
                        val sel = if (Recordings.isPublic(act)) vols.size else vol
                        AlertDialog.Builder(act).setTitle("Guardar grabaciones en")
                            .setSingleChoiceItems(labels.toTypedArray(), sel) { d, i ->
                                d.dismiss()
                                if (i == vols.size) {
                                    if (android.os.Build.VERSION.SDK_INT <= 28) {
                                        act.requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 11)
                                    }
                                    Recordings.setPublic(act, true)
                                    toast(act, "Las próximas grabaciones se guardan en Películas/MiTV")
                                } else {
                                    Recordings.setPublic(act, false)
                                    Recordings.setVolume(act, i)
                                }
                                onChanged()
                            }.show()
                    }
                    2 -> {
                        val gbs = longArrayOf(0, 1, 2, 3, 4, 8)
                        val labels = gbs.map { if (it == 0L) "Sin límite (hasta dejar ${Recordings.gb(Recordings.MIN_FREE)} libres)" else "$it GB" }.toTypedArray()
                        AlertDialog.Builder(act).setTitle("Límite para grabaciones")
                            .setSingleChoiceItems(labels, gbs.indexOfFirst { it * (1L shl 30) == limit }.coerceAtLeast(0)) { d, i ->
                                Recordings.setLimitBytes(act, gbs[i] * (1L shl 30)); d.dismiss(); onChanged()
                            }.show()
                    }
                }
            }.show()
    }
}
