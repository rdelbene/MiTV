package com.mitv.app

import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/** Pestaña Grabaciones: espacio usado y libre, lista para ver, detener y borrar. */
class RecordingsPage(act: HomeActivity) : Page(act) {
    override val view: View = LayoutInflater.from(act).inflate(R.layout.page_recordings, null)
    private val list: RecyclerView = view.findViewById(R.id.rec_list)
    private val empty: TextView = view.findViewById(R.id.rec_empty)
    private val space: TextView = view.findViewById(R.id.rec_space)
    private val where: TextView = view.findViewById(R.id.rec_where)
    private val bar: ProgressBar = view.findViewById(R.id.rec_bar)
    private val adapter = RecAdapter(onClick = { open(it) }, onLong = { options(it) })
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { refreshData(); if (Recordings.all(act).any { it.isActive }) handler.postDelayed(this, 3000) }
    }
    private val listener: () -> Unit = { refreshData() }

    init {
        list.layoutManager = LinearLayoutManager(act)
        list.adapter = adapter
        view.findViewById<Button>(R.id.rec_settings).setOnClickListener { RecordUi.settings(act) { refreshData() } }
    }

    override fun onShow() {
        Recordings.addListener(listener)
        refreshData()
        handler.removeCallbacks(tick); handler.postDelayed(tick, 3000)
    }

    override fun onHide() {
        Recordings.removeListener(listener)
        handler.removeCallbacks(tick)
    }

    override fun onDestroy() = onHide()
    override fun refresh(changed: Boolean) = refreshData()
    override fun focusContent() { list.post { list.getChildAt(0)?.requestFocus() ?: view.findViewById<View>(R.id.rec_settings).requestFocus() } }

    private fun refreshData() {
        val recs = Recordings.all(act)
        val used = Recordings.usedBytes(act)
        val free = Recordings.freeBytes(act)
        val limit = Recordings.limitBytes(act)
        space.text = "Grabaciones: ${Recordings.gb(used)}  ·  Libre: ${Recordings.gb(free)}" +
            if (limit > 0) "  ·  Límite: ${Recordings.gb(limit)}" else ""
        val total = if (limit > 0) limit else used + free
        bar.progress = if (total > 0) ((used * 1000) / total).toInt() else 0
        val vols = Recordings.volumes(act)
        val q = Recordings.defaultQuality(act)
        where.text = "Se guardan en: ${Recordings.whereLabel(act)}  ·  " +
            "Calidad por defecto: ${q.label.substringBefore(" (")} (≈ ${"%.1f".format(q.gbPerHour)} GB por hora)"
        adapter.update(recs)
        empty.visibility = if (recs.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun playable() = Recordings.all(act).filter { it.playable && !it.isScheduled }

    private fun open(r: Recording) {
        when {
            r.isScheduled -> options(r)
            r.playable -> {
                val all = playable()
                Launcher.play(act, r.asEntry(), all.map { it.asEntry() }, UserData.getProgress(act, r.asEntry().url)?.pos ?: 0)
            }
            else -> options(r)
        }
    }

    private fun options(r: Recording) {
        val opts = mutableListOf<Pair<String, () -> Unit>>()
        if (r.playable && !r.isScheduled) opts += "Ver" to { open(r) }
        if (r.isActive) opts += RecordUi.controlOptions(act, r)
        if (r.playable && !r.isActive && !r.isScheduled) {
            opts += "Editar (cortar)" to { EditorActivity.open(act, r.id) }
            opts += "Compartir" to { RecordShare.share(act, r) }
        }
        if (!r.isScheduled) opts += "Ubicación del archivo" to {
            AlertDialog.Builder(act).setTitle("Ubicación")
                .setMessage(r.file + "\n\n" + (if (r.file.contains("/Android/data/")) "Carpeta privada de MiTV: se borra si desinstalás la app."
                    else "Carpeta pública: la ven otras apps y no se borra al desinstalar MiTV.") +
                    "\n\nTambién podés bajarla al celular desde la página de MiTV (sección Grabaciones).")
                .setPositiveButton("Listo", null).show()
        }
        if (r.isScheduled) opts += "Cancelar la grabación programada" to { Recordings.delete(act, r.id) }
        if (!r.isScheduled) opts += "Borrar" to {
            AlertDialog.Builder(act).setTitle("¿Borrar \"${r.title}\"?")
                .setMessage("Se libera ${Recordings.gb(File(r.file).length())}.")
                .setPositiveButton("Borrar") { _, _ -> Recordings.delete(act, r.id) }
                .setNegativeButton("Cancelar", null).show()
        }
        AlertDialog.Builder(act)
            .setCustomTitle(menuTitle(act, r.title, RecAdapter.describe(r)))
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .show()
    }
}

class RecAdapter(
    private val onClick: (Recording) -> Unit,
    private val onLong: (Recording) -> Unit,
) : RecyclerView.Adapter<RecAdapter.VH>() {

    private var items: List<Recording> = emptyList()

    /** Mantiene el foco si sólo cambian los datos (tamaño, estado). */
    fun update(list: List<Recording>) {
        val same = list.map { it.id } == items.map { it.id }
        items = list
        if (same) notifyItemRangeChanged(0, list.size, "u") else notifyDataSetChanged()
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val logo: ImageView = v.findViewById(R.id.rc_logo)
        val title: TextView = v.findViewById(R.id.rc_title)
        val info: TextView = v.findViewById(R.id.rc_info)
        val state: TextView = v.findViewById(R.id.rc_state)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_recording, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val r = items[position]
        h.title.text = r.title
        h.info.text = describe(r)
        h.logo.load(r.logo) { placeholder(R.drawable.card_placeholder); error(R.drawable.card_placeholder) }
        val (label, color) = when (r.state) {
            "recording" -> if (r.paused) "❚❚ En pausa" to 0xFFFFC24D.toInt() else "● Grabando" to 0xFFFF4757.toInt()
            "scheduled" -> "Programada" to 0xFF4C8DFF.toInt()
            "done" -> "Lista" to 0xFF3DDC97.toInt()
            "stopped" -> "Detenida" to 0xFFFFC24D.toInt()
            else -> "Falló" to 0xFFFF8A80.toInt()
        }
        h.state.text = label
        h.state.setTextColor(color)
        h.itemView.setOnClickListener { onClick(r) }
        h.itemView.setOnLongClickListener { onLong(r); true }
    }

    companion object {
        fun describe(r: Recording): String {
            val f = SimpleDateFormat("EEE d/M HH:mm", Locale("es", "AR"))
            val size = File(r.file).length().takeIf { it > 0 } ?: r.bytes
            val dur = if (r.end > r.start && !r.isScheduled && !r.isActive) Text.time(r.end - r.start) else null
            return listOfNotNull(
                when {
                    r.isScheduled -> "Empieza ${f.format(r.start)}"
                    else -> f.format(r.start)
                },
                if (r.isScheduled) "hasta ${SimpleDateFormat("HH:mm", Locale.getDefault()).format(r.end)}" else dur,
                if (!r.isScheduled && size > 0) Recordings.gb(size) else null,
                r.quality.label.substringBefore(" ("),
                r.error,
            ).joinToString("  ·  ")
        }
    }
}
