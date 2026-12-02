package com.mitv.app

import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Guía en grilla: canales en filas y horarios en columnas.
 * ◀ ▶ recorren los programas; en el borde, la grilla avanza o retrocede una hora.
 * OK sobre lo que están dando ahora abre el canal.
 */
class GuideActivity : BaseActivity() {

    private lateinit var rows: RecyclerView
    private lateinit var header: LinearLayout
    private lateinit var status: TextView
    private lateinit var infoTitle: TextView
    private lateinit var infoTime: TextView
    private lateinit var infoDesc: TextView
    private lateinit var btnAll: Button
    private lateinit var btnFav: Button
    private lateinit var btnInfo: Button
    private val adapter = GridAdapter()

    private var filter = "info"
    private var windowStart = 0L
    private var windowLen = 3 * HOUR
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { adapter.notifyDataSetChanged(); handler.postDelayed(this, 60_000) }
    }
    private val epgListener: () -> Unit = { refresh() }

    companion object {
        private const val HOUR = 3_600_000L
        private const val SLOT = 30 * 60_000L
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_guide)
        rows = findViewById(R.id.guide_rows)
        header = findViewById(R.id.guide_header)
        status = findViewById(R.id.guide_status)
        infoTitle = findViewById(R.id.guide_info_title)
        infoTime = findViewById(R.id.guide_info_time)
        infoDesc = findViewById(R.id.guide_info_desc)
        btnAll = findViewById(R.id.btn_guide_all)
        btnFav = findViewById(R.id.btn_guide_fav)
        btnInfo = findViewById(R.id.btn_guide_info)

        if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) windowLen = 90 * 60_000L
        resetWindow()

        rows.layoutManager = LinearLayoutManager(this)
        rows.adapter = adapter
        btnAll.setOnClickListener { filter = "all"; refresh() }
        btnFav.setOnClickListener { filter = "fav"; refresh() }
        btnInfo.setOnClickListener { filter = "info"; refresh() }
        findViewById<Button>(R.id.btn_guide_prev).setOnClickListener { shift(-HOUR) }
        findViewById<Button>(R.id.btn_guide_next).setOnClickListener { shift(+HOUR) }
        findViewById<Button>(R.id.btn_guide_now).setOnClickListener { resetWindow(); refresh() }
        findViewById<Button>(R.id.btn_guide_search).setOnClickListener { TileFactory.startSearch(this) }

        Epg.addListener(epgListener)
        lifecycleScope.launch {
            if (Library.isEmpty) Library.load(this@GuideActivity)
            if (Epg.state == Epg.State.NONE || Epg.state == Epg.State.ERROR) Library.startEpg(this@GuideActivity)
            val live = Library.visibleLive(this@GuideActivity)
            filter = when {
                UserData.favorites(this@GuideActivity, live).any { Epg.programmes(it).isNotEmpty() } -> "fav"
                live.any { Epg.programmes(it).isNotEmpty() } -> "info"
                else -> "all"
            }
            refresh()
            rows.post { focusRow(0, start = true) }
        }
    }

    override fun onResume() { super.onResume(); handler.postDelayed(tick, 60_000) }
    override fun onPause() { handler.removeCallbacks(tick); super.onPause() }
    override fun onDestroy() { Epg.removeListener(epgListener); super.onDestroy() }

    private fun resetWindow() {
        windowStart = (System.currentTimeMillis() / SLOT) * SLOT
    }

    private fun channels(): List<MediaEntry> {
        val live = Library.visibleLive(this)
        return when (filter) {
            "fav" -> UserData.favorites(this, live)
            "info" -> live.filter { Epg.programmes(it).isNotEmpty() }
            else -> live
        }
    }

    private fun refresh() {
        btnAll.isActivated = filter == "all"
        btnFav.isActivated = filter == "fav"
        btnInfo.isActivated = filter == "info"
        val list = channels()
        adapter.submit(list)
        buildHeader()
        status.text = when {
            Epg.state == Epg.State.LOADING -> Epg.message
            filter == "fav" && list.isEmpty() -> "No tenés canales favoritos. Mantené apretado OK sobre un canal para agregarlo."
            filter == "info" && list.isEmpty() -> Epg.message.ifEmpty { "Ningún canal tiene guía todavía." }
            else -> "${list.size} canales  ·  " + Epg.message
        }
    }

    private fun buildHeader() {
        header.removeAllViews()
        val f = SimpleDateFormat("HH:mm", Locale.getDefault())
        var t = windowStart
        while (t < windowStart + windowLen) {
            header.addView(TextView(this).apply {
                text = f.format(t)
                setTextColor(getColor(R.color.text_dim))
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            t += SLOT
        }
        val day = SimpleDateFormat("EEEE d", Locale("es", "AR")).format(windowStart)
        findViewById<TextView>(R.id.guide_day).text = day.replaceFirstChar { it.uppercase() }
    }

    private fun shift(delta: Long) {
        val min = (System.currentTimeMillis() / SLOT) * SLOT - 2 * HOUR
        val max = System.currentTimeMillis() + 30 * HOUR
        windowStart = (windowStart + delta).coerceIn(min, max)
        adapter.notifyDataSetChanged()
        buildHeader()
    }

    /** Pone el foco en una celda de la fila: la primera (start) o la última. */
    private fun focusRow(row: Int, start: Boolean) {
        rows.scrollToPosition(row)
        rows.post {
            val holder = rows.findViewHolderForAdapterPosition(row) as? GridAdapter.VH ?: return@post
            val cells = holder.cells
            if (cells.childCount == 0) return@post
            cells.getChildAt(if (start) 0 else cells.childCount - 1).requestFocus()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val v = currentFocus
            val tag = v?.tag as? CellTag
            if (tag != null) {
                val parent = v.parent as ViewGroup
                val idx = parent.indexOfChild(v)
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && idx == parent.childCount - 1) {
                    shift(+HOUR); focusRow(tag.row, start = true); return true
                }
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && idx == 0) {
                    val before = windowStart
                    shift(-HOUR)
                    if (windowStart != before) { focusRow(tag.row, start = false); return true }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun showInfo(t: CellTag) {
        val p = t.programme
        if (p == null) {
            infoTitle.text = t.channel.name
            infoTime.text = "Sin información de programación"
            infoDesc.text = ""
            return
        }
        val now = System.currentTimeMillis()
        val state = when {
            p.start <= now && p.stop > now -> "  ·  EN VIVO (${p.progress()}%)"
            p.stop <= now -> "  ·  ya terminó"
            else -> ""
        }
        infoTitle.text = p.title
        infoTime.text = "${t.channel.name}  ·  ${p.range()}$state"
        infoDesc.text = p.desc.orEmpty()
    }

    private fun onCellClick(t: CellTag) {
        val now = System.currentTimeMillis()
        val p = t.programme
        if (p == null || (p.start <= now && p.stop > now) || p.stop <= now) {
            Launcher.play(this, t.channel, adapter.items, 0)
        } else {
            // Programa futuro: recordatorio
            val f = SimpleDateFormat("HH:mm", Locale.getDefault())
            val r = Reminders.Reminder(t.channel.key, t.channel.name, p.title, p.start)
            val has = Reminders.has(this, r.channelKey, r.start)
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setCustomTitle(menuTitle(this, p.title, "${t.channel.name}  ·  empieza a las ${f.format(p.start)}"))
                .setItems(arrayOf(if (has) "Quitar recordatorio" else "Recordarme cuando empiece", "Programar grabación")) { _, which ->
                    if (which == 1) { RecordUi.scheduleProgramme(this, t.channel, p); return@setItems }
                    if (has) {
                        Reminders.remove(this, r)
                        Toast.makeText(this, "Recordatorio quitado", Toast.LENGTH_SHORT).show()
                    } else {
                        Reminders.add(this, r)
                        if (android.os.Build.VERSION.SDK_INT >= 33) {
                            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
                        }
                        Toast.makeText(this, "Te aviso a las ${f.format(p.start)}", Toast.LENGTH_SHORT).show()
                    }
                    adapter.notifyItemChanged(t.row)
                }.show()
        }
    }

    private fun onCellLong(t: CellTag) {
        val cell = currentFocus
        val idx = (cell?.parent as? ViewGroup)?.indexOfChild(cell) ?: 0
        ChannelMenu.show(this, t.channel) {
            adapter.notifyItemChanged(t.row)
            // Volver a poner el foco en la misma celda
            rows.post {
                val h = rows.findViewHolderForAdapterPosition(t.row) as? GridAdapter.VH ?: return@post
                h.cells.getChildAt(idx.coerceAtMost(h.cells.childCount - 1))?.requestFocus()
            }
        }
    }

    class CellTag(val row: Int, val channel: MediaEntry, val programme: Programme?)

    inner class GridAdapter : RecyclerView.Adapter<GridAdapter.VH>() {
        var items: List<MediaEntry> = emptyList(); private set

        fun submit(list: List<MediaEntry>) { items = list; notifyDataSetChanged() }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val logo: ImageView = v.findViewById(R.id.gr_logo)
            val name: TextView = v.findViewById(R.id.gr_name)
            val cells: LinearLayout = v.findViewById(R.id.gr_cells)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_guide_row, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val e = items[position]
            h.name.text = "${position + 1}  " + (if (UserData.isFav(this@GuideActivity, e.key)) "• " else "") + e.name
            h.logo.load(e.logo) { placeholder(R.drawable.card_placeholder); error(R.drawable.card_placeholder) }
            h.cells.removeAllViews()

            val ws = windowStart
            val we = windowStart + windowLen
            val now = System.currentTimeMillis()
            val progs = Epg.programmes(e).filter { it.stop > ws && it.start < we }
            var cursor = ws
            val inflater = LayoutInflater.from(h.itemView.context)
            fun addCell(start: Long, end: Long, p: Programme?) {
                if (end <= start) return
                val cell = inflater.inflate(R.layout.item_guide_cell, h.cells, false) as TextView
                cell.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, (end - start).toFloat())
                cell.text = p?.title ?: if (progs.isEmpty()) "Sin guía  ·  OK para ver el canal" else "—"
                // Campanita en los programas con recordatorio
                val bell = p != null && Reminders.has(this@GuideActivity, e.key, p.start)
                cell.setCompoundDrawablesRelativeWithIntrinsicBounds(if (bell) R.drawable.ic_clock else 0, 0, 0, 0)
                cell.compoundDrawablePadding = (6 * resources.displayMetrics.density).toInt()
                cell.gravity = Gravity.CENTER_VERTICAL
                cell.isActivated = p != null && p.start <= now && p.stop > now
                val tag = CellTag(position, e, p)
                cell.tag = tag
                cell.setOnFocusChangeListener { _, has -> if (has) showInfo(tag) }
                cell.setOnClickListener { onCellClick(tag) }
                cell.setOnLongClickListener { onCellLong(tag); true }
                h.cells.addView(cell)
            }
            for (p in progs) {
                val s = maxOf(p.start, ws)
                if (s > cursor) addCell(cursor, s, null)
                val end = minOf(p.stop, we)
                addCell(maxOf(s, cursor), end, p)
                cursor = maxOf(cursor, end)
            }
            if (cursor < we) addCell(cursor, we, null)
        }
    }
}
