package com.mitv.app

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import java.util.Calendar
import kotlin.random.Random

private fun Int.dp(v: View) = (this * v.resources.displayMetrics.density).toInt()

/** ¿Pantalla vertical (celular)? */
private fun isPortrait(v: View) = v.resources.getBoolean(R.bool.is_portrait)

/** Cuántas columnas de pósters entran a lo ancho. */
private fun posterSpans(v: View, reservedDp: Int): Int {
    val dm = v.resources.displayMetrics
    val widthDp = dm.widthPixels / dm.density
    return ((widthDp - reservedDp) / 172).toInt().coerceAtLeast(2)
}

// ================================================================ INICIO

class HomePage(act: HomeActivity) : Page(act) {
    private val adapter = RowsAdapter()
    private val list = RecyclerView(act).apply {
        layoutManager = LinearLayoutManager(act)
        adapter = this@HomePage.adapter
        clipToPadding = false
        setPadding(0, 6.dp(this), 0, 40.dp(this))
    }
    override val view: View = list
    private val f = TileFactory(act) { build(soft = true) }

    private var built = false
    override fun onShow() = build(soft = built)
    override fun refresh(changed: Boolean) = build(soft = !changed && built)

    override fun focusContent() {
        list.post { list.getChildAt(0)?.findViewById<View>(R.id.hero_button)?.requestFocus() ?: list.requestFocus() }
    }

    private fun build(soft: Boolean = false) {
        val ctx = act
        val live = Library.visibleLive(ctx)
        val movies = Health.filterMovies(ctx, Parental.visible(ctx, Library.movies))
        val shows = Health.filterShows(ctx, Library.shows.filter { !Parental.isHidden(ctx, it.category) })
        val rows = mutableListOf<Row>()

        // Mientras cargan las listas: tarjetas "esqueleto"
        if (Library.isEmpty && (Library.isLoading || !built)) {
            adapter.submit(List(3) { i -> Row.Shelf(if (i == 0) "Cargando…" else "", List(8) { f.skeleton() }) })
            return
        }

        // Portada: lo que estabas viendo + destacados del día
        val day = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
        val cont = UserData.continueWatching(ctx).filter { !Parental.isHidden(ctx, it.group) }
        val hero = mutableListOf<HeroItem>()
        cont.take(2).forEach { e ->
            val s = if (e.kind == Kind.SERIES) Library.showOf(e) else null
            hero += if (s != null) f.heroShow(s) else f.heroMovie(e)
        }
        UserData.lastChannel(ctx)?.takeIf { !Parental.isHidden(ctx, it.group) }?.let { hero += f.heroChannel(it, live) }
        movies.filter { it.logo != null }.shuffled(Random(day)).take(3).forEach { hero += f.heroMovie(it) }
        shows.filter { it.logo != null }.shuffled(Random(day + 1)).take(2).forEach { hero += f.heroShow(it) }
        if (hero.isNotEmpty()) rows += Row.Hero(hero.take(6))

        if (cont.isNotEmpty()) rows += Row.Shelf("Seguir viendo", cont.take(20).map { f.continueTile(it) }, R.drawable.ic_continue)

        val (fyMovies, fyShows) = Library.forYou(ctx)
        val fy = fyMovies.take(10).map { f.movie(it) } + fyShows.take(8).map { f.show(it) }
        if (fy.isNotEmpty()) rows += Row.Shelf("Para vos", fy.shuffled(Random(day + 7)), R.drawable.ic_heart)

        val cams = live.filter { it.group == Cameras.GROUP }
        if (cams.isNotEmpty()) rows += Row.Shelf("Mis cámaras", cams.map { f.channel(it, cams) } +
            (if (cams.size >= 2) listOf(f.more("Ver todas a la vez") { Cameras.mosaic(act) }) else emptyList()), R.drawable.ic_camera)

        val recent = UserData.recentChannels(ctx).filter { !Parental.isHidden(ctx, it.group) }
        if (recent.isNotEmpty()) rows += Row.Shelf("Canales recientes", recent.map { f.channel(it, recent) }, R.drawable.ic_history)

        val favLive = UserData.favorites(ctx, live)
        if (favLive.isNotEmpty()) rows += Row.Shelf("Canales favoritos", favLive.map { f.channel(it, favLive) }, R.drawable.ic_star)
        val favMovies = UserData.favorites(ctx, movies)
        if (favMovies.isNotEmpty()) rows += Row.Shelf("Películas favoritas", favMovies.map { f.movie(it) }, R.drawable.ic_star)
        val favShows = shows.filter { UserData.isFav(ctx, it.key) }
        if (favShows.isNotEmpty()) rows += Row.Shelf("Series favoritas", favShows.map { f.show(it) }, R.drawable.ic_star)

        // Algunas categorías de cada tipo
        Library.groups(live.filter { it.group != Cameras.GROUP }).entries.take(2).forEach { (g, ch) ->
            rows += Row.Shelf(g, ch.take(20).map { f.channel(it, ch) } +
                f.more("Ver todos los canales") { act.openTab(1) }, R.drawable.ic_live)
        }
        Library.groups(movies).entries.take(6).forEach { (g, ms) ->
            rows += Row.Shelf(g, ms.take(15).map { f.movie(it) } +
                f.more("Ver todo\n$g") { act.openTab(2, g) }, R.drawable.ic_movie)
        }
        if (shows.isNotEmpty()) {
            rows += Row.Shelf("Series", shows.take(15).map { f.show(it) } +
                f.more("Ver todas las series") { act.openTab(3) }, R.drawable.ic_series)
        }

        if (rows.isEmpty()) {
            rows += Row.Shelf(
                "Empezá acá", listOf(
                    Tile(
                        title = "Agregar listas", style = TileStyle.MORE,
                        onClick = { act.startActivity(Intent(act, PlaylistsActivity::class.java)) },
                    )
                )
            )
        }
        if (soft) adapter.update(rows) else adapter.submit(rows)
        built = true
    }
}

