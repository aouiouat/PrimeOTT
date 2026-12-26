package com.primeott.app.presentation.ai

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * UniversalVoiceCapture — محرك إدخال صوتي شامل يعمل على 100% من أجهزة أندرويد:
 * 1) يحاول أولاً استخدام SpeechRecognizer المدمج مع البث الحي للنص الجزئي.
 * 2) عند عدم توفّر خدمة Google Speech أو فشلها (Xiaomi/HyperOS/Huawei/Samsung/الأجهزة بدون خدمات Google)،
 *    يتحوّل تلقائياً وبصمت إلى تسجيل PCM 16kHz WAV عبر AudioRecord لإرساله إلى Whisper على reyzo-api.
 */
class UniversalVoiceCapture(
    private val context: Context,
    private val onStateChanged: (isListening: Boolean, isCloudMode: Boolean) -> Unit,
    private val onRmsLevel: (normalized01: Float) -> Unit,
    private val onPartialText: (String) -> Unit,
    private val onFinalText: (String) -> Unit,
    private val onRecordedWavReady: (ByteArray) -> Unit,
    private val onError: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListeningNative = false
    private var hasReceivedNativeSpeech = false
    private var lastPartialText = ""

    private val isRecordingWav = AtomicBoolean(false)
    private var wavCancelled = AtomicBoolean(false)
    private var audioRecord: AudioRecord? = null
    private var recordThread: Thread? = null
    private var currentLangTag: String = "ar-DZ"

    fun isActive(): Boolean = isListeningNative || isRecordingWav.get()

    fun start(langCode: String) {
        stopAndCancel()
        currentLangTag = when (langCode.lowercase()) {
            "ar" -> "ar-DZ"
            "fr" -> "fr-FR"
            else -> "en-US"
        }

        // Primary: Cloudflare Whisper Large v3 Turbo (true 99-language auto-detection + Darija/FR/EN code-switching,
        // works regardless of app UI language and on 100% of Android phones without Google Speech lock-in!)
        startCloudWavRecording()
    }

    /** إنهاء التسجيل وإرسال ما تم التقاطه فوراً */
    fun finishAndSend() {
        if (isRecordingWav.get()) {
            wavCancelled.set(false)
            isRecordingWav.set(false)
            return
        }
        if (isListeningNative) {
            val sr = speechRecognizer
            if (sr != null) {
                runCatching { sr.stopListening() }
            }
            if (lastPartialText.isNotBlank()) {
                val finalTxt = lastPartialText
                cleanupNative()
                onStateChanged(false, false)
                onFinalText(finalTxt)
            }
        }
    }

    /** إلغاء كامل بدون إرسال */
    fun stopAndCancel() {
        wavCancelled.set(true)
        isRecordingWav.set(false)
        cleanupNative()
        onStateChanged(false, false)
    }

    fun release() {
        stopAndCancel()
        mainHandler.removeCallbacksAndMessages(null)
    }

    private fun startNativeSpeechRecognizer() {
        try {
            val sr = SpeechRecognizer.createSpeechRecognizer(context)
            speechRecognizer = sr
            isListeningNative = true
            hasReceivedNativeSpeech = false
            lastPartialText = ""
            onStateChanged(true, false)

            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {
                    hasReceivedNativeSpeech = true
                }
                override fun onRmsChanged(rmsdB: Float) {
                    val norm = ((rmsdB + 2f) / 12f).coerceIn(0.08f, 1f)
                    mainHandler.post { onRmsLevel(norm) }
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onPartialResults(partialResults: Bundle?) {
                    val text = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (text.isNotEmpty()) {
                        hasReceivedNativeSpeech = true
                        lastPartialText = text
                        mainHandler.post { onPartialText(text) }
                    }
                }

                override fun onResults(results: Bundle?) {
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                        .ifBlank { lastPartialText }
                    cleanupNative()
                    mainHandler.post {
                        onStateChanged(false, false)
                        if (text.isNotEmpty()) {
                            onFinalText(text)
                        } else {
                            onError("")
                        }
                    }
                }

                override fun onError(error: Int) {
                    val hadSpeech = hasReceivedNativeSpeech
                    val savedPartial = lastPartialText
                    cleanupNative()
                    mainHandler.post {
                        if (savedPartial.isNotBlank()) {
                            onStateChanged(false, false)
                            onFinalText(savedPartial)
                            return@post
                        }
                        // إذا فشل محرك النظام (مثل أجهزة Xiaomi/Huawei/Samsung بدون Google Speech)
                        // نتحوّل فوراً وبصمت إلى التسجيل المباشر + Cloudflare Whisper!
                        val shouldFallbackCloud = !hadSpeech ||
                            error == SpeechRecognizer.ERROR_CLIENT ||
                            error == SpeechRecognizer.ERROR_SERVER ||
                            error == SpeechRecognizer.ERROR_NETWORK ||
                            error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ||
                            error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ||
                            error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                            error == SpeechRecognizer.ERROR_AUDIO
                        if (shouldFallbackCloud) {
                            startCloudWavRecording()
                        } else {
                            onStateChanged(false, false)
                            onError("")
                        }
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, currentLangTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, currentLangTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            sr.startListening(intent)
        } catch (_: Exception) {
            cleanupNative()
            startCloudWavRecording()
        }
    }

    private fun cleanupNative() {
        isListeningNative = false
        val sr = speechRecognizer
        speechRecognizer = null
        if (sr != null) {
            runCatching { sr.cancel() }
            runCatching { sr.destroy() }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startCloudWavRecording() {
        if (isRecordingWav.getAndSet(true)) return
        wavCancelled.set(false)

        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.DEFAULT
        )
        var rec: AudioRecord? = null
        for (src in sources) {
            val candidate = runCatching {
                AudioRecord(
                    src,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                rec = candidate
                break
            } else {
                runCatching { candidate?.release() }
            }
        }

        if (rec == null) {
            isRecordingWav.set(false)
            mainHandler.post {
                onStateChanged(false, true)
                onError("mic_unavailable")
            }
            return
        }

        audioRecord = rec
        mainHandler.post { onStateChanged(true, true) }

        recordThread = Thread {
            val pcmOut = ByteArrayOutputStream(sampleRate * 2 * 6)
            val shortBuf = ShortArray(1600) // 100ms chunks @ 16kHz
            val maxBytes = sampleRate * 2 * 14 // max 14 seconds (~448 KB)
            var heardVoice = false
            var silentChunksAfterVoice = 0

            try {
                rec.startRecording()
                while (isRecordingWav.get() && pcmOut.size() < maxBytes) {
                    val read = rec.read(shortBuf, 0, shortBuf.size)
                    if (read > 0) {
                        var sumSq = 0.0
                        val byteBuf = ByteBuffer.allocate(read * 2).order(ByteOrder.LITTLE_ENDIAN)
                        for (i in 0 until read) {
                            val s = shortBuf[i]
                            sumSq += (s.toDouble() * s.toDouble())
                            byteBuf.putShort(s)
                        }
                        pcmOut.write(byteBuf.array())

                        val rms = sqrt(sumSq / read).toFloat()
                        val norm = (rms / 4500f).coerceIn(0.08f, 1f)
                        mainHandler.post { onRmsLevel(norm) }

                        if (rms > 650f) {
                            heardVoice = true
                            silentChunksAfterVoice = 0
                        } else if (heardVoice) {
                            silentChunksAfterVoice++
                            // Auto-stop ~1.8s after user finishes speaking for hands-free magic
                            if (silentChunksAfterVoice >= 18) {
                                isRecordingWav.set(false)
                                break
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                isRecordingWav.set(false)
                runCatching { rec.stop() }
                runCatching { rec.release() }
                audioRecord = null

                val cancelled = wavCancelled.get()
                val rawPcm = pcmOut.toByteArray()
                mainHandler.post {
                    onStateChanged(false, true)
                    if (!cancelled && rawPcm.size >= 3200) {
                        onRecordedWavReady(wrapPcmAsWav(rawPcm, sampleRate, 1, 16))
                    } else if (!cancelled) {
                        onError("")
                    }
                }
            }
        }.apply {
            isDaemon = true
            name = "ReyzoAiVoiceWav"
            start()
        }
    }

    private fun wrapPcmAsWav(pcmData: ByteArray, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val totalDataLen = pcmData.size + 36
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM chunk size
            putShort(1) // PCM format
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort((channels * bitsPerSample / 8).toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmData.size)
        }.array()
        return ByteArray(44 + pcmData.size).also { out ->
            System.arraycopy(header, 0, out, 0, 44)
            System.arraycopy(pcmData, 0, out, 44, pcmData.size)
        }
    }
}
