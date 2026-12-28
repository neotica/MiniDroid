package id.neotica.minidroid

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import id.neotica.minidroid.core.AudioStreamServerCore

/**
 * Streams 44.1 kHz 16-bit LE stereo PCM from Goldfish audio (/dev/eac via shared KMP
 * AudioStreamServerCore) straight into Android's native AudioTrack.
 */
class AudioPlaybackServer(
    port: Int = EmulatorService.AUDIO_PORT
) {
    @Volatile
    var pcmTap: ((ByteArray, Int) -> Unit)? = null

    private val trackLock = Any()
    private var track: AudioTrack? = null
    private var playing = false

    private val core = AudioStreamServerCore(
        port = port,
        onPcm = { buf, len -> writePcm(buf, len) },
        onIdle = { pauseAndFlush() },
        onSessionEnded = { releaseTrack() }
    )

    fun start() = core.start()

    fun stop() {
        core.stop()
        releaseTrack()
    }

    private fun ensureTrackLocked(): AudioTrack? {
        track?.let { return it }
        val sampleRate = AudioStreamServerCore.SAMPLE_RATE
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(8192)
        val bufSize = maxOf(minBuf * 2, 16384)
        return try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(bufSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
                .also { track = it }
        } catch (_: Exception) {
            null
        }
    }

    private fun writePcm(buf: ByteArray, len: Int) {
        pcmTap?.let { tap ->
            try {
                tap(buf, len)
            } catch (_: Exception) {
            }
        }
        val t = synchronized(trackLock) {
            val tr = ensureTrackLocked() ?: return
            if (!playing) {
                try {
                    tr.play()
                    playing = true
                } catch (_: Exception) {
                    return
                }
            }
            tr
        }
        try {
            t.write(buf, 0, len, AudioTrack.WRITE_BLOCKING)
        } catch (_: Exception) {
        }
    }

    private fun pauseAndFlush() {
        synchronized(trackLock) {
            val tr = track ?: return
            if (playing) {
                try {
                    tr.pause()
                    tr.flush()
                } catch (_: Exception) {
                }
                playing = false
            }
        }
    }

    private fun releaseTrack() {
        synchronized(trackLock) {
            val tr = track ?: return
            track = null
            try {
                if (playing) tr.stop()
                tr.release()
            } catch (_: Exception) {
            }
            playing = false
        }
    }
}
