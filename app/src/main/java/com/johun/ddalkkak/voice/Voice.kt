package com.johun.ddalkkak.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

/** 안드로이드 기본 음성 인식(STT)과 TTS. 앱 음성을 사용자 말로 잘못 듣지 않게, 말하는 동안은 듣지 않는다. */
class Voice(private val ctx: Context) {
    private var tts: TextToSpeech? = null
    private val ttsReady = CompletableDeferred<Boolean>()
    @Volatile var speaking = false
        private set
    private var recognizer: SpeechRecognizer? = null

    data class Heard(val text: String?, val sttMs: Long, val error: Int? = null)

    init {
        tts = TextToSpeech(ctx) { st ->
            tts?.language = Locale.KOREAN
            ttsReady.complete(st == TextToSpeech.SUCCESS)
        }
    }

    suspend fun speak(text: String) {
        if (text.isBlank() || !ttsReady.await()) return
        speaking = true
        try {
            suspendCancellableCoroutine { cont ->
                val id = UUID.randomUUID().toString()
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(u: String?) {}
                    override fun onDone(u: String?) { if (u == id && cont.isActive) cont.resume(Unit) }
                    @Deprecated("") override fun onError(u: String?) { if (cont.isActive) cont.resume(Unit) }
                    override fun onStop(u: String?, interrupted: Boolean) { if (cont.isActive) cont.resume(Unit) }
                })
                tts?.speak(text.take(TextToSpeech.getMaxSpeechInputLength() - 1), TextToSpeech.QUEUE_FLUSH, null, id)
                cont.invokeOnCancellation { tts?.stop() }
            }
        } finally { speaking = false }
    }

    fun stopSpeaking() { tts?.stop() }

    /**
     * 한 번 듣기. silenceMs 안에 말이 시작되지 않으면 null(무응답).
     * sttMs = 말이 끝난 뒤 결과가 나오기까지 걸린 시간.
     */
    suspend fun listen(silenceMs: Long = 5000, onPartial: (String) -> Unit = {}): Heard = withContext(Dispatchers.Main) {
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) return@withContext Heard(null, 0, -1)
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(ctx).also { recognizer = it }
        coroutineScope {
            var began = false
            var endAt = 0L
            val done = CompletableDeferred<Heard>()
            listening = done
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) {}
                override fun onBeginningOfSpeech() { began = true }
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() { endAt = System.currentTimeMillis() }
                override fun onError(e: Int) { done.complete(Heard(null, 0, e)) }
                override fun onResults(b: Bundle?) {
                    val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    done.complete(Heard(t, if (endAt > 0) System.currentTimeMillis() - endAt else 0))
                }
                override fun onPartialResults(b: Bundle?) { b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onPartial) }
                override fun onEvent(t: Int, b: Bundle?) {}
            })
            r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                // 반응 속도: 기기 안 인식을 먼저 쓰고, 말이 끝난 뒤 기다리는 시간을 짧게(지원하는 인식기만 따름)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 500L)
            })
            val timer = launch { delay(silenceMs); if (!began) { r.cancel(); done.complete(Heard(null, 0, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) } }
            try { done.await() } finally { timer.cancel(); if (!done.isCompleted) r.cancel() }
        }
    }

    /** 지금 듣는 중이면 끊는다. recognizer.cancel() 은 콜백을 안 불러 듣기가 끝나지 않으므로 직접 '못 들음'으로 끝낸다 */
    @Volatile private var listening: CompletableDeferred<Heard>? = null
    /** 부분 인식 글자를 최종으로 받고 듣기를 끝낸다(말이 끝나기 전에 시작) */
    fun acceptPartial(text: String) { listening?.complete(Heard(text, 0)); recognizer?.cancel() }

    fun cancelListening() { recognizer?.cancel(); listening?.complete(Heard(null, 0, SpeechRecognizer.ERROR_CLIENT)) }

    fun destroy() {
        recognizer?.destroy(); recognizer = null
        tts?.shutdown()
    }
}
