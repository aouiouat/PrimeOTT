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
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * VoiceChatManager - محرك الدردشة الصوتية اللحظية مع:
 * - إرسال غير متزامن (لا يوقف AudioRecord أبداً)
 * - أولوية للبث عبر WebSocket ثم HTTP fallback
 * - إلغاء الصدى والضجيج وكشف المتحدث
 */
class VoiceChatManager(
    private val context: Context,
    private val roomId: String,
    private val userId: String,
    private val userName: String = "مشاهد",
    private val isWebSocketActive: () -> Boolean = { false },
    private val onLocalSpeakingChanged: ((Boolean, Int) -> Unit)? = null
) {

    private val sampleRate = 16000
    private val isRunning = AtomicBoolean(false)
    private val isMicMuted = AtomicBoolean(true)
    private val isHostForceMuted = AtomicBoolean(false)
    private val isSpeakerMuted = AtomicBoolean(false)

    private val locallyMutedParticipants = ConcurrentHashMap.newKeySet<String>()
    private val httpUploadQueue = ArrayBlockingQueue<ByteArray>(6)

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var gainControl: AutomaticGainControl? = null

    private var recordThread: Thread? = null
    private var httpSenderThread: Thread? = null
    private var playThread: Thread? = null

    /** يُستدعى من خيط التسجيل لإرسال الصوت فوراً عبر WebSocket; يُرجع true إذا تم الإرسال */
    var onOutgoingVoiceFrame: ((ByteArray) -> Boolean)? = null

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
            ).coerceAtLeast(3200)

            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minRecBuf * 2
            )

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
            ).coerceAtLeast(3200)

            audioTrack = AudioTrack.Builder()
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
                .build()

            audioRecord?.startRecording()
            audioTrack?.play()

            // خيط التسجيل: لا يقوم بأي اتصال شبكة مباشرة لمنع أي تأخير أو تقطيع في الصوت
            recordThread = Thread {
                val buf = ByteArray(1600)
                var wasRecordingActive = true
                while (isRunning.get()) {
                    try {
                        if (isMicMuted.get() || isHostForceMuted.get()) {
                            if (wasRecordingActive) {
                                wasRecordingActive = false
                                onLocalSpeakingChanged?.invoke(false, 0)
                            }
                            Thread.sleep(100)
                            continue
                        }
                        wasRecordingActive = true
                        val read = audioRecord?.read(buf, 0, buf.size) ?: 0
                        if (read > 0) {
                            val chunk = buf.copyOf(read)
                            val level = calculateRmsLevel(chunk)
                            val speaking = level > 350
                            onLocalSpeakingChanged?.invoke(speaking, level)
                            if (speaking) {
                                val sentOverWs = onOutgoingVoiceFrame?.invoke(chunk) == true
                                if (!sentOverWs) {
                                    // إذا امتلأ الطابور نحذف أقدم مقطع لتفادي تراكم التأخير (Zero Lag)
                                    if (!httpUploadQueue.offer(chunk)) {
                                        httpUploadQueue.poll()
                                        httpUploadQueue.offer(chunk)
                                    }
                                }
                            }
                        }
                    } catch (_: InterruptedException) {
                        break
                    } catch (_: Exception) {
                    }
                }
            }.apply { isDaemon = true; name = "PrimeVoiceRecord"; start() }

            // خيط إرسال HTTP الاحتياطي عند غياب WebSocket
            httpSenderThread = Thread {
                while (isRunning.get()) {
                    try {
                        val chunk = httpUploadQueue.take()
                        VoiceSyncHelper.pushAudioChunk(roomId, userId, userName, chunk)
                    } catch (_: InterruptedException) {
                        break
                    } catch (_: Exception) {
                    }
                }
            }.apply { isDaemon = true; name = "PrimeVoiceHttpPush"; start() }

            // خيط استقبال الصوت الاحتياطي (يعمل فقط عندما لا يكون WebSocket نشطاً أو بفاصل متباعد)
            playThread = Thread {
                var lastServerTs = System.currentTimeMillis() - 1000L
                while (isRunning.get()) {
                    try {
                        if (isWebSocketActive()) {
                            Thread.sleep(800)
                            continue
                        }
                        if (!isSpeakerMuted.get()) {
                            val chunks = VoiceSyncHelper.pullAudioChunks(
                                roomId = roomId,
                                excludeUserId = userId,
                                sinceTs = lastServerTs,
                                mutedUserIds = locallyMutedParticipants
                            )
                            for (pkt in chunks) {
                                if (pkt.timestamp > lastServerTs) {
                                    lastServerTs = pkt.timestamp
                                }
                                if (!locallyMutedParticipants.contains(pkt.senderId)) {
                                    audioTrack?.write(pkt.pcmBytes, 0, pkt.pcmBytes.size)
                                }
                            }
                        }
                        Thread.sleep(110)
                    } catch (_: InterruptedException) {
                        break
                    } catch (_: Exception) {
                    }
                }
            }.apply { isDaemon = true; name = "PrimeVoiceHttpPull"; start() }

        } catch (_: Exception) {
            isRunning.set(false)
        }
    }

    fun playIncomingWebSocketVoice(senderId: String, pcmBytes: ByteArray) {
        if (!isRunning.get() || isSpeakerMuted.get() || senderId == userId) return
        if (locallyMutedParticipants.contains(senderId)) return
        try {
            audioTrack?.write(pcmBytes, 0, pcmBytes.size)
        } catch (_: Exception) {
        }
    }

    private fun calculateRmsLevel(pcm: ByteArray): Int {
        var sum = 0.0
        var count = 0
        var i = 0
        while (i + 1 < pcm.size) {
            val sample = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort()
            sum += sample * sample
            count++
            i += 2
        }
        return if (count > 0) sqrt(sum / count).toInt() else 0
    }

    fun setMuted(muted: Boolean) {
        if (isHostForceMuted.get() && !muted) return
        isMicMuted.set(muted)
        if (muted) {
            httpUploadQueue.clear()
            onLocalSpeakingChanged?.invoke(false, 0)
        }
    }

    fun setHostForceMuted(forceMuted: Boolean) {
        isHostForceMuted.set(forceMuted)
        if (forceMuted) {
            isMicMuted.set(true)
            httpUploadQueue.clear()
            onLocalSpeakingChanged?.invoke(false, 0)
        }
    }

    fun isMuted(): Boolean = isMicMuted.get() || isHostForceMuted.get()

    fun isForceMutedByHost(): Boolean = isHostForceMuted.get()

    fun setSpeakerMuted(muted: Boolean) {
        isSpeakerMuted.set(muted)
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
        httpUploadQueue.clear()
        try { recordThread?.interrupt() } catch (_: Exception) {}
        try { httpSenderThread?.interrupt() } catch (_: Exception) {}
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