// ================================================================ TV EN VIVO

class LivePage(act: HomeActivity) : Page(act) {
    override val view: View = LayoutInflater.from(act).inflate(R.layout.page_live, null)
    private val categories: RecyclerView = view.findViewById(R.id.live_categories)
    private val channels: RecyclerView = view.findViewById(R.id.live_channels)
    private val playerView: PlayerView = view.findViewById(R.id.live_preview)
    private val previewFrame: View? = view.findViewById(R.id.live_preview_frame)
    private val previewMsg: TextView = view.findViewById(R.id.live_preview_msg)
    private val infoName: TextView = view.findViewById(R.id.live_info_name)
    private val infoNow: TextView = view.findViewById(R.id.live_info_now)
    private val infoBar: ProgressBar = view.findViewById(R.id.live_info_progress)
    private val infoDesc: TextView = view.findViewById(R.id.live_info_desc)
    private val infoNext: TextView = view.findViewById(R.id.live_info_next)

    private val portrait = isPortrait(view)
    private val sectionAdapter = SectionAdapter(onSelected = { showSection(it) }, onAction = { }, chips = portrait)
    private val channelAdapter: LiveChannelAdapter = LiveChannelAdapter(
        onFocus = { i -> onChannelFocused(i) },
        onClick = { i ->
            // Celular: el primer toque muestra la vista previa; el segundo abre pantalla completa
            if (channels.isInTouchMode && i != focused) onChannelFocused(i, immediate = true) else openFull(i)
        },
        onLongClick = { e -> ChannelMenu.show(act, e) { channelAdapter.refreshInPlace() } },
        isFav = { UserData.isFav(act, it.key) },
        isSelected = { it == focused && channels.isInTouchMode },
    )
    private var current: List<MediaEntry> = emptyList()
    private var focused = -1
    private var player: ExoPlayer? = null
    private var previewing: MediaEntry? = null
    private val handler = Handler(Looper.getMainLooper())
    private val startPreview = Runnable { preview() }

