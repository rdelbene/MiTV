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
import androidx.media3.exoplayer.DefaultLoadControl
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

    // Pausa en vivo y siguiente episodio
    private lateinit var liveControls: View
    private lateinit var lvStatus: TextView
    private lateinit var lvPlay: android.widget.Button
    private lateinit var nextEp: View
    private lateinit var neTitle: TextView
    private lateinit var neCount: TextView
    private var nextDismissedFor = -1
    private val hideControls = Runnable { liveControls.visibility = View.GONE; playerView.requestFocus() }
    private val tick = object : Runnable {
        override fun run() { onTick(); handler.postDelayed(this, 1000) }
    }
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

        liveControls = findViewById(R.id.live_controls)
        lvStatus = findViewById(R.id.lv_status)
        lvPlay = findViewById(R.id.lv_play)
        lvPlay.setOnClickListener { togglePause(); poke() }
        findViewById<View>(R.id.lv_back).setOnClickListener { seekLive(-30_000); poke() }
        findViewById<View>(R.id.lv_fwd).setOnClickListener { seekLive(+30_000); poke() }
        findViewById<View>(R.id.lv_live).setOnClickListener { goLive(); poke() }
        findViewById<View>(R.id.lv_list).setOnClickListener { liveControls.visibility = View.GONE; showList() }

        nextEp = findViewById(R.id.next_ep)
        neTitle = findViewById(R.id.ne_title)
        neCount = findViewById(R.id.ne_count)
        findViewById<View>(R.id.ne_play).setOnClickListener { nextEp.visibility = View.GONE; switchTo(PlayerQueue.index + 1) }
        findViewById<View>(R.id.ne_cancel).setOnClickListener {
            nextDismissedFor = PlayerQueue.index; nextEp.visibility = View.GONE; playerView.requestFocus()
        }
        listPanel = findViewById(R.id.list_panel)
        channelList = findViewById(R.id.channel_list)

        listAdapter = ChannelRowAdapter(
            onClick = { i -> hideList(); switchTo(i) },
            onLongClick = { e -> ChannelMenu.show(this, e) { listAdapter.notifyItemRangeChanged(0, listAdapter.itemCount, "u") } },
            isFav = { UserData.isFav(this, it.key) },
            isCurrent = { it == PlayerQueue.index },
        )
        channelList.layoutManager = LinearLayoutManager(this)
        channelList.adapter = listAdapter
    }

    override fun onStart() {
        super.onStart()
        if (current == null) return
        val load = DefaultLoadControl.Builder()
            .setBackBuffer(10 * 60_000, true)
            .build()
        val p = ExoPlayer.Builder(this).setLoadControl(load).build()
        p.addListener(listener)
        handler.post(tick)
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
        nextEp.visibility = View.GONE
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
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                // Estuvo en pausa más de lo que el canal guarda: volvemos al vivo
                player?.let { it.seekToDefaultPosition(); it.prepare() }
                toast("Este canal no guarda tanto tiempo; volviste al vivo")
                return
            }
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
            if (e.kind == Kind.SERIES && next != null && next.kind == Kind.SERIES && nextDismissedFor != PlayerQueue.index) {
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
            if (liveControls.visibility == View.VISIBLE) {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) { handler.post(hideControls); return true }
                poke()
                return super.dispatchKeyEvent(event)
            }
            if (nextEp.visibility == View.VISIBLE && event.keyCode == KeyEvent.KEYCODE_BACK) {
                nextDismissedFor = PlayerQueue.index; nextEp.visibility = View.GONE; return true
            }
            if (e.isLive) when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    togglePause(); showControls(); return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { seekLive(-30_000); showControls(); return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekLive(+30_000); showControls(); return true }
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
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> { showControls(); return true }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_MENU -> { showBanner(); return true }
                }
            }
        }
        if (e != null && e.isLive && event.action == KeyEvent.ACTION_UP &&
            listPanel.visibility != View.VISIBLE && liveControls.visibility != View.VISIBLE &&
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
                showControls(); return true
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
        if (e != null && e.isLive && ::listPanel.isInitialized && listPanel.visibility != View.VISIBLE &&
            liveControls.visibility != View.VISIBLE
        ) {
            gestures.onTouchEvent(ev)
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    // ---------- Pausar y retroceder la TV en vivo ----------
    //  OK abre la barra: Pausar · ◀ 30 s · 30 s ▶ · En vivo · Canales.
    //  Hasta dónde se puede volver depende de cada canal (lo que guarda su servidor).

    private fun showControls() {
        if (current?.isLive != true) return
        liveControls.visibility = View.VISIBLE
        banner.visibility = View.VISIBLE
        fillBanner(current!!)
        updateControls()
        lvPlay.requestFocus()
        poke()
    }

    /** Cada tecla mantiene la barra visible 6 segundos más. */
    private fun poke() {
        handler.removeCallbacks(hideControls)
        handler.postDelayed(hideControls, 6000)
        handler.removeCallbacks(hideBanner)
        handler.postDelayed(hideBanner, 6000)
    }

    private fun togglePause() {
        val p = player ?: return
        p.playWhenReady = !p.playWhenReady
        updateControls()
    }

    private fun seekLive(delta: Long) {
        val p = player ?: return
        val target = (p.currentPosition + delta).coerceAtLeast(0)
        val dur = p.duration
        if (dur != C.TIME_UNSET && target >= dur - 5_000) goLive() else p.seekTo(target)
        updateControls()
    }

    private fun goLive() {
        val p = player ?: return
        p.seekToDefaultPosition()
        p.playWhenReady = true
        updateControls()
    }

    private fun updateControls() {
        val p = player ?: return
        val playing = p.playWhenReady
        lvPlay.text = if (playing) getString(R.string.lv_pause) else "Seguir"
        lvPlay.setCompoundDrawablesRelativeWithIntrinsicBounds(if (playing) R.drawable.ic_pause else R.drawable.ic_play, 0, 0, 0)
        val behind = p.currentLiveOffset
        lvStatus.text = when {
            !playing -> "En pausa" + if (behind != C.TIME_UNSET && behind > 15_000) "  ·  −${Text.time(behind)}" else ""
            behind != C.TIME_UNSET && behind > 15_000 -> "−${Text.time(behind)} del vivo"
            else -> "En vivo"
        }
        lvStatus.setTextColor(getColor(if (behind != C.TIME_UNSET && behind > 15_000 || !playing) R.color.gold else R.color.live_red))
    }

    // ---------- Siguiente episodio en 10 segundos ----------

    private fun onTick() {
        val p = player ?: return
        val e = current ?: return
        if (liveControls.visibility == View.VISIBLE) updateControls()
        if (e.kind != Kind.SERIES || e.isLive) return
        val next = PlayerQueue.items.getOrNull(PlayerQueue.index + 1) ?: return
        if (next.kind != Kind.SERIES || nextDismissedFor == PlayerQueue.index) return
        val dur = p.duration
        if (dur == C.TIME_UNSET || dur < 60_000 || !p.isPlaying) return
        val left = dur - p.currentPosition
        if (left in 1..10_500) {
            if (nextEp.visibility != View.VISIBLE) {
                nextEp.visibility = View.VISIBLE
                neTitle.text = Library.showOf(next)?.let { Show.episodeLabel(next, it.name) } ?: next.name
                findViewById<View>(R.id.ne_play).requestFocus()
            }
            neCount.text = "Empieza en ${((left + 999) / 1000)} segundos"
        }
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
