package com.mitv.app

import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Pantalla de carga: muestra el logo mientras se cargan las listas. */
class SplashActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)
        findViewById<TextView>(R.id.splash_version).text = "v" + BuildConfig.VERSION_NAME
        val status = findViewById<TextView>(R.id.splash_status)

        lifecycleScope.launch {
            status.text = getString(R.string.loading)
            // Si alguna lista tarda mucho, entramos igual y sigue cargando adentro
            withTimeoutOrNull(12_000) { Library.load(this@SplashActivity) }
            delay(300)
            startActivity(Intent(this@SplashActivity, HomeActivity::class.java))
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
            finish()
        }
    }
}
