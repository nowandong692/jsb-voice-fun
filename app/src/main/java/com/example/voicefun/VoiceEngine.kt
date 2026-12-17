package com.example.voicefun

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Process
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.tanh

/** 아이들이 고르는 목소리 종류 */
enum class Effect(val label: String) {
    NORMAL("🙂 원래 목소리"),
    CHIPMUNK("🐿️ 다람쥐"),
    MONSTER("👹 괴물"),
    ROBOT("🤖 로봇"),
    ALIEN("👽 외계인"),
    CAVE("🏔️ 동굴 메아리"),
}

/**
 * 마이크 → 효과 → 스피커를 실시간으로 이어 주는 엔진.
 * 안드로이드 기본 AudioRecord / AudioTrack 의 저지연 모드를 사용합니다.
 */
class VoiceEngine(private val context: Context) {

    @Volatile var effect: Effect = Effect.CHIPMUNK
    /** 출력 볼륨 (0.0 ~ 3.0) */
    @Volatile var volume: Float = 1.0f

    @Volatile private var running = false
    private var thread: Thread? = null

    val isRunning: Boolean get() = running

    @SuppressLint("MissingPermission") // 권한은 MainActivity 에서 먼저 확인합니다.
    fun start(): Boolean {
        if (running) return true

        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val sampleRate = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 48000
        val framesPerBurst = am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 256
        val chunk = max(framesPerBurst, 128)

        val inMin = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT
        )
        val outMin = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT
        )
        if (inMin <= 0 || outMin <= 0) return false

        val record = try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION) // 가공이 적어 지연이 짧음
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                )
                .setBufferSizeInBytes(max(inMin, chunk * 4 * 2))
                .build()
        } catch (e: Exception) {
            return false
        }

        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(outMin)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            record.release()
            return false
        }

        if (record.state != AudioRecord.STATE_INITIALIZED || track.state != AudioTrack.STATE_INITIALIZED) {
            record.release(); track.release()
            return false
        }

        running = true
        thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val fx = EffectChain(sampleRate)
            val inBuf = FloatArray(chunk)
            val outBuf = FloatArray(chunk)
            try {
                record.startRecording()
                track.play()
                while (running) {
                    val n = record.read(inBuf, 0, chunk, AudioRecord.READ_BLOCKING)
                    if (n <= 0) continue
                    fx.process(inBuf, outBuf, n, effect, volume)
                    track.write(outBuf, 0, n, AudioTrack.WRITE_BLOCKING)
                }
            } catch (_: Exception) {
            } finally {
                try { record.stop() } catch (_: Exception) {}
                try { track.pause(); track.flush(); track.stop() } catch (_: Exception) {}
                record.release()
                track.release()
                running = false
            }
        }, "VoiceEngine")
        thread!!.start()
        return true
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }
}

/** 효과들을 한 샘플씩 처리합니다. */
private class EffectChain(private val sr: Int) {
    private val pitch = PitchShifter(sr)

    // 메아리용 지연선 (최대 0.5초)
    private val echoBuf = FloatArray(sr / 2 + 1)
    private var echoPos = 0

    // 로봇/외계인용 링 모듈레이터
    private var ringPhase = 0.0

    // 잡음·하울링을 줄이는 간단한 노이즈 게이트
    private var env = 0f
    private var gate = 0f

    fun process(input: FloatArray, output: FloatArray, n: Int, effect: Effect, volume: Float) {
        pitch.ratio = when (effect) {
            Effect.CHIPMUNK -> 1.75f
            Effect.MONSTER -> 0.6f
            Effect.ALIEN -> 1.3f
            else -> 1.0f
        }
        for (i in 0 until n) {
            var x = input[i]

            // 노이즈 게이트: 조용할 때는 소리를 내보내지 않음
            env = max(abs(x), env * 0.9995f)
            val target = if (env > 0.015f) 1f else 0f
            gate += (target - gate) * 0.003f
            x *= gate

            var y = pitch.process(x)

            when (effect) {
                Effect.ROBOT -> y *= ring(60.0)
                Effect.ALIEN -> y = y * (0.5f + 0.5f * ring(22.0))
                Effect.CAVE -> y = echo(y, delaySec = 0.22f, feedback = 0.45f)
                else -> {}
            }

            // 볼륨 + 부드러운 클리핑(찢어지는 소리 방지)
            output[i] = tanh(y * volume * 1.5f)
        }
    }

    private fun ring(freq: Double): Float {
        ringPhase += 2.0 * PI * freq / sr
        if (ringPhase > 2.0 * PI) ringPhase -= 2.0 * PI
        return sin(ringPhase).toFloat()
    }

    private fun echo(x: Float, delaySec: Float, feedback: Float): Float {
        val d = (delaySec * sr).toInt().coerceIn(1, echoBuf.size - 1)
        var readPos = echoPos - d
        if (readPos < 0) readPos += echoBuf.size
        val delayed = echoBuf[readPos]
        echoBuf[echoPos] = x + delayed * feedback
        echoPos = (echoPos + 1) % echoBuf.size
        return x + delayed * 0.7f
    }
}

/**
 * 두 개의 읽기 헤드를 엇갈려 쓰는 지연선 방식 피치 시프터.
 * 계산이 가볍고 지연이 짧아서(약 20ms) 실시간 마이크에 알맞습니다.
 */
private class PitchShifter(sr: Int) {
    private val size = 8192
    private val mask = size - 1
    private val buf = FloatArray(size)
    private var w = 0
    private var phase = 0f
    private val window = (sr * 0.04f).coerceAtMost((size - 4).toFloat()) // 40ms 창

    var ratio = 1f

    fun process(x: Float): Float {
        buf[w] = x
        val y: Float
        if (ratio == 1f) {
            y = x
        } else {
            phase += (1f - ratio) / window
            phase -= floor(phase)              // 0..1 범위 유지
            var p2 = phase + 0.5f
            if (p2 >= 1f) p2 -= 1f
            // 두 해닝 창의 합은 항상 1이라 소리 크기가 일정합니다.
            val g1 = 0.5f - 0.5f * cos(2.0 * PI * phase).toFloat()
            val g2 = 1f - g1
            y = tap(phase) * g1 + tap(p2) * g2
        }
        w = (w + 1) and mask
        return y
    }

    private fun tap(p: Float): Float {
        val delay = p * window + 1f
        var pos = w - delay
        if (pos < 0) pos += size
        val i = pos.toInt()
        val frac = pos - i
        val a = buf[i and mask]
        val b = buf[(i + 1) and mask]
        return a + (b - a) * frac
    }
}
