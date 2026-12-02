package com.mitv.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Todo el contenido cargado en memoria, ya separado y sin duplicados. */
object Library {

    @Volatile var live: List<MediaEntry> = emptyList(); private set
    @Volatile var vod: List<MediaEntry> = emptyList(); private set
    @Volatile var errors: List<String> = emptyList(); private set
    @Volatile var shows: List<Show> = emptyList(); private set
    @Volatile private var showByKey: Map<String, Show> = emptyMap()
    @Volatile var duplicatesRemoved = 0; private set

    /** Resultado de cada lista (para mostrarlo en "Mis listas"). */
    data class Stats(val live: Int, val movies: Int, val episodes: Int, val error: String?) {
        fun describe(): String = error?.let { "No se pudo cargar: $it" }
            ?: "$live canales  ·  $movies películas  ·  $episodes episodios"
    }
    @Volatile var stats: Map<String, Stats> = emptyMap(); private set
    @Volatile private var epgUrls: List<String> = emptyList()
    @Volatile private var signature: String? = null
    private val epgRunning = AtomicBoolean(false)

    val isEmpty get() = live.isEmpty() && vod.isEmpty()
    @Volatile var isLoading = false; private set

    /** Carga (o recarga si cambiaron las listas). Devuelve true si recargó. */
    suspend fun load(ctx: Context, force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        val sig = Sources.signature(app)
        if (!force && sig == signature) return@withContext false
        isLoading = true
        try {

        val all = mutableListOf<MediaEntry>()
        val epg = linkedSetOf<String>()
        val errs = mutableListOf<String>()
        val st = HashMap<String, Stats>()
        for (pl in Sources.getPlaylists(app).filter { it.enabled }) {
            try {
                val parsed = M3uParser.parse(Sources.read(app, pl), pl.type)
                all += parsed.entries
                epg += parsed.epgUrls
                st[pl.id] = Stats(
                    parsed.entries.count { it.kind == Kind.LIVE },
                    parsed.entries.count { it.kind == Kind.MOVIE },
                    parsed.entries.count { it.kind == Kind.SERIES },
                    if (parsed.entries.isEmpty()) "la lista está vacía" else null,
                )
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                errs += "${pl.name}: $msg"
                st[pl.id] = Stats(0, 0, 0, msg)
            }
        }
        stats = st
        epg += Sources.getEpgUrls(app)

        val unique = dedupe(all)
        duplicatesRemoved = all.size - unique.size
        live = mergeAlternatives(app, unique.filter { it.isLive })
        vod = unique.filter { !it.isLive }
        shows = Show.build(unique.filter { it.kind == Kind.SERIES })
        showByKey = shows.associateBy { it.key }
        errors = errs
        epgUrls = epg.toList()
        signature = sig
        startEpg(app, force = true)
        Meta.enrich(app)
        Health.autoCheck(app)
        true
        } finally {
            isLoading = false
        }
    }

    /**
     * Quita duplicados:
     *  - misma URL → se descarta;
     *  - mismo canal (nombre normalizado: "TN HD" = "TN (720p)") → se une y la otra
     *    URL queda como señal alternativa si la principal falla;
     *  - misma película / mismo episodio → se deja uno.
     */
    private fun dedupe(list: List<MediaEntry>): List<MediaEntry> {
        val byKey = LinkedHashMap<String, MediaEntry>()
        val seenUrls = HashSet<String>()
        for (e in list) {
            if (!seenUrls.add(e.url)) continue
            val existing = byKey[e.key]
            byKey[e.key] = when {
                existing == null -> e
                existing.isLive -> existing.copy(
                    urls = existing.urls + e.urls,
                    logo = existing.logo ?: e.logo,
                    tvgId = existing.tvgId ?: e.tvgId,
                )
                else -> existing
            }
        }
        return byKey.values.toList()
    }

    fun groups(entries: List<MediaEntry>): LinkedHashMap<String, List<MediaEntry>> =
        LinkedHashMap(entries.groupBy { it.group })

    fun search(query: String, liveMode: Boolean): List<MediaEntry> {
        val words = Text.norm(query).let { if (it.isEmpty()) return emptyList() else listOf(it) }
        val source = if (liveMode) live else vod
        return source.filter { e ->
            val hay = Text.norm(e.name) + "|" + Text.norm(e.group)
            words.all { it in hay }
        }.sortedBy { e ->
            // Primero los que empiezan con lo buscado
            if (Text.norm(e.name).startsWith(words[0])) 0 else 1
        }
    }

