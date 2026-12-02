package com.mitv.app

import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlin.concurrent.thread

/**
 * Menú al mantener apretado un canal (en el celular: dejar el dedo; en el TV: mantener OK).
 *  ★ Favorito · 🩺 Probar si funciona · 🔎 Buscar señal nueva
 */
object ChannelMenu {

    fun show(act: AppCompatActivity, e: MediaEntry, onChanged: () -> Unit) {
        val fav = UserData.isFav(act, e.key)
        val num = ChannelPrefs.number(act, e.key)
        val state = listOfNotNull(
            num?.let { "Canal $it" },
            when {
                Health.isDead(e) -> "Sin señal en la última revisión"
                e.urls.size > 1 -> "${e.urls.size} señales disponibles"
                else -> e.group
            },
        ).joinToString("  ·  ")
        val opts = mutableListOf<Pair<String, () -> Unit>>()
        opts += (if (fav) "Quitar de favoritos" else "Agregar a favoritos") to {
            val now = UserData.toggleFav(act, e.key)
            toast(act, if (now) "Agregado a favoritos" else "Quitado de favoritos")
            onChanged()
        }
        if (fav) {
            val favs = UserData.favorites(act, Library.visibleLive(act))
            val i = favs.indexOfFirst { it.key == e.key }
            if (i > 0) opts += "Subir en favoritos" to { ChannelPrefs.moveFavorite(act, favs, e.key, -1); onChanged() }
            if (i in 0 until favs.size - 1) opts += "Bajar en favoritos" to { ChannelPrefs.moveFavorite(act, favs, e.key, +1); onChanged() }
        }
        opts += "Grabar este canal" to { RecordUi.recordLive(act, e) }
        opts += "Probar si funciona" to { test(act, e, onChanged) }
        opts += "Buscar señal nueva (máx. 45 s)" to { search(act, e, onChanged) }
        opts += (if (num != null) "Cambiar número ($num)" else "Asignarle un número") to { numberDialog(act, e, onChanged) }
        opts += "Cambiar nombre" to { renameDialog(act, e, onChanged) }
        opts += "Ocultar este canal" to {
            ChannelPrefs.setHidden(act, e.key, true)
            toast(act, "Canal oculto. Se vuelve a mostrar desde Mi MiTV → Canales.")
            onChanged()
        }
        AlertDialog.Builder(act)
            .setCustomTitle(menuTitle(act, e.name, state))
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .show()
    }

    private fun renameDialog(act: AppCompatActivity, e: MediaEntry, onChanged: () -> Unit) {
        val input = android.widget.EditText(act).apply {
            setText(ChannelPrefs.customName(act, e.key) ?: e.name)
            setSingleLine()
            selectAll()
        }
        AlertDialog.Builder(act).setTitle("Nombre del canal").setView(input)
            .setPositiveButton("Guardar") { _, _ -> ChannelPrefs.rename(act, e.key, input.text.toString()); onChanged() }
            .setNeutralButton("Original") { _, _ -> ChannelPrefs.rename(act, e.key, null); onChanged() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun numberDialog(act: AppCompatActivity, e: MediaEntry, onChanged: () -> Unit) {
        val input = android.widget.EditText(act).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(android.text.InputFilter.LengthFilter(4))
            setText(ChannelPrefs.number(act, e.key)?.toString() ?: "")
            hint = "Ej: 11"
        }
        AlertDialog.Builder(act).setTitle("Número de ${e.name}")
            .setMessage("Con ese número lo elegís desde el control y aparece primero en la lista.")
            .setView(input)
            .setPositiveButton("Guardar") { _, _ ->
                ChannelPrefs.setNumber(act, e.key, input.text.toString().toIntOrNull()?.takeIf { it > 0 }); onChanged()
            }
            .setNeutralButton("Quitar") { _, _ -> ChannelPrefs.setNumber(act, e.key, null); onChanged() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /** Prueba las señales del canal (8 s cada una como máximo). */
    private fun test(act: AppCompatActivity, e: MediaEntry, onChanged: () -> Unit) {
        val dialog = AlertDialog.Builder(act).setTitle(e.name)
            .setMessage("Probando ${e.urls.size} señal(es)…").setCancelable(false).show()
        thread(isDaemon = true) {
            val client = Sources.http.newBuilder()
                .callTimeout(8, java.util.concurrent.TimeUnit.SECONDS).build()
            val ok = e.urls.filter { it.startsWith("http") }.count { Health.probeNow(client, it) }
            act.runOnUiThread {
                dialog.dismiss()
                if (act.isFinishing) return@runOnUiThread
                AlertDialog.Builder(act).setTitle(e.name)
                    .setMessage(
                        if (ok > 0) "Funciona: $ok de ${e.urls.size} señales responden."
                        else "Ninguna señal responde ahora.\n\n¿Buscar una señal nueva para este canal?"
                    )
                    .setPositiveButton(if (ok > 0) "Listo" else "Buscar") { _, _ -> if (ok == 0) search(act, e, onChanged) }
                    .setNegativeButton(if (ok > 0) null else "Cerrar", null)
                    .show()
                onChanged()
            }
        }
    }

    /** Busca señales nuevas sólo para este canal, con progreso y botón para detener. */
    fun search(act: AppCompatActivity, e: MediaEntry?, onChanged: () -> Unit) {
        if (AltFinder.isRunning) { toast(act, "Ya hay una búsqueda en curso"); return }
        if (Health.isRunning) { toast(act, "Esperá a que termine la revisión de canales"); return }
        AltFinder.start(act, e)
        val limit = if (e != null) "Límite: 45 segundos." else "Límite: 3 minutos en total, 20 segundos por canal."
        val dialog = AlertDialog.Builder(act)
            .setTitle(if (e != null) "Buscando señal para ${e.name}" else "Buscando señales nuevas")
            .setMessage("Preparando…")
            .setCancelable(false)
            .setNegativeButton("Detener", null)
            .show()
        val btn = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
        lateinit var listener: () -> Unit
        listener = {
            if (AltFinder.isRunning) {
                dialog.setMessage(AltFinder.progress + "\n\n" + limit)
            } else {
                dialog.setTitle("Listo")
                dialog.setMessage(AltFinder.result)
                btn.text = "Cerrar"
                AltFinder.removeListener(listener)
                onChanged()
            }
        }
        AltFinder.addListener(listener)
        btn.setOnClickListener {
            if (AltFinder.isRunning) { AltFinder.cancel(); btn.text = "Deteniendo…" } else dialog.dismiss()
        }
    }

    private fun toast(act: AppCompatActivity, m: String) = Toast.makeText(act, m, Toast.LENGTH_SHORT).show()
}
