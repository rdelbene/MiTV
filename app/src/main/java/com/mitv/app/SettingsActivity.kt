package com.mitv.app

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * Pantalla para pegar las URLs de tus listas M3U (una por línea).
 * Tip: para escribir cómodo, usá el teclado del celular desde la app Google TV.
 */
class SettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        val input = findViewById<EditText>(R.id.sources_input)
        input.setText(Sources.getList(this).joinToString("\n"))

        findViewById<Button>(R.id.btn_save).setOnClickListener {
            Sources.saveList(this, input.text.toString())
            Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
            finish()
        }
        findViewById<Button>(R.id.btn_demo).setOnClickListener {
            input.setText(Sources.DEMO)
        }
    }
}
