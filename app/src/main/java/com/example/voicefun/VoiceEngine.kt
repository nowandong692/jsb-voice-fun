package com.example.voicefun

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlin.random.Random

/** 아이들이 고르는 목소리 종류 */
enum class Effect(val label: String) {
    SANTA("🎅 산타 할아버지"),
    CHIPMUNK("🐿️ 다람쥐"),
    MONSTER("👹 괴물"),
    ROBOT("🤖 로봇"),
    ALIEN("👽 외계인"),
    CAVE("🏔️ 동굴 메아리"),
    NORMAL("🙂 원래 목소리"),
}

/**
 * 마이크 → 효과 → 스피커를 실시간으로 이어 주는 엔진.
 *
 * - 이어폰(유선/USB) 마이크가 있으면 그 마이크로 듣고,
 * - [forceSpeaker] 가 켜져 있으면 이어폰이 꽂혀 있어도 휴대폰 스피커로 소리를 냅니다.
 * - [callMode] 는 안드로이드 통화 경로를 써서 스피커를 강제하고 에코 제거를 켭니다.
 *   (일반 모드에서 스피커로 안 나오는 기기를 위한 예비 방법)
 */
class VoiceEngine(private val context: Context) {

    @Volatile var effect: Effect = Effect.SANTA
    /** 출력 볼륨 (0.0 ~ 3.0) */
    @Volatile var volume: Float = 0.8f
    /** 이어폰이 꽂혀 있어도 휴대폰 스피커로 소리 내기 (시작할 때 적용) */
    @Volatile var forceSpeaker: Boolean = true
    /** 통화 모드 (시작할 때 적용) */
    @Volatile var callMode: Boolean = false

    /** 실제로 연결된 입력/출력 장치를 알려 줍니다. 메인 스레드에서 호출됩니다. */
    var onRouteInfo: ((input: String, output: String, outputIsSpeaker: Boolean) -> Unit)? = null
    /** 하울링을 감지해서 소리를 줄였을 때 호출됩니다. 메인 스레드에서 호출됩니다. */
    var onHowlDetected: (() -> Unit)? = null

    @Volatile private var running = false
    private var thread: Thread? = null
    private val main = Handler(Looper.getMainLooper())
    private val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var usedCallMode = false

    val isRunning: Boolean get() = running

