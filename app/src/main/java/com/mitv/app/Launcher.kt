package com.mitv.app

import android.content.Context
import android.content.Intent
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/** Lo que se va a reproducir y su lista (para pasar de canal / de episodio). */
object PlayerQueue {
    var items: List<MediaEntry> = emptyList(); private set
    var index = 0

    fun set(queue: List<MediaEntry>, current: MediaEntry) {
        val i = queue.indexOf(current)
        if (i >= 0) { items = queue; index = i } else { items = listOf(current); index = 0 }
    }

    val current: MediaEntry? get() = items.getOrNull(index)
}

object Launcher {

    /** Canales: abre directo. Películas/series: ofrece continuar, empezar de nuevo y favoritos. */
    fun open(act: AppCompatActivity, e: MediaEntry, queue: List<MediaEntry>, onChanged: () -> Unit = {}) {
        if (e.isLive) {
            play(act, e, queue, 0); return
        }
        val prog = UserData.getProgress(act, e.url)
        val fav = UserData.isFav(act, e.key)
        val options = mutableListOf<Pair<String, () -> Unit>>()
        if (prog != null) {
            options += "▶  Seguir desde ${Text.time(prog.pos)}" to { play(act, e, queue, prog.pos) }
            options += "⟲  Empezar de nuevo" to {
                UserData.clearProgress(act, e.url); play(act, e, queue, 0)
            }
        } else {
            options += "▶  Reproducir" to { play(act, e, queue, 0) }
        }
        options += (if (fav) "☆  Quitar de favoritos" else "★  Agregar a favoritos") to {
            UserData.toggleFav(act, e.key); onChanged()
        }
        AlertDialog.Builder(act)
            .setTitle(e.title)
            .setItems(options.map { it.first }.toTypedArray()) { _, which -> options[which].second() }
            .show()
    }

    fun play(ctx: Context, e: MediaEntry, queue: List<MediaEntry>, startPos: Long) {
        PlayerQueue.set(queue, e)
        ctx.startActivity(
            Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_START, startPos)
        )
    }
}
