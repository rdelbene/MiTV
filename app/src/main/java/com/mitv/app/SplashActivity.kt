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
class SplashActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)
        findViewById<TextView>(R.id.splash_version).text = "v" + BuildConfig.VERSION_NAME
        val status = findViewById<TextView>(R.id.splash_status)

        lifecycleScope.launch {
            status.text = getString(R.string.loading)
            // Si alguna lista tarda mucho, entramos igual y sigue cargando adentro
            // Con listas guardadas abre al instante; si es la primera vez, las descarga
            withTimeoutOrNull(12_000) { Library.load(this@SplashActivity) }
            delay(300)
            val next = if (Profiles.all(this@SplashActivity).size > 1) ProfilesActivity::class.java else HomeActivity::class.java
            startActivity(Intent(this@SplashActivity, next))
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
            finish()
        }
    }
}
