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
    override fun onCreate(savedInstanceState: Bundle?) {
        theme.applyStyle(Look.accentStyle(this), true)
        super.onCreate(savedInstanceState)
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
