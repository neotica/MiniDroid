package id.neotica.minidroid

import android.content.ContentValues
import android.content.Context
import android.graphics.Canvas
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.Surface
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Native guest screen & audio recorder (H.264 + AAC -> MP4) using MediaCodec + MediaMuxer.
 * Captures the crisp guest framebuffer directly from EmulatorView and taps 44.1 kHz stereo PCM
 * from AudioPlaybackServer, saving recordings to Movies/MiniDroid/ without MediaProjection.
 */
class ScreenRecorder(
    private val context: Context,
    private val sizeProvider: () -> Pair<Int, Int>,
    private val frameDrawer: (Canvas, Int, Int) -> Unit,
    private val flavorName: String = GuestProfile.flavorName,
    private val onStateChanged: (recording: Boolean, elapsedMs: Long) -> Unit,
    private val onFinished: (Result<String>) -> Unit
) {

    companion object {
        const val VIDEO_FPS = 30
        const val AUDIO_SAMPLE_RATE = 44100
        const val AUDIO_CHANNELS = 2
        const val AUDIO_BITRATE = 128_000
        const val AUDIO_BYTES_PER_FRAME = AUDIO_CHANNELS * 2 // 16-bit stereo = 4 bytes/sample-frame
        const val AUDIO_CHUNK_FRAMES = 1024
        const val AUDIO_CHUNK_BYTES = AUDIO_CHUNK_FRAMES * AUDIO_BYTES_PER_FRAME // 4096 bytes (~23.22 ms)

        /**
         * Computes a crisp, 16-pixel macroblock-aligned output size for the guest framebuffer.
         * Upscales small retro resolutions (e.g. 320x240 -> 960x720, 320x480 -> 640x960) so
         * video players preserve sharp pixel art without blurriness.
         */
        fun computeVideoSize(srcW: Int, srcH: Int): Pair<Int, Int> {
            val safeW = srcW.coerceAtLeast(64)
            val safeH = srcH.coerceAtLeast(64)
            val maxDim = maxOf(safeW, safeH)
            val scale = when {
                maxDim <= 320 -> 3
                maxDim <= 480 -> 2
                else -> 1
            }
            val outW = (((safeW * scale) + 15) / 16) * 16
            val outH = (((safeH * scale) + 15) / 16) * 16
            return outW to outH
        }

        fun computeVideoBitrate(outW: Int, outH: Int, fps: Int = VIDEO_FPS): Int {
            val estimated = (outW.toLong() * outH.toLong() * fps.toLong()) / 4L
            return estimated.coerceIn(1_500_000L, 6_000_000L).toInt()
        }

        fun formatElapsed(elapsedMs: Long): String {
            val totalSec = (elapsedMs.coerceAtLeast(0L) / 1000L)
            val hours = totalSec / 3600L
            val mins = (totalSec % 3600L) / 60L
            val secs = totalSec % 60L
            return if (hours > 0L) {
                String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
            } else {
                String.format(Locale.US, "%02d:%02d", mins, secs)
            }
        }

        fun buildFileName(flavorName: String, timestamp: String): String {
            return when (flavorName) {
                "wear" -> "MiniWear_$timestamp.mp4"
                "wear71" -> "MiniWear71_$timestamp.mp4"
                "neoticaDonut" -> "NeoticaOS_1.6_$timestamp.mp4"
                "neoticaFroyo" -> "NeoticaOS_2.2_$timestamp.mp4"
                else -> "MiniDroid_${flavorName}_$timestamp.mp4"
            }
        }
    }

    /**
     * Thread-safe circular byte buffer for tapping 44.1 kHz 16-bit stereo guest PCM.
     * Drops oldest samples on overflow so AudioPlaybackServer never stalls, and pads
     * underruns with zeroed silence so the MP4 audio timeline stays continuous.
     */
    internal class PcmRingBuffer(capacityBytes: Int = 256 * 1024) {
        private val buf = ByteArray(capacityBytes.coerceAtLeast(AUDIO_CHUNK_BYTES * 2))
        private var readPos = 0
        private var writePos = 0
        private var count = 0

        @Synchronized
        fun available(): Int = count

        @Synchronized
        fun clear() {
            readPos = 0
            writePos = 0
            count = 0
        }

        @Synchronized
        fun write(src: ByteArray, offset: Int, length: Int) {
            if (length <= 0) return
            val srcStart: Int
            val toWrite: Int
            if (length >= buf.size) {
                // Keep only the newest buf.size bytes
                srcStart = offset + (length - buf.size)
                toWrite = buf.size
                readPos = 0
                writePos = 0
                count = 0
            } else {
                srcStart = offset
                toWrite = length
                val overflow = (count + toWrite) - buf.size
                if (overflow > 0) {
                    readPos = (readPos + overflow) % buf.size
                    count -= overflow
                }
            }
            val firstPart = minOf(toWrite, buf.size - writePos)
            System.arraycopy(src, srcStart, buf, writePos, firstPart)
            val remaining = toWrite - firstPart
            if (remaining > 0) {
                System.arraycopy(src, srcStart + firstPart, buf, 0, remaining)
            }
            writePos = (writePos + toWrite) % buf.size
            count += toWrite
        }

        /**
         * Reads up to [length] bytes into [dst], zero-filling any remainder with silence.
         * Returns the number of live (non-silence) PCM bytes copied.
         */
        @Synchronized
        fun readOrSilence(dst: ByteArray, length: Int): Int {
            val len = length.coerceIn(0, dst.size)
            val live = minOf(count, len)
            if (live > 0) {
                val firstPart = minOf(live, buf.size - readPos)
                System.arraycopy(buf, readPos, dst, 0, firstPart)
                val remaining = live - firstPart
                if (remaining > 0) {
                    System.arraycopy(buf, 0, dst, firstPart, remaining)
                }
                readPos = (readPos + live) % buf.size
                count -= live
            }
            if (live < len) {
                dst.fill(0, live, len)
            }
            return live
        }
    }

    private val recording = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)
    private val muxerLock = Object()
    private val pcmBuffer = PcmRingBuffer()

    @Volatile
    private var startNanoTime = 0L

    @Volatile
    private var audioEnabled = false

    @Volatile
    private var muxerStarted = false

    @Volatile
    private var wroteVideoSample = false

    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var lastVideoPtsUs = -1L
    private var lastAudioPtsUs = -1L

    private var videoEncoder: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var audioEncoder: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var tempFile: File? = null

    private var videoPumpThread: Thread? = null
    private var videoDrainThread: Thread? = null
    private var audioLoopThread: Thread? = null

    val isRecording: Boolean
        get() = recording.get()

    val elapsedMs: Long
        get() = if (recording.get() && startNanoTime > 0L) {
            (System.nanoTime() - startNanoTime) / 1_000_000L
        } else {
            0L
        }

    fun start(): Boolean {
        if (!recording.compareAndSet(false, true)) return false
        stopping.set(false)
        muxerStarted = false
        wroteVideoSample = false
        videoTrackIndex = -1
        audioTrackIndex = -1
        lastVideoPtsUs = -1L
        lastAudioPtsUs = -1L
        pcmBuffer.clear()

        try {
            val (srcW, srcH) = sizeProvider()
            val (outW, outH) = computeVideoSize(srcW, srcH)
            val bitrate = computeVideoBitrate(outW, outH, VIDEO_FPS)

            val tmp = File(context.cacheDir, "minidroid_rec_${System.currentTimeMillis()}.mp4")
            tempFile = tmp

            val vFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, VIDEO_FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val vCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            vCodec.configure(vFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = vCodec.createInputSurface()
            vCodec.start()
            videoEncoder = vCodec
            inputSurface = surface

            // Optional 44.1 kHz stereo AAC audio track (gracefully falls back to video-only if unavailable)
            audioEnabled = try {
                val aFormat = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC,
                    AUDIO_SAMPLE_RATE,
                    AUDIO_CHANNELS
                ).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, AUDIO_CHUNK_BYTES * 2)
                }
                val aCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                aCodec.configure(aFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                aCodec.start()
                audioEncoder = aCodec
                EmulatorService.setAudioTap { buf, len ->
                    if (recording.get()) {
                        pcmBuffer.write(buf, 0, len)
                    }
                }
                true
            } catch (_: Exception) {
                try {
                    audioEncoder?.release()
                } catch (_: Exception) {
                }
                audioEncoder = null
                false
            }

            muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            startNanoTime = System.nanoTime()
            onStateChanged(true, 0L)

            videoDrainThread = thread(name = "MiniDroidRecVideoDrain", isDaemon = true) {
                drainVideoLoop(vCodec)
            }
            videoPumpThread = thread(name = "MiniDroidRecVideoPump", isDaemon = true) {
                pumpVideoLoop(vCodec, surface, outW, outH)
            }
            if (audioEnabled) {
                audioEncoder?.let { aCodec ->
                    audioLoopThread = thread(name = "MiniDroidRecAudioLoop", isDaemon = true) {
                        audioEncodeLoop(aCodec)
                    }
                }
            }
            return true
        } catch (e: Exception) {
            recording.set(false)
            EmulatorService.setAudioTap(null)
            releaseResources(deleteTemp = true)
            onStateChanged(false, 0L)
            onFinished(Result.failure(e))
            return false
        }
    }

    fun stop() {
        if (!recording.get() && !stopping.get()) return
        if (!stopping.compareAndSet(false, true)) return
        recording.set(false)
        EmulatorService.setAudioTap(null)

        thread(name = "MiniDroidRecFinalize", isDaemon = true) {
            try {
                try {
                    videoPumpThread?.join(4_000L)
                } catch (_: InterruptedException) {
                }
                try {
                    audioLoopThread?.join(4_000L)
                } catch (_: InterruptedException) {
                }
                try {
                    videoDrainThread?.join(4_000L)
                } catch (_: InterruptedException) {
                }

                val hasOutput = muxerStarted && wroteVideoSample
                releaseResources(deleteTemp = false)

                val tmp = tempFile
                tempFile = null
                if (!hasOutput || tmp == null || !tmp.exists() || tmp.length() == 0L) {
                    tmp?.delete()
                    onStateChanged(false, 0L)
                    onFinished(Result.failure(IllegalStateException("Recording was too short to save")))
                    return@thread
                }

                val savedLocation = persistMp4ToGallery(tmp)
                tmp.delete()
                onStateChanged(false, 0L)
                onFinished(Result.success(savedLocation))
            } catch (e: Exception) {
                releaseResources(deleteTemp = true)
                onStateChanged(false, 0L)
                onFinished(Result.failure(e))
            } finally {
                stopping.set(false)
            }
        }
    }

    private fun pumpVideoLoop(vCodec: MediaCodec, surface: Surface, outW: Int, outH: Int) {
        val frameIntervalNs = 1_000_000_000L / VIDEO_FPS
        var nextFrameNs = startNanoTime
        var lastUiNotifyMs = 0L
        var framesRendered = 0

        try {
            while (recording.get() || framesRendered == 0) {
                val canvas = try {
                    surface.lockCanvas(null)
                } catch (_: Exception) {
                    break
                }
                try {
                    frameDrawer(canvas, outW, outH)
                } finally {
                    try {
                        surface.unlockCanvasAndPost(canvas)
                    } catch (_: Exception) {
                        break
                    }
                }
                framesRendered++

                val nowNs = System.nanoTime()
                val elapsed = (nowNs - startNanoTime) / 1_000_000L
                if (recording.get() && elapsed - lastUiNotifyMs >= 450L) {
                    lastUiNotifyMs = elapsed
                    onStateChanged(true, elapsed)
                }

                if (!recording.get()) break

                nextFrameNs += frameIntervalNs
                val sleepMs = (nextFrameNs - System.nanoTime()) / 1_000_000L
                if (sleepMs > 0L) {
                    try {
                        Thread.sleep(sleepMs.coerceAtMost(40L))
                    } catch (_: InterruptedException) {
                        break
                    }
                } else if (sleepMs < -150L) {
                    // Resync pacing if the device paused momentarily
                    nextFrameNs = System.nanoTime()
                }
            }
        } finally {
            try {
                vCodec.signalEndOfInputStream()
            } catch (_: Exception) {
            }
        }
    }

    private fun drainVideoLoop(vCodec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var firstRawPtsUs = -1L

        while (true) {
            val outIdx = try {
                vCodec.dequeueOutputBuffer(info, 25_000L)
            } catch (_: Exception) {
                break
            }
            when {
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!recording.get() && stopping.get()) {
                        // Continue draining until EOS arrives after signalEndOfInputStream
                        continue
                    }
                }
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        val m = muxer ?: return
                        if (videoTrackIndex < 0) {
                            videoTrackIndex = m.addTrack(vCodec.outputFormat)
                            maybeStartMuxerLocked()
                        }
                    }
                }
                outIdx >= 0 -> {
                    val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val outBuf = vCodec.getOutputBuffer(outIdx)
                    if (!isConfig && outBuf != null && info.size > 0) {
                        if (waitForMuxerStarted()) {
                            if (firstRawPtsUs < 0L) {
                                firstRawPtsUs = info.presentationTimeUs
                            }
                            var ptsUs = (info.presentationTimeUs - firstRawPtsUs).coerceAtLeast(0L)
                            if (ptsUs <= lastVideoPtsUs) {
                                ptsUs = lastVideoPtsUs + 1L
                            }
                            lastVideoPtsUs = ptsUs
                            info.presentationTimeUs = ptsUs
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            synchronized(muxerLock) {
                                if (muxerStarted && videoTrackIndex >= 0) {
                                    muxer?.writeSampleData(videoTrackIndex, outBuf, info)
                                    wroteVideoSample = true
                                }
                            }
                        }
                    }
                    try {
                        vCodec.releaseOutputBuffer(outIdx, false)
                    } catch (_: Exception) {
                        break
                    }
                    if (isEos) break
                }
            }
        }
    }

    private fun audioEncodeLoop(aCodec: MediaCodec) {
        val chunk = ByteArray(AUDIO_CHUNK_BYTES)
        val info = MediaCodec.BufferInfo()
        var totalFramesFed = 0L
        var eosQueued = false

        try {
            while (true) {
                if (!eosQueued) {
                    val elapsedUs = (System.nanoTime() - startNanoTime) / 1_000L
                    val targetFrames = (elapsedUs * AUDIO_SAMPLE_RATE) / 1_000_000L
                    val shouldFeed = !recording.get() || (totalFramesFed <= targetFrames)

                    if (shouldFeed) {
                        val inIdx = try {
                            aCodec.dequeueInputBuffer(10_000L)
                        } catch (_: Exception) {
                            break
                        }
                        if (inIdx >= 0) {
                            val ptsUs = (totalFramesFed * 1_000_000L) / AUDIO_SAMPLE_RATE
                            if (!recording.get()) {
                                aCodec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                eosQueued = true
                            } else {
                                val inBuf = aCodec.getInputBuffer(inIdx)
                                if (inBuf != null) {
                                    inBuf.clear()
                                    val len = minOf(AUDIO_CHUNK_BYTES, inBuf.capacity())
                                    pcmBuffer.readOrSilence(chunk, len)
                                    inBuf.put(chunk, 0, len)
                                    aCodec.queueInputBuffer(inIdx, 0, len, ptsUs, 0)
                                    totalFramesFed += (len / AUDIO_BYTES_PER_FRAME)
                                }
                            }
                        }
                    } else {
                        try {
                            Thread.sleep(6L)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }

                // Drain any available encoded AAC packets
                var eosReached = false
                while (true) {
                    val outIdx = try {
                        aCodec.dequeueOutputBuffer(info, if (eosQueued) 15_000L else 0L)
                    } catch (_: Exception) {
                        eosReached = true
                        break
                    }
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            synchronized(muxerLock) {
                                val m = muxer ?: return
                                if (audioTrackIndex < 0) {
                                    audioTrackIndex = m.addTrack(aCodec.outputFormat)
                                    maybeStartMuxerLocked()
                                }
                            }
                        }
                        outIdx >= 0 -> {
                            val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            val outBuf = aCodec.getOutputBuffer(outIdx)
                            if (!isConfig && outBuf != null && info.size > 0 && muxerStarted) {
                                var ptsUs = info.presentationTimeUs.coerceAtLeast(0L)
                                if (ptsUs <= lastAudioPtsUs) {
                                    ptsUs = lastAudioPtsUs + 1L
                                }
                                lastAudioPtsUs = ptsUs
                                info.presentationTimeUs = ptsUs
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                synchronized(muxerLock) {
                                    if (muxerStarted && audioTrackIndex >= 0) {
                                        muxer?.writeSampleData(audioTrackIndex, outBuf, info)
                                    }
                                }
                            }
                            try {
                                aCodec.releaseOutputBuffer(outIdx, false)
                            } catch (_: Exception) {
                                eosReached = true
                                break
                            }
                            if (isEos) {
                                eosReached = true
                                break
                            }
                        }
                    }
                }
                if (eosReached) break
            }
        } catch (_: Exception) {
            // If AAC encoding fails mid-way before muxer starts, unblock video-only start
            synchronized(muxerLock) {
                if (!muxerStarted) {
                    audioEnabled = false
                    maybeStartMuxerLocked()
                }
            }
        }
    }

    private fun maybeStartMuxerLocked() {
        if (muxerStarted) return
        val videoReady = videoTrackIndex >= 0
        val audioReady = !audioEnabled || audioTrackIndex >= 0
        if (videoReady && audioReady) {
            muxer?.start()
            muxerStarted = true
            muxerLock.notifyAll()
        }
    }

    private fun waitForMuxerStarted(): Boolean {
        if (muxerStarted) return true
        val deadline = System.currentTimeMillis() + 1_500L
        synchronized(muxerLock) {
            while (!muxerStarted && System.currentTimeMillis() < deadline) {
                val rem = deadline - System.currentTimeMillis()
                if (rem <= 0L) break
                try {
                    muxerLock.wait(rem.coerceAtMost(100L))
                } catch (_: InterruptedException) {
                    break
                }
            }
            if (!muxerStarted && videoTrackIndex >= 0) {
                // Audio track never became ready; proceed with video-only so no keyframes are lost
                audioEnabled = false
                maybeStartMuxerLocked()
            }
            return muxerStarted
        }
    }

    private fun persistMp4ToGallery(srcFile: File): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = buildFileName(flavorName, stamp)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_MOVIES}/MiniDroid"
                )
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore video insert failed")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(srcFile).use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                    }
                } ?: throw IllegalStateException("Cannot open video output stream")
                val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            "Movies/MiniDroid/$fileName"
        } else {
            val dir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: ImageInstaller.defaultSharedDir(context),
                "MiniDroid"
            ).apply { mkdirs() }
            val outFile = File(dir, fileName)
            FileInputStream(srcFile).use { input ->
                FileOutputStream(outFile).use { out ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            }
            MediaScannerConnection.scanFile(context, arrayOf(outFile.absolutePath), arrayOf("video/mp4"), null)
            outFile.absolutePath
        }
    }

    private fun releaseResources(deleteTemp: Boolean) {
        try {
            videoEncoder?.stop()
        } catch (_: Exception) {
        }
        try {
            videoEncoder?.release()
        } catch (_: Exception) {
        }
        videoEncoder = null

        try {
            inputSurface?.release()
        } catch (_: Exception) {
        }
        inputSurface = null

        try {
            audioEncoder?.stop()
        } catch (_: Exception) {
        }
        try {
            audioEncoder?.release()
        } catch (_: Exception) {
        }
        audioEncoder = null

        synchronized(muxerLock) {
            try {
                if (muxerStarted) {
                    muxer?.stop()
                }
            } catch (_: Exception) {
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
            muxer = null
            muxerStarted = false
        }

        if (deleteTemp) {
            try {
                tempFile?.delete()
            } catch (_: Exception) {
            }
            tempFile = null
        }
    }
}
