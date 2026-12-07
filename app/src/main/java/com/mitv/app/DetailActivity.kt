package com.mitv.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.launch

/** Ficha de una película o de una serie (con temporadas y episodios). */
class DetailActivity : BaseActivity() {

    companion object {
        private const val EXTRA_KEY = "key"
        private const val EXTRA_SHOW = "show"

        fun openMovie(ctx: Context, e: MediaEntry) = ctx.startActivity(
            Intent(ctx, DetailActivity::class.java).putExtra(EXTRA_KEY, e.key).putExtra(EXTRA_SHOW, false)
        )

        fun openShow(ctx: Context, s: Show) = ctx.startActivity(
            Intent(ctx, DetailActivity::class.java).putExtra(EXTRA_KEY, s.key).putExtra(EXTRA_SHOW, true)
        )
    }

    private lateinit var poster: ImageView
    private lateinit var backdrop: ImageView
    private lateinit var title: TextView
    private lateinit var meta: TextView
    private lateinit var overview: TextView
    private lateinit var btnPlay: Button
    private lateinit var btnRestart: Button
    private lateinit var btnFav: Button
    private lateinit var btnDownload: Button
    private lateinit var seasonsRow: LinearLayout
    private lateinit var episodesTitle: TextView
    private lateinit var episodes: RecyclerView
    private lateinit var related: RecyclerView
    private val episodeAdapter = EpisodeAdapter { e, list -> playEpisode(e, list) }
    private val relatedAdapter = TileAdapter()

