package com.primeott.app.presentation.watch

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * VoiceChatManager - محرك صوتي فائق السرعة بدون تأخير (Zero-Lag Binary WebSocket + G.711 u-law 8kHz):
 * - ضغط G.711 u-law (320 بايت لكل 40ms = 8KB/s فقط)
 * - إرسال واستقبال ثنائي مباشر عبر Cloudflare Durable Object WebSocket
 * - إلغاء الصدى والضجيج (AEC + NS + AGC) + طابور تشغيل منخفض التأخير
 */
class VoiceChatManager(
    private val context: Context,
    private val roomId: String,
    private val userId: String,
    private val userName: String = "Viewer",
    private val isWebSocketActive: () -> Boolean = { false },
    private val onLocalSpeakingChanged: ((Boolean, Int) -> Unit)? = null
) {
    private val sampleRate = 8000
    private val frameSamples = 320 // 40ms @ 8kHz -> 640 bytes PCM16 -> 320 bytes u-law
    private val isRunning = AtomicBoolean(false)
    private val isMicMuted = AtomicBoolean(true)
    private val isHostForceMuted = AtomicBoolean(false)
    private val isSpeakerMuted = AtomicBoolean(false)

    private val locallyMutedParticipants = ConcurrentHashMap.newKeySet<String>()
    private val incomingPlayQueue = ArrayBlockingQueue<ByteArray>(16)

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var gainControl: AutomaticGainControl? = null

    private var recordThread: Thread? = null
    private var playThread: Thread? = null

    /** يُرسل مقطع u-law الثنائي مباشرة عبر WebSocket */
    var onOutgoingUlawFrame: ((ByteArray) -> Boolean)? = null

    @SuppressLint("MissingPermission")
    fun startVoiceChat() {
        if (isRunning.getAndSet(true)) return

        try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION
            audioManager?.isSpeakerphoneOn = true

            val minRecBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(frameSamples * 4)

            val sourcesToTry = intArrayOf(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.DEFAULT
            )
            var createdRecord: AudioRecord? = null
            for (src in sourcesToTry) {
                val candidate = runCatching {
                    AudioRecord(
                        src,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minRecBuf * 2
                    )
                }.getOrNull()
                if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                    createdRecord = candidate
                    break
                } else {
                    runCatching { candidate?.release() }
                }
            }
            audioRecord = createdRecord
            if (audioRecord == null) {
                isRunning.set(false)
                return
            }

            val sessionId = audioRecord?.audioSessionId ?: 0
            if (sessionId != 0) {
                if (AcousticEchoCanceler.isAvailable()) {
                    echoCanceler = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
                }
                if (NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
                }
                if (AutomaticGainControl.isAvailable()) {
                    gainControl = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
                }
            }

            val minPlayBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(frameSamples * 4)

            val trackBuilder = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minPlayBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                trackBuilder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            }
            audioTrack = trackBuilder.build()

            audioRecord?.startRecording()
            audioTrack?.play()

            // خيط التسجيل: يقرأ 40ms، يضغط u-law، ويرسل عبر WebSocket بدون أي حجز
            recordThread = Thread {
                val pcmShorts = ShortArray(frameSamples)
                var hangoverFrames = 0
                var lastSpeaking = false

                while (isRunning.get()) {
                    try {
                        if (isMicMuted.get() || isHostForceMuted.get()) {
                            if (lastSpeaking) {
                                lastSpeaking = false
                                onLocalSpeakingChanged?.invoke(false, 0)
                            }
                            hangoverFrames = 0
                            Thread.sleep(60)
                            continue
                        }
                        val read = audioRecord?.read(pcmShorts, 0, frameSamples) ?: 0
                        if (read > 0) {
                            val rms = calculateRms(pcmShorts, read)
                            if (rms > 240) {
                                hangoverFrames = 7 // ~280ms hangover حتى لا تتقطع نهاية الكلمات
                            } else if (hangoverFrames > 0) {
                                hangoverFrames--
                            }
                            val speaking = hangoverFrames > 0
                            if (speaking != lastSpeaking) {
                                lastSpeaking = speaking
                                onLocalSpeakingChanged?.invoke(speaking, rms)
                            }
                            if (speaking) {
                                val ulaw = encodeUlaw(pcmShorts, read)
                                onOutgoingUlawFrame?.invoke(ulaw)
                            }
                        }
                    } catch (_: InterruptedException) {
                        break
                    } catch (_: Exception) {
                    }
                }
            }.apply {
                isDaemon = true
                priority = Thread.MAX_PRIORITY
                name = "ReyzoVoiceRec"
                start()
            }

            // خيط التشغيل منخفض التأخير: يفك ضغط u-law ويكتب مباشرة إلى AudioTrack
            playThread = Thread {
                while (isRunning.get()) {
                    try {
                        val ulaw = incomingPlayQueue.take()
                        if (!isSpeakerMuted.get()) {
                            val pcm = decodeUlaw(ulaw)
                            audioTrack?.write(pcm, 0, pcm.size)
                        }
                    } catch (_: InterruptedException) {
                        break
                    } catch (_: Exception) {
                    }
                }
            }.apply {
                isDaemon = true
                priority = Thread.MAX_PRIORITY
                name = "ReyzoVoicePlay"
                start()
            }
        } catch (_: Exception) {
            isRunning.set(false)
        }
    }

    /** استقبال فوري لمقطع u-law من WebSocket بدون أي تأخير (يدير الطابور تلقائياً لمنع تراكم التأخير) */
    fun playIncomingUlawVoice(senderId: String, ulawBytes: ByteArray) {
        if (!isRunning.get() || isSpeakerMuted.get() || senderId == userId) return
        if (locallyMutedParticipants.contains(senderId)) return
        if (!incomingPlayQueue.offer(ulawBytes)) {
            incomingPlayQueue.poll() // حذف أقدم 40ms فقط للحفاظ على تزامن لحظي 0-lag
            incomingPlayQueue.offer(ulawBytes)
        }
    }

    private fun calculateRms(samples: ShortArray, len: Int): Int {
        var sum = 0.0
        for (i in 0 until len) {
            val s = samples[i].toDouble()
            sum += s * s
        }
        return if (len > 0) sqrt(sum / len).toInt() else 0
    }

    // G.711 u-law encoder (16-bit PCM -> 8-bit u-law)
    private fun encodeUlaw(pcm: ShortArray, len: Int): ByteArray {
        val out = ByteArray(len)
        for (i in 0 until len) {
            var sample = pcm[i].toInt()
            val sign = (sample shr 8) and 0x80
            if (sign != 0) sample = -sample
            if (sample > 32635) sample = 32635
            sample += 0x84
            var exp = 7
            var expMask = 0x4000
            while ((sample and expMask) == 0 && exp > 0) {
                exp--
                expMask = expMask shr 1
            }
            val mantissa = (sample shr (exp + 3)) and 0x0F
            out[i] = (sign or (exp shl 4) or mantissa).inv().toByte()
        }
        return out
    }

    // G.711 u-law decoder (8-bit u-law -> 16-bit PCM)
    private fun decodeUlaw(ulaw: ByteArray): ShortArray {
        val out = ShortArray(ulaw.size)
        for (i in ulaw.indices) {
            val u = ulaw[i].toInt().inv() and 0xFF
            val sign = u and 0x80
            val exp = (u shr 4) and 0x07
            val mantissa = u and 0x0F
            var sample = ((mantissa shl 3) + 0x84) shl exp
            sample -= 0x84
            out[i] = (if (sign != 0) -sample else sample).toShort()
        }
        return out
    }

    fun setMuted(muted: Boolean) {
        if (isHostForceMuted.get() && !muted) return
        isMicMuted.set(muted)
        if (muted) onLocalSpeakingChanged?.invoke(false, 0)
    }

    fun setHostForceMuted(forceMuted: Boolean) {
        isHostForceMuted.set(forceMuted)
        if (forceMuted) {
            isMicMuted.set(true)
            onLocalSpeakingChanged?.invoke(false, 0)
        }
    }

    fun isMuted(): Boolean = isMicMuted.get() || isHostForceMuted.get()

    fun isForceMutedByHost(): Boolean = isHostForceMuted.get()

    fun setSpeakerMuted(muted: Boolean) {
        isSpeakerMuted.set(muted)
        if (muted) incomingPlayQueue.clear()
    }

    fun isSpeakerMuted(): Boolean = isSpeakerMuted.get()

    fun setParticipantMutedLocally(targetUserId: String, muted: Boolean) {
        if (muted) locallyMutedParticipants.add(targetUserId)
        else locallyMutedParticipants.remove(targetUserId)
    }

    fun isParticipantMutedLocally(targetUserId: String): Boolean =
        locallyMutedParticipants.contains(targetUserId)

    fun stopVoiceChat() {
        isRunning.set(false)
        incomingPlayQueue.clear()
        try { recordThread?.interrupt() } catch (_: Exception) {}
        try { playThread?.interrupt() } catch (_: Exception) {}
        try { echoCanceler?.release() } catch (_: Exception) {}
        try { noiseSuppressor?.release() } catch (_: Exception) {}
        try { gainControl?.release() } catch (_: Exception) {}
        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Exception) {}
        try {
            audioTrack?.stop()
            audioTrack?.release()
        } catch (_: Exception) {}
        audioRecord = null
        audioTrack = null
    }

    fun release() = stopVoiceChat()
}