    init {
        categories.layoutManager = LinearLayoutManager(
            act, if (portrait) LinearLayoutManager.HORIZONTAL else LinearLayoutManager.VERTICAL, false
        )
        categories.adapter = sectionAdapter
        channels.layoutManager = LinearLayoutManager(act)
        channels.adapter = channelAdapter
        // En la tele: desde una categoría, "derecha" va siempre a la lista de canales
        // (si la categoría tiene pocos canales, el foco se iba al botón Pantalla completa)
        if (!portrait) categories.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(v: View) {
                v.setOnKeyListener { _, code, ev ->
                    code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT && ev.action == android.view.KeyEvent.ACTION_DOWN && focusChannels()
                }
            }
            override fun onChildViewDetachedFromWindow(v: View) {}
        })
        // Desde un canal: "izquierda" vuelve a la categoría en la que estabas; "derecha" marca la vista previa
        if (!portrait) channels.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(v: View) {
                v.setOnKeyListener { _, code, ev ->
                    if (ev.action != android.view.KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when (code) {
                        android.view.KeyEvent.KEYCODE_DPAD_LEFT -> focusSelectedCategory(categories, sectionAdapter)
                        android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> previewFrame?.requestFocus() == true
                        else -> false
                    }
                }
            }
            override fun onChildViewDetachedFromWindow(v: View) {}
        })
        // Celular: tocar la vista previa abre pantalla completa
        playerView.setOnClickListener { if (focused >= 0) openFull(focused) }
        // En la tele: la vista previa se puede marcar; OK la abre a pantalla completa
        previewFrame?.setOnClickListener { if (focused >= 0) openFull(focused) }
        previewFrame?.setOnKeyListener { _, code, ev ->
            code == android.view.KeyEvent.KEYCODE_DPAD_LEFT && ev.action == android.view.KeyEvent.ACTION_DOWN && focusChannels()
        }
        view.findViewById<Button>(R.id.live_btn_full).setOnClickListener { if (focused >= 0) openFull(focused) }
        view.findViewById<Button>(R.id.live_btn_guide).setOnClickListener {
            act.startActivity(Intent(act, GuideActivity::class.java))
        }
        playerView.useController = false
    }

    override fun onShow() {
        if (current.isEmpty()) buildSections()
        if (focused >= 0) handler.postDelayed(startPreview, 600)
    }

    override fun onHide() {
        handler.removeCallbacks(startPreview)
        releasePlayer()
    }

    override fun onDestroy() = onHide()

    override fun refresh(changed: Boolean) {
        if (changed || current.isEmpty()) buildSections() else channelAdapter.refreshInPlace()
    }

    override fun onEpgChanged() {
        channelAdapter.refreshInPlace()
        current.getOrNull(focused)?.let { showInfo(it) }
    }

    override fun focusContent() {
        channels.post {
            val i = focused.coerceAtLeast(0)
            channels.findViewHolderForAdapterPosition(i)?.itemView?.requestFocus() ?: channels.requestFocus()
        }
    }

    private fun visibleLive() = Library.visibleLive(act)

    private fun buildSections() {
        val live = visibleLive()
        val list = mutableListOf(
            Section("fav", "Favoritos", icon = R.drawable.ic_star),
            Section("recent", "Recientes", icon = R.drawable.ic_history),
            Section("all", "Todos  ·  ${live.size}", icon = R.drawable.ic_grid),
        )
        Library.groups(live).forEach { (g, ch) -> list += Section("cat:$g", "$g  ·  ${ch.size}", icon = R.drawable.ic_folder) }
        val start = when {
            UserData.favorites(act, live).isNotEmpty() -> 0
            UserData.recentChannels(act).isNotEmpty() -> 1
            else -> 2
        }
        sectionAdapter.submit(list, start)
        showSection(list[start])
        // Arranca en el último canal visto
        UserData.lastChannel(act)?.let { last ->
            val i = current.indexOfFirst { it.key == last.key }
            if (i >= 0) { focused = i; channels.scrollToPosition(i); showInfo(last) }
        }
    }

    /** Marca el canal elegido (o el primero) de la lista. */
    private fun focusChannels(): Boolean {
        val n = channelAdapter.itemCount
        if (n == 0) return false
        val target = if (focused in 0 until n) focused else 0
        channels.findViewHolderForAdapterPosition(target)?.itemView?.let { it.requestFocus(); return true }
        channels.scrollToPosition(target)
        channels.post { channels.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus() }
        return true
    }

    private fun showSection(s: Section) {
        val live = visibleLive()
        current = when {
            s.id == "fav" -> UserData.favorites(act, live)
            s.id == "recent" -> UserData.recentChannels(act).filter { !Parental.isHidden(act, it.group) }
            s.id == "all" -> live
            s.id.startsWith("cat:") -> live.filter { it.group == s.id.removePrefix("cat:") }
            else -> emptyList()
        }
        focused = if (current.isEmpty()) -1 else 0
        channelAdapter.submit(current)
        channels.scrollToPosition(0)
        if (current.isEmpty()) {
            infoName.text = when (s.id) {
                "fav" -> "Sin favoritos todavía"
                "recent" -> "Todavía no viste canales"
                else -> "No hay canales"
            }
            infoNow.text = if (s.id == "fav") "Mantené apretado OK sobre un canal para agregarlo." else ""
            infoBar.visibility = View.INVISIBLE; infoDesc.text = ""; infoNext.text = ""
        } else showInfo(current[0])
    }

    private fun onChannelFocused(i: Int, immediate: Boolean = false) {
        focused = i
        current.getOrNull(i)?.let { showInfo(it) }
        handler.removeCallbacks(startPreview)
        handler.postDelayed(startPreview, if (immediate) 0 else 700)
        if (immediate) channelAdapter.refreshInPlace()
    }

    private fun showInfo(e: MediaEntry) {
        infoName.text = e.name
        val (now, next) = Epg.nowNext(e)
        if (now != null) {
            infoNow.text = "Ahora  ${now.range()}   ${now.title}"
            infoBar.visibility = View.VISIBLE
            infoBar.progress = now.progress()
            infoDesc.text = now.desc.orEmpty()
        } else {
            infoNow.text = e.group
            infoBar.visibility = View.INVISIBLE
            infoDesc.text = if (Epg.state == Epg.State.LOADING) "Cargando guía…" else "Sin información de programación"
        }
        infoNext.text = next?.let { "Después  ${it.range()}   ${it.title}" } ?: ""
    }

    private fun preview() {
        val e = current.getOrNull(focused) ?: return
        if (previewing == e && player != null) return
        previewing = e
        val p = player ?: Players.build(act).also {
            player = it
            playerView.player = it
            it.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    previewMsg.text = "Sin señal"
                    previewMsg.visibility = View.VISIBLE
                }
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY) previewMsg.visibility = View.GONE
                }
            })
        }
        previewMsg.text = "Cargando…"
        previewMsg.visibility = View.VISIBLE
        val b = MediaItem.Builder().setUri(e.url)
        if ("m3u8" in e.url.lowercase()) b.setMimeType(MimeTypes.APPLICATION_M3U8)
        p.setMediaItem(b.build())
        p.prepare()
        p.playWhenReady = true
    }

    private fun releasePlayer() {
        player?.release()
        player = null
        previewing = null
        playerView.player = null
    }

    private fun openFull(i: Int) {
        val e = current.getOrNull(i) ?: return
        releasePlayer()
        Launcher.play(act, e, current, 0)
    }
}