    /** Suma a cada canal las señales de respaldo encontradas por AltFinder. */
    private fun mergeAlternatives(ctx: Context, list: List<MediaEntry>): List<MediaEntry> {
        val alts = AltFinder.saved(ctx)
        if (alts.isEmpty()) return list
        return list.map { e ->
            val extra = alts[e.key].orEmpty().filter { it !in e.urls }
            if (extra.isEmpty()) e else e.copy(urls = e.urls + extra)
        }
    }

    fun applyAlternatives(ctx: Context) { live = mergeAlternatives(ctx, live) }

    /** Canales a mostrar: sin categorías ocultas ni (si se eligió) canales caídos. */
    fun visibleLive(ctx: Context): List<MediaEntry> =
        ChannelPrefs.apply(ctx, Health.filter(ctx, Parental.visible(ctx, live)))

    val movies: List<MediaEntry> get() = vod.filter { it.kind == Kind.MOVIE }

    fun show(key: String): Show? = showByKey[key]

    /** Reemplaza una serie (por ejemplo, cuando se bajan sus episodios de Xtream). */
    fun replaceShow(s: Show) {
        shows = shows.map { if (it.key == s.key) s else it }
        showByKey = shows.associateBy { it.key }
        val known = vod.map { it.url }.toHashSet()
        vod = vod + s.episodes.filter { it.url !in known && !it.url.startsWith("xtream-series:") }
    }

    /**
     * Recomendaciones según lo que mirás: películas y series de tus categorías favoritas
     * que todavía no viste. Sin historial, las mejor puntuadas.
     */
    fun forYou(ctx: Context): Pair<List<MediaEntry>, List<Show>> {
        val h = UserData.history(ctx)
        val seen = h.map { it.third }.toHashSet() + UserData.continueWatching(ctx).map { it.key }
        val day = java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_YEAR)
        val movies = Parental.visible(ctx, this.movies)
        val shows = this.shows.filter { !Parental.isHidden(ctx, it.category) }
        if (h.isEmpty()) {
            val top = movies.filter { (Meta.get(it.key)?.rating ?: 0.0) >= 7 }.shuffled(kotlin.random.Random(day)).take(20)
            return top to shows.filter { (Meta.get(it.key)?.rating ?: 0.0) >= 7.5 }.take(12)
        }
        val weight = h.groupingBy { it.second }.eachCount()
        val score = { cat: String, key: String -> (weight[cat] ?: 0) * 10 + ((Meta.get(key)?.rating ?: 5.0) * 2).toInt() }
        val rnd = kotlin.random.Random(day)
        val m = movies.filter { it.key !in seen && (weight[it.group] ?: 0) > 0 }
            .shuffled(rnd).sortedByDescending { score(it.group, it.key) }.take(20)
        val s = shows.filter { it.key !in seen && (weight[it.category] ?: 0) > 0 }
            .shuffled(rnd).sortedByDescending { score(it.category, it.key) }.take(15)
        return m to s
    }

    /** La serie a la que pertenece un episodio. */
    fun showOf(e: MediaEntry): Show? = showByKey[Show.keyFor(Show.nameOf(e))]

    fun searchShows(query: String): List<Show> {
        val q = Text.norm(query)
        if (q.isEmpty()) return emptyList()
        return shows.filter { q in Text.norm(it.name) || q in Text.norm(it.category) }
            .sortedBy { if (Text.norm(it.name).startsWith(q)) 0 else 1 }
    }

    fun byKey(key: String): MediaEntry? =
        live.firstOrNull { it.key == key } ?: vod.firstOrNull { it.key == key }

    /** Descarga la guía en segundo plano (no bloquea la pantalla). */
    fun startEpg(ctx: Context, force: Boolean = false) {
        val urls = epgUrls
        if (urls.isEmpty() || live.isEmpty()) {
            Epg.setEmpty(); return
        }
        if (!epgRunning.compareAndSet(false, true)) return
        val channels = live
        thread(isDaemon = true, name = "mitv-epg") {
            try {
                Epg.load(ctx.applicationContext, urls, channels, force)
            } finally {
                epgRunning.set(false)
            }
        }
    }
}
