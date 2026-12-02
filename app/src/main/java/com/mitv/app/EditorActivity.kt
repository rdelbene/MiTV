package com.mitv.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.ui.PlayerView
import java.io.File

/**
 * Editor de grabaciones: marcás un inicio y un fin y elegís
 *  - "Quedarme con este tramo" (recortar), o
 *  - "Quitar este tramo" (por ejemplo, una tanda publicitaria).
 * Corte rápido: no recomprime el video (segundos); puede empezar 1-2 s antes del punto marcado.
 * Corte exacto: más preciso, pero recomprime y tarda más.
 */
@UnstableApi
class EditorActivity : BaseActivity() {

    companion object {
        fun open(ctx: Context, id: String) =
            ctx.startActivity(Intent(ctx, EditorActivity::class.java).putExtra("id", id))
    }

    private lateinit var rec: Recording
    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var marks: TextView
    private lateinit var position: TextView
    private lateinit var btnMode: Button
    private lateinit var btnExact: Button
    private var startMs = -1L
    private var endMs = -1L
    private var keepMode = true
    private var exact = false
    private var transformer: Transformer? = null
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { updatePosition(); handler.postDelayed(this, 500) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        rec = Recordings.get(this, intent.getStringExtra("id") ?: "") ?: run { finish(); return }
        setContentView(R.layout.activity_editor)
        playerView = findViewById(R.id.ed_player)
        marks = findViewById(R.id.ed_marks)
        position = findViewById(R.id.ed_pos)
        btnMode = findViewById(R.id.ed_mode)
        btnExact = findViewById(R.id.ed_exact)
        findViewById<TextView>(R.id.ed_title).text = rec.title

        fun seek(d: Long) = player?.let { it.seekTo((it.currentPosition + d).coerceIn(0, maxOf(0, it.duration))) }
        findViewById<View>(R.id.ed_back60).setOnClickListener { seek(-60_000) }
        findViewById<View>(R.id.ed_back10).setOnClickListener { seek(-10_000) }
        findViewById<View>(R.id.ed_fwd10).setOnClickListener { seek(10_000) }
        findViewById<View>(R.id.ed_fwd60).setOnClickListener { seek(60_000) }
        findViewById<View>(R.id.ed_play).setOnClickListener { player?.let { it.playWhenReady = !it.playWhenReady } }
        findViewById<View>(R.id.ed_start).setOnClickListener {
            startMs = player?.currentPosition ?: 0
            if (endMs in 0..startMs) endMs = -1
            updateMarks()
        }
        findViewById<View>(R.id.ed_end).setOnClickListener {
            endMs = player?.currentPosition ?: 0
            if (startMs >= endMs) startMs = -1
            updateMarks()
        }
        findViewById<View>(R.id.ed_preview).setOnClickListener { preview() }
        btnMode.setOnClickListener { keepMode = !keepMode; updateMarks() }
        btnExact.setOnClickListener { exact = !exact; updateMarks() }
        findViewById<View>(R.id.ed_save).setOnClickListener { askSave() }
        updateMarks()
    }

