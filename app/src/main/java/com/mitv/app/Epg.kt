package com.mitv.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Xml
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPInputStream

data class Programme(val start: Long, val stop: Long, val title: String, val desc: String?) {
    fun progress(now: Long = System.currentTimeMillis()): Int =
        if (stop <= start) 0 else (((now - start) * 100) / (stop - start)).toInt().coerceIn(0, 100)

    fun range(): String {
        val f = SimpleDateFormat("HH:mm", Locale.getDefault())
        return f.format(start) + "–" + f.format(stop)
    }
}

/** Guía de programación (formato XMLTV, .xml o .xml.gz). */
object Epg {
    enum class State { NONE, LOADING, READY, ERROR }

    @Volatile var state = State.NONE; private set
    @Volatile var message: String = ""; private set
    @Volatile private var data: Map<String, List<Programme>> = emptyMap()   // id de canal → programas
    @Volatile private var nameToId: Map<String, String> = emptyMap()       // nombre normalizado → id
    @Volatile private var loadedAt = 0L

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun notifyChanged() = main.post { listeners.forEach { it() } }

    fun setEmpty() {
        state = State.NONE
        message = "Tus listas no traen guía de programación. Podés agregar una URL de guía (EPG) en \"Mis listas\"."
        data = emptyMap(); nameToId = emptyMap()
        notifyChanged()
    }

