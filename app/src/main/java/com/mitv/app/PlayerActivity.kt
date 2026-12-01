package com.mitv.app

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load

/**
 * Reproductor.
 *  Canales:  ▲ / ▼ o CH+ / CH-  → cambiar de canal sin salir
 *            OK                 → lista de canales (mantener OK = favorito)
 *            ◀ / ▶              → info del canal y qué están dando
 *  Pelis/series: controles normales; CH+ / CH- → episodio siguiente / anterior.
 */
class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_START = "start"
    }

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var banner: View
    private lateinit var bnLogo: android.widget.ImageView
    private lateinit var bnNum: TextView
    private lateinit var bnTitle: TextView
    private lateinit var bnFav: View
    private lateinit var bnNow: TextView
    private lateinit var bnProgress: android.widget.ProgressBar
    private lateinit var bnNext: TextView
    private lateinit var bnHint: TextView
    private lateinit var listPanel: View
    private lateinit var channelList: RecyclerView
    private lateinit var listAdapter: ChannelRowAdapter

    private var urlIndex = 0
    private var firstStart = true
    private val handler = Handler(Looper.getMainLooper())
    private val hideBanner = Runnable { banner.visibility = View.GONE }

    private val current get() = PlayerQueue.current

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val first = PlayerQueue.current ?: run { finish(); return }
        urlIndex = Health.bestIndex(first)
        setContentView(R.layout.activity_player)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        playerView = findViewById(R.id.player_view)
        banner = findViewById(R.id.banner)
        bnLogo = findViewById(R.id.bn_logo)
        bnNum = findViewById(R.id.bn_num)
        bnTitle = findViewById(R.id.bn_title)
        bnFav = findViewById(R.id.bn_fav)
        bnNow = findViewById(R.id.bn_now)
        bnProgress = findViewById(R.id.bn_progress)
        bnNext = findViewById(R.id.bn_next)
        bnHint = findViewById(R.id.bn_hint)
        listPanel = findViewById(R.id.list_panel)
        channelList = findViewById(R.id.channel_list)

        listAdapter = ChannelRowAdapter(
            onClick = { i -> hideList(); switchTo(i) },
            onLongClick = { e -> ChannelMenu.show(this, e) { listAdapter.notifyDataSetChanged() } },
            isFav = { UserData.isFav(this, it.key) },
            isCurrent = { it == PlayerQueue.index },
        )
        channelList.layoutManager = LinearLayoutManager(this)
        channelList.adapter = listAdapter
    }

    override fun onStart() {
        super.onStart()
        if (current == null) return
        val p = ExoPlayer.Builder(this).build()
        p.addListener(listener)
        playerView.player = p
        player = p
        val start = if (firstStart) intent.getLongExtra(EXTRA_START, 0L) else resumePos()
        firstStart = false
        prepare(start)
    }

    override fun onStop() {
        saveProgress()
        player?.release()
        player = null
        if (::playerView.isInitialized) playerView.player = null
        handler.removeCallbacksAndMessages(null)
        super.onStop()
    }

    private fun resumePos(): Long {
        val e = current ?: return 0
        return if (e.isLive) 0 else UserData.getProgress(this, e.url)?.pos ?: 0
    }

    // ---------- Reproducción ----------

    private var prepareToken = 0

    private fun prepare(startPos: Long) {
        val e = current ?: return
        if (player == null) return
        val raw = e.urls[urlIndex.coerceIn(0, e.urls.size - 1)]
        val token = ++prepareToken
        if (!Archive.isArchive(raw)) {
            startMedia(e, raw, startPos); return
        }
        // Internet Archive: buscamos el archivo de video recién ahora
        player?.stop()
        fillBanner(e)
        bnNow.text = "Cargando…"
        banner.visibility = View.VISIBLE
        handler.removeCallbacks(hideBanner)
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Archive.resolve(raw) } }
            if (token != prepareToken || player == null) return@launch
            r.onSuccess { startMedia(e, it, startPos) }
                .onFailure { toast("No se pudo abrir: ${it.message}"); showBanner() }
        }
    }

    private fun startMedia(e: MediaEntry, url: String, startPos: Long) {
        val p = player ?: return
        val builder = MediaItem.Builder()
            .setUri(url)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(e.title).build())
        val lower = url.lowercase()
        when {
            "m3u8" in lower -> builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            ".mpd" in lower -> builder.setMimeType(MimeTypes.APPLICATION_MPD)
        }
        if (e.isLive) UserData.addRecentChannel(this, e)
        playerView.useController = !e.isLive
        if (e.isLive) playerView.hideController()
        p.setMediaItem(builder.build(), startPos)
        p.prepare()
        p.playWhenReady = true
        playerView.requestFocus()
        showBanner()
    }

    private fun switchTo(index: Int) {
        if (index == PlayerQueue.index || index !in PlayerQueue.items.indices) return
        saveProgress()
        PlayerQueue.index = index
        urlIndex = PlayerQueue.current?.let { Health.bestIndex(it) } ?: 0
        prepare(resumePos())
    }

    private fun zap(delta: Int) {
        val size = PlayerQueue.items.size
        if (size <= 1) return
        switchTo((PlayerQueue.index + delta).mod(size))
    }

    private fun saveProgress() {
        val p = player ?: return
        val e = current ?: return
        if (e.isLive || p.isCurrentMediaItemLive) return
        val duration = p.duration
        if (duration == C.TIME_UNSET) return
        UserData.saveProgress(this, e, p.currentPosition, duration)
    }

    private val listener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            val e = current ?: return
            if (urlIndex < e.urls.size - 1) {
                // Canal duplicado: probamos la otra señal
                urlIndex++
                toast("Señal caída, probando alternativa ${urlIndex + 1} de ${e.urls.size}…")
                prepare(0)
            } else {
                toast("No se pudo reproducir \"${e.name}\" (${error.errorCodeName})")
                showBanner()
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state != Player.STATE_ENDED) return
            val e = current ?: return
            if (e.isLive) return
            UserData.clearProgress(this@PlayerActivity, e.url)
            val next = PlayerQueue.items.getOrNull(PlayerQueue.index + 1)
            if (e.kind == Kind.SERIES && next != null && next.kind == Kind.SERIES) {
                toast("Siguiente episodio: ${next.name}")
                switchTo(PlayerQueue.index + 1)
            }
        }
    }

    // ---------- Control remoto ----------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val e = current
        if (e != null && event.action == KeyEvent.ACTION_DOWN) {
            if (listPanel.visibility == View.VISIBLE) {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) { hideList(); return true }
                return super.dispatchKeyEvent(event)
            }
            when (event.keyCode) {
                KeyEvent.KEYCODE_CHANNEL_UP -> { zap(+1); return true }
                KeyEvent.KEYCODE_CHANNEL_DOWN -> { zap(-1); return true }
            }
            if (e.isLive) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> { zap(-1); return true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> { zap(+1); return true }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> { showList(); return true }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_MENU -> { showBanner(); return true }
                }
            }
        }
        if (e != null && e.isLive && event.action == KeyEvent.ACTION_UP &&
            listPanel.visibility != View.VISIBLE &&
            event.keyCode in setOf(
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT
            )
        ) return true
        return super.dispatchKeyEvent(event)
    }

    // ---------- Celular: gestos táctiles ----------
    //  Canales: tocar = lista de canales; deslizar arriba/abajo = cambiar de canal.

    private val gestures by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                showList(); return true
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (kotlin.math.abs(vy) < kotlin.math.abs(vx) || kotlin.math.abs(vy) < 800) return false
                zap(if (vy < 0) +1 else -1)
                return true
            }
        })
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val e = current
        if (e != null && e.isLive && ::listPanel.isInitialized && listPanel.visibility != View.VISIBLE) {
            gestures.onTouchEvent(ev)
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    // ---------- Banner con info y guía ----------

    private fun showBanner() {
        val e = current ?: return
        fillBanner(e)
        banner.visibility = View.VISIBLE
        handler.removeCallbacks(hideBanner)
        handler.postDelayed(hideBanner, 5000)
    }

    /** Logo, número, nombre, programa actual con progreso, el siguiente y una ayuda de teclas. */
    private fun fillBanner(e: MediaEntry) {
        bnLogo.load(Meta.get(e.key)?.poster ?: e.logo) {
            placeholder(R.drawable.card_placeholder); error(R.drawable.card_placeholder)
        }
        bnNum.text = if (PlayerQueue.items.size > 1 && e.isLive) (PlayerQueue.index + 1).toString() else ""
        bnNum.visibility = if (bnNum.text.isEmpty()) View.GONE else View.VISIBLE
        bnTitle.text = e.title
        bnFav.visibility = if (UserData.isFav(this, e.key)) View.VISIBLE else View.GONE
        val touch = playerView.isInTouchMode
        if (e.isLive) {
            val (now, next) = Epg.nowNext(e)
            bnNow.text = when {
                now != null -> "${now.range()}   ${now.title}"
                Health.isDead(e) -> "Sin señal en la última revisión"
                else -> e.group
            }
            bnProgress.visibility = if (now != null) View.VISIBLE else View.GONE
            bnProgress.progress = now?.progress() ?: 0
            bnNext.text = next?.let { "Después   ${it.range()}   ${it.title}" }
                ?: if (e.urls.size > 1) "Señal ${urlIndex + 1} de ${e.urls.size}" else ""
            bnHint.text = if (touch) "Deslizá ↑ ↓ para cambiar de canal  ·  tocá para ver la lista"
            else "▲ ▼  cambiar canal     OK  lista de canales     ◀ ▶  información"
        } else {
            bnNow.text = e.group
            bnProgress.visibility = View.GONE
            bnNext.text = ""
            bnHint.text = if (e.kind == Kind.SERIES && !touch) "CH+ / CH−  episodio siguiente / anterior" else ""
        }
        bnNext.visibility = if (bnNext.text.isEmpty()) View.GONE else View.VISIBLE
        bnHint.visibility = if (bnHint.text.isEmpty()) View.GONE else View.VISIBLE
    }

    // ---------- Lista lateral de canales ----------

    private fun showList() {
        listAdapter.submit(PlayerQueue.items)
        listPanel.visibility = View.VISIBLE
        banner.visibility = View.GONE
        val i = PlayerQueue.index
        (channelList.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(i, 200)
        channelList.post {
            channelList.findViewHolderForAdapterPosition(i)?.itemView?.requestFocus()
                ?: channelList.requestFocus()
        }
    }

    private fun hideList() {
        listPanel.visibility = View.GONE
        playerView.requestFocus()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}

/** Filas de la lista lateral: número, nombre y qué están dando. */
class ChannelRowAdapter(
    private val onClick: (Int) -> Unit,
    private val onLongClick: (MediaEntry) -> Unit,
    private val isFav: (MediaEntry) -> Boolean,
    private val isCurrent: (Int) -> Boolean,
) : RecyclerView.Adapter<ChannelRowAdapter.VH>() {

    private var items: List<MediaEntry> = emptyList()

    fun submit(list: List<MediaEntry>) {
        items = list
        notifyDataSetChanged()
    }

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val name: TextView = view.findViewById(R.id.row_name)
        val now: TextView = view.findViewById(R.id.row_now)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_channel_row, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val e = items[position]
        holder.name.text = buildString {
            append(position + 1).append("  ")
            if (isFav(e)) append("★ ")
            append(e.name)
        }
        val now = Epg.nowNext(e).first
        holder.now.text = now?.let { "${it.range()}  ${it.title}" } ?: e.group
        holder.itemView.isActivated = isCurrent(position)
        holder.itemView.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onClick(pos)
        }
        holder.itemView.setOnLongClickListener {
            onLongClick(e)
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) notifyItemChanged(pos)
            true
        }
    }
}
