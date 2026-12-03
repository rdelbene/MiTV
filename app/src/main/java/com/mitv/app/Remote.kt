package com.mitv.app

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/** La página del celular queda disponible mientras MiTV está abierta (no sólo en "Mis listas"). */
object ServerHub {
    private var server: ImportServer? = null
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    @Synchronized
    fun start(ctx: Context): Boolean {
        if (server != null) return true
        val s = ImportServer(ctx.applicationContext) { main.post { listeners.forEach { it() } } }
        if (s.start()) { server = s; Lan.register(ctx, s.port) }
        return server != null
    }

    @Synchronized
    fun stop(ctx: Context? = null) { server?.stop(); server = null; ctx?.let { Lan.unregister(it) } }

    fun address(): String? = server?.address()
}

/**
 * Control remoto desde el celular: cambiar de canal, pausar y elegir un canal de la lista.
 * El reproductor se registra como "destino" mientras está en pantalla.
 */
object Remote {
    interface Target {
        fun remoteZap(delta: Int)
        fun remoteTogglePause()
        fun remotePrevious()
        fun remotePlay(e: MediaEntry, queue: List<MediaEntry>)
        fun remoteNow(): String
    }

    @Volatile var target: Target? = null
    private val main = Handler(Looper.getMainLooper())

    fun nowPlaying(): String = target?.remoteNow() ?: "Nada en reproducción"

    fun play(ctx: Context, key: String) = main.post {
        val live = Library.visibleLive(ctx)
        val e = live.firstOrNull { it.key == key } ?: return@post
        val t = target
        if (t != null) t.remotePlay(e, live)
        else {
            PlayerQueue.set(live, e)
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Otro equipo (por ejemplo el celular) manda algo para ver acá, en el mismo punto. */
    fun open(ctx: Context, o: org.json.JSONObject) = main.post {
        val url = o.optString("url")
        val key = o.optString("key")
        val kind = runCatching { Kind.valueOf(o.optString("kind")) }.getOrDefault(Kind.LIVE)
        val live = Library.visibleLive(ctx)
        val e = (if (kind == Kind.LIVE) live.firstOrNull { it.url == url || it.key == key } else null)
            ?: Library.vod.firstOrNull { it.url == url }
            ?: MediaEntry(
                name = o.optString("name"), urls = listOf(url), logo = o.optString("logo").ifBlank { null },
                group = o.optString("group"), tvgId = o.optString("tvg").ifBlank { null }, kind = kind,
            )
        val queue = when {
            e.isLive -> if (live.contains(e)) live else listOf(e)
            else -> Library.showOf(e)?.episodes ?: listOf(e)
        }
        PlayerQueue.set(queue, e)
        ctx.startActivity(
            Intent(ctx, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_START, if (e.isLive) 0L else o.optLong("pos"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    fun command(ctx: Context, c: String) = main.post {
        val t = target
        when (c) {
            "up" -> t?.remoteZap(+1)
            "down" -> t?.remoteZap(-1)
            "pause" -> t?.remoteTogglePause()
            "prev" -> t?.remotePrevious()
        }
        if (t == null && c in setOf("up", "down")) {
            // Nada en pantalla: arranca por el último canal
            val live = Library.visibleLive(ctx)
            (UserData.lastChannel(ctx) ?: live.firstOrNull())?.let { play(ctx, it.key) }
        }
    }
}
