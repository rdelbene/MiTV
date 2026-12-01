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
    private val f = TileFactory(act) { build() }

    override fun onShow() = build()
    override fun refresh(changed: Boolean) = build()

    override fun focusContent() {
        list.post { list.getChildAt(0)?.findViewById<View>(R.id.hero_button)?.requestFocus() ?: list.requestFocus() }
    }

    private fun build() {
        val ctx = act
        val live = Library.visibleLive(ctx)
        val movies = Parental.visible(ctx, Library.movies)
        val shows = Library.shows.filter { !Parental.isHidden(ctx, it.category) }
        val rows = mutableListOf<Row>()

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

        if (cont.isNotEmpty()) rows += Row.Shelf("▶  Seguir viendo", cont.take(20).map { f.continueTile(it) })

        val recent = UserData.recentChannels(ctx).filter { !Parental.isHidden(ctx, it.group) }
        if (recent.isNotEmpty()) rows += Row.Shelf("🕘  Canales recientes", recent.map { f.channel(it, recent) })

        val favLive = UserData.favorites(ctx, live)
        if (favLive.isNotEmpty()) rows += Row.Shelf("★  Canales favoritos", favLive.map { f.channel(it, favLive) })
        val favMovies = UserData.favorites(ctx, movies)
        if (favMovies.isNotEmpty()) rows += Row.Shelf("★  Películas favoritas", favMovies.map { f.movie(it) })
        val favShows = shows.filter { UserData.isFav(ctx, it.key) }
        if (favShows.isNotEmpty()) rows += Row.Shelf("★  Series favoritas", favShows.map { f.show(it) })

        // Algunas categorías de cada tipo
        Library.groups(live).entries.take(2).forEach { (g, ch) ->
            rows += Row.Shelf("📺  $g", ch.take(20).map { f.channel(it, ch) } +
                f.more("Ver todos los canales") { act.openTab(1) })
        }
        Library.groups(movies).entries.take(6).forEach { (g, ms) ->
            rows += Row.Shelf("🎬  $g", ms.take(15).map { f.movie(it) } +
                f.more("Ver todo\n$g") { act.openTab(2, g) })
        }
        if (shows.isNotEmpty()) {
            rows += Row.Shelf("📼  Series", shows.take(15).map { f.show(it) } +
                f.more("Ver todas las series") { act.openTab(3) })
        }

        if (rows.isEmpty()) {
            rows += Row.Shelf(
                "Empezá acá", listOf(
                    Tile(
                        title = "☰  Agregar listas", style = TileStyle.MORE,
                        onClick = { act.startActivity(Intent(act, PlaylistsActivity::class.java)) },
                    )
                )
            )
        }
        adapter.submit(rows)
    }
}

// ================================================================ TV EN VIVO

