package com.mitv.app

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** Abre una película o episodio desde "Seguir viendo" de Google TV, en el punto donde quedó. */
class DeepLinkActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent?.data?.getQueryParameter("u")
        lifecycleScope.launch {
            if (Library.isEmpty) Library.load(this@DeepLinkActivity)
            val entry = url?.let { u -> Library.vod.firstOrNull { it.url == u } ?: UserData.getProgress(this@DeepLinkActivity, u)?.entry }
            if (entry == null) {
                startActivity(Intent(this@DeepLinkActivity, SplashActivity::class.java))
            } else {
                val queue = if (entry.kind == Kind.SERIES) Library.showOf(entry)?.episodes ?: listOf(entry) else listOf(entry)
                Launcher.play(this@DeepLinkActivity, entry, queue, UserData.getProgress(this@DeepLinkActivity, entry.url)?.pos ?: 0)
            }
            finish()
        }
    }
}
