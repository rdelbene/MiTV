package com.mitv.app

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/** Ítem de la columna izquierda. action = abre otra pantalla (buscar, guía). */
data class Section(val id: String, val label: String, val action: Boolean = false, val icon: Int? = null)

class SectionAdapter(
    private val onSelected: (Section) -> Unit,
    private val onAction: (Section) -> Unit,
    /** true = chips horizontales (celular en vertical). */
    private val chips: Boolean = false,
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
                .inflate(if (chips) R.layout.item_chip else R.layout.item_category, parent, false) as TextView
        )

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val s = items[position]
        holder.text.text = s.label
        holder.text.setCompoundDrawablesRelativeWithIntrinsicBounds(s.icon ?: 0, 0, 0, 0)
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
