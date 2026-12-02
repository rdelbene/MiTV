package com.mitv.app

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * Recordatorios de la guía: avisan cuando empieza un programa.
 * Con MiTV abierta aparece un cartel con "Ver ahora"; con la app cerrada, una notificación.
 */
object Reminders {
    private const val PREFS = "mitv_reminders"
    private const val CHANNEL = "reminders"

    data class Reminder(val channelKey: String, val channelName: String, val title: String, val start: Long) {
        val id get() = (channelKey + start).hashCode()
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(ctx: Context): List<Reminder> = try {
        val a = JSONArray(prefs(ctx).getString("list", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            Reminder(it.getString("k"), it.getString("c"), it.getString("t"), it.getLong("s"))
        }
    } catch (_: Exception) { emptyList() }

    private fun save(ctx: Context, list: List<Reminder>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("k", it.channelKey).put("c", it.channelName).put("t", it.title).put("s", it.start)) }
        prefs(ctx).edit().putString("list", a.toString()).apply()
    }

    fun has(ctx: Context, channelKey: String, start: Long) = all(ctx).any { it.channelKey == channelKey && it.start == start }

    fun add(ctx: Context, r: Reminder) {
        save(ctx, (all(ctx).filter { it.id != r.id } + r).sortedBy { it.start })
        schedule(ctx, r)
    }

    fun remove(ctx: Context, r: Reminder) {
        save(ctx, all(ctx).filter { it.id != r.id })
        alarm(ctx)?.cancel(pending(ctx, r))
    }

    /** Los que ya empezaron (hasta 10 minutos tarde); se quitan de la lista. */
    fun takeDue(ctx: Context): List<Reminder> {
        val now = System.currentTimeMillis()
        val list = all(ctx)
        val due = list.filter { it.start <= now + 30_000 && it.start > now - 10 * 60_000 }
        val keep = list.filter { it.start > now + 30_000 }
        if (due.isNotEmpty() || keep.size != list.size) save(ctx, keep)
        due.forEach { alarm(ctx)?.cancel(pending(ctx, it)) }
        return due
    }

    // ----- Notificación con la app cerrada -----

    private fun alarm(ctx: Context) = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

    private fun pending(ctx: Context, r: Reminder): PendingIntent {
        val i = Intent(ctx.applicationContext, ReminderReceiver::class.java)
            .putExtra("k", r.channelKey).putExtra("c", r.channelName).putExtra("t", r.title)
        return PendingIntent.getBroadcast(ctx.applicationContext, r.id, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun schedule(ctx: Context, r: Reminder) {
        try {
            // Ventana de 1 minuto antes del inicio (no requiere permiso de alarmas exactas)
            alarm(ctx)?.setWindow(AlarmManager.RTC_WAKEUP, r.start - 60_000, 60_000, pending(ctx, r))
        } catch (_: Exception) {
        }
    }

    fun notify(ctx: Context, key: String, channel: String, title: String) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Recordatorios", NotificationManager.IMPORTANCE_HIGH))
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val open = Intent(ctx, DeepLinkActivity::class.java)
            .setData(Uri.parse("mitv://play?ch=" + Uri.encode(key)))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(ctx, key.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_clock)
            .setContentTitle("Empieza ahora en $channel")
            .setContentText(title)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        nm.notify(key.hashCode(), n)
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Reminders.notify(ctx, intent.getStringExtra("k") ?: return, intent.getStringExtra("c") ?: "", intent.getStringExtra("t") ?: "")
    }
}

/** Apagado automático: "apagar en 30, 60, 90 o 120 minutos". */
object SleepTimer {
    @Volatile var endAt = 0L; private set
    @Volatile var warned = false

    val active get() = endAt > System.currentTimeMillis()
    fun set(minutes: Int) { endAt = if (minutes <= 0) 0 else System.currentTimeMillis() + minutes * 60_000L; warned = false }
    fun minutesLeft() = ((endAt - System.currentTimeMillis()) / 60_000L).toInt().coerceAtLeast(0) + 1

    fun label(): String = if (active) "en ${minutesLeft()} min" else "apagado"

    fun chooser(act: android.app.Activity, onChanged: () -> Unit = {}) {
        val mins = intArrayOf(0, 15, 30, 60, 90, 120)
        val labels = mins.map { if (it == 0) "Apagado" else "En $it minutos" }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(act)
            .setTitle("Apagado automático" + if (active) "  ·  quedan ${minutesLeft()} min" else "")
            .setItems(labels) { _, i -> set(mins[i]); onChanged()
                android.widget.Toast.makeText(act, if (mins[i] == 0) "Apagado automático desactivado" else "MiTV se cierra en ${mins[i]} minutos", android.widget.Toast.LENGTH_SHORT).show()
            }.show()
    }
}