    /** Programas que todavía no terminaron cuyo título contiene lo buscado. */
    fun search(query: String, channels: List<MediaEntry>, limit: Int = 60): List<Pair<MediaEntry, Programme>> {
        val q = Text.norm(query)
        if (q.length < 2 || data.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        return channels.asSequence()
            .flatMap { ch -> programmes(ch).asSequence().filter { it.stop > now && q in Text.norm(it.title) }.map { ch to it } }
            .sortedBy { it.second.start }
            .take(limit)
            .toList()
    }

    /** "Ahora", "Hoy 21:00", "Mañana 18:30", "vie 20:00" */
    fun whenLabel(p: Programme): String {
        val now = System.currentTimeMillis()
        if (p.start <= now && p.stop > now) return "Ahora"
        val cal = java.util.Calendar.getInstance()
        val today = cal.get(java.util.Calendar.DAY_OF_YEAR)
        cal.timeInMillis = p.start
        val day = cal.get(java.util.Calendar.DAY_OF_YEAR)
        val hm = SimpleDateFormat("HH:mm", Locale.getDefault()).format(p.start)
        return when (day - today) {
            0 -> "Hoy $hm"
            1 -> "Mañana $hm"
            else -> SimpleDateFormat("EEE HH:mm", Locale("es", "AR")).format(p.start)
        }
    }

    fun programmes(e: MediaEntry): List<Programme> {
        val d = data
        val id = e.tvgId?.lowercase()?.takeIf { d.containsKey(it) }
            ?: nameToId[Text.norm(e.name)]
            ?: e.tvgId?.let { nameToId[idName(it)] }
            ?: return emptyList()
        return d[id].orEmpty()
    }

    /** Programa actual y siguiente. */
    fun nowNext(e: MediaEntry): Pair<Programme?, Programme?> {
        if (!e.isLive) return null to null
        val list = programmes(e)
        if (list.isEmpty()) return null to null
        val now = System.currentTimeMillis()
        val i = list.indexOfFirst { it.start <= now && it.stop > now }
        return if (i >= 0) list[i] to list.getOrNull(i + 1)
        else null to list.firstOrNull { it.start > now }
    }

    fun load(ctx: Context, urls: List<String>, channels: List<MediaEntry>, force: Boolean) {
        if (!force && state == State.READY && System.currentTimeMillis() - loadedAt < 3 * HOUR) return
        state = State.LOADING
        message = "Cargando guía de programación…"
        notifyChanged()

        val wantedIds = channels.mapNotNull { it.tvgId?.lowercase() }.toHashSet()
        val wantedNames = (channels.map { Text.norm(it.name) } +
            channels.mapNotNull { it.tvgId?.let { id -> idName(id) } }).filter { it.isNotEmpty() }.toHashSet()
        val outData = HashMap<String, MutableList<Programme>>()
        val outNames = HashMap<String, String>()
        val errs = mutableListOf<String>()

        for (url in urls) {
            try {
                val file = cached(ctx, url)
                parse(file, wantedIds, wantedNames, outData, outNames)
            } catch (e: Exception) {
                errs += "${url.substringAfter("//").substringBefore('/')}: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        outData.values.forEach { it.sortBy { p -> p.start } }
        data = outData
        nameToId = outNames
        loadedAt = System.currentTimeMillis()
        if (outData.isEmpty()) {
            state = State.ERROR
            message = if (errs.isNotEmpty()) "No se pudo cargar la guía: " + errs.joinToString("; ")
            else "La guía no tiene información para tus canales."
        } else {
            state = State.READY
            message = "Guía cargada: ${outData.size} canales con programación."
        }
        notifyChanged()
    }

    /** Guarda la guía descargada en caché por 12 horas. */
    private fun cached(ctx: Context, url: String): File {
        val dir = File(ctx.cacheDir, "epg").apply { mkdirs() }
        val f = File(dir, "g" + url.hashCode().toUInt().toString() + ".dat")
        if (f.exists() && f.length() > 0 && System.currentTimeMillis() - f.lastModified() < 12 * HOUR) return f
        val tmp = File(dir, f.name + ".tmp")
        val req = Request.Builder().url(url).header("User-Agent", "MiTV (Android TV)").build()
        Sources.http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val body = resp.body ?: error("vacía")
            tmp.outputStream().use { out -> body.byteStream().copyTo(out) }
        }
        if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
        return f
    }

    private fun parse(
        file: File,
        wantedIds: Set<String>,
        wantedNames: Set<String>,
        outData: HashMap<String, MutableList<Programme>>,
        outNames: HashMap<String, String>,
    ) {
        val now = System.currentTimeMillis()
        val windowStart = now - 2 * HOUR
        val windowEnd = now + 36 * HOUR
        val fmtTz = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
        val fmtUtc = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        fun time(s: String?): Long {
            if (s.isNullOrBlank()) return 0
            val t = s.trim()
            return try {
                if (t.length >= 20) fmtTz.parse(t)?.time ?: 0 else fmtUtc.parse(t.take(14))?.time ?: 0
            } catch (_: Exception) { 0 }
        }

        var input: InputStream = BufferedInputStream(FileInputStream(file), 64 * 1024)
        input.mark(4)
        val b1 = input.read(); val b2 = input.read()
        input.reset()
        if (b1 == 0x1f && b2 == 0x8b) input = GZIPInputStream(input, 64 * 1024)

        input.use { stream ->
            val p = Xml.newPullParser()
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            p.setInput(stream, null)

            val keep = HashSet<String>()
            var channelId: String? = null
            var progChannel: String? = null
            var progStart = 0L
            var progStop = 0L
            var title: String? = null
            var desc: String? = null

            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "channel" -> {
                            channelId = p.getAttributeValue(null, "id")?.lowercase()
                            channelId?.let {
                                if (it in wantedIds) keep += it
                                // El id de la guía también sirve como nombre ("Telefe.ar" → "telefe")
                                val n = idName(it)
                                if (n in wantedNames) { keep += it; outNames.putIfAbsent(n, it) }
                            }
                        }
                        "display-name" -> {
                            val id = channelId
                            if (id != null) {
                                val n = Text.norm(p.nextText())
                                if (n in wantedNames) {
                                    keep += id
                                    outNames.putIfAbsent(n, id)
                                }
                            }
                        }
                        "programme" -> {
                            val ch = p.getAttributeValue(null, "channel")?.lowercase()
                            if (ch != null && (ch in keep || ch in wantedIds)) {
                                progChannel = ch
                                progStart = time(p.getAttributeValue(null, "start"))
                                progStop = time(p.getAttributeValue(null, "stop"))
                                title = null; desc = null
                            } else progChannel = null
                        }
                        "title" -> if (progChannel != null && title == null) title = p.nextText()
                        "desc" -> if (progChannel != null && desc == null) desc = p.nextText()
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    when (p.name) {
                        "channel" -> channelId = null
                        "programme" -> {
                            val ch = progChannel
                            val t = title
                            if (ch != null && t != null && progStop > windowStart && progStart < windowEnd) {
                                outData.getOrPut(ch) { mutableListOf() } += Programme(progStart, progStop, t, desc)
                            }
                            progChannel = null
                        }
                    }
                }
                ev = p.next()
            }
        }
    }

    /** "TelefeInternacional.ar@SD" → "telefeinternacional" */
    private fun idName(id: String): String =
        Text.norm(id.substringBefore('@').substringBeforeLast('.'))

    private const val HOUR = 3_600_000L
}
