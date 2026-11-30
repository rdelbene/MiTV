package com.mitv.app

import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_TITLE = "title"
    }

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var url: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        playerView = findViewById(R.id.player_view)
        url = intent.getStringExtra(EXTRA_URL) ?: run { finish(); return }
    }

    override fun onStart() {
        super.onStart()
        if (::url.isInitialized) initPlayer()
    }

    override fun onStop() {
        releasePlayer()
        super.onStop()
    }

    private fun initPlayer() {
        val builder = MediaItem.Builder()
            .setUri(url)
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(intent.getStringExtra(EXTRA_TITLE)).build()
            )
        // Muchas listas IPTV no terminan en .m3u8: le damos una pista al reproductor
        val lower = url.lowercase()
        when {
            "m3u8" in lower -> builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            ".mpd" in lower -> builder.setMimeType(MimeTypes.APPLICATION_MPD)
        }

        val p = ExoPlayer.Builder(this).build()
        playerView.player = p
        p.setMediaItem(builder.build(), Sources.getPosition(this, url))
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(
                    this@PlayerActivity,
                    "No se pudo reproducir: ${error.errorCodeName}",
                    Toast.LENGTH_LONG
                ).show()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) Sources.clearPosition(this@PlayerActivity, url)
            }
        })
        p.playWhenReady = true
        p.prepare()
        player = p
        playerView.requestFocus()
    }

    private fun releasePlayer() {
        player?.let { p ->
            // Guarda por dónde ibas (sólo películas/episodios, no TV en vivo)
            val duration = p.duration
            if (!p.isCurrentMediaItemLive && duration != C.TIME_UNSET) {
                val pos = p.currentPosition
                if (pos > 10_000 && pos < duration - 30_000) Sources.savePosition(this, url, pos)
                else Sources.clearPosition(this, url)
            }
            p.release()
        }
        player = null
        playerView.player = null
    }
}
