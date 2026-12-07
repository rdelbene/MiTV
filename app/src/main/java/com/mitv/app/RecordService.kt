package com.mitv.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Servicio que graba en segundo plano (sigue aunque cambies de canal o salgas de MiTV).
 * Muestra un aviso "Grabando…" mientras trabaja. Hasta 2 grabaciones a la vez.
 */
class RecordService : Service() {

    companion object {
        const val ACTION_START = "com.mitv.app.REC_START"
        const val ACTION_STOP = "com.mitv.app.REC_STOP"
        const val ACTION_PAUSE = "com.mitv.app.REC_PAUSE"
        const val ACTION_RESUME = "com.mitv.app.REC_RESUME"
        private const val CHANNEL = "recordings"
        private const val NOTIF_ID = 4242
        private const val MAX_PARALLEL = 2
        private val stopFlags = ConcurrentHashMap<String, Boolean>()
        private val pauseFlags = ConcurrentHashMap<String, Boolean>()

        fun isPaused(id: String) = pauseFlags[id] == true

        /** Pausar (on = true) o continuar una grabación en curso. */
        fun pause(ctx: Context, id: String, on: Boolean) {
            if (!stopFlags.containsKey(id)) return
            pauseFlags[id] = on
            Recordings.update(ctx, id) { it.copy(paused = on) }
            ctx.startService(Intent(ctx, RecordService::class.java).setAction(if (on) ACTION_PAUSE else ACTION_RESUME).putExtra("id", id))
        }

        fun isRunning(id: String) = stopFlags.containsKey(id)
        val runningCount get() = stopFlags.size

        fun start(ctx: Context, id: String) {
            ContextCompat.startForegroundService(
                ctx, Intent(ctx, RecordService::class.java).setAction(ACTION_START).putExtra("id", id)
            )
        }

        fun stop(ctx: Context, id: String) {
            stopFlags[id] = true
            ctx.startService(Intent(ctx, RecordService::class.java).setAction(ACTION_STOP).putExtra("id", id))
        }
    }

    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        val id = intent?.getStringExtra("id")
        when (intent?.action) {
            ACTION_START -> if (id != null) begin(id)
            ACTION_STOP -> if (id != null) stopFlags[id] = true
            ACTION_PAUSE, ACTION_RESUME -> if (id != null && stopFlags.containsKey(id)) {
                val on = intent.action == ACTION_PAUSE
                if (pauseFlags[id] != on) { pauseFlags[id] = on; Recordings.update(this, id) { it.copy(paused = on) } }
                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, notification())
            }
        }
        if (stopFlags.isEmpty()) finishIfIdle()
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Grabaciones", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(this, 1, Intent(this, SplashActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val active = Recordings.all(this).filter { it.isActive }
        val titles = active.joinToString(", ") { it.title + if (isPaused(it.id)) " (en pausa)" else "" }
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_record)
            .setContentTitle(if (stopFlags.size > 1) "Grabando ${stopFlags.size} programas" else if (active.firstOrNull()?.let { isPaused(it.id) } == true) "Grabación en pausa" else "Grabando")
            .setContentText(titles.ifEmpty { "MiTV" })
            .setOngoing(true)
            .setContentIntent(open)
        // Con una sola grabación: botones para pausar/continuar y detener desde el aviso
        active.singleOrNull()?.let { r ->
            fun pi(action: String, code: Int) = PendingIntent.getService(this, code,
                Intent(this, RecordService::class.java).setAction(action).putExtra("id", r.id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            if (isPaused(r.id)) b.addAction(0, "Continuar", pi(ACTION_RESUME, 11)) else b.addAction(0, "Pausar", pi(ACTION_PAUSE, 12))
            b.addAction(0, "Detener", pi(ACTION_STOP, 13))
        }
        return b.build()
    }

    private fun goForeground() {
        val n = notification()
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(NOTIF_ID, n)
    }

    private fun locks(on: Boolean) {
        if (on) {
            if (wake == null) wake = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MiTV:rec").apply { acquire(6 * 3_600_000L) }
            if (wifi == null) wifi = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MiTV:rec").apply { acquire() }
        } else {
            wake?.let { if (it.isHeld) it.release() }; wake = null
            wifi?.let { if (it.isHeld) it.release() }; wifi = null
        }
    }

    private fun begin(id: String) {
        val rec = Recordings.get(this, id) ?: return
        if (stopFlags.containsKey(id)) return
        if (stopFlags.size >= MAX_PARALLEL) {
            Recordings.update(this, id) { it.copy(state = "failed", error = "Ya hay $MAX_PARALLEL grabaciones en curso") }
            return
        }
        if (Recordings.availableForRecording(this) <= 50L * 1024 * 1024) {
            Recordings.update(this, id) { it.copy(state = "failed", error = "No hay espacio libre") }
            return
        }
        stopFlags[id] = false
        pauseFlags[id] = false
        locks(true)
        Recordings.update(this, id) { it.copy(state = "recording", start = minOf(it.start, System.currentTimeMillis()).takeIf { s -> s > 0 } ?: System.currentTimeMillis()) }
        goForeground()
        val app = applicationContext
        thread(isDaemon = true, name = "mitv-rec-$id") {
            var state = "done"
            var error: String? = null
            var ext = "ts"
            try {
                val src = if (Archive.isArchive(rec.sourceUrl)) Archive.resolve(rec.sourceUrl) else rec.sourceUrl
                var lastSave = 0L
                ext = if (Cameras.isCamera(src)) CameraRecorder(
                    ctx = app,
                    url = src,
                    endAt = rec.end,
                    out = File(rec.file),
                    shouldStop = { stopFlags[id] == true },
                    isPaused = { pauseFlags[id] == true },
                    spaceLeft = { Recordings.availableForRecording(app) },
                    onProgress = { b ->
                        val now = System.currentTimeMillis()
                        if (now - lastSave > 5000) {
                            lastSave = now
                            Recordings.update(app, id) { it.copy(bytes = b) }
                        }
                    },
                ).run() else Recorder(
                    url = src,
                    quality = rec.quality,
                    endAt = rec.end,
                    out = File(rec.file),
                    shouldStop = { stopFlags[id] == true },
                    isPaused = { pauseFlags[id] == true },
                    spaceLeft = { Recordings.availableForRecording(app) },
                    onProgress = { b ->
                        val now = System.currentTimeMillis()
                        if (now - lastSave > 5000) {
                            lastSave = now
                            Recordings.update(app, id) { it.copy(bytes = b) }
                        }
                    },
                ).run()
                if (stopFlags[id] == true) state = "stopped"
            } catch (e: Recorder.NoSpace) {
                state = "stopped"; error = "Se detuvo: no queda espacio libre"
            } catch (e: Exception) {
                state = if (File(rec.file).length() > 0) "stopped" else "failed"
                error = e.message ?: e.javaClass.simpleName
            } finally {
                // Extensión correcta según el formato grabado
                var path = rec.file
                val f = File(path)
                if (f.exists() && !path.endsWith(".$ext")) {
                    val g = File(path.substringBeforeLast('.') + "." + ext)
                    if (f.renameTo(g)) path = g.path
                }
                path = Recordings.publish(app, path)
                val size = File(path).length()
                Recordings.update(app, id) {
                    it.copy(state = if (size == 0L && state != "failed") "failed" else state,
                        error = error ?: if (size == 0L) "No se grabó nada (la señal no respondió)" else null,
                        file = path, bytes = size, paused = false, end = if (it.end == 0L || state != "done") System.currentTimeMillis() else it.end)
                }
                stopFlags.remove(id)
                pauseFlags.remove(id)
                finishIfIdle()
            }
        }
    }

    private fun finishIfIdle() {
        if (stopFlags.isEmpty()) {
            locks(false)
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
            stopSelf()
        } else {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, notification())
        }
    }

    override fun onDestroy() {
        stopFlags.keys.forEach { stopFlags[it] = true }
        locks(false)
        super.onDestroy()
    }
}
