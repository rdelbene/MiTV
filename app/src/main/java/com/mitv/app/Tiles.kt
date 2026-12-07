package com.mitv.app

import android.content.Context
import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load

enum class TileStyle { POSTER, LANDSCAPE, MORE, SKELETON }

/** Una tarjeta genérica: canal, película, serie o "ver todo". */
class Tile(
    val title: String,
    val subtitle: String? = null,
    val image: String? = null,
    val progress: Int? = null,
    val badge: String? = null,
    val style: TileStyle,
    /** null = no es un canal; "rec" grabando; "paused" grabación en pausa. */
    val rec: String? = null,
    /** Sin señal en la última revisión: se ve atenuada. */
    val dead: Boolean = false,
    val onClick: () -> Unit,
    val onLongClick: (() -> Unit)? = null,
)

class HeroItem(
    /** "Película", "Serie", "En vivo" */
    val kind: String,
    val title: String,
    val subtitle: String,
    val image: String?,
    val action: String,
    val onClick: () -> Unit,
)

sealed class Row {
    class Hero(val items: List<HeroItem>) : Row()
    class Shelf(val title: String, val tiles: List<Tile>, val icon: Int? = null) : Row()
}

// ---------------------------------------------------------------- Tarjetas

class TileAdapter : RecyclerView.Adapter<TileAdapter.VH>() {

    companion object {
        /** La pantalla principal escucha qué tarjeta tiene el foco. */
        var onTileFocused: ((Tile) -> Unit)? = null
    }

    var items: List<Tile> = emptyList(); private set

    fun submit(list: List<Tile>) {
        items = list
        notifyDataSetChanged()
    }

    /** Actualiza sin rearmar (mantiene el foco) si la cantidad no cambió. */
    fun update(list: List<Tile>) {
        if (list.size != items.size) { submit(list); return }
        items = list
        notifyItemRangeChanged(0, list.size, "u")
    }

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val image: ImageView? = view.findViewById(R.id.tile_image)
        val title: TextView = view.findViewById(R.id.tile_title)
        val sub: TextView? = view.findViewById(R.id.tile_sub)
        val bar: ProgressBar? = view.findViewById(R.id.tile_progress)
        val badge: TextView? = view.findViewById(R.id.tile_badge)
        val rec: TextView? = view.findViewById(R.id.tile_rec)

        init {
            // Esquinas redondeadas en pósters y logos
            view.findViewById<View>(R.id.tile_frame)?.clipToOutline = true
        }
    }

    override fun getItemViewType(position: Int) = items[position].style.ordinal

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val layout = when (TileStyle.entries[viewType]) {
            TileStyle.POSTER -> R.layout.item_tile_poster
            TileStyle.LANDSCAPE -> R.layout.item_tile_landscape
            TileStyle.MORE -> R.layout.item_tile_more
            TileStyle.SKELETON -> R.layout.item_tile_skeleton
        }
        return VH(LayoutInflater.from(parent.context).inflate(layout, parent, false))
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val t = items[position]
        if (t.style == TileStyle.SKELETON) {
            // Brillo que va y viene mientras carga
            if (holder.itemView.getTag(R.id.tile_frame) == null) {
                val anim = android.animation.ObjectAnimator.ofFloat(holder.itemView, View.ALPHA, 0.35f, 1f).apply {
                    duration = 900
                    repeatMode = android.animation.ValueAnimator.REVERSE
                    repeatCount = android.animation.ValueAnimator.INFINITE
                    startDelay = (position % 6) * 120L
                    start()
                }
                holder.itemView.setTag(R.id.tile_frame, anim)
            }
            return
        }
        holder.title.text = t.title
        holder.sub?.let {
            it.text = t.subtitle
            it.visibility = if (t.subtitle.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        holder.bar?.let {
            it.visibility = if (t.progress == null) View.GONE else View.VISIBLE
            it.progress = t.progress ?: 0
        }
        holder.badge?.visibility = if (t.badge.isNullOrBlank()) View.GONE else View.VISIBLE
        holder.itemView.alpha = if (t.dead) 0.45f else 1f
        holder.rec?.let {
            it.visibility = if (t.rec == null) View.GONE else View.VISIBLE
            it.text = if (t.rec == "paused") "❚❚ REC" else "● REC"
        }
        holder.image?.load(t.image) {
            crossfade(true)
            placeholder(R.drawable.card_placeholder)
            error(R.drawable.card_placeholder)
        }
        holder.itemView.setOnClickListener { t.onClick() }
        holder.itemView.setOnLongClickListener {
            t.onLongClick?.invoke(); t.onLongClick != null
        }
        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            if (hasFocus) onTileFocused?.invoke(t)
            val s = if (hasFocus) 1.07f else 1f
            v.animate().scaleX(s).scaleY(s).translationZ(if (hasFocus) 12f else 0f).setDuration(160).start()
        }
    }
}

// ---------------------------------------------------------------- Filas

class RowsAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var rows: List<Row> = emptyList()
    private val pool = RecyclerView.RecycledViewPool()

    fun submit(list: List<Row>) {
        rows = list
        notifyDataSetChanged()
    }

    private fun shape(r: Row) = if (r is Row.Shelf) "S:" + r.title + ":" + r.tiles.size else "H"

    /** Si las filas son las mismas, sólo refresca su contenido (no se pierde el lugar ni el foco). */
    fun update(list: List<Row>) {
        if (list.size != rows.size || list.indices.any { shape(list[it]) != shape(rows[it]) }) { submit(list); return }
        rows = list
        notifyItemRangeChanged(0, list.size, "u")
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) { onBindViewHolder(holder, position); return }
        val r = rows[position]
        if (r is Row.Shelf && holder is ShelfVH) holder.adapter.update(r.tiles)
        // La portada no se toca para no cortar su rotación
    }

    override fun getItemViewType(position: Int) = if (rows[position] is Row.Hero) 0 else 1
    override fun getItemCount() = rows.size

    class ShelfVH(view: View, pool: RecyclerView.RecycledViewPool) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.shelf_title)
        val list: RecyclerView = view.findViewById(R.id.shelf_list)
        val adapter = TileAdapter()

        init {
            list.layoutManager = LinearLayoutManager(view.context, LinearLayoutManager.HORIZONTAL, false)
            list.adapter = adapter
            list.setRecycledViewPool(pool)
        }
    }

    class HeroVH(view: View) : RecyclerView.ViewHolder(view) {
        val image: ImageView = view.findViewById(R.id.hero_image)
        val title: TextView = view.findViewById(R.id.hero_title)
        val sub: TextView = view.findViewById(R.id.hero_sub)
        val button: Button = view.findViewById(R.id.hero_button)
        val next: Button = view.findViewById(R.id.hero_next)
        val kind: TextView = view.findViewById(R.id.hero_kind)
        val indicator: android.widget.LinearLayout = view.findViewById(R.id.hero_indicator)

        init { view.clipToOutline = true }
        var items: List<HeroItem> = emptyList()
        var index = 0
        private val rotate = object : Runnable {
            override fun run() {
                if (!button.hasFocus() && !next.hasFocus() && items.size > 1) show(index + 1)
                itemView.postDelayed(this, 8000)
            }
        }

        fun bind(list: List<HeroItem>) {
            items = list
            index = 0
            show(0)
            itemView.removeCallbacks(rotate)
            itemView.postDelayed(rotate, 8000)
            button.setOnClickListener { items.getOrNull(index)?.onClick?.invoke() }
            next.setOnClickListener { show(index + 1) }
            next.visibility = if (items.size > 1) View.VISIBLE else View.GONE
        }

        fun show(i: Int) {
            if (items.isEmpty()) return
            index = i.mod(items.size)
            val h = items[index]
            kind.text = h.kind
            title.text = h.title
            sub.text = h.subtitle
            button.text = h.action
            // Indicador de páginas: barritas
            indicator.removeAllViews()
            if (items.size > 1) {
                val d = itemView.resources.displayMetrics.density
                items.indices.forEach { i ->
                    indicator.addView(View(itemView.context).apply {
                        setBackgroundResource(if (i == index) R.drawable.indicator_on else R.drawable.indicator_off)
                        layoutParams = android.widget.LinearLayout.LayoutParams(
                            ((if (i == index) 22 else 8) * d).toInt(), (4 * d).toInt()
                        ).apply { marginEnd = (5 * d).toInt() }
                    })
                }
            }
            image.load(h.image) {
                crossfade(true)
                error(R.drawable.hero_fallback)
                placeholder(R.drawable.hero_fallback)
            }
        }

        fun stop() = itemView.removeCallbacks(rotate)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        return if (viewType == 0) HeroVH(inf.inflate(R.layout.item_row_hero, parent, false))
        else ShelfVH(inf.inflate(R.layout.item_row_shelf, parent, false), pool)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val r = rows[position]) {
            is Row.Hero -> (holder as HeroVH).bind(r.items)
            is Row.Shelf -> {
                val h = holder as ShelfVH
                h.title.text = r.title
                h.title.setCompoundDrawablesRelativeWithIntrinsicBounds(r.icon ?: 0, 0, 0, 0)
                h.adapter.submit(r.tiles)
                h.list.scrollToPosition(0)
            }
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is HeroVH) holder.stop()
        super.onViewRecycled(holder)
    }
}

// ---------------------------------------------------------------- Fábrica de tarjetas

/** Arma tarjetas y portada a partir del contenido, con sus acciones. */
class TileFactory(private val act: AppCompatActivity, private val onChanged: () -> Unit) {

    private fun toast(msg: String) = Toast.makeText(act, msg, Toast.LENGTH_SHORT).show()

