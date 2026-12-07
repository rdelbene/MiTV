package com.mitv.app

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory

/**
 * Reproductores de MiTV. Usan la misma conexión que las descargas (OkHttp):
 * siguen redirecciones http↔https (por ejemplo archive.org o Dropbox), mandan
 * el mismo identificador y, si el equipo no tiene un decodificador, prueban otro.
 * Así, lo que se puede descargar también se puede ver.
 */
object Players {
    const val USER_AGENT = "MiTV (Android TV)"

    @OptIn(UnstableApi::class)
    fun build(ctx: Context, load: LoadControl? = null): ExoPlayer {
        val http = OkHttpDataSource.Factory(Sources.http).setUserAgent(USER_AGENT)
        val data = DefaultDataSource.Factory(ctx, http)
        val renderers = DefaultRenderersFactory(ctx)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        val b = ExoPlayer.Builder(ctx, renderers).setMediaSourceFactory(DefaultMediaSourceFactory(data))
        if (load != null) b.setLoadControl(load)
        return b.build()
    }

    /**
     * Arregla links mal escritos o que abren una página en vez del video:
     * "ttps://", "https:/x", "dl dropbox.com", páginas de Dropbox y de Google Drive.
     */
    fun fixUrl(raw: String): String {
        var u = raw.trim()
        if (u.startsWith("ttps://")) u = "h$u"
        if (u.startsWith("ttp://")) u = "h$u"
        u = u.replace(Regex("^(https?):/(?!/)"), "$1://")
        u = u.replace("://dl dropbox.com", "://dl.dropbox.com")
        // Página de Dropbox (www.dropbox.com/...?dl=0) → archivo directo
        if (Regex("^https?://(www\\.)?dropbox\\.com/", RegexOption.IGNORE_CASE).containsMatchIn(u)) {
            u = u.replaceFirst(Regex("^https?://(www\\.)?dropbox\\.com/", RegexOption.IGNORE_CASE), "https://dl.dropboxusercontent.com/")
                .replace("dl=0", "dl=1")
        }
        // Página de Google Drive → descarga directa
        Regex("drive\\.google\\.com/file/d/([\\w-]+)").find(u)?.let {
            u = "https://drive.google.com/uc?export=download&id=${it.groupValues[1]}"
        }
        return u
    }

    /** Explicación entendible de por qué no se pudo reproducir. */
    fun reason(e: PlaybackException): String = when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "el archivo ya no está en el servidor"
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "el servidor no responde"
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED -> "el formato del archivo no se puede leer mientras se transmite"
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> "este equipo no puede decodificar ese video"
        else -> e.errorCodeName
    }
}
