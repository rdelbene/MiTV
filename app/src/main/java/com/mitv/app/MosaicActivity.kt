package com.mitv.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

/**
 * Mosaico: 4 canales a la vez en pantalla dividida.
 *  - El cuadro marcado tiene el sonido (los demás, en silencio).
 *  - OK: ese canal a pantalla completa.  Mantener OK: cambiar el canal de ese cuadro.
 * Para no exigir de más al equipo, cada cuadro se ve en calidad reducida.
 */
class MosaicActivity : BaseActivity() {

    companion object {
        private var pending: List<MediaEntry> = emptyList()
        private var pool: List<MediaEntry> = emptyList()

        /** channels = los 4 (o menos) a mostrar; all = lista para elegir reemplazos. */
        fun open(ctx: Context, channels: List<MediaEntry>, all: List<MediaEntry>) {
            pending = channels.take(4)
            pool = all
            ctx.startActivity(Intent(ctx, MosaicActivity::class.java))
        }
    }

    private val slots = arrayOfNulls<MediaEntry>(4)
    private val players = arrayOfNulls<ExoPlayer>(4)
    private lateinit var cells: List<FrameLayout>
    private lateinit var views: List<PlayerView>
    private lateinit var labels: List<TextView>
    private var audioSlot = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (pending.isEmpty()) { finish(); return }
        setContentView(R.layout.activity_mosaic)
        cells = listOf(R.id.mo_c0, R.id.mo_c1, R.id.mo_c2, R.id.mo_c3).map { findViewById(it) }
        views = listOf(R.id.mo_v0, R.id.mo_v1, R.id.mo_v2, R.id.mo_v3).map { findViewById(it) }
        labels = listOf(R.id.mo_l0, R.id.mo_l1, R.id.mo_l2, R.id.mo_l3).map { findViewById(it) }
        pending.forEachIndexed { i, e -> slots[i] = e }
        cells.forEachIndexed { i, c ->
            views[i].useController = false
            c.setOnFocusChangeListener { _, has -> if (has) setAudio(i) }
            c.setOnClickListener {
                // En el celular: el primer toque da el sonido; el segundo, pantalla completa
                if (c.isInTouchMode && audioSlot != i) setAudio(i) else full(i)
            }
            c.setOnLongClickListener { choose(i); true }
        }
        Toast.makeText(this, "OK: pantalla completa  ·  Mantener OK: cambiar canal", Toast.LENGTH_LONG).show()
    }

    override fun onStart() {
        super.onStart()
        for (i in 0 until 4) start(i)
        cells[audioSlot].requestFocus()
        setAudio(audioSlot)
    }

    override fun onStop() {
        for (i in 0 until 4) { players[i]?.release(); players[i] = null; views[i].player = null }
        super.onStop()
    }

    private fun start(i: Int) {
        players[i]?.release(); players[i] = null
        val e = slots[i]
        if (e == null) {
            labels[i].text = "Vacío  ·  mantené OK para elegir un canal"
            return
        }
        val p = ExoPlayer.Builder(this).build()
        // Calidad reducida: 4 videos a la vez exigen mucho al equipo
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setMaxVideoSize(960, 540).build()
        p.volume = if (i == audioSlot) 1f else 0f
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                labels[i].text = e.name + "  ·  sin señal o el equipo no da para más videos"
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) labels[i].text = e.name
            }
        })
        views[i].player = p
        val url = e.urls[Health.bestIndex(e)]
        val b = MediaItem.Builder().setUri(url)
        if ("m3u8" in url.lowercase()) b.setMimeType(MimeTypes.APPLICATION_M3U8)
        p.setMediaItem(b.build())
        p.prepare()
        p.playWhenReady = true
        players[i] = p
        labels[i].text = e.name + "  ·  cargando…"
    }

    private fun setAudio(i: Int) {
        audioSlot = i
        players.forEachIndexed { k, p -> p?.volume = if (k == i) 1f else 0f }
        cells.forEachIndexed { k, c -> c.isActivated = k == i }
    }

    private fun full(i: Int) {
        val e = slots[i] ?: return choose(i)
        Launcher.play(this, e, pool.ifEmpty { slots.filterNotNull() }, 0)
        finish()
    }

    private fun choose(i: Int) {
        val list = pool.ifEmpty { Library.visibleLive(this) }
        if (list.isEmpty()) return
        AlertDialog.Builder(this).setTitle("Canal para este cuadro")
            .setItems(list.map { it.name }.toTypedArray()) { _, w ->
                slots[i] = list[w]
                start(i)
                setAudio(i)
            }.show()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && (event.keyCode == KeyEvent.KEYCODE_MENU)) {
            choose(audioSlot); return true
        }
        return super.dispatchKeyEvent(event)
    }
}