    private var movie: MediaEntry? = null
    private var show: Show? = null
    private var season = 1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_detail)
        poster = findViewById(R.id.d_poster)
        backdrop = findViewById(R.id.d_backdrop)
        title = findViewById(R.id.d_title)
        meta = findViewById(R.id.d_meta)
        overview = findViewById(R.id.d_overview)
        btnPlay = findViewById(R.id.d_play)
        btnRestart = findViewById(R.id.d_restart)
        btnFav = findViewById(R.id.d_fav)
        btnDownload = findViewById(R.id.d_download)
        seasonsRow = findViewById(R.id.d_seasons)
        episodesTitle = findViewById(R.id.d_episodes_title)
        episodes = findViewById(R.id.d_episodes)
        related = findViewById(R.id.d_related)

        episodes.layoutManager = LinearLayoutManager(this)
        episodes.adapter = episodeAdapter
        related.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        related.adapter = relatedAdapter

        lifecycleScope.launch {
            if (Library.isEmpty) Library.load(this@DetailActivity)
            val key = intent.getStringExtra(EXTRA_KEY).orEmpty()
            if (intent.getBooleanExtra(EXTRA_SHOW, false)) show = Library.show(key)
            else movie = Library.byKey(key)
            if (movie == null && show == null) {
                Toast.makeText(this@DetailActivity, "Este título ya no está en tus listas", Toast.LENGTH_LONG).show()
                finish(); return@launch
            }
            bind()
            btnPlay.requestFocus()
            loadXtreamEpisodes()
        }
    }

    override fun onResume() {
        super.onResume()
        if (movie != null || show != null) bind()   // actualiza progreso al volver del reproductor
    }

    private fun bind() {
        movie?.let { bindMovie(it) }
        show?.let { bindShow(it) }
        val key = movie?.key ?: show?.key
        val poster = Meta.get(key ?: "")?.poster ?: movie?.logo ?: show?.logo
        tintFromPoster(poster)
    }

    private var tinted: String? = null

    /** Toma el color principal del póster y lo usa en los botones y detalles de la ficha. */
    private fun tintFromPoster(url: String?) {
        if (url == null || url == tinted) return
        tinted = url
        lifecycleScope.launch {
            val req = coil.request.ImageRequest.Builder(this@DetailActivity)
                .data(url).allowHardware(false).size(200).build()
            val bmp = (coil.Coil.imageLoader(this@DetailActivity).execute(req).drawable
                as? android.graphics.drawable.BitmapDrawable)?.bitmap ?: return@launch
            val palette = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                androidx.palette.graphics.Palette.from(bmp).generate()
            }
            var c = palette.vibrantSwatch?.rgb ?: palette.lightVibrantSwatch?.rgb ?: palette.dominantSwatch?.rgb ?: return@launch
            // Que se lea bien sobre fondo oscuro
            if (androidx.core.graphics.ColorUtils.calculateLuminance(c) < 0.18) c = androidx.core.graphics.ColorUtils.blendARGB(c, 0xFFFFFFFF.toInt(), 0.35f)
            applyTint(c)
        }
    }

    private fun applyTint(color: Int) {
        val d = resources.displayMetrics.density
        fun round(fill: Int) = android.graphics.drawable.GradientDrawable().apply { setColor(fill); cornerRadius = 10 * d }
        val states = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), round(0xFFFFFFFF.toInt()))
            addState(intArrayOf(), round(color))
        }
        btnPlay.background = states
        meta.setTextColor(androidx.core.graphics.ColorUtils.blendARGB(color, 0xFFFFFFFF.toInt(), 0.45f))
        episodesTitle.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0)
        findViewById<View>(R.id.d_accent_bar)?.setBackgroundColor(color)
    }

    // ---------- Película ----------

    private fun bindMovie(e: MediaEntry) {
        val m = Meta.get(e.key)
        title.text = e.name.substringBefore(" · ")
        meta.text = listOfNotNull("Película", e.group, m?.line() ?: e.name.substringAfter(" · ", "").ifEmpty { null })
            .joinToString("  ·  ")
        overview.text = m?.overview ?: ""
        overview.visibility = if (m?.overview.isNullOrBlank()) View.GONE else View.VISIBLE
        poster.load(m?.poster ?: e.logo) { placeholder(R.drawable.card_placeholder); error(R.drawable.card_placeholder) }
        backdrop.load(m?.backdrop ?: m?.poster ?: e.logo) { error(R.drawable.hero_fallback) }
        val p = UserData.getProgress(this, e.url)
        btnPlay.text = if (p != null) "Seguir desde ${Text.time(p.pos)}" else "Reproducir"
        btnPlay.setOnClickListener {
            Launcher.play(this, e, listOf(e), UserData.getProgress(this, e.url)?.pos ?: 0)
        }
        btnRestart.visibility = if (p != null) View.VISIBLE else View.GONE
        btnRestart.setOnClickListener {
            UserData.clearProgress(this, e.url); Launcher.play(this, e, listOf(e), 0)
        }
        bindFav(e.key)
        btnDownload.setOnClickListener { RecordUi.download(this, e) }
        seasonsRow.visibility = View.GONE
        episodesTitle.text = "Más en ${e.group}"
        episodes.visibility = View.GONE
        related.visibility = View.VISIBLE
        val f = TileFactory(this) { bind() }
        relatedAdapter.submit(
            Health.filterMovies(this, Parental.visible(this, Library.movies)).filter { it.group == e.group && it.key != e.key }
                .take(20).map { f.movie(it) }
        )
    }

    // ---------- Serie ----------

    private fun bindShow(s: Show) {
        val m = Meta.get(s.key)
        title.text = s.name
        meta.text = listOfNotNull("Serie", s.category, m?.line(), "${s.seasons.size} temporada(s)", "${s.episodes.size} episodios")
            .joinToString("  ·  ")
        overview.text = m?.overview ?: ""
        overview.visibility = if (m?.overview.isNullOrBlank()) View.GONE else View.VISIBLE
        poster.load(m?.poster ?: s.logo) { placeholder(R.drawable.card_placeholder); error(R.drawable.card_placeholder) }
        backdrop.load(m?.backdrop ?: m?.poster ?: s.logo) { error(R.drawable.hero_fallback) }

        // Dónde seguir: el último episodio a medias, o el siguiente al último terminado
        val inProgress = s.episodes.firstOrNull { UserData.getProgress(this, it.url) != null }
        val target = inProgress ?: s.episodes.first()
        val p = inProgress?.let { UserData.getProgress(this, it.url) }
        btnPlay.text = if (p != null) "Seguir: ${Show.episodeLabel(target, s.name).take(28)}" else "Ver desde el principio"
        btnPlay.setOnClickListener { playEpisode(target, s.episodes) }
        btnRestart.visibility = if (p != null) View.VISIBLE else View.GONE
        btnRestart.text = "Empezar de nuevo"
        btnRestart.setOnClickListener {
            UserData.clearProgress(this, target.url); Launcher.play(this, target, s.episodes, 0)
        }
        bindFav(s.key)
        btnDownload.setOnClickListener { RecordUi.download(this, target) }

        val seasons = s.seasons
        if (season !in seasons) season = Show.season(target)
        related.visibility = View.GONE
        episodes.visibility = View.VISIBLE
        seasonsRow.removeAllViews()
        if (seasons.size > 1) {
            seasonsRow.visibility = View.VISIBLE
            for (n in seasons) {
                val b = LayoutInflater.from(this).inflate(R.layout.item_season_chip, seasonsRow, false) as Button
                b.text = "Temporada $n"
                b.isActivated = n == season
                b.setOnClickListener { season = n; bindShow(s) }
                seasonsRow.addView(b)
            }
        } else seasonsRow.visibility = View.GONE
        episodesTitle.text = if (seasons.size > 1) "Episodios · Temporada $season" else "Episodios"
        episodeAdapter.submit(s.episodesOf(season), s.name, s.episodes)
    }

    private fun loadXtreamEpisodes() {
        val s = show ?: return
        val ph = s.episodes.singleOrNull()?.takeIf { it.url.startsWith(Xtream.SERIES) } ?: return
        episodesTitle.text = "Cargando episodios…"
        btnPlay.isEnabled = false
        lifecycleScope.launch {
            val eps = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Xtream.episodes(ph) } }
            btnPlay.isEnabled = true
            eps.onSuccess { list ->
                if (list.isEmpty()) { episodesTitle.text = "Esta serie no tiene episodios disponibles"; return@onSuccess }
                val full = s.copy(episodes = list.sortedWith(compareBy({ Show.season(it) }, { Show.episode(it) ?: 0 })))
                Library.replaceShow(full)
                show = full
                bind()
            }.onFailure { episodesTitle.text = "No se pudieron cargar los episodios: ${it.message}" }
        }
    }

    private fun playEpisode(e: MediaEntry, queue: List<MediaEntry>) {
        if (e.url.startsWith(Xtream.SERIES)) { toast("Esperá a que carguen los episodios"); return }
        Launcher.play(this, e, queue, UserData.getProgress(this, e.url)?.pos ?: 0)
    }

    private fun bindFav(key: String) {
        fun label() {
            val fav = UserData.isFav(this, key)
            btnFav.text = if (fav) "En favoritos" else "Favoritos"
            btnFav.setCompoundDrawablesRelativeWithIntrinsicBounds(
                if (fav) R.drawable.ic_star_filled else R.drawable.ic_star, 0, 0, 0
            )
        }
        label()
        btnFav.setOnClickListener { UserData.toggleFav(this, key); label() }
    }
}

