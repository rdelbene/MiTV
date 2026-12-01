package com.mitv.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

/**
 * Búsqueda por voz: abre el reconocimiento de voz de Google (el mismo del control)
 * y devuelve lo que dijiste. Registrar en onCreate (antes de que la pantalla arranque).
 */
class Voice(private val act: AppCompatActivity, onResult: (String) -> Unit) {
    private val launcher: ActivityResultLauncher<Intent> =
        act.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val text = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!text.isNullOrBlank()) onResult(text)
        }

    fun listen() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-AR")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Decí un canal, una película o una serie")
        try {
            launcher.launch(i)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(act, "Este equipo no tiene reconocimiento de voz", Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        /** Si lo dicho coincide con un canal, lo abre directo; si no, muestra resultados. */
        fun handle(act: AppCompatActivity, text: String) {
            val q = Text.norm(text.removePrefix("poner ").removePrefix("pone ").removePrefix("ver "))
            val live = Library.visibleLive(act)
            val exact = live.filter { Text.norm(it.name) == q }
            if (exact.size == 1) {
                Toast.makeText(act, exact[0].name, Toast.LENGTH_SHORT).show()
                Launcher.play(act, exact[0], live, 0)
                return
            }
            act.startActivity(Intent(act, SearchActivity::class.java).putExtra(SearchActivity.EXTRA_QUERY, text))
        }
    }
}
