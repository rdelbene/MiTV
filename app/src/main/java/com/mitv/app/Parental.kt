package com.mitv.app

import android.content.Context

/**
 * Control parental: categorías ocultas protegidas con PIN.
 * Por defecto se ocultan las categorías para adultos ("adult", "xxx", "+18"…).
 */
object Parental {
    private const val PREFS = "mitv_parental"
    private const val KEY_PIN = "pin"
    private const val KEY_HIDDEN = "hidden"
    private const val KEY_BLOCK_ADULT = "block_adult"

    private val adultRegex = Regex("""(?i)(adult|adulto|xxx|\+18|18\+|porn|erotic|er[oó]tic)""")

    /** Se desbloquea con el PIN hasta cerrar la app. */
    @Volatile var unlocked = false

    @Volatile private var cache: Triple<String, Set<String>, Boolean>? = null

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(Profiles.prefsName(ctx, PREFS), Context.MODE_PRIVATE)

    private fun state(ctx: Context): Triple<String, Set<String>, Boolean> {
        cache?.let { return it }
        val p = prefs(ctx)
        return Triple(
            p.getString(KEY_PIN, "") ?: "",
            p.getStringSet(KEY_HIDDEN, emptySet())?.toSet() ?: emptySet(),
            p.getBoolean(KEY_BLOCK_ADULT, true),
        ).also { cache = it }
    }

    fun resetCache() { cache = null }

    fun hasPin(ctx: Context) = state(ctx).first.isNotEmpty()
    fun checkPin(ctx: Context, pin: String) = state(ctx).first == pin
    fun hiddenGroups(ctx: Context) = state(ctx).second
    fun blockAdult(ctx: Context) = state(ctx).third

    fun setPin(ctx: Context, pin: String) {
        prefs(ctx).edit().putString(KEY_PIN, pin).apply(); cache = null
    }

    fun setHidden(ctx: Context, groups: Set<String>) {
        prefs(ctx).edit().putStringSet(KEY_HIDDEN, HashSet(groups)).apply(); cache = null
    }

    fun setBlockAdult(ctx: Context, block: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_BLOCK_ADULT, block).apply(); cache = null
    }

    fun isHidden(ctx: Context, group: String): Boolean {
        if (unlocked) return false
        val (_, hidden, adult) = state(ctx)
        return group in hidden || (adult && adultRegex.containsMatchIn(group))
    }

    fun visible(ctx: Context, list: List<MediaEntry>): List<MediaEntry> {
        if (unlocked) return list
        return list.filter { !isHidden(ctx, it.group) }
    }
}