class LiveChannelAdapter(
    private val onFocus: (Int) -> Unit,
    private val onClick: (Int) -> Unit,
    private val onLongClick: (MediaEntry) -> Unit,
    private val isFav: (MediaEntry) -> Boolean,
    private val isSelected: (Int) -> Boolean = { false },
) : RecyclerView.Adapter<LiveChannelAdapter.VH>() {

    private var items: List<MediaEntry> = emptyList()

    fun submit(list: List<MediaEntry>) { items = list; notifyDataSetChanged() }

    /** Redibuja textos (guía, favoritos, caídos) sin perder el canal marcado. */
    fun refreshInPlace() = notifyItemRangeChanged(0, items.size, "u")

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val num: TextView = v.findViewById(R.id.lc_num)
        val logo: ImageView = v.findViewById(R.id.lc_logo)
        val name: TextView = v.findViewById(R.id.lc_name)
        val now: TextView = v.findViewById(R.id.lc_now)
        val bar: ProgressBar = v.findViewById(R.id.lc_progress)
        val fav: ImageView = v.findViewById(R.id.lc_fav)
        val rec: TextView = v.findViewById(R.id.lc_rec)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_live_channel, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val e = items[position]
        h.num.text = (ChannelPrefs.number(h.itemView.context, e.key) ?: (position + 1)).toString()
        h.name.text = e.name
        h.fav.visibility = if (isFav(e)) View.VISIBLE else View.GONE
        val rec = Recordings.activeFor(h.itemView.context, e)
        h.rec.visibility = if (rec != null) View.VISIBLE else View.GONE
        h.rec.text = if (rec?.paused == true) "❚❚ REC" else "● REC"
        h.itemView.alpha = if (Health.isDead(e)) 0.45f else 1f
        h.itemView.isActivated = isSelected(position)
        h.logo.load(e.logo) { placeholder(R.drawable.card_placeholder); error(R.drawable.card_placeholder) }
        val now = Epg.nowNext(e).first
        h.now.text = if (Health.isDead(e)) "Sin señal" else now?.title ?: e.group
        h.bar.visibility = if (now == null) View.GONE else View.VISIBLE
        h.bar.progress = now?.progress() ?: 0
        h.itemView.setOnFocusChangeListener { _, has ->
            val p = h.bindingAdapterPosition
            if (has && p != RecyclerView.NO_POSITION) onFocus(p)
        }
        h.itemView.setOnClickListener {
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) onClick(p)
        }
        h.itemView.setOnLongClickListener { onLongClick(e); true }
    }
}

// ================================================================ PELÍCULAS / SERIES

class VodPage(act: HomeActivity, private val series: Boolean) : Page(act) {
    override val view: View = LayoutInflater.from(act).inflate(R.layout.page_vod, null)
    private val categories: RecyclerView = view.findViewById(R.id.vod_categories)
    private val grid: RecyclerView = view.findViewById(R.id.vod_grid)
    private val title: TextView = view.findViewById(R.id.vod_title)
    private val empty: TextView = view.findViewById(R.id.vod_empty)
    private val portrait = isPortrait(view)
    private val sectionAdapter = SectionAdapter(onSelected = { showSection(it) }, onAction = { }, chips = portrait)
    private val tiles = TileAdapter()
    private val f = TileFactory(act) { current?.let { showSection(it, soft = true) } }
    private var sections: List<Section> = emptyList()
    private var current: Section? = null
    private val counter = TextView(act).apply {
        setTextColor(act.getColor(R.color.text_dim))
        textSize = 16f
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }

