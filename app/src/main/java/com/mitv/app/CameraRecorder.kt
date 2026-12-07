package com.mitv.app

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.HandlerThread
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Graba una cámara (RTSP) a un .mp4 sin volver a codificar el video:
 * ExoPlayer recibe la señal y, en vez de mostrarla, le pasa cada cuadro a MediaMuxer.
 * El audio de las Tapo (G.711) se convierte a AAC para que el .mp4 se escuche en cualquier lado.
 * Si la cámara se corta, se reconecta sola y sigue en el mismo archivo.
 */
@OptIn(UnstableApi::class)
class CameraRecorder(
    private val ctx: Context,
    private val url: String,
    private val endAt: Long,
    private val out: File,
    private val shouldStop: () -> Boolean,
    private val isPaused: () -> Boolean,
    private val spaceLeft: () -> Long,
    private val onProgress: (Long) -> Unit,
) {
    @Volatile private var failure: String? = null
    @Volatile private var lastSampleAt = 0L
    private val sink = Sink()

    fun run(): String {
        out.parentFile?.mkdirs()
        val thread = HandlerThread("mitv-cam-rec").apply { start() }
        val h = Handler(thread.looper)
        var player: ExoPlayer? = null
        fun open() {
            player?.release()
            val p = ExoPlayer.Builder(ctx, RenderersFactory { _, _, _, _, _ ->
                arrayOf<Renderer>(Capture(C.TRACK_TYPE_VIDEO), Capture(C.TRACK_TYPE_AUDIO))
            }).setLooper(thread.looper).build()
            p.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    failure = error.errorCodeName
                    sink.resync()
                    // Se reintenta en unos segundos
                    h.postDelayed({ if (!shouldStop()) open() }, 4000)
                }
            })
            p.setMediaSource(RtspMediaSource.Factory().setForceUseRtpTcp(true).setTimeoutMs(10_000)
                .createMediaSource(MediaItem.fromUri(url)))
            p.prepare()
            p.playWhenReady = true
            player = p
            lastSampleAt = System.currentTimeMillis()
        }
        h.post { open() }
        try {
            while (true) {
                Thread.sleep(500)
                if (shouldStop()) break
                if (endAt > 0 && System.currentTimeMillis() >= endAt) break
                if (spaceLeft() < 20L * 1024 * 1024) throw Recorder.NoSpace()
                // Sin cuadros nuevos por 20 s: reconectar
                if (!isPaused() && System.currentTimeMillis() - lastSampleAt > 20_000) {
                    lastSampleAt = System.currentTimeMillis()
                    h.post { sink.resync(); open() }
                }
                onProgress(sink.written)
            }
        } finally {
            val done = CountDownLatch(1)
            h.post {
                try { player?.release() } catch (_: Exception) {}
                sink.finish()
                done.countDown()
            }
            done.await(10, TimeUnit.SECONDS)
            thread.quitSafely()
        }
        if (!sink.started) error(failure?.let { "La cámara no respondió ($it). Revisá IP, usuario y clave." } ?: "La cámara no mandó video")
        onProgress(sink.written)
        return "mp4"
    }

    // ---------- Recibe cuadros sin decodificarlos ----------

    private inner class Capture(type: Int) : BaseRenderer(type) {
        private val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
        private var ended = false

        override fun getName() = "MiTVCapture"
        override fun isReady() = true
        override fun isEnded() = ended

        override fun supportsFormat(format: Format): Int {
            val mime = format.sampleMimeType
            val ok = when (trackType) {
                C.TRACK_TYPE_VIDEO -> mime == MimeTypes.VIDEO_H264 || mime == MimeTypes.VIDEO_H265
                C.TRACK_TYPE_AUDIO -> mime == MimeTypes.AUDIO_AAC || mime == MimeTypes.AUDIO_ALAW || mime == MimeTypes.AUDIO_MLAW
                else -> false
            }
            return RendererCapabilities.create(if (ok) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE)
        }

        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            var n = 0
            while (n++ < 200) {
                buffer.clear()
                when (readSource(formatHolder, buffer, 0)) {
                    C.RESULT_FORMAT_READ -> formatHolder.format?.let { sink.format(trackType, it) }
                    C.RESULT_BUFFER_READ -> {
                        if (buffer.isEndOfStream) { ended = true; return }
                        buffer.flip()
                        val data = buffer.data ?: continue
                        val bytes = ByteArray(data.remaining()).also { data.get(it) }
                        lastSampleAt = System.currentTimeMillis()
                        sink.sample(trackType, bytes, buffer.timeUs, buffer.isKeyFrame)
                    }
                    else -> return
                }
            }
        }
    }

    // ---------- Arma el .mp4 ----------

    private inner class Sink {
        private val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false; private set
        var written = 0L; private set
        private var videoFmt: MediaFormat? = null
        private var audioFmt: MediaFormat? = null
        private var audioExpected = false
        private var videoReadyAt = 0L
        private var vTrack = -1
        private var aTrack = -1
        private var videoMime = ""
        private val pending = ArrayList<Triple<Int, ByteArray, Pair<Long, Int>>>()   // pista, datos, (tiempo, flags)

        // Tiempo: el archivo es continuo aunque haya pausas o cortes
        private var offset = Long.MIN_VALUE
        private var needSync = true
        private var lastV = -1L
        private var lastA = -1L
        private var lastRawV = 0L

        // Audio G.711 → AAC
        private var encoder: MediaCodec? = null
        private var alaw = true
        private var rate = 8000
        private var channels = 1
        private var wasPaused = false

        fun resync() { needSync = true }

        fun format(type: Int, f: Format) {
            if (type == C.TRACK_TYPE_VIDEO) {
                if (videoFmt != null) return
                videoMime = f.sampleMimeType ?: MimeTypes.VIDEO_H264
                val w = if (f.width > 0) f.width else 1920
                val hgt = if (f.height > 0) f.height else 1080
                val mf = MediaFormat.createVideoFormat(videoMime, w, hgt)
                f.initializationData.forEachIndexed { i, b -> mf.setByteBuffer("csd-$i", ByteBuffer.wrap(b)) }
                if (f.initializationData.isEmpty()) return   // se arma con el primer cuadro clave
                videoFmt = mf
                videoReadyAt = System.currentTimeMillis()
                maybeStart()
            } else {
                audioExpected = true
                if (audioFmt != null || encoder != null) return
                rate = if (f.sampleRate > 0) f.sampleRate else 8000
                channels = if (f.channelCount > 0) f.channelCount else 1
                when (f.sampleMimeType) {
                    MimeTypes.AUDIO_AAC -> {
                        val mf = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels)
                        f.initializationData.firstOrNull()?.let { mf.setByteBuffer("csd-0", ByteBuffer.wrap(it)) }
                        audioFmt = mf
                        maybeStart()
                    }
                    else -> try {
                        alaw = f.sampleMimeType == MimeTypes.AUDIO_ALAW
                        val mf = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
                            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                            setInteger(MediaFormat.KEY_BIT_RATE, 48_000)
                        }
                        encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                            configure(mf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); start()
                        }
                    } catch (_: Exception) { encoder = null; audioExpected = false }   // sin audio
                }
            }
        }

        /** Arranca cuando está el video y el audio (o pasaron 3 s sin audio). */
        private fun maybeStart() {
            if (started || videoFmt == null) return
            val waitAudio = audioExpected && audioFmt == null && System.currentTimeMillis() - videoReadyAt < 3000
            if (waitAudio) return
            vTrack = muxer.addTrack(videoFmt!!)
            audioFmt?.let { aTrack = muxer.addTrack(it) }
            muxer.start()
            started = true
            pending.forEach { (t, d, tf) -> write(t, d, tf.first, tf.second) }
            pending.clear()
        }

        fun sample(type: Int, data: ByteArray, timeUs: Long, key: Boolean) {
            val paused = isPaused()
            if (paused) { wasPaused = true; return }
            if (wasPaused) { wasPaused = false; needSync = true }
            if (type == C.TRACK_TYPE_VIDEO) {
                if (videoFmt == null && key) buildVideoFormat(data)
                if (needSync) {
                    if (!key) return
                    // Primer cuadro clave (al empezar, tras una pausa o un corte): el archivo sigue sin saltos
                    offset = if (lastV < 0) timeUs else timeUs - lastV - 40_000
                    needSync = false
                }
                lastRawV = timeUs
                val pts = timeUs - offset
                if (pts <= lastV) return
                lastV = pts
                queue(vTrackOrPending(), data, pts, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            } else {
                if (needSync || offset == Long.MIN_VALUE) return
                val pts = timeUs - offset
                if (pts < 0) return
                val enc = encoder
                if (enc != null) encode(enc, data, pts) else {
                    if (pts <= lastA) return
                    lastA = pts
                    queue(AUDIO, data, pts, 0)
                }
            }
            if (!started) maybeStart()
        }

        private val AUDIO = 1
        private val VIDEO = 0
        private fun vTrackOrPending() = VIDEO

        private fun queue(which: Int, data: ByteArray, pts: Long, flags: Int) {
            if (started) write(which, data, pts, flags)
            else if (pending.size < 600) pending += Triple(which, data, pts to flags)
        }

        private fun write(which: Int, data: ByteArray, pts: Long, flags: Int) {
            val track = if (which == VIDEO) vTrack else aTrack
            if (track < 0) return
            val info = MediaCodec.BufferInfo().apply { set(0, data.size, pts, flags) }
            try {
                muxer.writeSampleData(track, ByteBuffer.wrap(data), info)
                written += data.size
            } catch (_: Exception) {}
        }

        /** Algunas cámaras no mandan SPS/PPS en la descripción: se sacan del primer cuadro clave. */
        private fun buildVideoFormat(frame: ByteArray) {
            if (videoMime != MimeTypes.VIDEO_H264 && videoMime.isNotEmpty()) return
            val nals = splitNals(frame)
            val sps = nals.firstOrNull { (it[4].toInt() and 0x1f) == 7 } ?: return
            val pps = nals.firstOrNull { (it[4].toInt() and 0x1f) == 8 } ?: return
            val mf = MediaFormat.createVideoFormat(MimeTypes.VIDEO_H264, 1920, 1080)
            mf.setByteBuffer("csd-0", ByteBuffer.wrap(sps)); mf.setByteBuffer("csd-1", ByteBuffer.wrap(pps))
            videoFmt = mf
            videoReadyAt = System.currentTimeMillis()
        }

        private fun splitNals(b: ByteArray): List<ByteArray> {
            val starts = mutableListOf<Int>()
            var i = 0
            while (i + 3 < b.size) {
                if (b[i] == 0.toByte() && b[i + 1] == 0.toByte() && b[i + 2] == 0.toByte() && b[i + 3] == 1.toByte()) { starts += i; i += 4 } else i++
            }
            return starts.mapIndexed { k, s -> b.copyOfRange(s, if (k + 1 < starts.size) starts[k + 1] else b.size) }
                .filter { it.size > 4 }
        }

        // ----- G.711 → PCM → AAC -----

        private fun encode(enc: MediaCodec, g711: ByteArray, pts: Long) {
            val pcm = ByteArray(g711.size * 2)
            for (k in g711.indices) {
                val s = if (alaw) alawToPcm(g711[k].toInt() and 0xff) else ulawToPcm(g711[k].toInt() and 0xff)
                pcm[2 * k] = (s and 0xff).toByte(); pcm[2 * k + 1] = ((s shr 8) and 0xff).toByte()
            }
            try {
                var off = 0
                while (off < pcm.size) {
                    val idx = enc.dequeueInputBuffer(10_000)
                    if (idx < 0) break
                    val inBuf = enc.getInputBuffer(idx) ?: break
                    val n = minOf(inBuf.capacity(), pcm.size - off)
                    inBuf.clear(); inBuf.put(pcm, off, n)
                    val t = pts + off.toLong() / 2 / channels * 1_000_000L / rate
                    enc.queueInputBuffer(idx, 0, n, t, 0)
                    off += n
                }
                drain(enc)
            } catch (_: Exception) {}
        }

        private fun drain(enc: MediaCodec) {
            val info = MediaCodec.BufferInfo()
            while (true) {
                val idx = enc.dequeueOutputBuffer(info, 0)
                when {
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { if (audioFmt == null) { audioFmt = enc.outputFormat; maybeStart() } }
                    idx < 0 -> return
                    else -> {
                        val buf = enc.getOutputBuffer(idx)
                        if (buf != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.presentationTimeUs > lastA) {
                            val bytes = ByteArray(info.size)
                            buf.position(info.offset); buf.get(bytes)
                            lastA = info.presentationTimeUs
                            queue(AUDIO, bytes, info.presentationTimeUs, 0)
                        }
                        enc.releaseOutputBuffer(idx, false)
                    }
                }
            }
        }

        private fun alawToPcm(v0: Int): Int {
            val v = v0 xor 0x55
            val sign = v and 0x80
            val exp = (v and 0x70) shr 4
            var mant = v and 0x0f
            mant = if (exp == 0) (mant shl 4) + 8 else ((mant shl 4) + 0x108) shl (exp - 1)
            return if (sign != 0) mant else -mant
        }

        private fun ulawToPcm(v0: Int): Int {
            val v = v0.inv() and 0xff
            val sign = v and 0x80
            val exp = (v shr 4) and 0x07
            val mant = v and 0x0f
            val s = (((mant shl 3) + 0x84) shl exp) - 0x84
            return if (sign != 0) -s else s
        }

        fun finish() {
            try { encoder?.stop(); encoder?.release() } catch (_: Exception) {}
            try { if (started) muxer.stop() } catch (_: Exception) {}
            try { muxer.release() } catch (_: Exception) {}
        }
    }
}
