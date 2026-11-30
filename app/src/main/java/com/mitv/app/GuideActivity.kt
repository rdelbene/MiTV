package com.mitv.app

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.launch

/** Guía de canales: qué están dando ahora y qué sigue en cada canal. */
class GuideActivity : AppCompatActivity() {

    private lateinit var adapter: GuideAdapter
    private lateinit var status: TextView
    private lateinit var btnAll: Button
    private lateinit var btnFav: Button
    private lateinit var btnWithInfo: Button
    private var filter = "all"
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 60_000) }
    }
    private val epgListener: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_guide)

        status = findViewById(R.id.guide_status)
        btnAll = findViewById(R.id.btn_guide_all)
        btnFav = findViewById(R.id.btn_guide_fav)
        btnWithInfo = findViewById(R.id.btn_guide_info)

        adapter = GuideAdapter(
            onClick = { e, list -> Launcher.play(this, e, list, 0) },
            onLongClick = { e ->
                val fav = UserData.toggleFav(this, e.key)
                Toast.makeText(this, if (fav) "★ Agregado a favoritos" else "Quitado de favoritos", Toast.LENGTH_SHORT).show()
                refresh()
            },
            isFav = { UserData.isFav(this, it.key) },
        )
        findViewById<RecyclerView>(R.id.guide_list).apply {
            layoutManager = LinearLayoutManager(this@GuideActivity)
            adapter = this@GuideActivity.adapter
        }

        btnAll.setOnClickListener { filter = "all"; refresh() }
        btnFav.setOnClickListener { filter = "fav"; refresh() }
        btnWithInfo.setOnClickListener { filter = "info"; refresh() }

        Epg.addListener(epgListener)
        lifecycleScope.launch {
            if (Library.isEmpty) Library.load(this@GuideActivity)
            if (Epg.state == Epg.State.NONE || Epg.state == Epg.State.ERROR) Library.startEpg(this@GuideActivity)
            if (UserData.favorites(this@GuideActivity, Library.live).isNotEmpty()) filter = "fav"
            refresh()
            findViewById<RecyclerView>(R.id.guide_list).requestFocus()
        }
    }

    override fun onResume() {
        super.onResume()
        handler.postDelayed(tick, 60_000)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    override fun onDestroy() {
        Epg.removeListener(epgListener)
        super.onDestroy()
    }

    private fun refresh() {
        btnAll.isActivated = filter == "all"
        btnFav.isActivated = filter == "fav"
        btnWithInfo.isActivated = filter == "info"
        val list = when (filter) {
            "fav" -> UserData.favorites(this, Library.live)
            "info" -> Library.live.filter { Epg.programmes(it).isNotEmpty() }
            else -> Library.live
        }
        adapter.submit(list)
        status.text = when {
            Epg.state == Epg.State.LOADING -> Epg.message
            filter == "fav" && list.isEmpty() -> "No tenés canales favoritos. Mantené apretado OK sobre un canal para agregarlo."
            else -> Epg.message.ifEmpty { "${list.size} canales" }
        }
    }
}

class GuideAdapter(
    private val onClick: (MediaEntry, List<MediaEntry>) -> Unit,
    private val onLongClick: (MediaEntry) -> Unit,
    private val isFav: (MediaEntry) -> Boolean,
) : RecyclerView.Adapter<GuideAdapter.VH>() {

    private var items: List<MediaEntry> = emptyList()

    fun submit(list: List<MediaEntry>) {
        items = list
        notifyDataSetChanged()
    }

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val logo: ImageView = view.findViewById(R.id.g_logo)
        val name: TextView = view.findViewById(R.id.g_name)
        val now: TextView = view.findViewById(R.id.g_now)
        val bar: ProgressBar = view.findViewById(R.id.g_progress)
        val next: TextView = view.findViewById(R.id.g_next)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_guide, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val e = items[position]
        holder.name.text = "${position + 1}  " + (if (isFav(e)) "★ " else "") + e.name
        holder.logo.load(e.logo) {
            placeholder(R.drawable.card_placeholder)
            error(R.drawable.card_placeholder)
        }
        val (now, next) = Epg.nowNext(e)
        if (now != null) {
            holder.now.text = "Ahora  ${now.range()}   ${now.title}"
            holder.bar.visibility = View.VISIBLE
            holder.bar.progress = now.progress()
        } else {
            holder.now.text = "Sin información de programación"
            holder.bar.visibility = View.INVISIBLE
        }
        holder.next.text = next?.let { "Después  ${it.range()}   ${it.title}" } ?: ""
        holder.next.visibility = if (next == null) View.GONE else View.VISIBLE
        holder.itemView.setOnClickListener { onClick(e, items) }
        holder.itemView.setOnLongClickListener { onLongClick(e); true }
    }
}