    init {
        categories.layoutManager = LinearLayoutManager(
            act, if (portrait) LinearLayoutManager.HORIZONTAL else LinearLayoutManager.VERTICAL, false
        )
        categories.adapter = sectionAdapter
        grid.layoutManager = GridLayoutManager(act, posterSpans(view, if (portrait) 24 else 270))
        grid.adapter = tiles
        // Contador "500 / 939" al lado del título
        (title.parent as? ViewGroup)?.let { parent ->
            val i = parent.indexOfChild(title)
            parent.removeView(title)
            val row = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = title.layoutParams.let { ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (it is ViewGroup.MarginLayoutParams) setMargins(it.leftMargin, it.topMargin, it.rightMargin + (16 * act.resources.displayMetrics.density).toInt(), it.bottomMargin) } }
            }
            row.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(counter, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            parent.addView(row, i)
        }
        // En la tele: desde la primera columna, "izquierda" vuelve a la categoría en la que estabas
        if (!portrait) grid.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(v: View) {
                v.setOnKeyListener { _, code, ev ->
                    if (code != android.view.KeyEvent.KEYCODE_DPAD_LEFT || ev.action != android.view.KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    val pos = grid.getChildAdapterPosition(v)
                    val spans = (grid.layoutManager as GridLayoutManager).spanCount
                    pos >= 0 && pos % spans == 0 && focusSelectedCategory(categories, sectionAdapter)
                }
            }
            override fun onChildViewDetachedFromWindow(v: View) {}
        })
        // En la tele: posición de la tarjeta marcada
        grid.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            val item = now?.let { grid.findContainingItemView(it) } ?: return@addOnGlobalFocusChangeListener
            val pos = grid.getChildAdapterPosition(item)
            if (pos >= 0) showCount(pos + 1)
        }
        // En el celular: la última que se ve al deslizar
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (!rv.isInTouchMode) return
                val lm = rv.layoutManager as GridLayoutManager
                val last = lm.findLastVisibleItemPosition()
                if (last >= 0) showCount(last + 1)
            }
        })
    }

    private fun showCount(pos: Int) {
        val total = tiles.itemCount
        counter.text = if (total > 0) "${pos.coerceIn(1, total)} / $total" else ""
    }

    /** Orden alfabético sin importar mayúsculas, acentos ni signos del principio. */
    private fun sortKey(name: String) = Text.norm(name).trimStart { !it.isLetterOrDigit() }

    override fun onShow() { if (sections.isEmpty()) build() else current?.let { showSection(it, soft = true) } }
    override fun refresh(changed: Boolean) { if (changed || sections.isEmpty()) build() else current?.let { showSection(it, soft = true) } }

    override fun focusContent() {
        grid.post { grid.getChildAt(0)?.requestFocus() ?: categories.requestFocus() }
    }

    fun selectCategory(group: String) {
        if (sections.isEmpty()) build()
        val i = sections.indexOfFirst { it.id == "cat:$group" }
        if (i >= 0) {
            sectionAdapter.submit(sections, i)
            categories.scrollToPosition(i)
            showSection(sections[i])
        }
    }

    private fun movies() = Health.filterMovies(act, Parental.visible(act, Library.movies))
    private fun shows() = Health.filterShows(act, Library.shows.filter { !Parental.isHidden(act, it.category) })

    private fun build() {
        val list = mutableListOf<Section>()
        if (series) {
            val s = shows()
            list += Section("fav", "Favoritas", icon = R.drawable.ic_star)
            list += Section("continue", "Seguir viendo", icon = R.drawable.ic_continue)
            list += Section("all", "Todas  ·  ${s.size}", icon = R.drawable.ic_grid)
            s.groupBy { it.category }.forEach { (c, l) -> list += Section("cat:$c", "$c  ·  ${l.size}", icon = R.drawable.ic_folder) }
        } else {
            val m = movies()
            list += Section("fav", "Favoritas", icon = R.drawable.ic_star)
            list += Section("continue", "Seguir viendo", icon = R.drawable.ic_continue)
            list += Section("all", "Todas  ·  ${m.size}", icon = R.drawable.ic_grid)
            Library.groups(m).forEach { (g, l) -> list += Section("cat:$g", "$g  ·  ${l.size}", icon = R.drawable.ic_folder) }
        }
        sections = list
        val start = list.indexOfFirst { it.id == "all" }
        sectionAdapter.submit(list, start)
        showSection(list[start])
    }

    private fun showSection(s: Section, soft: Boolean = false) {
        val same = soft && current?.id == s.id
        current = s
        title.text = s.label
        val result: List<Tile>
        var emptyMsg = ""
        if (series) {
            val all = shows()
            val chosen = when {
                s.id == "fav" -> all.filter { UserData.isFav(act, it.key) }.sortedBy { sortKey(it.name) }
                s.id == "continue" -> UserData.continueWatching(act)
                    .filter { it.kind == Kind.SERIES }.mapNotNull { Library.showOf(it) }.distinct()
                s.id == "all" -> all.sortedBy { sortKey(it.name) }
                s.id.startsWith("cat:") -> all.filter { it.category == s.id.removePrefix("cat:") }.sortedBy { sortKey(it.name) }
                else -> emptyList()
            }
            result = chosen.map { f.show(it) }
            if (all.isEmpty()) emptyMsg = "No hay series cargadas.\n\nAgregá \"Películas y series clásicas (Internet Archive)\" en Mi MiTV → Mis listas → Listas sugeridas."
            else if (s.id == "fav") emptyMsg = "Mantené apretado OK sobre una serie para agregarla a favoritas."
        } else {
            val all = movies()
            result = when {
                s.id == "fav" -> UserData.favorites(act, all).sortedBy { sortKey(it.name) }.map { f.movie(it) }
                s.id == "continue" -> UserData.continueWatching(act).filter { it.kind == Kind.MOVIE }.map { f.continueTile(it) }
                s.id == "all" -> all.sortedBy { sortKey(it.name) }.map { f.movie(it) }
                s.id.startsWith("cat:") -> all.filter { it.group == s.id.removePrefix("cat:") }.sortedBy { sortKey(it.name) }.map { f.movie(it) }
                else -> emptyList()
            }
            if (all.isEmpty()) emptyMsg = "No hay películas cargadas.\n\nAgregá \"Películas y series clásicas (Internet Archive)\" en Mi MiTV → Mis listas → Listas sugeridas."
            else if (s.id == "fav") emptyMsg = "Mantené apretado OK sobre una película para agregarla a favoritas."
        }
        if (Library.errors.isNotEmpty() && result.isEmpty()) emptyMsg += "\n\nNo se pudo cargar: " + Library.errors.joinToString("\n")
        if (same) tiles.update(result) else tiles.submit(result)
        if (!same) showCount(1)
        if (result.isEmpty()) counter.text = ""
        empty.text = if (emptyMsg.isEmpty() && result.isEmpty()) "Nada por acá todavía." else emptyMsg
        empty.visibility = if (result.isEmpty()) View.VISIBLE else View.GONE
    }
}

// ================================================================ MI MITV

class ProfilePage(act: HomeActivity) : Page(act) {
    override val view: View = LayoutInflater.from(act).inflate(R.layout.page_profile, null)
    private val info: TextView = view.findViewById(R.id.profile_info)

    init {
        view.findViewById<Button>(R.id.pf_lists).setOnClickListener {
            act.startActivity(Intent(act, PlaylistsActivity::class.java))
        }
        view.findViewById<Button>(R.id.pf_guide).setOnClickListener {
            act.startActivity(Intent(act, GuideActivity::class.java))
        }
        view.findViewById<Button>(R.id.pf_parental).setOnClickListener { parental() }
        view.findViewById<Button>(R.id.pf_reload).setOnClickListener { listsMenu() }
        view.findViewById<Button>(R.id.pf_update).setOnClickListener { Updater.check(act, silent = false) }
        view.findViewById<Button>(R.id.pf_search).setOnClickListener { TileFactory.startSearch(act) }
        view.findViewById<Button>(R.id.pf_tmdb).setOnClickListener { tmdbDialog() }
        view.findViewById<Button>(R.id.pf_health).setOnClickListener { healthMenu() }
        view.findViewById<Button>(R.id.pf_cameras).setOnClickListener { Cameras.menu(act) }
        view.findViewById<Button>(R.id.pf_backup).setOnClickListener { backupMenu() }
        view.findViewById<Button>(R.id.pf_look).setOnClickListener { lookMenu() }
    }

    // ---------- Pósters (TMDB) ----------

