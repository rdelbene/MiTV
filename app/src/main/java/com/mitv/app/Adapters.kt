package com.mitv.app

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.RecyclerView
import coil.load

/** Ítem de la columna izquierda. action = abre otra pantalla (buscar, guía). */
data class Section(val id: String, val label: String, val action: Boolean = false)

class SectionAdapter(
    private val onSelected: (Section) -> Unit,
    private val onAction: (Section) -> Unit,
) : RecyclerView.Adapter<SectionAdapter.VH>() {

    private var items: List<Section> = emptyList()
    var selected = -1; private set

    fun submit(list: List<Section>, select: Int) {
        items = list
        selected = select
        notifyDataSetChanged()
    }

    class VH(val text: TextView) : RecyclerView.ViewHolder(text)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(
            LayoutInflater.from(parent.context)
                .inflate(R.layout.item_category, parent, false) as TextView
        )

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val s = items[position]
        holder.text.text = s.label
        holder.text.isActivated = position == selected
        val choose = {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION && pos != selected) {
                val old = selected
                selected = pos
                if (old >= 0) notifyItemChanged(old)
                notifyItemChanged(pos)
                onSelected(items[pos])
            }
        }
        // Las categorías se muestran con sólo pasar por encima; las acciones necesitan OK
        holder.text.setOnFocusChangeListener { _, hasFocus -> if (hasFocus && !s.action) choose() }
        holder.text.setOnClickListener { if (s.action) onAction(s) else choose() }
    }
}

/** Grilla de canales / películas / episodios. */
class CardAdapter(
    private val onClick: (MediaEntry, List<MediaEntry>) -> Unit,
    private val onLongClick: (MediaEntry) -> Unit,
    private val isFav: (MediaEntry) -> Boolean,
    private val subtitle: (MediaEntry) -> String?,
    private val progress: (MediaEntry) -> Int?,
) : RecyclerView.Adapter<CardAdapter.VH>() {

    var items: List<MediaEntry> = emptyList(); private set

    fun submit(list: List<MediaEntry>) {
        items = list
        notifyDataSetChanged()
    }

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val image: ImageView = view.findViewById(R.id.card_image)
        val name: TextView = view.findViewById(R.id.card_name)
        val sub: TextView = view.findViewById(R.id.card_sub)
        val bar: ProgressBar = view.findViewById(R.id.card_progress)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_card, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val e = items[position]
        holder.name.text = (if (isFav(e)) "★ " else "") + e.name
        val sub = subtitle(e)
        holder.sub.text = sub
        holder.sub.visibility = if (sub.isNullOrBlank()) View.GONE else View.VISIBLE
        val pr = progress(e)
        holder.bar.visibility = if (pr == null) View.INVISIBLE else View.VISIBLE
        holder.bar.progress = pr ?: 0
        holder.image.load(e.logo) {
            crossfade(true)
            placeholder(R.drawable.card_placeholder)
            error(R.drawable.card_placeholder)
        }
        holder.itemView.setOnClickListener { onClick(e, items) }
        holder.itemView.setOnLongClickListener {
            onLongClick(e)
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) notifyItemChanged(pos)
            true
        }
        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            val s = if (hasFocus) 1.08f else 1f
            v.animate().scaleX(s).scaleY(s).setDuration(120).start()
        }
    }

    companion object {
        /** Adaptador estándar: OK abre, mantener OK = favorito, muestra guía o progreso. */
        fun standard(act: AppCompatActivity, onFavChanged: () -> Unit): CardAdapter = CardAdapter(
            onClick = { e, list -> Launcher.open(act, e, list, onFavChanged) },
            onLongClick = { e ->
                val fav = UserData.toggleFav(act, e.key)
                Toast.makeText(
                    act,
                    if (fav) "★ Agregado a favoritos" else "Quitado de favoritos",
                    Toast.LENGTH_SHORT
                ).show()
                onFavChanged()
            },
            isFav = { UserData.isFav(act, it.key) },
            subtitle = { e ->
                if (e.isLive) Epg.nowNext(e).first?.title
                else UserData.getProgress(act, e.url)?.let { "Quedaste en ${Text.time(it.pos)}" }
                    ?: if (e.kind == Kind.SERIES) e.group else null
            },
            progress = { e ->
                if (e.isLive) Epg.nowNext(e).first?.progress()
                else UserData.getProgress(act, e.url)?.percent
            },
        )
    }
}
