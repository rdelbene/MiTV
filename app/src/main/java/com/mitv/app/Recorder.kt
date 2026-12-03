package com.mitv.app

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Graba una señal a un archivo:
 *  - HLS (.m3u8): elige la calidad entre las variantes disponibles, baja los segmentos
 *    a medida que salen (en vivo) o todos (a pedido) y los une en un solo archivo.
 *    Soporta segmentos cifrados con AES-128.
 *  - Directo (.ts, .mp4, .mkv…): copia el flujo tal cual.
 * Se detiene al llegar a la hora de fin, al pedirlo el usuario o si falta espacio.
 */
class Recorder(
    private val url: String,
    private val quality: RecQuality,
    private val endAt: Long,                 // 0 = hasta completar (a pedido) o detener
    private val out: File,
    private val shouldStop: () -> Boolean,
    private val isPaused: () -> Boolean = { false },
    private val spaceLeft: () -> Long,       // bytes que todavía se pueden usar
    private val onProgress: (Long) -> Unit,  // bytes escritos
) {
    class NoSpace : Exception("Sin espacio suficiente")

    private val client: OkHttpClient = Sources.http.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private var written = 0L
    private val keys = HashMap<String, ByteArray>()

    fun run(): String {
        out.parentFile?.mkdirs()
        val lower = url.lowercase()
        return if ("m3u8" in lower || looksLikeHls()) recordHls() else recordDirect()
    }

    private fun looksLikeHls(): Boolean = try {
        client.newCall(Request.Builder().url(url).header("Range", "bytes=0-512").build()).execute().use { r ->
            val type = r.header("Content-Type").orEmpty().lowercase()
            "mpegurl" in type || (r.body?.string()?.startsWith("#EXTM3U") == true)
        }
    } catch (_: Exception) { false }

    private fun text(u: String): String =
        client.newCall(Request.Builder().url(u).header("User-Agent", "MiTV (Android TV)").build()).execute().use { r ->
            if (!r.isSuccessful) error("HTTP ${r.code}")
            r.body?.string().orEmpty()
        }

    private fun bytes(u: String): ByteArray =
        client.newCall(Request.Builder().url(u).header("User-Agent", "MiTV (Android TV)").build()).execute().use { r ->
            if (!r.isSuccessful) error("HTTP ${r.code}")
            r.body?.bytes() ?: ByteArray(0)
        }

    private fun resolve(base: String, ref: String): String = try { URI(base).resolve(ref.trim()).toString() } catch (_: Exception) { ref }

    private fun attr(line: String, name: String): String? =
        Regex("""$name=("[^"]*"|[^,]*)""").find(line)?.groupValues?.get(1)?.trim('"')

    private fun write(fos: FileOutputStream, data: ByteArray) {
        if (data.isEmpty()) return
        if (spaceLeft() - data.size < 0) throw NoSpace()
        fos.write(data)
        written += data.size
        onProgress(written)
    }

    private fun timeUp() = endAt > 0 && System.currentTimeMillis() >= endAt

    // ---------- HLS ----------

    /** Elige la variante según la calidad pedida (por ancho de banda). */
    private fun pickVariant(master: String, base: String): String {
        data class V(val bw: Long, val uri: String, val separateAudio: Boolean)
        val lines = master.lines()
        val vars = mutableListOf<V>()
        val audioGroupsWithUri = lines.filter { it.startsWith("#EXT-X-MEDIA") && "TYPE=AUDIO" in it && "URI=" in it }
            .mapNotNull { attr(it, "GROUP-ID") }.toSet()
        for (i in lines.indices) {
            val l = lines[i]
            if (!l.startsWith("#EXT-X-STREAM-INF")) continue
            val uri = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: continue
            val bw = attr(l, "AVERAGE-BANDWIDTH")?.toLongOrNull() ?: attr(l, "BANDWIDTH")?.toLongOrNull() ?: 0
            vars += V(bw, resolve(base, uri), attr(l, "AUDIO") in audioGroupsWithUri)
        }
        if (vars.isEmpty()) return base
        // Preferimos variantes con el audio incluido (las de audio aparte no se pueden unir acá)
        val pool = vars.filter { !it.separateAudio }.ifEmpty { vars }.sortedBy { it.bw }
        val chosen = when (quality) {
            RecQuality.HIGH -> pool.last()
            RecQuality.MIN -> pool.first()
            else -> pool.lastOrNull { it.bw <= quality.maxBitrate } ?: pool.first()
        }
        return chosen.uri
    }

    private fun recordHls(): String {
        var mediaUrl = url
        val first = text(url)
        if ("#EXT-X-STREAM-INF" in first) mediaUrl = pickVariant(first, url)
        var lastSeq = -1L
        var mapWritten = false
        var ext = "ts"
        FileOutputStream(out, true).use { fos ->
            while (true) {
                if (shouldStop() || timeUp()) break
                val pl = if (mediaUrl == url && lastSeq < 0 && "#EXTINF" in first) first else text(mediaUrl)
                val lines = pl.lines()
                val target = lines.firstOrNull { it.startsWith("#EXT-X-TARGETDURATION") }?.substringAfter(':')?.trim()?.toDoubleOrNull() ?: 6.0
                var seq = lines.firstOrNull { it.startsWith("#EXT-X-MEDIA-SEQUENCE") }?.substringAfter(':')?.trim()?.toLongOrNull() ?: 0L
                var keyMethod: String? = null
                var keyUri: String? = null
                var keyIv: String? = null
                var newSegments = 0
                for (l in lines) {
                    when {
                        l.startsWith("#EXT-X-KEY") -> {
                            keyMethod = attr(l, "METHOD")
                            keyUri = attr(l, "URI")?.let { resolve(mediaUrl, it) }
                            keyIv = attr(l, "IV")
                            if (keyMethod != null && keyMethod != "NONE" && keyMethod != "AES-128") {
                                error("esta señal usa un cifrado que no se puede grabar")
                            }
                        }
                        l.startsWith("#EXT-X-MAP") && !mapWritten -> {
                            attr(l, "URI")?.let { write(fos, bytes(resolve(mediaUrl, it))) }
                            mapWritten = true
                            ext = "mp4"
                        }
                        l.isNotBlank() && !l.startsWith("#") -> {
                            val s = seq++
                            if (s <= lastSeq) continue
                            if (shouldStop() || timeUp()) break
                            if (isPaused()) { lastSeq = s; continue }   // en pausa: se saltea
                            var data = try { bytes(resolve(mediaUrl, l)) } catch (e: Exception) { lastSeq = s; continue }
                            if (keyMethod == "AES-128" && keyUri != null) data = decrypt(data, keyUri!!, keyIv, s)
                            write(fos, data)
                            lastSeq = s
                            newSegments++
                        }
                    }
                }
                if ("#EXT-X-ENDLIST" in pl) break      // a pedido: terminó
                // En vivo: esperamos el próximo segmento
                Thread.sleep(((if (newSegments == 0) target / 2 else target) * 1000).toLong().coerceIn(1000, 10_000))
            }
        }
        return ext
    }

    private fun decrypt(data: ByteArray, keyUri: String, ivHex: String?, seq: Long): ByteArray {
        val key = keys.getOrPut(keyUri) { bytes(keyUri) }
        val iv = ByteArray(16)
        if (ivHex != null) {
            val hex = ivHex.removePrefix("0x").removePrefix("0X").padStart(32, '0')
            for (i in 0 until 16) iv[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        } else {
            for (i in 0 until 8) iv[15 - i] = (seq shr (8 * i)).toByte()
        }
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return c.doFinal(data)
    }

    // ---------- Directo ----------

    private fun recordDirect(): String {
        val ext = url.substringBefore('?').substringAfterLast('.', "ts").lowercase().take(4).ifBlank { "ts" }
        client.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url(url).header("User-Agent", "MiTV (Android TV)").build()).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                val body = r.body ?: error("sin datos")
                val len = body.contentLength()
                if (len > 0 && len > spaceLeft()) throw NoSpace()
                FileOutputStream(out, true).use { fos ->
                    val buf = ByteArray(256 * 1024)
                    val ins = body.byteStream()
                    while (true) {
                        if (shouldStop() || timeUp()) break
                        val n = ins.read(buf)
                        if (n < 0) break
                        if (!isPaused()) write(fos, buf.copyOf(n))
                    }
                }
            }
        return ext
    }
}
