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
import androidx.media3.common.Format
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.ui.AspectRatioFrameLayout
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
class PlayerActivity : BaseActivity(), Remote.Target {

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

    // Canal anterior, números, segundo canal
    private var prevIndex = -1
    private lateinit var numEntry: TextView
    private val digits = StringBuilder()
    private val commitDigits = Runnable { goToNumber() }
    private lateinit var pipFrame: View
    private lateinit var pipView: PlayerView
    private var pipPlayer: ExoPlayer? = null
    private var pipEntry: MediaEntry? = null
    private var pickingPip = false
    private val leveler = Leveler()
    private lateinit var skipIntro: View
    private lateinit var ptzPanel: View
    private var moving = false
    @Volatile private var ptzBusy = false
    private lateinit var recBadge: TextView
    private lateinit var lvRec: android.widget.Button
    private var recBlink: android.animation.ObjectAnimator? = null
    private var recSig = ""
    private val recListener: () -> Unit = {
        updateRecBadge()
        // La lista lateral sólo se redibuja si empieza, se pausa o termina una grabación
        val sig = Recordings.cached(this).filter { it.isActive }.joinToString { it.id + it.paused }
        if (sig != recSig) { recSig = sig; listAdapter.notifyDataSetChanged() }
    }
    private var introShownFor = -1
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
        findViewById<View>(R.id.lv_prev).setOnClickListener { previousChannel(); poke() }
        findViewById<View>(R.id.lv_pip).setOnClickListener {
            if (pipEntry != null) pipMenu()
            else { pickingPip = true; liveControls.visibility = View.GONE; showList()
                toast("Elegí el segundo canal") }
        }
        findViewById<View>(R.id.lv_swap).setOnClickListener { swapPip(); poke() }
        findViewById<View>(R.id.lv_opts).setOnClickListener { showOptions() }
        findViewById<View>(R.id.lv_mosaic).setOnClickListener { chooseMosaic() }
        findViewById<View>(R.id.lv_move).setOnClickListener { startMove() }
        ptzPanel = findViewById(R.id.ptz_panel)
        mapOf(R.id.ptz_up to (0f to 1f), R.id.ptz_down to (0f to -1f), R.id.ptz_left to (-1f to 0f), R.id.ptz_right to (1f to 0f))
            .forEach { (id, d) -> findViewById<View>(id).setOnClickListener { ptz(d.first, d.second) } }
        findViewById<View>(R.id.ptz_done).setOnClickListener { stopMove() }
        findViewById<View>(R.id.lv_rec).setOnClickListener { current?.let { RecordUi.recordButton(this, it) { updateRecBadge() } } }
        recBadge = findViewById(R.id.rec_badge)
        lvRec = findViewById(R.id.lv_rec)