    private fun toggleFav(key: String) {
        val fav = UserData.toggleFav(act, key)
        toast(if (fav) "Agregado a favoritos" else "Quitado de favoritos")
        onChanged()
    }

    fun channel(e: MediaEntry, queue: List<MediaEntry>): Tile {
        val now = Epg.nowNext(e).first
        val dead = Health.isDead(e)
        return Tile(
            title = e.name,
            subtitle = if (dead) "Sin señal" else now?.title ?: e.group,
            dead = dead,
            image = e.logo,
            progress = now?.progress(),
            badge = if (UserData.isFav(act, e.key)) "fav" else null,
            style = TileStyle.LANDSCAPE,
            rec = Recordings.activeFor(act, e)?.let { if (it.paused) "paused" else "rec" },
            onClick = { Launcher.play(act, e, queue, 0) },
            onLongClick = { ChannelMenu.show(act, e, onChanged) },
        )
    }

    fun movie(e: MediaEntry): Tile {
        val p = UserData.getProgress(act, e.url)
        val m = Meta.get(e.key)
        val dead = Health.isDead(e)
        return Tile(
            title = e.name.substringBefore(" · "),
            subtitle = if (dead) "Sin señal" else m?.line() ?: e.name.substringAfter(" · ", "").ifEmpty { null },
            dead = dead,
            image = m?.poster ?: e.logo,
            progress = p?.percent,
            badge = if (UserData.isFav(act, e.key)) "fav" else null,
            style = TileStyle.POSTER,
            onClick = { DetailActivity.openMovie(act, e) },
            onLongClick = { toggleFav(e.key) },
        )
    }

    fun show(s: Show): Tile = Tile(
        title = s.name,
        subtitle = when {
            Health.isDead(s) -> "Sin señal"
            Health.deadEpisodes(s) > 0 -> "${Health.deadEpisodes(s)} de ${s.episodes.size} episodios sin señal"
            else -> Meta.get(s.key)?.line() ?: "${s.episodes.size} episodios"
        },
        dead = Health.isDead(s),
        image = Meta.get(s.key)?.poster ?: s.logo,
        badge = if (UserData.isFav(act, s.key)) "fav" else null,
        style = TileStyle.POSTER,
        onClick = { DetailActivity.openShow(act, s) },
        onLongClick = { toggleFav(s.key) },
    )

    /** Un episodio en "Seguir viendo": abre la ficha de su serie. */
    fun continueTile(e: MediaEntry): Tile {
        val p = UserData.getProgress(act, e.url)
        val show = if (e.kind == Kind.SERIES) Library.showOf(e) else null
        return Tile(
            title = show?.name ?: e.name,
            subtitle = if (show != null) Show.episodeLabel(e, show.name) else p?.let { "Quedaste en ${Text.time(it.pos)}" },
            image = Meta.get(show?.key ?: e.key)?.poster ?: e.logo ?: show?.logo,
            progress = p?.percent,
            style = TileStyle.POSTER,
            onClick = {
                if (show != null) DetailActivity.openShow(act, show) else DetailActivity.openMovie(act, e)
            },
        )
    }

    fun skeleton() = Tile(title = "", style = TileStyle.SKELETON, onClick = {})

    fun more(label: String, onClick: () -> Unit) =
        Tile(title = label, style = TileStyle.MORE, onClick = onClick)

    fun heroMovie(e: MediaEntry) = HeroItem(
        title = e.name.substringBefore(" · "),
        subtitle = Meta.get(e.key)?.let { m -> listOfNotNull(m.line(), m.overview?.take(160)).joinToString("\n") }
            ?: e.group,
        image = Meta.get(e.key)?.let { it.backdrop ?: it.poster } ?: e.logo,
        kind = "Película",
        action = UserData.getProgress(act, e.url)?.let { "Seguir desde ${Text.time(it.pos)}" } ?: "Ver ahora",
        onClick = { DetailActivity.openMovie(act, e) },
    )

    fun heroShow(s: Show) = HeroItem(
        title = s.name,
        subtitle = Meta.get(s.key)?.overview?.take(160)
            ?: "${s.seasons.size} temporada(s)  ·  ${s.episodes.size} episodios",
        image = Meta.get(s.key)?.let { it.backdrop ?: it.poster } ?: s.logo,
        kind = "Serie",
        action = "Ver serie",
        onClick = { DetailActivity.openShow(act, s) },
    )

    fun heroChannel(e: MediaEntry, queue: List<MediaEntry>): HeroItem {
        val now = Epg.nowNext(e).first
        return HeroItem(
            title = e.name,
            subtitle = now?.let { "Ahora  ${it.range()}  ·  ${it.title}" } ?: e.group,
            image = e.logo,
            kind = "En vivo",
            action = "Ver canal",
            onClick = { Launcher.play(act, e, queue, 0) },
        )
    }

    companion object {
        fun startSearch(ctx: Context) = ctx.startActivity(Intent(ctx, SearchActivity::class.java))
    }
}
