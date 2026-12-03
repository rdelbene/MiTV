package com.mitv.app

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.util.TypedValue
import androidx.appcompat.app.AppCompatActivity

/** Apariencia: color de la app, fondo dinámico y protector de pantalla. */
object Look {
    private const val PREFS = "mitv_look"

    val ACCENTS = listOf(
        "Blue" to "Azul", "Violet" to "Violeta", "Green" to "Verde", "Orange" to "Naranja",
        "Red" to "Rojo", "Teal" to "Turquesa", "Gold" to "Dorado",
    )

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun accent(ctx: Context) = prefs(ctx).getString("accent", "Blue") ?: "Blue"
    fun setAccent(ctx: Context, name: String) = prefs(ctx).edit().putString("accent", name).apply()

    fun backdrop(ctx: Context) = prefs(ctx).getBoolean("backdrop", true)
    fun setBackdrop(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("backdrop", on).apply()

    /** Minutos sin tocar nada hasta el protector (0 = apagado). */
    fun screensaverMinutes(ctx: Context) = prefs(ctx).getInt("saver_min", 5)
    fun setScreensaverMinutes(ctx: Context, m: Int) = prefs(ctx).edit().putInt("saver_min", m).apply()

    fun normalize(ctx: Context) = prefs(ctx).getBoolean("normalize", true)
    fun setNormalize(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("normalize", on).apply()

    /** Ventana flotante al salir de la app (sólo celular). */
    fun pip(ctx: Context) = prefs(ctx).getBoolean("pip", true)
    fun setPip(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("pip", on).apply()

    /** Segundos que salta "Saltar intro" (por defecto 90). */
    fun introSeconds(ctx: Context) = prefs(ctx).getInt("intro_s", 90)
    fun setIntroSeconds(ctx: Context, s: Int) = prefs(ctx).edit().putInt("intro_s", s).apply()

    fun resizeMode(ctx: Context) = prefs(ctx).getInt("resize", 0)
    fun setResizeMode(ctx: Context, m: Int) = prefs(ctx).edit().putInt("resize", m).apply()

    fun accentStyle(ctx: Context): Int = when (accent(ctx)) {
        "Violet" -> R.style.Accent_Violet
        "Green" -> R.style.Accent_Green
        "Orange" -> R.style.Accent_Orange
        "Red" -> R.style.Accent_Red
        "Teal" -> R.style.Accent_Teal
        "Gold" -> R.style.Accent_Gold
        else -> R.style.Accent_Blue
    }

    /** Color de acento del tema actual (para usar desde el código). */
    fun accentColor(ctx: Context): Int {
        val tv = TypedValue()
        ctx.theme.resolveAttribute(androidx.appcompat.R.attr.colorAccent, tv, true)
        return tv.data
    }

    /** Transiciones suaves entre pantallas. */
    fun enter(a: Activity) = a.overridePendingTransition(R.anim.screen_enter, R.anim.screen_hold)
    fun exit(a: Activity) = a.overridePendingTransition(R.anim.screen_hold, R.anim.screen_exit)
}

/** Base de todas las pantallas: aplica el color elegido y las transiciones. */
open class BaseActivity : AppCompatActivity() {
    private val tickHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() { checkTimers(); tickHandler.postDelayed(this, 10_000) }
    }
    private var sleepDialog: androidx.appcompat.app.AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        theme.applyStyle(Look.accentStyle(this), true)
        super.onCreate(savedInstanceState)
    }

    override fun onResume() {
        super.onResume()
        tickHandler.post(ticker)
    }

    override fun onPause() {
        tickHandler.removeCallbacks(ticker)
        super.onPause()
    }

    private fun checkTimers() {
        Recordings.startDue(this)
        // Recordatorios de la guía
        for (r in Reminders.takeDue(this)) {
            val ch = Library.visibleLive(this).firstOrNull { it.key == r.channelKey }
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setCustomTitle(menuTitle(this, "Está empezando", "${r.title}  ·  ${r.channelName}"))
                .setPositiveButton("Ver ahora") { _, _ -> if (ch != null) Launcher.play(this, ch, Library.visibleLive(this), 0) }
                .setNegativeButton("Cerrar", null)
                .show()
        }
        // Apagado automático: aviso 60 s antes y cierre
        val end = SleepTimer.endAt
        if (end <= 0) return
        val left = end - System.currentTimeMillis()
        if (left <= 0) {
            SleepTimer.set(0)
            sleepDialog?.dismiss()
            finishAffinity()
        } else if (left <= 60_000 && !SleepTimer.warned) {
            SleepTimer.warned = true
            sleepDialog = androidx.appcompat.app.AlertDialog.Builder(this)
                .setCustomTitle(menuTitle(this, "MiTV se apaga en 1 minuto", "Apagado automático"))
                .setPositiveButton("Seguir mirando") { _, _ -> SleepTimer.set(0) }
                .setNegativeButton("Cerrar ahora") { _, _ -> SleepTimer.set(0); finishAffinity() }
                .show()
        }
    }

    override fun startActivity(intent: android.content.Intent?) {
        super.startActivity(intent)
        Look.enter(this)
    }

    override fun finish() {
        super.finish()
        Look.exit(this)
    }
}