private fun DetailActivity.toast(m: String) = android.widget.Toast.makeText(this, m, android.widget.Toast.LENGTH_SHORT).show()

class EpisodeAdapter(
    private val onClick: (MediaEntry, List<MediaEntry>) -> Unit,
) : RecyclerView.Adapter<EpisodeAdapter.VH>() {

    private var items: List<MediaEntry> = emptyList()
    private var showName = ""
    private var queue: List<MediaEntry> = emptyList()

    fun submit(list: List<MediaEntry>, show: String, all: List<MediaEntry>) {
        items = list; showName = show; queue = all
        notifyDataSetChanged()
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val num: TextView = v.findViewById(R.id.ep_num)
        val name: TextView = v.findViewById(R.id.ep_name)
        val state: TextView = v.findViewById(R.id.ep_state)
        val bar: ProgressBar = v.findViewById(R.id.ep_progress)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_episode, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val e = items[position]
        val ctx = h.itemView.context
        h.num.text = (Show.episode(e) ?: (position + 1)).toString()
        h.name.text = Show.episodeLabel(e, showName)
        val p = UserData.getProgress(ctx, e.url)
        val dead = Health.isDead(e)
        h.state.text = if (dead) "Sin señal" else p?.let { "Quedaste en ${Text.time(it.pos)}" } ?: ""
        h.itemView.alpha = if (dead) 0.5f else 1f
        h.bar.visibility = if (p == null) View.GONE else View.VISIBLE
        h.bar.progress = p?.percent ?: 0
        h.itemView.setOnClickListener { onClick(e, queue) }
    }
}
