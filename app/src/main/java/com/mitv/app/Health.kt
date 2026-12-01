package com.mitv.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Revisa qué canales funcionan: prueba cada señal en segundo plano,
 * marca los caídos y, si querés, los oculta. Se repite sola una vez por día.
 */
object Health {
    private const val PREFS = "mitv_health"
    private const val KEY_STATUS = "status"
    private const val KEY_LAST = "last_run"
    private const val KEY_HIDE = "hide_dead"
    private const val DAY = 24 * 3_600_000L

    /** url → true (anda) / false (caída) */
    private val status = ConcurrentHashMap<String, Boolean>()
    @Volatile private var loaded = false
    private val running = AtomicBoolean(false)
    @Volatile var checked = 0; private set
    @Volatile var total = 0; private set
    @Volatile var lastSummary = ""; private set

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun notifyChanged() = main.post { listeners.forEach { it() } }

    private val client by lazy {
        Sources.http.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val isRunning get() = running.get()
    @Volatile private var cancelled = false
    @Volatile private var pool: java.util.concurrent.ExecutorService? = null

    /** Detiene la revisión en curso (lo ya revisado se guarda). */
    fun cancel() {
        cancelled = true
        pool?.shutdownNow()
    }

    fun hideDead(ctx: Context) = prefs(ctx).getBoolean(KEY_HIDE, false)
    fun setHideDead(ctx: Context, hide: Boolean) = prefs(ctx).edit().putBoolean(KEY_HIDE, hide).apply()

    @Synchronized
    private fun ensureLoaded(ctx: Context) {
        if (loaded) return
        loaded = true
        try {
            val o = JSONObject(prefs(ctx).getString(KEY_STATUS, "{}") ?: "{}")
            for (k in o.keys()) status[k] = o.getBoolean(k)
            lastSummary = summary()
        } catch (_: Exception) {
        }
    }

    private fun save(ctx: Context) {
        val o = JSONObject()
        status.forEach { (k, v) -> o.put(k, v) }
        prefs(ctx).edit().putString(KEY_STATUS, o.toString()).putLong(KEY_LAST, System.currentTimeMillis()).apply()
    }

    /** Caído = se revisó y ninguna de sus señales anda. */
    fun isDead(e: MediaEntry): Boolean =
        e.isLive && e.urls.all { status[it] == false }

    /** La primera señal que anda (para empezar por ahí). */
    fun bestIndex(e: MediaEntry): Int =
        e.urls.indexOfFirst { status[it] == true }.takeIf { it >= 0 }
            ?: e.urls.indexOfFirst { status[it] != false }.coerceAtLeast(0)

    private fun summary(): String {
        val live = Library.live
        if (live.isEmpty() || status.isEmpty()) return ""
        val dead = live.count { isDead(it) }
        return "$dead de ${live.size} canales sin señal"
    }

    fun filter(ctx: Context, list: List<MediaEntry>): List<MediaEntry> =
        if (hideDead(ctx)) list.filter { !isDead(it) } else list

    /** Revisión automática: una vez por día. */
    fun autoCheck(ctx: Context) {
        ensureLoaded(ctx)
        if (!ctx.isTv()) return   // en el celular no gastamos batería: sólo a pedido
        val last = prefs(ctx).getLong(KEY_LAST, 0)
        if (System.currentTimeMillis() - last > DAY) checkAll(ctx)
    }

    fun checkAll(ctx: Context) {
        val app = ctx.applicationContext
        ensureLoaded(app)
        val channels = Library.live
        val urls = channels.flatMap { it.urls }.filter { it.startsWith("http") }.distinct()
        if (urls.isEmpty() || !running.compareAndSet(false, true)) return
        total = urls.size
        checked = 0
        cancelled = false
        notifyChanged()
        thread(isDaemon = true, name = "mitv-health") {
            val pool = Executors.newFixedThreadPool(8).also { this.pool = it }
            val count = AtomicInteger(0)
            val deadline = System.currentTimeMillis() + 5 * 60_000L   // nunca más de 5 minutos
            try {
                urls.forEach { url ->
                    pool.execute {
                        if (cancelled || System.currentTimeMillis() > deadline) return@execute
                        status[url] = probe(url)
                        val n = count.incrementAndGet()
                        checked = n
                        if (n % 25 == 0) notifyChanged()
                    }
                }
                pool.shutdown()
                pool.awaitTermination(6, TimeUnit.MINUTES)
                pool.shutdownNow()
                save(app)
                lastSummary = summary()
            } catch (_: Exception) {
            } finally {
                if (cancelled) { save(app); lastSummary = summary() }
                this.pool = null
                running.set(false)
                notifyChanged()
            }
        }
    }

    /** Prueba una señal con el cliente indicado y guarda el resultado. */
    fun probeNow(c: okhttp3.OkHttpClient, url: String): Boolean =
        probe(url, c).also { status[url] = it }

    private fun probe(url: String, c: okhttp3.OkHttpClient = client): Boolean = try {
        val req = Request.Builder().url(url)
            .header("User-Agent", "MiTV (Android TV)")
            .header("Range", "bytes=0-4095")
            .build()
        c.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@use false
            val buf = ByteArray(4096)
            val n = r.body?.byteStream()?.read(buf) ?: -1
            when {
                n <= 0 -> false
                "m3u8" in url.lowercase() -> String(buf, 0, n).contains("#EXTM3U")
                else -> true
            }
        }
    } catch (_: Exception) {
        false
    }
}
