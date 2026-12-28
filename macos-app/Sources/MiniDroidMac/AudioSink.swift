import AVFoundation
import Foundation

/// Native macOS AVAudioEngine PCM player consuming 44.1 kHz 16-bit LE stereo PCM from Goldfish audio.
final class MacAudioSink {
    private let lock = NSLock()
    private let engine = AVAudioEngine()
    private let playerNode = AVAudioPlayerNode()
    private let format: AVAudioFormat
    private var configured = false
    private var isMuted = false

    init() {
        // AVAudioEngine mixer expects Float32 non-interleaved stereo at 44.1 kHz
        self.format = AVAudioFormat(
            commonFormat: .pcmFormatFloat32,
            sampleRate: 44100,
            channels: 2,
            interleaved: false
        )!
    }

    func setMuted(_ muted: Bool) {
        lock.lock()
        isMuted = muted
        playerNode.volume = muted ? 0.0 : 1.0
        lock.unlock()
    }

    func writePcm16Stereo(_ data: Data) {
        let frameCount = data.count / 4
        if frameCount <= 0 { return }

        lock.lock()
        defer { lock.unlock() }

        if isMuted { return }

        if !configured {
            engine.attach(playerNode)
            engine.connect(playerNode, to: engine.mainMixerNode, format: format)
            configured = true
        }
        if !engine.isRunning {
            do {
                try engine.start()
            } catch {
                return
            }
        }
        if !playerNode.isPlaying {
            playerNode.play()
        }

        guard let buffer = AVAudioPCMBuffer(
            pcmFormat: format,
            frameCapacity: AVAudioFrameCount(frameCount)
        ) else { return }
        buffer.frameLength = AVAudioFrameCount(frameCount)

        guard let left = buffer.floatChannelData?[0],
              let right = buffer.floatChannelData?[1] else { return }

        data.withUnsafeBytes { rawBuf in
            guard let samples = rawBuf.bindMemory(to: Int16.self).baseAddress else { return }
            let scale: Float = 1.0 / 32768.0
            for i in 0..<frameCount {
                left[i] = Float(Int16(littleEndian: samples[i * 2])) * scale
                right[i] = Float(Int16(littleEndian: samples[i * 2 + 1])) * scale
            }
        }

        playerNode.scheduleBuffer(buffer, completionHandler: nil)
    }

    func pauseAndFlush() {
        lock.lock()
        defer { lock.unlock() }
        if playerNode.isPlaying {
            playerNode.stop()
        }
    }

    func stop() {
        lock.lock()
        defer { lock.unlock() }
        if playerNode.isPlaying {
            playerNode.stop()
        }
        if engine.isRunning {
            engine.stop()
        }
    }
}