    fun headsetMic(): AudioDeviceInfo? =
        am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE
        }

    private fun builtinSpeaker(): AudioDeviceInfo? =
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        }

    @SuppressLint("MissingPermission") // 권한은 MainActivity 에서 먼저 확인합니다.
    fun start(): Boolean {
        if (running) return true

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

        val speaker = builtinSpeaker()
        val extMic = headsetMic()
        usedCallMode = callMode

        if (usedCallMode) enterCallMode(speaker)

        val record = try {
            AudioRecord.Builder()
                .setAudioSource(
                    if (usedCallMode) MediaRecorder.AudioSource.VOICE_COMMUNICATION
                    else MediaRecorder.AudioSource.VOICE_RECOGNITION // 가공이 적어 지연이 짧음
                )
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
            if (usedCallMode) leaveCallMode()
            return false
        }

        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(
                            if (usedCallMode) AudioAttributes.USAGE_VOICE_COMMUNICATION
                            else AudioAttributes.USAGE_MEDIA
                        )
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
            if (usedCallMode) leaveCallMode()
            return false
        }

        if (record.state != AudioRecord.STATE_INITIALIZED || track.state != AudioTrack.STATE_INITIALIZED) {
            record.release(); track.release()
            if (usedCallMode) leaveCallMode()
            return false
        }

        // 이어폰 마이크로 듣고, 휴대폰 스피커로 내보내기
        if (extMic != null) record.setPreferredDevice(extMic)
        if (forceSpeaker && speaker != null) track.setPreferredDevice(speaker)

        // 통화 모드에서는 휴대폰이 제공하는 에코 제거/잡음 제거도 켭니다.
        val aec = if (usedCallMode && AcousticEchoCanceler.isAvailable())
            AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true } else null
        val ns = if (usedCallMode && NoiseSuppressor.isAvailable())
            NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true } else null

        running = true
        thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val fx = EffectChain(sampleRate)
            val inBuf = FloatArray(chunk)
            val outBuf = FloatArray(chunk)
            var blocks = 0
            val reportAt = setOf(sampleRate * 3 / 10 / chunk, sampleRate * 2 / chunk) // 0.3초, 2초 뒤
            try {
                record.startRecording()
                track.play()
                while (running) {
                    val n = record.read(inBuf, 0, chunk, AudioRecord.READ_BLOCKING)
                    if (n <= 0) continue
                    val howl = fx.process(inBuf, outBuf, n, effect, volume)
                    track.write(outBuf, 0, n, AudioTrack.WRITE_BLOCKING)
                    if (howl) main.post { onHowlDetected?.invoke() }
                    blocks++
                    if (blocks in reportAt) reportRoute(record, track)
                }
            } catch (_: Exception) {
            } finally {
                try { record.stop() } catch (_: Exception) {}
                try { track.pause(); track.flush(); track.stop() } catch (_: Exception) {}
                aec?.release(); ns?.release()
                record.release()
                track.release()
                if (usedCallMode) leaveCallMode()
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

    private fun reportRoute(record: AudioRecord, track: AudioTrack) {
        val inDev = record.routedDevice
        val outDev = track.routedDevice
        val inName = deviceName(inDev, input = true)
        val outName = deviceName(outDev, input = false)
        val isSpeaker = outDev?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        main.post { onRouteInfo?.invoke(inName, outName, isSpeaker) }
    }

    @Suppress("DEPRECATION")
    private fun enterCallMode(speaker: AudioDeviceInfo?) {
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        if (!forceSpeaker) return
        if (Build.VERSION.SDK_INT >= 31 && speaker != null) {
            am.setCommunicationDevice(speaker)
        } else {
            am.isSpeakerphoneOn = true
        }
    }

    @Suppress("DEPRECATION")
    private fun leaveCallMode() {
        if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice() else am.isSpeakerphoneOn = false
        am.mode = AudioManager.MODE_NORMAL
    }

    private fun deviceName(d: AudioDeviceInfo?, input: Boolean): String = when (d?.type) {
        null -> "알 수 없음"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "휴대폰 마이크"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "휴대폰 스피커"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "통화용 수화부"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> if (input) "이어폰 마이크" else "이어폰"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "이어폰"
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> if (input) "USB 마이크" else "USB 이어폰"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "블루투스"
        else -> "기타 장치"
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

    // 웅웅거리는 저음을 걸러 내는 필터 (하울링이 잘 생기는 구간)
    private val hpA = (1.0 / (2 * PI * 140.0)).let { rc -> (rc / (rc + 1.0 / sr)).toFloat() }
    private var hpX = 0f
    private var hpY = 0f

    // 조용할 때 소리를 막는 노이즈 게이트
    private var env = 0f
    private var gate = 0f

    // 하울링 감지기: 크고 일정한 소리가 이어지면 볼륨을 자동으로 줄입니다.
    private var guard = 1f
    private var prevRms = 0f
    private var steadyBlocks = 0
    private var holdBlocks = 0

    // 산타용 방울 소리
    private var bellEnv = 0f
    private val bellDecay = exp(-1.0 / (0.12 * sr)).toFloat()
    private var bellCountdown = 0
    private val bellFreq = FloatArray(3)
    private val bellPhase = DoubleArray(3)
    private val amps = doubleArrayOf(1.0, 0.6, 0.35)

    /** @return 이번 블록에서 하울링을 새로 감지했으면 true */
    fun process(input: FloatArray, output: FloatArray, n: Int, effect: Effect, volume: Float): Boolean {
        pitch.ratio = when (effect) {
            Effect.SANTA -> 0.78f
            Effect.CHIPMUNK -> 1.75f
            Effect.MONSTER -> 0.6f
            Effect.ALIEN -> 1.3f
            else -> 1.0f
        }
        val blockMs = 1000f * n / sr
        var sumSq = 0f

        for (i in 0 until n) {
            // 저음 차단
            val raw = input[i]
            hpY = hpA * (hpY + raw - hpX)
            hpX = raw
            var x = hpY

            // 노이즈 게이트 (문턱을 높여 주변 소리가 다시 들어가는 것을 줄임)
            env = max(abs(x), env * 0.9995f)
            val target = if (env > 0.03f) 1f else 0f
            gate += (target - gate) * 0.003f
            x *= gate

            var y = pitch.process(x)

            when (effect) {
                Effect.ROBOT -> y *= ring(60.0)
                Effect.ALIEN -> y = y * (0.5f + 0.5f * ring(22.0))
                Effect.CAVE -> y = echo(y, delaySec = 0.22f, feedback = 0.45f)
                Effect.SANTA -> {
                    y = echo(y * 1.2f, delaySec = 0.07f, feedback = 0.25f) // 넉넉하게 울리는 목소리
                    y += bells()
                }
                else -> {}
            }

            sumSq += y * y
            // 볼륨 + 하울링 보호 + 부드러운 클리핑(찢어지는 소리 방지)
            output[i] = tanh(y * volume * guard * 1.5f)
        }

        // ---- 하울링 감지 (블록 단위) ----
        val rms = sqrt(sumSq / n)
        val steady = rms > 0.12f && abs(rms - prevRms) < 0.2f * max(prevRms, 1e-4f)
        steadyBlocks = if (steady) steadyBlocks + 1 else max(0, steadyBlocks - 2)
        prevRms = rms
        var newlyDetected = false
        if (steadyBlocks * blockMs > 350f) {        // 0.35초 넘게 크고 일정한 소리 = 하울링
            if (holdBlocks == 0) newlyDetected = true
            guard = max(0.08f, guard * 0.5f)
            holdBlocks = (1500f / blockMs).toInt()  // 1.5초 동안 줄인 상태 유지
            steadyBlocks = 0
        } else if (holdBlocks > 0) {
            holdBlocks--
        } else {
            guard += (1f - guard) * 0.01f           // 천천히 원래 볼륨으로
        }
        return newlyDetected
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

    /** 말하는 동안 '찰랑찰랑' 썰매 방울 소리 */
    private fun bells(): Float {
        if (--bellCountdown <= 0) {
            bellCountdown = (sr * (0.16f + Random.nextFloat() * 0.18f)).toInt()
            if (gate > 0.5f) {
                val base = 2200f + Random.nextFloat() * 700f
                bellFreq[0] = base; bellFreq[1] = base * 1.51f; bellFreq[2] = base * 2.13f
                bellEnv = 1f
            }
        }
        if (bellEnv < 1e-4f) return 0f
        var s = 0.0
        for (k in 0 until 3) {
            bellPhase[k] += 2.0 * PI * bellFreq[k] / sr
            if (bellPhase[k] > 2.0 * PI) bellPhase[k] -= 2.0 * PI
            s += amps[k] * sin(bellPhase[k])
        }
        bellEnv *= bellDecay
        return (s * bellEnv * 0.05).toFloat()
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
