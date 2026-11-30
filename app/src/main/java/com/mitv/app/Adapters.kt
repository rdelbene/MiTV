package com.mitv.app

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load

/** Columna izquierda: categorías (group-title de la lista). */
class CategoryAdapter(
    private val onSelected: (String) -> Unit,
) : RecyclerView.Adapter<CategoryAdapter.VH>() {

    private var items: List<String> = emptyList()
    private var selected = 0

    fun submit(list: List<String>) {
        items = list
        selected = 0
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
        val name = items[position]
        holder.text.text = name
        holder.text.isActivated = position == selected
        val choose = {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION && pos != selected) {
                val old = selected
                selected = pos
                notifyItemChanged(old)
                notifyItemChanged(pos)
                onSelected(items[pos])
            }
        }
        // Con el control remoto basta con pasar por encima de la categoría
        holder.text.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) choose() }
        holder.text.setOnClickListener { choose() }
    }
}

/** Grilla derecha: canales, películas o episodios. */
class CardAdapter(
    private val onClick: (MediaEntry) -> Unit,
) : RecyclerView.Adapter<CardAdapter.VH>() {

    private var items: List<MediaEntry> = emptyList()

    fun submit(list: List<MediaEntry>) {
        items = list
        notifyDataSetChanged()
    }

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val image: ImageView = view.findViewById(R.id.card_image)
        val name: TextView = view.findViewById(R.id.card_name)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_card, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val entry = items[position]
        holder.name.text = entry.name
        holder.image.load(entry.logo) {
            crossfade(true)
            placeholder(R.drawable.card_placeholder)
            error(R.drawable.card_placeholder)
        }
        holder.itemView.setOnClickListener { onClick(entry) }
        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            val s = if (hasFocus) 1.08f else 1f
            v.animate().scaleX(s).scaleY(s).setDuration(120).start()
        }
    }
}
