package com.mitv.app

import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build

/**
 * Volumen parejo entre canales: comprime los picos y sube lo que suena bajo,
 * para que no haya saltos de volumen al hacer zapping.
 * (Si el equipo manda el audio sin procesar al televisor o barra de sonido —por ejemplo Dolby—,
 * el sistema no permite nivelarlo y simplemente no hace nada.)
 */
class Leveler {
    private var dp: DynamicsProcessing? = null
    private var le: LoudnessEnhancer? = null
    private var session = 0

    fun attach(audioSession: Int, enabled: Boolean) {
        if (audioSession == session && (dp != null || le != null)) { setEnabled(enabled); return }
        release()
        session = audioSession
        if (audioSession == 0 || !enabled) return
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                val cfg = DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
                    false, 0, true, 1, false, 0, true,
                ).build()
                val d = DynamicsProcessing(0, audioSession, cfg)
                // Compresor: a partir de -26 dB comprime 4:1 y después sube 9 dB el conjunto
                d.setMbcBandAllChannelsTo(0, DynamicsProcessing.MbcBand(
                    true, 20_000f, 8f, 250f, 4f, -26f, 6f, -70f, 1f, 0f, 9f,
                ))
                // Limitador: nada por encima de -1,5 dB (evita que algo "reviente")
                d.setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 80f, 12f, -1.5f, 0f))
                d.setEnabled(true)
                dp = d
            } else {
                le = LoudnessEnhancer(audioSession).apply { setTargetGain(400); setEnabled(true) }
            }
        } catch (_: Exception) {
            release()
        }
    }

    fun setEnabled(on: Boolean) {
        try { dp?.setEnabled(on); le?.setEnabled(on) } catch (_: Exception) {}
    }

    fun release() {
        try { dp?.release() } catch (_: Exception) {}
        try { le?.release() } catch (_: Exception) {}
        dp = null; le = null; session = 0
    }
}
