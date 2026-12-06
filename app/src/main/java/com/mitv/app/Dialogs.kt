package com.mitv.app

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.widget.TextView

/**
 * Título de dos líneas para menús con opciones.
 * (En Android, si un menú lleva texto descriptivo, la lista de opciones no se muestra;
 *  por eso la aclaración va dentro del título.)
 */
fun menuTitle(ctx: Context, title: String, subtitle: String?): TextView {
    val sb = SpannableStringBuilder(title)
    sb.setSpan(StyleSpan(Typeface.BOLD), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    sb.setSpan(RelativeSizeSpan(1.2f), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    if (!subtitle.isNullOrBlank()) {
        val start = sb.length + 1
        sb.append("\n").append(subtitle)
        sb.setSpan(ForegroundColorSpan(0xFF9AA3B2.toInt()), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(RelativeSizeSpan(0.85f), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    val pad = (20 * ctx.resources.displayMetrics.density).toInt()
    return TextView(ctx).apply {
        text = sb
        setTextColor(0xFFF2F4F8.toInt())
        textSize = 16f
        setPadding(pad, pad, pad, pad / 2)
    }
}


/** Lista de canales para elegir uno; arranca posicionada en [selected] y marca los de [marked]. */
fun pickChannel(
    act: android.app.Activity, title: String, list: List<MediaEntry>, selected: MediaEntry?,
    marked: Set<MediaEntry> = emptySet(), onPick: (MediaEntry) -> Unit,
) {
    if (list.isEmpty()) return
    val names = list.map { (if (it in marked) "▣  " else "     ") + it.name }
    val start = list.indexOf(selected).coerceAtLeast(0)
    val d = androidx.appcompat.app.AlertDialog.Builder(act)
        .setCustomTitle(menuTitle(act, title, if (marked.isNotEmpty()) "▣ = ya está en pantalla" else null))
        .setSingleChoiceItems(names.toTypedArray(), start) { dlg, i -> dlg.dismiss(); onPick(list[i]) }
        .setNegativeButton("Cancelar", null)
        .create()
    d.setOnShowListener { d.listView.setSelection(start); d.listView.requestFocus() }
    d.show()
}
