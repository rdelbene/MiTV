package com.mitv.app

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram

/**
 * Fila "Seguir viendo" de la pantalla de inicio de Google TV:
 * lo que dejaste a medias en MiTV aparece ahí y se retoma con un clic.
 * Sólo en el TV (Android 8 o superior). Si el sistema no lo permite, no hace nada.
 */
object WatchNext {
    private const val PREFS = "mitv_watchnext"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun supported(ctx: Context) = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && ctx.isTv()

    fun update(ctx: Context, e: MediaEntry, pos: Long, duration: Long) {
        if (!supported(ctx) || e.isLive || duration <= 0) return
        try {
            val app = ctx.applicationContext
            val show = if (e.kind == Kind.SERIES) Library.showOf(e) else null
            val meta = Meta.get(show?.key ?: e.key)
            val poster = meta?.poster ?: e.logo ?: show?.logo
            val intent = Intent(app, DeepLinkActivity::class.java)
                .setData(Uri.parse("mitv://play?u=" + Uri.encode(e.url)))
            val b = WatchNextProgram.Builder()
                .setType(if (show != null) TvContractCompat.PreviewProgramColumns.TYPE_TV_EPISODE else TvContractCompat.PreviewProgramColumns.TYPE_MOVIE)
                .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
                .setLastEngagementTimeUtcMillis(System.currentTimeMillis())
                .setTitle(show?.name ?: e.name.substringBefore(" · "))
                .setLastPlaybackPositionMillis(pos.toInt())
                .setDurationMillis(duration.toInt())
                .setInternalProviderId(e.url.hashCode().toString())
                .setIntentUri(Uri.parse(intent.toUri(Intent.URI_INTENT_SCHEME)))
            if (show != null) b.setEpisodeTitle(Show.episodeLabel(e, show.name))
            meta?.overview?.let { b.setDescription(it.take(200)) }
            poster?.let {
                b.setPosterArtUri(Uri.parse(it))
                b.setPosterArtAspectRatio(TvContractCompat.PreviewProgramColumns.ASPECT_RATIO_2_3)
            }
            val values = b.build().toContentValues()
            val key = e.url.hashCode().toString()
            val existing = prefs(app).getLong(key, -1L)
            val updated = existing >= 0 && app.contentResolver.update(
                TvContractCompat.buildWatchNextProgramUri(existing), values, null, null
            ) > 0
            if (!updated) {
                val uri = app.contentResolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, values)
                if (uri != null) prefs(app).edit().putLong(key, ContentUris.parseId(uri)).apply()
            }
        } catch (_: Exception) {
            // Algunos equipos no permiten escribir en "Seguir viendo": no pasa nada
        }
    }

    fun remove(ctx: Context, url: String) {
        if (!supported(ctx)) return
        try {
            val app = ctx.applicationContext
            val key = url.hashCode().toString()
            val id = prefs(app).getLong(key, -1L)
            if (id >= 0) {
                app.contentResolver.delete(TvContractCompat.buildWatchNextProgramUri(id), null, null)
                prefs(app).edit().remove(key).apply()
            }
        } catch (_: Exception) {
        }
    }
}
