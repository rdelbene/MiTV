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
        val state = when {
            Health.isDead(e) -> "⚠ Figuraba sin señal en la última revisión"
            e.urls.size > 1 -> "${e.urls.size} señales disponibles"
            else -> e.group
        }
        val opts = arrayOf(
            if (fav) "☆  Quitar de favoritos" else "★  Agregar a favoritos",
            "🩺  Probar si funciona",
            "🔎  Buscar señal nueva para este canal (máx. 45 s)",
        )
        AlertDialog.Builder(act)
            .setTitle(e.name)
            .setMessage(state)
            .setItems(opts) { _, w ->
                when (w) {
                    0 -> {
                        val now = UserData.toggleFav(act, e.key)
                        toast(act, if (now) "★ Agregado a favoritos" else "Quitado de favoritos")
                        onChanged()
                    }
                    1 -> test(act, e, onChanged)
                    2 -> search(act, e, onChanged)
                }
            }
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
                        if (ok > 0) "✓ Funciona ($ok de ${e.urls.size} señales responden)."
                        else "⚠ Ninguna señal responde ahora.\n\n¿Buscar una señal nueva para este canal?"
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