    private fun tmdbDialog() {
        val input = EditText(act).apply {
            setText(Meta.tmdbKey(act))
            hint = "Clave de API de TMDB"
            setSingleLine()
            setPadding(48, 24, 48, 24)
        }
        AlertDialog.Builder(act)
            .setTitle("Pósters y sinopsis (TMDB)")
            .setMessage(
                "Para ver póster, sinopsis en castellano, año y puntaje de las películas, cargá tu clave gratuita de TMDB:\n\n" +
                    "1. Creá una cuenta en themoviedb.org\n2. Entrá a Configuración → API y pedí una clave (uso personal)\n" +
                    "3. Pegala acá (más fácil desde el celular: Mis listas → la dirección que aparece arriba).\n\n" +
                    "Las series se completan igual con TVmaze, sin clave."
            )
            .setView(input)
            .setPositiveButton("Guardar") { _, _ ->
                Meta.setTmdbKey(act, input.text.toString())
                Meta.enrich(act)
                toast("Buscando pósters en segundo plano…")
                updateInfo()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---------- Canales caídos ----------

    private fun healthMenu() {
        val deadCount = Library.live.count { Health.isDead(it) }
        val pending = Health.vodPending()
        val opts = arrayOf(
            if (Health.isRunning) "Detener la revisión de ${Health.scope.label} (${Health.checked} de ${Health.total})" else "Revisar todos los canales ahora",
            if (Health.isRunning) "(esperá a que termine la revisión en curso)" else
                "Revisar películas y series (máx. 5 min" + (if (pending > 0) " · faltan $pending" else "") + ")",
            "Ocultar películas y series sin señal: " + if (Health.hideDeadVod(act)) "Sí" else "No",
            if (AltFinder.isRunning) "Detener la búsqueda de señales" else "Buscar señales nuevas para los $deadCount canales caídos (máx. 3 min)",
            "Ocultar canales sin señal: " + if (Health.hideDead(act)) "Sí" else "No",
            "Canales que ocultaste (${ChannelPrefs.hiddenCount(act)})",
            "Quitar nombres y números personalizados",
        )
        AlertDialog.Builder(act)
            .setCustomTitle(
                menuTitle(
                    act, "Canales, películas y series",
                    (if (act.isTv()) "En el TV los canales se revisan solos una vez por día; películas y series, a pedido."
                    else "En el celular todo es a pedido, para no gastar batería.") +
                        (Health.vodSummary().takeIf { it.isNotEmpty() }?.let { "\nÚltima revisión: $it." } ?: "")
                )
            )
            .setItems(opts) { _, w ->
                when (w) {
                    0 -> if (Health.isRunning) {
                        Health.cancel(); toast("Revisión detenida")
                    } else {
                        Health.checkAll(act); toast("Revisando canales en segundo plano…")
                    }
                    1 -> if (!Health.isRunning) {
                        if (Library.vod.isEmpty()) toast("No hay películas ni series cargadas")
                        else { Health.checkAll(act, Health.Scope.VOD); toast("Revisando películas y series en segundo plano (máx. 5 min)…") }
                    }
                    2 -> { Health.setHideDeadVod(act, !Health.hideDeadVod(act)); act.refreshAll() }
                    3 -> if (AltFinder.isRunning) { AltFinder.cancel(); toast("Búsqueda detenida") } else findAlternatives()
                    4 -> { Health.setHideDead(act, !Health.hideDead(act)); act.refreshAll() }
                    5 -> hiddenChannels()
                    6 -> AlertDialog.Builder(act).setTitle("¿Quitar nombres y números propios?")
                        .setPositiveButton("Quitar") { _, _ -> ChannelPrefs.clearCustom(act); act.refreshAll() }
                        .setNegativeButton("Cancelar", null).show()
                }
                updateInfo()
            }
            .show()
    }

    override fun onShow() = updateInfo()
    override fun refresh(changed: Boolean) = updateInfo()
    override fun onEpgChanged() = updateInfo()
    override fun focusContent() { view.findViewById<View>(R.id.pf_lists).requestFocus() }

    private fun updateInfo() {
        val rows = mutableListOf<Pair<String, String>>()
        rows += "Perfil" to Profiles.active(act).name
        rows += "Desde el celular" to (ServerHub.address() ?: "conectá el equipo a la WiFi")
        rows += "Versión" to BuildConfig.VERSION_NAME
        rows += "Listas" to "actualizadas ${Library.lastLoadedLabel()}" +
            (Library.autoRefreshHours(act).takeIf { it > 0 }?.let { "  ·  se actualizan cada $it h" } ?: "  ·  a pedido")
        rows += "Canales" to Library.live.size.toString()
        rows += "Películas" to Library.movies.size.toString()
        rows += "Series" to "${Library.shows.size}  (${Library.vod.size - Library.movies.size} episodios)"
        if (Library.duplicatesRemoved > 0) rows += "Duplicados quitados" to Library.duplicatesRemoved.toString()
        rows += "Guía" to Epg.message.ifEmpty { "sin datos" }
        rows += "Canales caídos" to when {
            Health.isRunning && Health.scope == Health.Scope.LIVE -> "revisando ${Health.checked} de ${Health.total}…"
            Health.lastSummary.isNotEmpty() -> Health.lastSummary + if (Health.hideDead(act)) " (ocultos)" else ""
            else -> "sin revisar"
        }
        rows += "Películas y series caídas" to when {
            Health.isRunning && Health.scope == Health.Scope.VOD -> "revisando ${Health.checked} de ${Health.total}…"
            Health.vodSummary().isNotEmpty() -> Health.vodSummary() + if (Health.hideDeadVod(act)) " (ocultas)" else ""
            else -> "sin revisar"
        }
        rows += "Pósters" to Meta.status.ifEmpty { if (Meta.tmdbKey(act).isEmpty()) "falta clave TMDB para películas" else "listos" }
        rows += "Control parental" to when {
            !Parental.hasPin(act) -> "sin PIN"
            Parental.unlocked -> "desbloqueado"
            else -> "activo"
        }
        val sb = android.text.SpannableStringBuilder()
        sb.append("RESUMEN\n\n")
        sb.setSpan(android.text.style.ForegroundColorSpan(0xFF5E6878.toInt()), 0, 7, 0)
        sb.setSpan(android.text.style.RelativeSizeSpan(0.8f), 0, 7, 0)
        rows.forEach { (k, v) ->
            val s0 = sb.length
            sb.append(k)
            sb.setSpan(android.text.style.ForegroundColorSpan(0xFF98A2B3.toInt()), s0, sb.length, 0)
            sb.append("\n").append(v).append("\n\n")
        }
        if (Library.errors.isNotEmpty()) sb.append("No se pudo cargar:\n").append(Library.errors.joinToString("\n"))
        info.text = sb
    }

    private fun hiddenChannels() {
        val keys = ChannelPrefs.hiddenKeys(act).toList()
        if (keys.isEmpty()) { toast("No ocultaste ningún canal. Se ocultan manteniendo apretado un canal."); return }
        val byKey = Library.live.associateBy { it.key }
        val names = keys.map { byKey[it]?.name ?: it.removePrefix("live:") }.toTypedArray()
        val show = BooleanArray(keys.size)
        AlertDialog.Builder(act).setTitle("Marcá los que querés volver a mostrar")
            .setMultiChoiceItems(names, show) { _, i, c -> show[i] = c }
            .setPositiveButton("Mostrar") { _, _ ->
                keys.forEachIndexed { i, k -> if (show[i]) ChannelPrefs.setHidden(act, k, false) }
                act.refreshAll(); updateInfo()
            }
            .setNeutralButton("Mostrar todos") { _, _ -> ChannelPrefs.unhideAll(act); act.refreshAll(); updateInfo() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /** Búsqueda de señales para todos los canales caídos (con progreso y botón para detener). */
    private fun findAlternatives() {
        if (Library.live.none { Health.isDead(it) }) {
            toast("No hay canales caídos. Primero usá \"Revisar todos los canales\"."); return
        }
        ChannelMenu.search(act, null) { act.refreshAll(); updateInfo() }
    }

    // ---------- Actualizar listas ----------

    private fun listsMenu() {
        val h = Library.autoRefreshHours(act)
        val opts = arrayOf(
            "Actualizar ahora",
            "Actualizar solas mientras la app está abierta: " + if (h == 0) "No (sólo a pedido)" else "cada $h h",
        )
        AlertDialog.Builder(act)
            .setCustomTitle(menuTitle(act, "Listas",
                "Al abrir la app se usan las listas guardadas (no se descargan de nuevo). Última actualización: ${Library.lastLoadedLabel()}."))
            .setItems(opts) { _, w ->
                if (w == 0) act.reload()
                else {
                    val hours = intArrayOf(0, 1, 3, 6, 12, 24)
                    val labels = hours.map { if (it == 0) "No, sólo cuando yo lo pida" else "Cada $it hora" + if (it > 1) "s" else "" }.toTypedArray()
                    AlertDialog.Builder(act)
                        .setCustomTitle(menuTitle(act, "Actualizar solas", "Se bajan en segundo plano mientras usás la app, sin cortar lo que estás viendo."))
                        .setSingleChoiceItems(labels, hours.indexOf(h).coerceAtLeast(0)) { d, i ->
                            Library.setAutoRefreshHours(act, hours[i]); d.dismiss(); updateInfo()
                        }.show()
                }
            }.show()
    }

    // ---------- Apariencia ----------

    private fun lookMenu() {
        val accentName = Look.ACCENTS.firstOrNull { it.first == Look.accent(act) }?.second ?: "Azul"
        val saver = Look.screensaverMinutes(act)
        val opts = arrayOf(
            "Color de la app: $accentName",
            "Fondo con el póster marcado: " + if (Look.backdrop(act)) "Sí" else "No",
            "Protector de pantalla: " + if (saver == 0) "apagado" else "a los $saver minutos",
        )
        AlertDialog.Builder(act)
            .setCustomTitle(menuTitle(act, "Apariencia", null))
            .setItems(opts) { _, w ->
                when (w) {
                    0 -> {
                        val names = Look.ACCENTS.map { it.second }.toTypedArray()
                        val cur = Look.ACCENTS.indexOfFirst { it.first == Look.accent(act) }
                        AlertDialog.Builder(act).setTitle("Color de la app")
                            .setSingleChoiceItems(names, cur) { d, i ->
                                Look.setAccent(act, Look.ACCENTS[i].first); d.dismiss(); act.recreate()
                            }.show()
                    }
                    1 -> { Look.setBackdrop(act, !Look.backdrop(act)); if (!Look.backdrop(act)) act.setBackdrop(null) }
                    2 -> {
                        val mins = intArrayOf(0, 2, 5, 10, 15, 30)
                        val labels = mins.map { if (it == 0) "Apagado" else "A los $it minutos" }.toTypedArray()
                        AlertDialog.Builder(act).setTitle("Protector de pantalla")
                            .setSingleChoiceItems(labels, mins.indexOf(saver).coerceAtLeast(0)) { d, i ->
                                Look.setScreensaverMinutes(act, mins[i]); d.dismiss()
                            }.show()
                    }
                }
            }.show()
    }

    // ---------- Copia de seguridad ----------

    private fun backupMenu() {
        if (act.isTv()) {
            AlertDialog.Builder(act)
                .setCustomTitle(menuTitle(act, "Copiar configuración", "Listas, favoritos, \"seguir viendo\", perfiles, guías y ajustes, para tenerlos igual en otro equipo."))
                .setItems(arrayOf("Traer la configuración de otro equipo (misma WiFi)", "Enviar mi configuración a otro equipo (misma WiFi)",
                    "Hacerla desde el celular (archivo)", "Compartir el archivo desde este equipo", "Restaurar desde un archivo de este equipo")) { _, w0 ->
                    if (w0 == 0) { act.pullConfig(); return@setItems }
                    if (w0 == 1) { act.pushConfig(); return@setItems }
                    val w = w0 - 2
                    when (w) {
                        0 -> AlertDialog.Builder(act)
                            .setTitle("Desde el celular")
                            .setMessage("1. Entrá a Mis listas en este equipo.\n2. En el celular (misma WiFi) abrí la dirección que aparece arriba.\n3. Usá \"Descargar copia\" o \"Restaurar copia\" al final de la página.")
                            .setPositiveButton("Ir a Mis listas") { _, _ -> act.startActivity(Intent(act, PlaylistsActivity::class.java)) }
                            .setNegativeButton("Cerrar", null)
                            .show()
                        1 -> act.exportBackup()
                        2 -> act.importBackup()
                    }
                }.show()
        } else {
            AlertDialog.Builder(act)
                .setCustomTitle(menuTitle(act, "Copiar configuración", "Listas, favoritos, \"seguir viendo\", perfiles, guías y ajustes, para tenerlos igual en otro equipo."))
                .setItems(arrayOf("Traer la configuración de otro equipo (misma WiFi)", "Enviar mi configuración a otro equipo (misma WiFi)",
                    "Guardar o compartir una copia (archivo)", "Restaurar desde un archivo")) { _, w ->
                    when (w) {
                        0 -> act.pullConfig()
                        1 -> act.pushConfig()
                        2 -> act.exportBackup()
                        else -> act.importBackup()
                    }
                }.show()
        }
    }

    // ---------- Control parental ----------

    private fun parental() {
        if (!Parental.hasPin(act)) {
            pinDialog("Creá un PIN de 4 números") { pin ->
                Parental.setPin(act, pin)
                toast("PIN creado"); parentalMenu()
            }
        } else if (!Parental.unlocked) {
            pinDialog("Ingresá tu PIN") { pin ->
                if (Parental.checkPin(act, pin)) parentalMenu() else toast("PIN incorrecto")
            }
        } else parentalMenu()
    }

    private fun parentalMenu() {
        val opts = arrayOf(
            if (Parental.unlocked) "Volver a bloquear" else "Mostrar lo oculto (hasta cerrar la app)",
            "Elegir categorías ocultas",
            "Ocultar automáticamente categorías para adultos: " + if (Parental.blockAdult(act)) "Sí" else "No",
            "Cambiar PIN",
        )
        AlertDialog.Builder(act).setTitle("Control parental").setItems(opts) { _, w ->
            when (w) {
                0 -> { Parental.unlocked = !Parental.unlocked; act.refreshAll() }
                1 -> chooseHidden()
                2 -> { Parental.setBlockAdult(act, !Parental.blockAdult(act)); act.refreshAll() }
                3 -> pinDialog("Nuevo PIN de 4 números") { Parental.setPin(act, it); toast("PIN cambiado") }
            }
            updateInfo()
        }.show()
    }

    private fun chooseHidden() {
        val groups = (Library.live.map { it.group } + Library.movies.map { it.group } +
            Library.shows.map { it.category }).distinct().sorted()
        if (groups.isEmpty()) { toast("No hay categorías cargadas"); return }
        val hidden = Parental.hiddenGroups(act).toMutableSet()
        val checked = BooleanArray(groups.size) { groups[it] in hidden }
        AlertDialog.Builder(act)
            .setTitle("Categorías ocultas")
            .setMultiChoiceItems(groups.toTypedArray(), checked) { _, w, isChecked ->
                if (isChecked) hidden += groups[w] else hidden -= groups[w]
            }
            .setPositiveButton("Guardar") { _, _ ->
                Parental.setHidden(act, hidden)
                act.refreshAll(); updateInfo()
                toast("${hidden.size} categorías ocultas")
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun pinDialog(title: String, onOk: (String) -> Unit) {
        val input = EditText(act).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(4))
            hint = "••••"
            textSize = 28f
            setPadding(48, 24, 48, 24)
        }
        AlertDialog.Builder(act)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("Aceptar") { _, _ ->
                val pin = input.text.toString()
                if (pin.length == 4) onOk(pin) else toast("El PIN tiene que tener 4 números")
            }
            .setNegativeButton("Cancelar", null)
            .show()
        input.requestFocus()
    }

    private fun toast(m: String) = Toast.makeText(act, m, Toast.LENGTH_SHORT).show()
}


/** Lleva el foco a la categoría elegida (no a la que quede a la misma altura). */
fun focusSelectedCategory(list: RecyclerView, adapter: SectionAdapter): Boolean {
    val i = adapter.selected
    if (i < 0) return false
    list.findViewHolderForAdapterPosition(i)?.itemView?.let { it.requestFocus(); return true }
    list.scrollToPosition(i)
    list.post { list.findViewHolderForAdapterPosition(i)?.itemView?.requestFocus() }
    return true
}
