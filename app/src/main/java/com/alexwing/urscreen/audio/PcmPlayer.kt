package com.alexwing.urscreen.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.alexwing.urscreen.protocol.AudioFormatInfo
import kotlin.math.max

/**
 * Reproduce el PCM de 16 bits que va saliendo de [queue]. Va en su propio hilo porque `AudioTrack.write` bloquea hasta
 * que hay sitio: ese bloqueo es lo que marca el ritmo de la reproducción.
 *
 * El búfer del `AudioTrack` es corto (unos 60 ms) a propósito: el retraso total es lo que haya en la cola más lo que
 * haya aquí, y la cola ya se encarga de absorber la irregularidad con la que llegan los trozos.
 */
class PcmPlayer(private val format: AudioFormatInfo, private val queue: JitterQueue) : Thread("urscreen-audio") {

    @Volatile
    private var running = true

    @Volatile
    var underruns = 0
        private set

    /** Para la reproducción. Despierta al hilo aunque esté esperando un trozo. */
    fun shutdown() {
        running = false
        queue.close()
        interrupt()
    }

    override fun run() {
        val mask = if (format.channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val bytesPerMs = format.sampleRate * format.channels * 2 / 1000
        val minimum = AudioTrack.getMinBufferSize(format.sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(format.sampleRate)
                        .setChannelMask(mask)
                        .build(),
                )
                .setBufferSizeInBytes(max(minimum, bytesPerMs * BUFFER_MS))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
        } catch (e: Exception) {
            return // sin salida de audio no hay nada que hacer; la app sigue como si no se hubiera pedido
        }
        try {
            var started = false
            var lastUnderruns = 0
            while (running) {
                val chunk = queue.take(100) ?: continue
                if (!started) {
                    // Se arranca con el primer trozo en la mano: una pista que suena sin datos cuenta como corte.
                    track.play()
                    started = true
                    lastUnderruns = track.underrunCount
                }
                track.write(chunk.pcm, 0, chunk.pcm.size)
                // Un corte real de la pista: se junta algo de audio antes de seguir, en vez de sonar a golpes.
                val now = track.underrunCount
                if (now > lastUnderruns) queue.rebuffer()
                lastUnderruns = now
                underruns = now
            }
        } finally {
            runCatching { track.pause(); track.flush() }
            track.release()
        }
    }

    private companion object {
        const val BUFFER_MS = 60
    }
}