        numEntry = findViewById(R.id.num_entry)
        skipIntro = findViewById(R.id.skip_intro)
        skipIntro.setOnClickListener {
            player?.let { it.seekTo(it.currentPosition + Look.introSeconds(this) * 1000L) }
            skipIntro.visibility = View.GONE
            playerView.requestFocus()
        }
        pipFrame = findViewById(R.id.pip_frame)
        pipView = findViewById(R.id.pip_view)
        pipView.useController = false
        playerView.resizeMode = Look.resizeMode(this)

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
            onClick = { i ->
                hideList()
                if (pickingPip) { pickingPip = false; PlayerQueue.items.getOrNull(i)?.let { startPip(it) } }
                else switchTo(i)
            },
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
        val p = Players.build(this, load)
        leveler.attach(p.audioSessionId, Look.normalize(this))
        if (android.os.Build.VERSION.SDK_INT >= 31 && !isTv()) pipParams()?.let { setPictureInPictureParams(it) }
        p.addListener(listener)
        handler.post(tick)
        Recordings.addListener(recListener)
        updateRecBadge()
        playerView.player = p
        player = p
        val start = if (firstStart) intent.getLongExtra(EXTRA_START, 0L) else resumePos()
        firstStart = false
        prepare(start)
    }

    override fun onStop() {
        Recordings.removeListener(recListener)
        stopPip()
        saveProgress()
        leveler.release()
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
        updateRecBadge()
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
        val builder = itemBuilder(e, url)
        if (e.isLive) UserData.addRecentChannel(this, e) else UserData.addHistory(this, e)
        playerView.useController = !e.isLive
        if (e.isLive) playerView.hideController()
        Cameras.setMedia(p, builder.build(), startPos)
        p.prepare()
        p.playWhenReady = true
        playerView.requestFocus()
        showBanner()
    }

    private fun itemBuilder(e: MediaEntry, url: String): MediaItem.Builder {
        val builder = MediaItem.Builder()
            .setUri(Players.fixUrl(url))
            .setMediaMetadata(MediaMetadata.Builder().setTitle(e.title).build())
        val lower = url.lowercase()
        when {
            "m3u8" in lower -> builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            ".mpd" in lower -> builder.setMimeType(MimeTypes.APPLICATION_MPD)
        }
        return builder
    }

    private fun switchTo(index: Int) {
        if (index == PlayerQueue.index || index !in PlayerQueue.items.indices) return
        prevIndex = PlayerQueue.index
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
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            leveler.attach(audioSessionId, Look.normalize(this@PlayerActivity))
        }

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
            } else if (!e.isLive && e.url.startsWith("http")) {
                vodFailed(e, error)
            } else {
                toast("No se pudo reproducir \"${e.name}\": ${Players.reason(error)}")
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
        // Moviendo la cámara: las flechas la mueven
        if (::ptzPanel.isInitialized && ptzPanel.visibility == View.VISIBLE && !ptzPanel.isInTouchMode) {
            if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> { ptz(0f, 1f); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { ptz(0f, -1f); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> { ptz(-1f, 0f); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { ptz(1f, 0f); return true }
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { stopMove(); return true }
            }
            if (event.keyCode in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
                    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER)) return true
        }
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
            if (event.keyCode == KeyEvent.KEYCODE_MENU || event.keyCode == KeyEvent.KEYCODE_SETTINGS) { showOptions(); return true }
            if (!e.isLive && event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER && event.repeatCount == 1) { showOptions(); return true }
            if (e.isLive) {
                val d = when (event.keyCode) {
                    in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> event.keyCode - KeyEvent.KEYCODE_0
                    in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> event.keyCode - KeyEvent.KEYCODE_NUMPAD_0
                    else -> -1
                }
                if (d >= 0) { onDigit(d); return true }
                if (event.keyCode == KeyEvent.KEYCODE_LAST_CHANNEL) { previousChannel(); return true }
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
            override fun onLongPress(e: MotionEvent) { showOptions() }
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
        if (e != null && !e.isLive) vodGestures.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    private val vodGestures by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onLongPress(e: MotionEvent) { showOptions() }
        })
    }

    /** Ya estaba abierto (por ejemplo en ventana flotante) y elegiste otra cosa para ver. */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val e = current ?: return
        if (player == null) return   // se prepara solo en onStart
        saveProgress()
        prevIndex = -1
        urlIndex = Health.bestIndex(e)
        prepare(intent.getLongExtra(EXTRA_START, 0L))
    }

    // ---------- Ventana flotante (celular) ----------

    private fun pipParams(): android.app.PictureInPictureParams? {
        if (android.os.Build.VERSION.SDK_INT < 26) return null
        val b = android.app.PictureInPictureParams.Builder().setAspectRatio(android.util.Rational(16, 9))
        if (android.os.Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(Look.pip(this) && !isTv()).setSeamlessResizeEnabled(true)
        return b.build()
    }

    private fun canPip() = android.os.Build.VERSION.SDK_INT >= 26 && !isTv() && Look.pip(this) &&
        packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE) &&
        player?.isPlaying == true

    /** Al tocar Inicio o cambiar de app, sigue en una ventanita. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (canPip() && android.os.Build.VERSION.SDK_INT < 31) pipParams()?.let { enterPictureInPictureMode(it) }
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        if (inPip) {
            banner.visibility = View.GONE
            liveControls.visibility = View.GONE
            listPanel.visibility = View.GONE
            nextEp.visibility = View.GONE
            stopPip()
            playerView.useController = false
            playerView.hideController()
        } else {
            playerView.useController = current?.isLive != true
        }
    }

    // ---------- Control remoto desde el celular ----------

    override fun onResume() { super.onResume(); Remote.target = this }
    override fun onPause() { if (Remote.target === this) Remote.target = null; super.onPause() }

    override fun remoteZap(delta: Int) { if (current?.isLive == true) zap(delta) else if (delta > 0) switchTo(PlayerQueue.index + 1) else switchTo(PlayerQueue.index - 1) }
    override fun remoteTogglePause() { player?.let { it.playWhenReady = !it.playWhenReady }; if (current?.isLive == true && liveControls.visibility == View.VISIBLE) updateControls() }
    override fun remotePrevious() = previousChannel()
    override fun remotePlay(e: MediaEntry, queue: List<MediaEntry>) = playEntry(e, queue)
    override fun remoteNow(): String {
        val e = current ?: return "Nada en reproducción"
        val now = if (e.isLive) Epg.nowNext(e).first?.title else null
        val num = ChannelPrefs.number(this, e.key) ?: (PlayerQueue.index + 1)
        return (if (e.isLive) "$num · " else "") + e.title + (now?.let { "  —  $it" } ?: "") +
            if (player?.playWhenReady == false) "  (en pausa)" else ""
    }

    // ---------- Canal anterior y números ----------

    private fun previousChannel() {
        if (prevIndex in PlayerQueue.items.indices && prevIndex != PlayerQueue.index) switchTo(prevIndex)
        else toast("Todavía no hay un canal anterior")
    }

    private fun onDigit(d: Int) {
        if (digits.length >= 4) digits.clear()
        digits.append(d)
        numEntry.text = digits
        numEntry.visibility = View.VISIBLE
        handler.removeCallbacks(commitDigits)
        handler.postDelayed(commitDigits, 1500)
    }

    /** Primero busca un canal con ese número propio; si no, la posición en la lista. */
    private fun goToNumber() {
        val n = digits.toString().toIntOrNull()
        digits.clear()
        numEntry.visibility = View.GONE
        if (n == null || n <= 0) return
        val queue = PlayerQueue.items
        val inQueue = queue.indexOfFirst { ChannelPrefs.number(this, it.key) == n }
        when {
            inQueue >= 0 -> switchTo(inQueue)
            else -> {
                val all = Library.visibleLive(this)
                val e = all.firstOrNull { ChannelPrefs.number(this, it.key) == n }
                when {
                    e != null -> playEntry(e, all)
                    n - 1 in queue.indices -> switchTo(n - 1)
                    else -> toast("No hay canal $n")
                }
            }
        }
    }

    /** Cambia a un canal que puede no estar en la lista actual. */
    private fun playEntry(e: MediaEntry, queue: List<MediaEntry>) {
        saveProgress()
        prevIndex = -1
        PlayerQueue.set(queue, e)
        urlIndex = Health.bestIndex(e)
        prepare(0)
    }

    // ---------- Dos canales a la vez ----------

    private fun startPip(e: MediaEntry) {
        stopPip()
        val p = Players.build(this)
        p.volume = 0f   // el sonido es del canal grande
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                toast("No se pudo abrir el segundo canal (puede que el equipo no soporte dos a la vez)")
                stopPip()
            }
        })
        pipView.player = p
        Cameras.setMedia(p, itemBuilder(e, Cameras.light(e.urls[Health.bestIndex(e)])).build())
        p.prepare()
        p.playWhenReady = true
        pipPlayer = p
        pipEntry = e
        findViewById<TextView>(R.id.pip_name).text = e.name
        pipFrame.visibility = View.VISIBLE
        findViewById<View>(R.id.lv_swap).visibility = View.VISIBLE
        findViewById<android.widget.Button>(R.id.lv_pip).text = "2 canales"
        findViewById<View>(R.id.lv_pip).layoutParams = findViewById<View>(R.id.lv_pip).layoutParams.apply { width = android.view.ViewGroup.LayoutParams.WRAP_CONTENT }
    }

    private fun stopPip() {
        pipPlayer?.release()
        pipPlayer = null
        pipEntry = null
        if (::pipFrame.isInitialized) {
            pipView.player = null
            pipFrame.visibility = View.GONE
            findViewById<View>(R.id.lv_swap).visibility = View.GONE
            findViewById<android.widget.Button>(R.id.lv_pip).text = ""
            findViewById<View>(R.id.lv_pip).layoutParams = findViewById<View>(R.id.lv_pip).layoutParams.apply { width = (48 * resources.displayMetrics.density).toInt() }
        }
    }

    /** Opciones con dos canales en pantalla. */
    private fun pipMenu() {
        val small = pipEntry ?: return
        val big = current ?: return
        val lives = PlayerQueue.items.filter { it.isLive }
        val opts = listOf<Pair<String, () -> Unit>>(
            "Intercambiar (${small.name} pasa a grande)" to { swapPip() },
            "Cambiar el canal chico (${small.name})" to {
                pickChannel(this, "Canal para la ventana chica", lives, small, setOf(big, small)) { startPip(it) }
            },
            "Cambiar el canal grande (${big.name})" to {
                pickChannel(this, "Canal para la pantalla grande", lives, big, setOf(big, small)) { e ->
                    val i = PlayerQueue.items.indexOf(e)
                    if (i >= 0) switchTo(i) else playEntry(e, PlayerQueue.items)
                }
            },
            "Mover la ventana chica" to { movePip() },
            "Cerrar el segundo canal" to { stopPip() },
        )
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setCustomTitle(menuTitle(this, "Dos canales", "Grande: ${big.name}  ·  Chico: ${small.name}"))
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .show()
    }

    private var pipCorner = 0
    private fun movePip() {
        pipCorner = (pipCorner + 1) % 4
        val lp = pipFrame.layoutParams as android.widget.FrameLayout.LayoutParams
        lp.gravity = when (pipCorner) {
            0 -> android.view.Gravity.TOP or android.view.Gravity.END
            1 -> android.view.Gravity.BOTTOM or android.view.Gravity.END
            2 -> android.view.Gravity.BOTTOM or android.view.Gravity.START
            else -> android.view.Gravity.TOP or android.view.Gravity.START
        }
        pipFrame.layoutParams = lp
    }

    /** El chico pasa a ser el grande y viceversa. */
    private fun swapPip() {
        val small = pipEntry ?: return
        val big = current ?: return
        stopPip()
        val i = PlayerQueue.items.indexOf(small)
        if (i >= 0) switchTo(i) else playEntry(small, PlayerQueue.items)
        startPip(big)
    }

    /** Película o episodio que no arranca: explicar y ofrecer descargarla (la descarga sigue otro camino). */
    private fun vodFailed(e: MediaEntry, error: PlaybackException) {
        if (isFinishing) return
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setCustomTitle(menuTitle(this, "No se pudo reproducir", "${e.name}: ${Players.reason(error)}."))
            .setItems(arrayOf("Probar de nuevo", "Descargarla y verla desde Grabaciones", "Volver")) { _, w ->
                when (w) {
                    0 -> { urlIndex = 0; prepare(player?.currentPosition ?: 0) }
                    1 -> { RecordUi.download(this, e); }
                    else -> finish()
                }
            }
            .setOnCancelListener { }
            .show()
    }

    // ---------- Mosaico ----------

    /**
     * Elegir hasta 4 canales (el actual ya viene marcado).
     * El botón "Ver mosaico" queda arriba, siempre a mano; al marcar el 4.º se abre solo.
     */
    private fun chooseMosaic() {
        val list = PlayerQueue.items.filter { it.isLive }
        val cur = current ?: return
        if (list.size < 2) { toast("Hacen falta al menos 2 canales en la lista"); return }
        val chosen = LinkedHashSet<Int>().apply { list.indexOf(cur).takeIf { it >= 0 }?.let { add(it) } }
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(8))
        }
        val title = TextView(this).apply {
            textSize = 20f; setTextColor(getColor(R.color.text)); typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val bar = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(10))
        }
        val go = android.widget.Button(this, null, 0, R.style.PrimaryButton).apply { text = "Ver mosaico" }
        val clear = android.widget.Button(this, null, 0, R.style.GhostButton).apply { text = "Desmarcar todo" }
        bar.addView(go, android.widget.LinearLayout.LayoutParams(-2, -2))
        bar.addView(clear, android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
        val listView = android.widget.ListView(this).apply {
            choiceMode = android.widget.ListView.CHOICE_MODE_MULTIPLE
            adapter = android.widget.ArrayAdapter(this@PlayerActivity, android.R.layout.simple_list_item_multiple_choice, list.map { it.name })
            itemsCanFocus = false
        }
        root.addView(title)
        root.addView(bar)
        root.addView(listView, android.widget.LinearLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.6).toInt()))

        val dialog = androidx.appcompat.app.AlertDialog.Builder(this).setView(root).create()
        fun refresh() {
            title.text = "Mosaico  ·  ${chosen.size} de 4 elegidos"
            go.isEnabled = chosen.size >= 2
            go.alpha = if (go.isEnabled) 1f else 0.5f
        }
        fun launch() {
            if (chosen.size < 2) { toast("Elegí al menos 2 canales"); return }
            dialog.dismiss()
            stopPip()
            MosaicActivity.open(this, chosen.map { list[it] }, list)
            finish()
        }
        chosen.forEach { listView.setItemChecked(it, true) }
        listView.setOnItemClickListener { _, _, i, _ ->
            if (i in chosen) chosen.remove(i)
            else if (chosen.size >= 4) { listView.setItemChecked(i, false); toast("Máximo 4 canales"); return@setOnItemClickListener }
            else chosen.add(i)
            listView.setItemChecked(i, i in chosen)
            refresh()
            if (chosen.size == 4) listView.postDelayed({ if (dialog.isShowing) launch() }, 400)   // con 4, se abre solo
        }
        // Desde cualquier canal de la lista, izquierda o derecha lleva al botón "Ver mosaico"
        listView.setOnKeyListener { _, code, ev ->
            if (ev.action == KeyEvent.ACTION_DOWN && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                go.requestFocus(); true
            } else false
        }
        go.setOnClickListener { launch() }
        clear.setOnClickListener {
            chosen.toList().forEach { listView.setItemChecked(it, false) }
            chosen.clear(); refresh(); listView.requestFocus()
        }
        go.nextFocusDownId = View.generateViewId().also { listView.id = it }
        clear.nextFocusDownId = listView.id
        refresh()
        dialog.show()
        dialog.window?.setLayout(dp(520).coerceAtMost(resources.displayMetrics.widthPixels - dp(24)), android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        list.indexOf(cur).takeIf { it >= 0 }?.let { listView.setSelection(it) }
        listView.requestFocus()
        if (list.size > 8) toast("Marcá los canales con OK. Con izquierda o derecha vas a \"Ver mosaico\"")
    }

    // ---------- Opciones: audio, subtítulos, imagen, apagado ----------

    private class TrackOpt(val group: Tracks.Group, val index: Int, val label: String, val selected: Boolean)

    private fun langLabel(f: Format, i: Int): String {
        val lang = f.language?.takeIf { it.isNotBlank() && it != "und" }?.let {
            java.util.Locale.forLanguageTag(it).getDisplayLanguage(java.util.Locale("es")).replaceFirstChar { c -> c.uppercase() }
        }
        val extra = if (f.channelCount >= 6) "5.1" else null
        return listOfNotNull(f.label, lang, extra).distinct().joinToString("  ·  ").ifEmpty { "Pista ${i + 1}" }
    }

    private fun tracks(type: Int): List<TrackOpt> {
        val p = player ?: return emptyList()
        return p.currentTracks.groups.filter { it.type == type }.flatMap { g ->
            (0 until g.length).filter { g.isTrackSupported(it) }.map { i ->
                TrackOpt(g, i, langLabel(g.getTrackFormat(i), i), g.isTrackSelected(i))
            }
        }
    }

    private fun resizeLabel() = when (playerView.resizeMode) {
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "Zoom (llenar recortando)"
        AspectRatioFrameLayout.RESIZE_MODE_FILL -> "Estirar"
        else -> "Ajustar (original)"
    }

    private fun showOptions() {
        val audio = tracks(C.TRACK_TYPE_AUDIO)
        val subs = tracks(C.TRACK_TYPE_TEXT)
        val opts = mutableListOf<Pair<String, () -> Unit>>()
        opts += "Audio: " + (audio.firstOrNull { it.selected }?.label ?: "automático") to { chooseTrack(C.TRACK_TYPE_AUDIO, audio) }
        opts += "Subtítulos: " + (subs.firstOrNull { it.selected }?.label ?: "desactivados") to { chooseTrack(C.TRACK_TYPE_TEXT, subs) }
        opts += "Formato de imagen: " + resizeLabel() to { chooseResize() }
        if (current?.isLive != true) {
            val sp = player?.playbackParameters?.speed ?: 1f
            opts += "Velocidad: " + speedLabel(sp) to { chooseSpeed() }
            opts += "Saltar intro: ${Look.introSeconds(this)} segundos" to { chooseIntro() }
        }
        opts += "Volumen parejo entre canales: " + (if (Look.normalize(this)) "Sí" else "No") to {
            val on = !Look.normalize(this)
            Look.setNormalize(this, on)
            player?.let { leveler.attach(it.audioSessionId, on) }
            leveler.setEnabled(on)
            toast(if (on) "Volumen parejo activado" else "Volumen parejo desactivado")
        }
        opts += "Apagado automático: " + SleepTimer.label() to { SleepTimer.chooser(this) }
        if (!isTv()) current?.let { e ->
            opts += "Ver en la tele" to {
                Lan.sendToTv(this, e, if (e.isLive) 0 else player?.currentPosition ?: 0) {
                    saveProgress(); player?.playWhenReady = false; finish()
                }
            }
        }
        if (!isTv()) opts += "Ventana flotante al salir: " + (if (Look.pip(this)) "Sí" else "No") to {
            Look.setPip(this, !Look.pip(this))
        }
        current?.let { e ->
            val rec = Recordings.activeFor(this, e)
            if (rec != null) opts += RecordUi.controlOptions(this, rec) { updateRecBadge() }
            else if (e.isLive) opts += "Grabar este canal" to { RecordUi.recordLive(this, e) }
            else if (!e.url.startsWith("file:")) opts += "Descargar para ver sin conexión" to { RecordUi.download(this, e) }
        }
        currentCamera()?.let { cam ->
            opts += "Mover la cámara" to { startMove() }
            opts += "Ir a una posición guardada" to { presets(cam) }
        }
        if (current?.isLive == true) opts += "Mosaico de 4 canales" to { chooseMosaic() }
        if (current?.isLive == true) {
            if (pipEntry != null) opts += "Dos canales: intercambiar, cambiar o cerrar" to { pipMenu() }
            else opts += "Ver dos canales a la vez" to { pickingPip = true; liveControls.visibility = View.GONE; showList(); toast("Elegí el segundo canal") }
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setCustomTitle(menuTitle(this, "Opciones", current?.title))
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .show()
    }

    private fun chooseTrack(type: Int, list: List<TrackOpt>) {
        val p = player ?: return
        val isText = type == C.TRACK_TYPE_TEXT
        if (list.isEmpty()) {
            toast(if (isText) "Este contenido no trae subtítulos" else "Este contenido tiene una sola pista de audio"); return
        }
        val labels = (if (isText) listOf("Desactivados") else emptyList()) + list.map { it.label }
        val sel = list.indexOfFirst { it.selected }.let { if (isText) it + 1 else it.coerceAtLeast(0) }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(if (isText) "Subtítulos" else "Audio")
            .setSingleChoiceItems(labels.toTypedArray(), sel) { d, w ->
                val b = p.trackSelectionParameters.buildUpon()
                if (isText && w == 0) b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                else {
                    val o = list[if (isText) w - 1 else w]
                    b.setTrackTypeDisabled(type, false)
                        .setOverrideForType(TrackSelectionOverride(o.group.mediaTrackGroup, o.index))
                }
                p.trackSelectionParameters = b.build()
                d.dismiss()
            }.show()
    }

    private fun speedLabel(s: Float) = (if (s == s.toInt().toFloat()) s.toInt().toString() else s.toString().replace('.', ',')) + "×"

    private fun chooseSpeed() {
        val speeds = floatArrayOf(0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
        val cur = player?.playbackParameters?.speed ?: 1f
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Velocidad")
            .setSingleChoiceItems(speeds.map { speedLabel(it) + if (it == 1f) " (normal)" else "" }.toTypedArray(), speeds.indexOfFirst { it == cur }.coerceAtLeast(1)) { d, i ->
                player?.setPlaybackSpeed(speeds[i]); d.dismiss()
            }.show()
    }

    private fun chooseIntro() {
        val secs = intArrayOf(30, 60, 90, 120, 180)
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("¿Cuánto salta \"Saltar intro\"?")
            .setSingleChoiceItems(secs.map { if (it < 60) "$it segundos" else "${it / 60} min" + if (it % 60 != 0) " ${it % 60} s" else "" }.toTypedArray(),
                secs.indexOf(Look.introSeconds(this)).coerceAtLeast(2)) { d, i ->
                Look.setIntroSeconds(this, secs[i]); d.dismiss()
            }.show()
    }

    private fun chooseResize() {
        val modes = intArrayOf(AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioFrameLayout.RESIZE_MODE_ZOOM, AspectRatioFrameLayout.RESIZE_MODE_FILL)
        val labels = arrayOf("Ajustar (original)", "Zoom (llenar recortando)", "Estirar")
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Formato de imagen")
            .setSingleChoiceItems(labels, modes.indexOf(playerView.resizeMode).coerceAtLeast(0)) { d, w ->
                playerView.resizeMode = modes[w]
                Look.setResizeMode(this, modes[w])
                d.dismiss()
            }.show()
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

    // ---------- Mover la cámara ----------

    private fun currentCamera(): Cameras.Camera? {
        val k = current?.key ?: return null
        if (!k.startsWith("cam:")) return null
        return Cameras.all(this).firstOrNull { "cam:" + it.id == k && it.host.isNotBlank() }
    }

    private fun startMove() {
        if (currentCamera() == null) { toast("Esta cámara no se puede mover desde MiTV"); return }
        liveControls.visibility = View.GONE
        banner.visibility = View.GONE
        ptzPanel.visibility = View.VISIBLE
        findViewById<TextView>(R.id.ptz_hint).text = "Mover ${current?.name}"
        if (ptzPanel.isInTouchMode) findViewById<View>(R.id.ptz_done).requestFocus() else ptzPanel.requestFocus()
    }

    private fun stopMove() {
        ptzPanel.visibility = View.GONE
        playerView.requestFocus()
    }

    private fun ptz(pan: Float, tilt: Float) {
        val cam = currentCamera() ?: return
        if (ptzBusy) return
        ptzBusy = true
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Onvif.move(cam, pan, tilt) } }
            ptzBusy = false
            r.onFailure { toast(it.message ?: "No se pudo mover la cámara") }
        }
    }

    private fun presets(cam: Cameras.Camera) {
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Onvif.presets(cam) } }
            r.onFailure { toast(it.message ?: "No se pudieron leer las posiciones") }
            val list = r.getOrNull() ?: return@launch
            if (list.isEmpty()) { toast("La cámara no tiene posiciones guardadas (se crean en la app Tapo)"); return@launch }
            androidx.appcompat.app.AlertDialog.Builder(this@PlayerActivity).setTitle("Ir a…")
                .setItems(list.map { it.second }.toTypedArray()) { _, w ->
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) { runCatching { Onvif.gotoPreset(cam, list[w].first) } }
                            .onFailure { toast(it.message ?: "No se pudo") }
                    }
                }.show()
        }
    }

    // ---------- Indicador de grabación ----------

    /** "● REC 12:34" titilando mientras se graba este canal; "❚❚ REC en pausa" si está pausada. */
    private fun updateRecBadge() {
        if (!::recBadge.isInitialized) return
        findViewById<View>(R.id.lv_move).visibility = if (currentCamera() != null) View.VISIBLE else View.GONE
        if (currentCamera() == null && ::ptzPanel.isInitialized) ptzPanel.visibility = View.GONE
        val e = current
        val r = e?.let { Recordings.activeFor(this, it) }
        if (r == null) {
            recBadge.visibility = View.GONE
            recBlink?.cancel(); recBlink = null; recBadge.alpha = 1f
            lvRec.contentDescription = getString(R.string.lv_rec)
            lvRec.text = ""
            lvRec.layoutParams = lvRec.layoutParams.apply { width = (48 * resources.displayMetrics.density).toInt() }
            return
        }
        val t = Text.time(System.currentTimeMillis() - r.start)
        val sp = android.text.SpannableString(if (r.paused) "❚❚  REC en pausa" else "●  REC  $t")
        sp.setSpan(android.text.style.ForegroundColorSpan(getColor(if (r.paused) R.color.gold else R.color.live_red)), 0, 2, 0)
        recBadge.text = sp
        recBadge.visibility = View.VISIBLE
        if (r.paused) { recBlink?.cancel(); recBlink = null; recBadge.alpha = 1f }
        else if (recBlink == null) {
            recBlink = android.animation.ObjectAnimator.ofFloat(recBadge, View.ALPHA, 1f, 0.45f).apply {
                duration = 900
                repeatMode = android.animation.ValueAnimator.REVERSE
                repeatCount = android.animation.ValueAnimator.INFINITE
                start()
            }
        }
        // El botón de grabar pasa a mostrar el estado (abre pausar/continuar/detener)
        lvRec.text = if (r.paused) "En pausa" else "Grabando"
        lvRec.contentDescription = "Grabación: pausar, continuar o detener"
        lvRec.layoutParams = lvRec.layoutParams.apply { width = android.view.ViewGroup.LayoutParams.WRAP_CONTENT }
    }

    // ---------- Siguiente episodio en 10 segundos ----------

    private fun onTick() {
        val p = player ?: return
        val e = current ?: return
        if (liveControls.visibility == View.VISIBLE) updateControls()
        if (recBadge.visibility == View.VISIBLE) updateRecBadge()
        if (!e.isLive && introShownFor != PlayerQueue.index && p.isPlaying) {
            val pos = p.currentPosition
            if (pos in 3_000..240_000 && p.duration > 15 * 60_000) {
                introShownFor = PlayerQueue.index
                skipIntro.visibility = View.VISIBLE
                if (!playerView.isInTouchMode) skipIntro.requestFocus()
                handler.postDelayed({
                    val had = skipIntro.hasFocus()
                    skipIntro.visibility = View.GONE
                    if (had) playerView.requestFocus()
                }, 12_000)
            }
        }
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
        Recordings.activeFor(holder.itemView.context, e)?.let { r ->
            val sp = android.text.SpannableStringBuilder(holder.name.text).append(if (r.paused) "  ❚❚" else "  ●")
            sp.setSpan(android.text.style.ForegroundColorSpan(if (r.paused) 0xFFFFC24D.toInt() else 0xFFFF4757.toInt()), sp.length - 2, sp.length, 0)
            holder.name.text = sp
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