    override fun onStart() {
        super.onStart()
        val p = ExoPlayer.Builder(this).build()
        playerView.player = p
        p.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(rec.file))))
        p.prepare()
        player = p
        handler.post(tick)
        findViewById<View>(R.id.ed_start).requestFocus()
    }

    override fun onStop() {
        handler.removeCallbacks(tick)
        player?.release(); player = null
        playerView.player = null
        super.onStop()
    }

    override fun onDestroy() {
        transformer?.cancel()
        super.onDestroy()
    }

    private fun duration() = player?.duration?.takeIf { it > 0 } ?: 0L

    private fun updatePosition() {
        val p = player ?: return
        position.text = "${Text.time(p.currentPosition)} / ${Text.time(duration())}"
    }

    private fun updateMarks() {
        val s = if (startMs >= 0) Text.time(startMs) else "—"
        val e = if (endMs >= 0) Text.time(endMs) else "—"
        val len = if (startMs >= 0 && endMs > startMs) Text.time(endMs - startMs) else "—"
        marks.text = "Inicio  $s     Fin  $e     Tramo  $len"
        btnMode.text = if (keepMode) "Quedarme con el tramo" else "Quitar el tramo"
        btnExact.text = if (exact) "Corte exacto (lento)" else "Corte rápido"
    }

    /** Muestra cómo queda: reproduce desde el inicio del tramo (o salta el tramo quitado). */
    private fun preview() {
        val p = player ?: return
        if (startMs < 0 || endMs <= startMs) { toast("Marcá inicio y fin primero"); return }
        if (keepMode) p.seekTo(startMs) else p.seekTo((startMs - 5_000).coerceAtLeast(0))
        p.playWhenReady = true
        if (!keepMode) {
            // Al llegar al inicio del tramo, salta al final (así se ve cómo queda sin la tanda)
            handler.postDelayed(object : Runnable {
                override fun run() {
                    val pl = player ?: return
                    if (pl.currentPosition >= startMs && pl.currentPosition < endMs) pl.seekTo(endMs)
                    else if (pl.currentPosition < startMs) handler.postDelayed(this, 300)
                }
            }, 300)
        }
    }

    private fun keepRanges(): List<Pair<Long, Long>> {
        val total = duration()
        return if (keepMode) listOf(startMs to endMs)
        else listOfNotNull((0L to startMs).takeIf { startMs > 1000 }, (endMs to total).takeIf { total - endMs > 1000 })
    }

    private fun askSave() {
        if (startMs < 0 || endMs <= startMs || endMs - startMs < 1000) { toast("Marcá un inicio y un fin (al menos 1 segundo)"); return }
        val ranges = keepRanges()
        if (ranges.isEmpty()) { toast("No quedaría nada del video"); return }
        val total = duration().coerceAtLeast(1)
        val kept = ranges.sumOf { it.second - it.first }
        val size = File(rec.file).length()
        val estimate = size * kept / total
        val free = Recordings.availableForRecording(this)
        if (estimate > free) {
            AlertDialog.Builder(this).setCustomTitle(menuTitle(this, "No hay espacio", "La versión editada ocuparía ≈ ${Recordings.gb(estimate)} y hay ${Recordings.gb(free)} libres."))
                .setPositiveButton("Entendido", null).show()
            return
        }
        AlertDialog.Builder(this)
            .setCustomTitle(menuTitle(this, "Guardar edición",
                "Queda de ${Text.time(kept)}  ·  ≈ ${Recordings.gb(estimate)}  ·  " + if (exact) "corte exacto (puede tardar)" else "corte rápido"))
            .setItems(arrayOf("Guardar como una grabación nueva", "Reemplazar la original (libera ${Recordings.gb(size)})")) { _, w ->
                export(ranges, kept, replace = w == 1)
            }.show()
    }

    private fun export(ranges: List<Pair<Long, Long>>, kept: Long, replace: Boolean) {
        player?.stop()   // libera el decodificador para el editor
        val outId = Recordings.newId()
        val safe = rec.title.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(40).ifEmpty { "grabacion" }
        val out = File(Recordings.dir(this), "$safe (editado)-$outId.mp4")
        val uri = Uri.fromFile(File(rec.file))
        val items = ranges.map { (a, b) ->
            EditedMediaItem.Builder(
                MediaItem.Builder().setUri(uri).setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(a).setEndPositionMs(b)
                        .setStartsAtKeyFrame(!exact)
                        .build()
                ).build()
            ).build()
        }

        val dialog = AlertDialog.Builder(this)
            .setCustomTitle(menuTitle(this, "Guardando la edición", "No cierres esta pantalla"))
            .setMessage("Preparando…")
            .setCancelable(false)
            .setNegativeButton("Cancelar") { _, _ -> transformer?.cancel(); out.delete(); toast("Edición cancelada") }
            .show()

        val t = Transformer.Builder(this)
            .apply { if (exact && items.size == 1) experimentalSetTrimOptimizationEnabled(true) }
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    handler.removeCallbacksAndMessages("progress")
                    dialog.dismiss()
                    val path = Recordings.publish(this@EditorActivity, out.path)
                    val f = File(path)
                    Recordings.put(this@EditorActivity, rec.copy(
                        id = outId, title = rec.title + " (editado)", state = "done", file = path,
                        bytes = f.length(), end = rec.start + kept, error = null, created = System.currentTimeMillis(),
                    ))
                    if (replace) Recordings.delete(this@EditorActivity, rec.id)
                    toast("Listo: ${Recordings.gb(f.length())}")
                    finish()
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    handler.removeCallbacksAndMessages("progress")
                    dialog.dismiss()
                    out.delete()
                    AlertDialog.Builder(this@EditorActivity)
                        .setCustomTitle(menuTitle(this@EditorActivity, "No se pudo editar",
                            (exportException.message ?: "error") + if (!exact) "\n\nProbá con \"Corte exacto\"." else ""))
                        .setPositiveButton("Entendido", null).show()
                    player?.prepare()
                }
            })
            .build()
        transformer = t
        if (items.size == 1) t.start(items[0], out.path)
        else t.start(Composition.Builder(EditedMediaItemSequence(items)).build(), out.path)

        // Progreso
        val holder = ProgressHolder()
        handler.postAtTime(object : Runnable {
            override fun run() {
                val state = t.getProgress(holder)
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) dialog.setMessage("${holder.progress}%")
                if (dialog.isShowing) handler.postAtTime(this, "progress", android.os.SystemClock.uptimeMillis() + 500)
            }
        }, "progress", android.os.SystemClock.uptimeMillis() + 500)
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