class LivePage(act: HomeActivity) : Page(act) {
    override val view: View = LayoutInflater.from(act).inflate(R.layout.page_live, null)
    private val categories: RecyclerView = view.findViewById(R.id.live_categories)
    private val channels: RecyclerView = view.findViewById(R.id.live_channels)
    private val playerView: PlayerView = view.findViewById(R.id.live_preview)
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
        onLongClick = { e ->
            val fav = UserData.toggleFav(act, e.key)
            Toast.makeText(act, if (fav) "★ Agregado a favoritos" else "Quitado de favoritos", Toast.LENGTH_SHORT).show()
            channelAdapter.notifyDataSetChanged()
        },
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
        // Celular: tocar la vista previa abre pantalla completa
        playerView.setOnClickListener { if (focused >= 0) openFull(focused) }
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
        if (changed || current.isEmpty()) buildSections() else channelAdapter.notifyDataSetChanged()
    }

    override fun onEpgChanged() {
        channelAdapter.notifyDataSetChanged()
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
            Section("fav", "★  Favoritos"),
            Section("recent", "🕘  Recientes"),
            Section("all", "Todos (${live.size})"),
        )
        Library.groups(live).forEach { (g, ch) -> list += Section("cat:$g", "$g (${ch.size})") }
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
        if (immediate) channelAdapter.notifyDataSetChanged()
    }

    private fun showInfo(e: MediaEntry) {
        infoName.text = e.name + if (UserData.isFav(act, e.key)) "  ★" else ""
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
        val p = player ?: ExoPlayer.Builder(act).build().also {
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

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val num: TextView = v.findViewById(R.id.lc_num)
        val logo: ImageView = v.findViewById(R.id.lc_logo)
        val name: TextView = v.findViewById(R.id.lc_name)
        val now: TextView = v.findViewById(R.id.lc_now)
        val bar: ProgressBar = v.findViewById(R.id.lc_progress)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_live_channel, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val e = items[position]
        h.num.text = (position + 1).toString()
        h.name.text = (if (isFav(e)) "★ " else "") + e.name
        h.itemView.alpha = if (Health.isDead(e)) 0.45f else 1f
        h.itemView.isActivated = isSelected(position)
        h.logo.load(e.logo) { placeholder(R.drawable.card_placeholder); error(R.drawable.card_placeholder) }
        val now = Epg.nowNext(e).first
        h.now.text = if (Health.isDead(e)) "⚠ Sin señal" else now?.title ?: e.group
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
    private val f = TileFactory(act) { current?.let { showSection(it) } }
    private var sections: List<Section> = emptyList()
    private var current: Section? = null

    init {
        categories.layoutManager = LinearLayoutManager(
            act, if (portrait) LinearLayoutManager.HORIZONTAL else LinearLayoutManager.VERTICAL, false
        )
        categories.adapter = sectionAdapter
        grid.layoutManager = GridLayoutManager(act, posterSpans(view, if (portrait) 24 else 270))
        grid.adapter = tiles
    }

    override fun onShow() { if (sections.isEmpty()) build() else current?.let { showSection(it) } }
    override fun refresh(changed: Boolean) { if (changed || sections.isEmpty()) build() else current?.let { showSection(it) } }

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

    private fun movies() = Parental.visible(act, Library.movies)
    private fun shows() = Library.shows.filter { !Parental.isHidden(act, it.category) }

    private fun build() {
        val list = mutableListOf<Section>()
        if (series) {
            val s = shows()
            list += Section("fav", "★  Favoritas")
            list += Section("continue", "▶  Seguir viendo")
            list += Section("all", "Todas (${s.size})")
            s.groupBy { it.category }.forEach { (c, l) -> list += Section("cat:$c", "$c (${l.size})") }
        } else {
            val m = movies()
            list += Section("fav", "★  Favoritas")
            list += Section("continue", "▶  Seguir viendo")
            list += Section("all", "Todas (${m.size})")
            Library.groups(m).forEach { (g, l) -> list += Section("cat:$g", "$g (${l.size})") }
        }
        sections = list
        val start = list.indexOfFirst { it.id == "all" }
        sectionAdapter.submit(list, start)
        showSection(list[start])
    }

    private fun showSection(s: Section) {
        current = s
        title.text = s.label
        val result: List<Tile>
        var emptyMsg = ""
        if (series) {
            val all = shows()
            val chosen = when {
                s.id == "fav" -> all.filter { UserData.isFav(act, it.key) }
                s.id == "continue" -> UserData.continueWatching(act)
                    .filter { it.kind == Kind.SERIES }.mapNotNull { Library.showOf(it) }.distinct()
                s.id == "all" -> all
                s.id.startsWith("cat:") -> all.filter { it.category == s.id.removePrefix("cat:") }
                else -> emptyList()
            }
            result = chosen.map { f.show(it) }
            if (all.isEmpty()) emptyMsg = "No hay series cargadas.\n\nAgregá \"Películas y series clásicas (Internet Archive)\" en Mi MiTV → Mis listas → Listas sugeridas."
            else if (s.id == "fav") emptyMsg = "Mantené apretado OK sobre una serie para agregarla a favoritas."
        } else {
            val all = movies()
            result = when {
                s.id == "fav" -> UserData.favorites(act, all).map { f.movie(it) }
                s.id == "continue" -> UserData.continueWatching(act).filter { it.kind == Kind.MOVIE }.map { f.continueTile(it) }
                s.id == "all" -> all.map { f.movie(it) }
                s.id.startsWith("cat:") -> all.filter { it.group == s.id.removePrefix("cat:") }.map { f.movie(it) }
                else -> emptyList()
            }
            if (all.isEmpty()) emptyMsg = "No hay películas cargadas.\n\nAgregá \"Películas y series clásicas (Internet Archive)\" en Mi MiTV → Mis listas → Listas sugeridas."
            else if (s.id == "fav") emptyMsg = "Mantené apretado OK sobre una película para agregarla a favoritas."
        }
        if (Library.errors.isNotEmpty() && result.isEmpty()) emptyMsg += "\n\n⚠ " + Library.errors.joinToString("\n")
        tiles.submit(result)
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
        view.findViewById<Button>(R.id.pf_reload).setOnClickListener { act.reload() }
        view.findViewById<Button>(R.id.pf_update).setOnClickListener { Updater.check(act, silent = false) }
        view.findViewById<Button>(R.id.pf_search).setOnClickListener { TileFactory.startSearch(act) }
        view.findViewById<Button>(R.id.pf_tmdb).setOnClickListener { tmdbDialog() }
        view.findViewById<Button>(R.id.pf_health).setOnClickListener { healthMenu() }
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
        val opts = arrayOf(
            if (Health.isRunning) "⏳  Revisando… (${Health.checked} de ${Health.total})" else "🩺  Revisar todos los canales ahora",
            "🔎  Buscar señales nuevas para los $deadCount canales caídos (máx. 3 min)",
            "🙈  Ocultar canales sin señal: " + if (Health.hideDead(act)) "SÍ" else "NO",
        )
        AlertDialog.Builder(act)
            .setTitle("Canales caídos")
            .setMessage(
                (if (act.isTv()) "La app prueba cada canal (en el TV también lo hace sola una vez por día). "
                else "En el celular la revisión es sólo a pedido, para no gastar batería. ") +
                    "Los que no responden se marcan \"⚠ Sin señal\"."
            )
            .setItems(opts) { _, w ->
                when (w) {
                    0 -> if (!Health.isRunning) {
                        Health.checkAll(act); toast("Revisando canales en segundo plano…")
                    }
                    1 -> findAlternatives()
                    2 -> { Health.setHideDead(act, !Health.hideDead(act)); act.refreshAll() }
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
        val sb = StringBuilder()
        sb.append("MiTV v").append(BuildConfig.VERSION_NAME).append("\n\n")
        sb.append("📺  ").append(Library.live.size).append(" canales\n")
        sb.append("🎬  ").append(Library.movies.size).append(" películas\n")
        sb.append("📼  ").append(Library.shows.size).append(" series (")
            .append(Library.vod.size - Library.movies.size).append(" episodios)\n")
        if (Library.duplicatesRemoved > 0) sb.append("🧹  ").append(Library.duplicatesRemoved).append(" duplicados quitados\n")
        sb.append("📋  ").append(Epg.message.ifEmpty { "Guía: sin datos" }).append("\n")
        sb.append("🩺  ").append(
            when {
                Health.isRunning -> "Revisando canales… ${Health.checked} de ${Health.total}"
                Health.lastSummary.isNotEmpty() -> Health.lastSummary + if (Health.hideDead(act)) " (ocultos)" else ""
                else -> "Canales sin revisar todavía"
            }
        ).append("\n")
        sb.append("🎞  ").append(
            Meta.status.ifEmpty { if (Meta.tmdbKey(act).isEmpty()) "Pósters de películas: falta clave TMDB" else "Pósters: listos" }
        ).append("\n")
        sb.append("🔒  Control parental: ").append(
            when {
                !Parental.hasPin(act) -> "sin PIN"
                Parental.unlocked -> "desbloqueado"
                else -> "activo"
            }
        ).append("\n")
        if (Library.errors.isNotEmpty()) sb.append("\n⚠  No se pudo cargar:\n").append(Library.errors.joinToString("\n"))
        info.text = sb
    }

    /** Búsqueda de señales con progreso, botón para detener y resultado. */
    private fun findAlternatives() {
        if (Health.isRunning) { toast("Esperá a que termine la revisión de canales"); return }
        if (Library.live.none { Health.isDead(it) }) {
            toast("No hay canales caídos. Primero usá \"Revisar todos los canales\"."); return
        }
        AltFinder.start(act)
        val dialog = AlertDialog.Builder(act)
            .setTitle("Buscando señales nuevas")
            .setMessage("Preparando…")
            .setCancelable(false)
            .setNegativeButton("Detener", null)
            .show()
        val btn = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
        lateinit var listener: () -> Unit
        listener = {
            if (AltFinder.isRunning) {
                dialog.setMessage(AltFinder.progress + "\n\nLímite: 3 minutos en total, 20 segundos por canal.")
            } else {
                dialog.setTitle("Listo")
                dialog.setMessage(AltFinder.result)
                btn.text = "Cerrar"
                AltFinder.removeListener(listener)
                act.refreshAll()
                updateInfo()
            }
        }
        AltFinder.addListener(listener)
        btn.setOnClickListener {
            if (AltFinder.isRunning) { AltFinder.cancel(); btn.text = "Deteniendo…" } else dialog.dismiss()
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
            if (Parental.unlocked) "🔒  Volver a bloquear" else "🔓  Mostrar lo oculto (hasta cerrar la app)",
            "📂  Elegir categorías ocultas",
            "🔞  Ocultar automáticamente categorías para adultos: " + if (Parental.blockAdult(act)) "SÍ" else "NO",
            "🔑  Cambiar PIN",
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
