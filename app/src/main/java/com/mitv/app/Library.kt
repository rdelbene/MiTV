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

    /** Última vez que se bajaron las listas (ms). */
    @Volatile var lastLoaded = 0L; private set
    /** true mientras se actualizan en segundo plano. */
    @Volatile var refreshing = false; private set
    @Volatile private var contentHash = 0

    /**
     * Carga las listas.
     *  - Si no cambiaron y ya están en memoria, no hace nada.
     *  - Al abrir la app usa la copia guardada (instantáneo, sin internet).
     *  - force = bajar todo de nuevo. background = sin pantalla de carga y conservando lo que hay si falla.
     * Devuelve true si el contenido cambió (hay que redibujar).
     */
    suspend fun load(ctx: Context, force: Boolean = false, background: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        val sig = Sources.signature(app)
        if (!force && sig == signature) return@withContext false
        if (!force && signature == null && loadCache(app, sig)) return@withContext true
        if (background) refreshing = true else isLoading = true
        try {
            val all = mutableListOf<MediaEntry>()
            val epg = linkedSetOf<String>()
            val errs = mutableListOf<String>()
            val st = HashMap<String, Stats>()
            val enabled = Sources.getPlaylists(app).filter { it.enabled }
            for (pl in enabled) {
                try {
                    val parsed = M3uParser.parse(Sources.read(app, pl, force), pl.type)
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
            // En segundo plano, si no bajó nada (sin internet), se conserva lo que había
            if (background && all.isEmpty() && enabled.isNotEmpty() && !isEmpty) return@withContext false
            epg += Sources.getEpgUrls(app)
            val unique = dedupe(all)
            val hash = hashOf(unique)
            val changed = hash != contentHash || sig != signature || isEmpty
            stats = st
            errors = errs
            lastLoaded = System.currentTimeMillis()
            if (changed) {
                apply(app, unique, all.size - unique.size, epg.toList(), sig, hash)
                startEpg(app, force = true)
            } else signature = sig
            saveCache(app, sig, unique, all.size - unique.size, epg.toList(), errs, st)
            Meta.enrich(app)
            Health.autoCheck(app)
            changed || !background
        } finally {
            isLoading = false
            refreshing = false
        }
    }

    private fun apply(app: Context, unique: List<MediaEntry>, dups: Int, epg: List<String>, sig: String, hash: Int) {
        duplicatesRemoved = dups
        live = mergeAlternatives(app, unique.filter { it.isLive })
        vod = unique.filter { !it.isLive }
        shows = Show.build(unique.filter { it.kind == Kind.SERIES })
        showByKey = shows.associateBy { it.key }
        epgUrls = epg
        signature = sig
        contentHash = hash
    }

    private fun hashOf(list: List<MediaEntry>): Int {
        var h = list.size
        for (e in list) h = 31 * h + e.url.hashCode() + 7 * e.name.hashCode()
        return h
    }

    // ---------- Copia guardada de las listas ----------
    // Formato de texto comprimido: una línea por canal/título, campos separados por tabulación.

    private const val CACHE_VERSION = "3"

    private fun cacheFile(ctx: Context) = java.io.File(ctx.filesDir, "library_cache.gz")

    private fun clean(s: String?) = (s ?: "").replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    private fun saveCache(app: Context, sig: String, list: List<MediaEntry>, dups: Int, epg: List<String>,
                          errs: List<String>, st: Map<String, Stats>) {
        try {
            val tmp = java.io.File(app.filesDir, "library_cache.tmp")
            java.util.zip.GZIPOutputStream(tmp.outputStream().buffered(256 * 1024)).bufferedWriter().use { w ->
                w.write("#v\t$CACHE_VERSION\n")
                w.write("#sig\t" + clean(sig) + "\n")
                w.write("#time\t$lastLoaded\n")
                w.write("#dups\t$dups\n")
                epg.forEach { w.write("#epg\t" + clean(it) + "\n") }
                errs.forEach { w.write("#err\t" + clean(it) + "\n") }
                st.forEach { (id, s) -> w.write("#stat\t$id\t${s.live}\t${s.movies}\t${s.episodes}\t${clean(s.error)}\n") }
                for (e in list) {
                    w.write(e.kind.ordinal.toString()); w.write("\t")
                    w.write(clean(e.name)); w.write("\t")
                    w.write(clean(e.group)); w.write("\t")
                    w.write(clean(e.logo)); w.write("\t")
                    w.write(clean(e.tvgId)); w.write("\t")
                    w.write(e.urls.joinToString("\u0001") { clean(it) })
                    w.write("\n")
                }
            }
            tmp.renameTo(cacheFile(app))
        } catch (_: Exception) {
        }
    }

    /** Lee la copia guardada. Sólo la usa si las listas configuradas son las mismas. */
    private fun loadCache(app: Context, sig: String): Boolean {
        val f = cacheFile(app)
        if (!f.exists()) return false
        return try {
            val list = ArrayList<MediaEntry>(4096)
            val epg = mutableListOf<String>()
            val errs = mutableListOf<String>()
            val st = HashMap<String, Stats>()
            var fileSig: String? = null
            var version = ""
            var time = 0L
            var dups = 0
            val kinds = Kind.entries
            java.util.zip.GZIPInputStream(f.inputStream().buffered(256 * 1024)).bufferedReader().useLines { lines ->
                for (l in lines) {
                    if (l.startsWith("#")) {
                        val p = l.split('\t')
                        when (p[0]) {
                            "#v" -> version = p.getOrNull(1).orEmpty()
                            "#sig" -> fileSig = p.getOrNull(1)
                            "#time" -> time = p.getOrNull(1)?.toLongOrNull() ?: 0
                            "#dups" -> dups = p.getOrNull(1)?.toIntOrNull() ?: 0
                            "#epg" -> p.getOrNull(1)?.let { epg += it }
                            "#err" -> p.getOrNull(1)?.let { errs += it }
                            "#stat" -> if (p.size >= 5) st[p[1]] = Stats(p[2].toInt(), p[3].toInt(), p[4].toInt(), p.getOrNull(5)?.ifBlank { null })
                        }
                        continue
                    }
                    val p = l.split('\t')
                    if (p.size < 6) continue
                    list += MediaEntry(
                        name = p[1], urls = p[5].split('\u0001'), logo = p[3].ifEmpty { null },
                        group = p[2], tvgId = p[4].ifEmpty { null }, kind = kinds[p[0].toInt()],
                    )
                }
            }
            if (version != CACHE_VERSION || fileSig != sig || list.isEmpty()) return false
            stats = st
            errors = errs
            lastLoaded = time
            apply(app, list, dups, epg, sig, hashOf(list))
            startEpg(app)
            Meta.enrich(app)
            Health.autoCheck(app)
            true
        } catch (_: Exception) {
            false
        }
    }

    // ---------- Actualización automática (opcional, mientras la app está abierta) ----------

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("mitv_refresh", Context.MODE_PRIVATE)

    /** Cada cuántas horas actualizar solas (0 = sólo a pedido). */
    fun autoRefreshHours(ctx: Context) = prefs(ctx).getInt("hours", 0)
    fun setAutoRefreshHours(ctx: Context, h: Int) = prefs(ctx).edit().putInt("hours", h).apply()

    fun autoRefreshDue(ctx: Context): Boolean {
        val h = autoRefreshHours(ctx)
        return h > 0 && !refreshing && !isLoading && System.currentTimeMillis() - lastLoaded > h * 3_600_000L
    }

    fun lastLoadedLabel(): String {
        if (lastLoaded <= 0) return "nunca"
        val min = (System.currentTimeMillis() - lastLoaded) / 60_000
        return when {
            min < 1 -> "recién"
            min < 60 -> "hace $min min"
            min < 48 * 60 -> "hace ${min / 60} h"
            else -> "hace ${min / 1440} días"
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
        Cameras.entries(ctx) + ChannelPrefs.apply(ctx, Health.filter(ctx, Parental.visible(ctx, live)))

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
        val movies = Health.filterMovies(ctx, Parental.visible(ctx, this.movies))
        val shows = Health.filterShows(ctx, this.shows.filter { !Parental.isHidden(ctx, it.category) })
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
