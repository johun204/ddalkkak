package com.johun.ddalkkak.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.util.Log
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
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

/**
 * 음성 인식(STT)과 TTS. 읽어 주는 동안엔 메아리를 지우는 마이크로 듣고([micPipe]), 읽는 글과 같은 말은 거른다([Echo]).
 * 인식: 한국어 온디바이스 팩이 깔려 있으면 Google 온디바이스 인식(네트워크 없음, 화면 글자·앱 이름을 힌트로 받음),
 * 없거나 실패하면 폰 기본 인식 서비스로.
 */
class Voice(private val ctx: Context, private val online: () -> Boolean) {
    private var tts: TextToSpeech? = null
    private val ttsReady = CompletableDeferred<Boolean>()
    @Volatile var speaking = false
        private set
    /** 지금 읽고 있는 글 */
    @Volatile private var saying = ""
    /** 읽는 중에도 들을 수 있는 폰인지(메아리 지우기가 없으면 예전처럼 다 읽고 듣는다) */
    val canInterrupt get() = testAudio != null || android.media.audiofx.AcousticEchoCanceler.isAvailable()
    private var recognizer: SpeechRecognizer? = null
    /** 인터넷 인식기(설정 '알아듣기'가 정확하게일 때) */
    private var net: SpeechRecognizer? = null
    private var offlineUntil = 0L
    private var stuck = 0
    /** 마이크 소리 크기 → 파형 */
    @Volatile private var onRms: (Float) -> Unit = {}
    /** 온디바이스 인식을 쓰는지(null = 아직 확인 전) */
    @Volatile var onDevice: Boolean? = null
        private set

    /** alts = 인식 후보(첫째가 text). "릴스"를 "뉴스"로 듣는 일이 있어 후보를 모두 계획 모델에 넘긴다 */
    data class Heard(val text: String?, val sttMs: Long, val error: Int? = null, val alts: List<String> = emptyList(), val scores: List<Float> = emptyList())

    init {
        tts = TextToSpeech(ctx) { st ->
            tts?.language = Locale.KOREAN
            ttsReady.complete(st == TextToSpeech.SUCCESS)
        }
    }

    suspend fun speak(text: String) {
        if (text.isBlank() || !ttsReady.await()) return
        // 음량 0 이면 읽지 않는다: 들리지도 않는데 읽는 동안 듣기만 멈췄다(12-23)
        if (ctx.getSystemService(android.media.AudioManager::class.java).getStreamVolume(android.media.AudioManager.STREAM_MUSIC) == 0 || testAudio != null) {
            if (testAudio == null) return
            // 소리 없는 시험: 읽는 시간만큼 읽는 척한다
            speaking = true; saying = text; cancelListening()
            try { val end = System.currentTimeMillis() + text.length * 130L; pretend = true; while (pretend && System.currentTimeMillis() < end) delay(50) } finally { speaking = false }
            return
        }
        speaking = true; saying = text
        cancelListening() // 이미 듣고 있었으면 끊는다: 읽어 주는 소리를 사용자의 답으로 듣지 않게(12-23)
        try {
            suspendCancellableCoroutine { cont ->
                val id = UUID.randomUUID().toString()
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(u: String?) {}
                    override fun onDone(u: String?) { if (u == id && cont.isActive) cont.resume(Unit) }
                    @Deprecated("") override fun onError(u: String?) { if (cont.isActive) cont.resume(Unit) }
                    override fun onStop(u: String?, interrupted: Boolean) { if (u == id && cont.isActive) cont.resume(Unit) }
                })
                // 읽기를 시작도 못 했으면 콜백이 안 온다 → 바로 끝(speaking 이 켜진 채면 영영 듣지 않는다)
                if (tts?.speak(text.take(TextToSpeech.getMaxSpeechInputLength() - 1), TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS && cont.isActive) cont.resume(Unit)
                cont.invokeOnCancellation { tts?.stop() }
            }
        } finally { speaking = false }
    }

    @Volatile private var pretend = false
    fun stopSpeaking() { pretend = false; tts?.stop() }

    /**
     * 한 번 듣기. silenceMs 안에 말이 시작되지 않으면 null(무응답).
     * sttMs = 말이 끝난 뒤 결과가 나오기까지 걸린 시간.
     */
    /** onReady = 인식기가 실제로 들을 준비가 된 순간(이때 '듣는 중' 표시를 켜야 첫 낱말이 안 잘린다) */
    suspend fun listen(silenceMs: Long = 5000, onReady: () -> Unit = {}, onRms: (Float) -> Unit = {}, onPartial: (String) -> Unit = {}): Heard = withContext(Dispatchers.Main) {
        this@Voice.onRms = onRms
        val over = if (speaking) saying else null // 읽는 중이면 메아리를 거르며 듣는다
        // 인터넷 인식(폰 기본 서비스): 시끄러운 곳에서 이름·앞말이 덜 빠지고 진짜 다른 후보도 준다(같은 녹음 20개 비교, 12-23). 안 되면 1분 동안 온디바이스로
        if (online() && System.currentTimeMillis() > offlineUntil) {
            val r = net ?: SpeechRecognizer.createSpeechRecognizer(ctx).also { net = it; Log.i(TAG, "음성 인식: 폰 기본 서비스(인터넷)") }
            val n = listenWith(r, silenceMs, onReady, onPartial, offline = false, over = over)
            if (n.error == null || n.error in QUIET) { stuck = 0; return@withContext n }
            // 인식기가 꼬이면(앞 듣기가 덜 끝남 등) 새로 만들어 다시. 세 번 이어지거나 인터넷 문제면 온디바이스로 — 쉬지 않고 되풀이하면 아무 말도 못 듣는다(12-23)
            net?.destroy(); net = null
            if (n.error !in NET_ERRORS && ++stuck < 3) { Log.w(TAG, "인터넷 인식기 오류(${n.error}) → 새로 만듦"); delay(300); return@withContext n }
            Log.w(TAG, "인터넷 인식 실패(${n.error}) → 1분 동안 온디바이스로")
            stuck = 0; offlineUntil = System.currentTimeMillis() + 60_000
        }
        val h = listenWith(engine(), silenceMs, onReady, onPartial, over = over)
        // 온디바이스가 언어·모델 문제로 실패하면 이번 앱 실행 동안 기본 인식으로 바꾸고 바로 다시 듣는다
        if (onDevice == true && h.error in FALLBACK_ERRORS) {
            Log.w(TAG, "온디바이스 인식 실패(${h.error}) → 기본 인식으로")
            recognizer?.destroy(); recognizer = null; onDevice = false
            return@withContext listenWith(engine(), silenceMs, onReady, onPartial, over = over)
        }
        if (h.error != null && h.error !in QUIET) delay(300) // 오류가 이어질 때 헛돌지 않게
        h
    }

    /** 처음 한 번: 한국어 온디바이스 팩이 깔려 있으면 온디바이스, 아니면 기본(팩이 받을 수 있으면 내려받기를 부탁해 둔다) */
    private suspend fun engine(): SpeechRecognizer {
        recognizer?.let { return it }
        // 확인에 쓴 온디바이스 인식기를 그대로 쓴다(따로 만들고 없애면 서비스 연결이 끊겨 오류 11, 폴드8 실측)
        val probe = if (onDevice != false && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)) SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx) else null
        if (onDevice == null) onDevice = probe != null && koreanOnDevice(probe)
        Log.i(TAG, "음성 인식: " + if (onDevice == true) "온디바이스(Google)" else "폰 기본 서비스")
        if (onDevice == true) return probe!!.also { recognizer = it }
        probe?.destroy()
        return SpeechRecognizer.createSpeechRecognizer(ctx).also { recognizer = it }
    }

    private suspend fun koreanOnDevice(probe: SpeechRecognizer): Boolean {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE, LANG)
        return try {
            withTimeoutOrNull(3000) {
                suspendCancellableCoroutine { cont ->
                    probe.checkRecognitionSupport(intent, ctx.mainExecutor, object : RecognitionSupportCallback {
                        override fun onSupportResult(r: RecognitionSupport) {
                            val ok = r.installedOnDeviceLanguages.any { it.startsWith("ko") }
                            if (!ok && (r.supportedOnDeviceLanguages + r.pendingOnDeviceLanguages).any { it.startsWith("ko") })
                                runCatching { probe.triggerModelDownload(intent) } // 다음 실행부터 온디바이스
                            Log.i(TAG, "온디바이스 한국어: 설치=${r.installedOnDeviceLanguages.filter { it.startsWith("ko") }} 지원=${r.supportedOnDeviceLanguages.any { it.startsWith("ko") }}")
                            if (cont.isActive) cont.resume(ok)
                        }
                        override fun onError(e: Int) { Log.w(TAG, "온디바이스 확인 실패 $e"); if (cont.isActive) cont.resume(false) }
                    })
                }
            } ?: false
        } catch (e: Exception) { Log.w(TAG, "온디바이스 확인 실패 $e"); false }
    }

    /** 시험용(adb --es say): 마이크 대신 이 소리를 인식기에 넣는다(소리도 안 나고 주변 말도 안 듣는다). null 이면 평소대로 마이크 */
    @Volatile var testAudio: java.util.concurrent.LinkedBlockingQueue<ByteArray>? = null

    /** 시험용: 소리 하나를 인식 서비스를 바꿔 가며 알아듣게 해 본다(service = 패키지/클래스, null 이면 온디바이스) */
    suspend fun testRecognize(pcm: ByteArray, service: String?, offline: Boolean = true): Heard = withContext(Dispatchers.Main) {
        val keep = testAudio
        testAudio = java.util.concurrent.LinkedBlockingQueue(listOf(pcm))
        val r = if (service == null) SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx) else SpeechRecognizer.createSpeechRecognizer(ctx, android.content.ComponentName.unflattenFromString(service))
        try { withTimeoutOrNull(20_000) { listenWith(r, 15_000, {}, {}, offline) } ?: Heard(null, 0, -99) } finally { r.destroy(); testAudio = keep; delay(800) }
    }

    /** 16kHz 모노 16비트를 실제 속도로 흘려보낸다. 넣을 소리가 없으면 무음. 말이 끝나고 1.7초(말이 없으면 5초) 뒤 닫는다 — 파일 입력은 닫혀야 결과가 나온다 */
    private fun testPipe(q: java.util.concurrent.LinkedBlockingQueue<ByteArray>): android.os.ParcelFileDescriptor {
        val (read, write) = android.os.ParcelFileDescriptor.createPipe()
        kotlin.concurrent.thread(isDaemon = true) {
            runCatching {
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(write).use { out ->
                    var cur = ByteArray(0); var at = 0; var quiet = 50
                    while (quiet > 0) {
                        if (at >= cur.size) { cur = q.poll()?.also { quiet = 18 } ?: ByteArray(3200).also { quiet-- }; at = 0 }
                        val n = minOf(3200, cur.size - at)
                        out.write(cur, at, n)
                        // 파일 입력은 소리 크기를 알려 주지 않으므로 파형도 볼 수 있게 직접 계산해 넘긴다
                        onRms(level(cur, at, n))
                        at += n
                        Thread.sleep(100)
                    }
                }
            }
        }
        return read
    }

    /**
     * 읽어 주는 동안 쓰는 마이크: 통화할 때처럼 스피커 소리(메아리)를 지운 소리를 인식기에 흘려보낸다. 둘째 값을 false 로 하면 마이크를 끈다.
     * 마이크나 메아리 지우기를 쓸 수 없으면 null
     */
    @android.annotation.SuppressLint("MissingPermission")
    private fun micPipe(): Pair<android.os.ParcelFileDescriptor, java.util.concurrent.atomic.AtomicBoolean>? {
        val size = maxOf(android.media.AudioRecord.getMinBufferSize(16000, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT), 6400)
        val rec = runCatching { android.media.AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, size) }.getOrNull() ?: return null
        val aec = if (rec.state == android.media.AudioRecord.STATE_INITIALIZED) runCatching { android.media.audiofx.AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull() else null
        if (aec == null) { rec.release(); return null }
        val on = java.util.concurrent.atomic.AtomicBoolean(true)
        val (read, write) = android.os.ParcelFileDescriptor.createPipe()
        kotlin.concurrent.thread(isDaemon = true) {
            runCatching {
                rec.startRecording()
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(write).use { out ->
                    val buf = ByteArray(3200)
                    while (on.get()) {
                        val n = rec.read(buf, 0, buf.size)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        onRms(level(buf, 0, n))
                    }
                }
            }
            runCatching { rec.stop() }; aec.release(); rec.release()
        }
        return read to on
    }

    /** 소리 크기를 인식기의 onRmsChanged 와 비슷한 값(-2~10)으로 */
    private fun level(b: ByteArray, at: Int, n: Int) = (at until at + n - 1 step 2).maxOf { kotlin.math.abs((b[it + 1].toInt() shl 8) or (b[it].toInt() and 255)) } / 32768f * 12f - 2f

    private suspend fun listenWith(r: SpeechRecognizer, silenceMs: Long, onReady: () -> Unit, onPartial: (String) -> Unit, offline: Boolean = true, over: String? = null): Heard =
        coroutineScope {
            val mic = if (over != null && testAudio == null) micPipe() else null
            if (over != null && testAudio == null && mic == null) { while (speaking) delay(100); return@coroutineScope Heard(null, 0, CANCELLED) } // 메아리를 못 지우면 다 읽고 나서
            fun mine(t: String) = if (over == null) t else Echo.mine(t, over)
            var began = false
            var talking = false
            var endAt = 0L
            // 마지막 결과가 비어 오면 직전까지 들은 글자를 쓴다(보였다가 버려지던 것). 단 "지" 같은 토막은 명령이 아니다: 제어 말이거나 5자 이상일 때만(12-23)
            var part: String? = null
            fun rest() = part?.takeIf { it.length >= 5 || com.johun.ddalkkak.agent.QuickCommand.parse(it) != null }
            val done = CompletableDeferred<Heard>()
            listening = done
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) { onReady() }
                override fun onBeginningOfSpeech() { talking = true; if (over == null) began = true }
                override fun onRmsChanged(v: Float) { onRms(v) }
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() { talking = false; endAt = System.currentTimeMillis() }
                override fun onError(e: Int) { done.complete(Heard(if (e == SpeechRecognizer.ERROR_NO_MATCH) rest() else null, 0, e)) }
                override fun onSegmentResults(b: Bundle) { if (mine(b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()).isNotBlank()) onResults(b) }
                override fun onEndOfSegmentedSession() { done.complete(Heard(rest(), 0, SpeechRecognizer.ERROR_NO_MATCH)) }
                override fun onResults(b: Bundle?) {
                    val texts = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().map { mine(it.trim()) }
                    val scores = b?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                    // 인식기가 확신 점수를 주면 후보 뒤에 붙인다("릴스 눌러 (0.58)") — 계획 모델이 애매한지 판단하게
                    val n = texts.size.coerceAtMost(5)
                    done.complete(Heard(texts.firstOrNull { it.isNotEmpty() } ?: rest(), if (endAt > 0) System.currentTimeMillis() - endAt else 0,
                        alts = texts.take(n), scores = scores?.take(n)?.takeIf { it.all { f -> f >= 0f } }.orEmpty()))
                }
                override fun onPartialResults(b: Bundle?) { b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(::mine)?.takeIf { it.isNotBlank() }?.let { part = it; if (over != null) { began = true; stopSpeaking() }; onPartial(it) } } // 사용자가 말하기 시작하면 읽기를 멈춘다
                override fun onEvent(t: Int, b: Bundle?) {}
            })
            val pipe = mic?.first ?: testAudio?.let(::testPipe)
            r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                pipe?.let {
                    putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE); putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, it); putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT); putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)
                }
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, LANG)
                // 인식 힌트(EXTRA_BIASING_STRINGS)는 넣지 않는다: 세 방식 모두 결과가 똑같았다(12-23)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5) // 후보 여러 개
                // 반응 속도: 기기 안 인식을 먼저 쓰고, 말이 끝난 뒤 기다리는 시간을 짧게(지원하는 인식기만 따름)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, offline)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 500L)
            })
            val timer = launch {
                // 읽기가 끝나면 평소 듣기로 돌아간다. 단 누가 말하는 중이면 끝까지(6초까지) 듣고, 말이 끝난 뒤 결과가 올 때까지 조금 더 기다린다
                if (over != null) { while (speaking) delay(100); delay(700); var n = 0; while ((talking || began) && n++ < 60) delay(100); delay(800); r.cancel(); done.complete(Heard(rest(), 0, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)); return@launch }
                delay(silenceMs); if (!began) { r.cancel(); done.complete(Heard(null, 0, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) } }
            try { done.await() } finally { timer.cancel(); mic?.second?.set(false); if (!done.isCompleted || pipe != null) r.cancel(); pipe?.close() }
        }

    /** 지금 듣는 중이면 끊는다. recognizer.cancel() 은 콜백을 안 불러 듣기가 끝나지 않으므로 직접 '못 들음'으로 끝낸다 */
    @Volatile private var listening: CompletableDeferred<Heard>? = null
    /** 부분 인식 글자를 최종으로 받고 듣기를 끝낸다(말이 끝나기 전에 시작) */
    fun acceptPartial(text: String) { listening?.complete(Heard(text, 0)); recognizer?.cancel(); net?.cancel() }

    fun cancelListening() { recognizer?.cancel(); net?.cancel(); listening?.complete(Heard(null, 0, CANCELLED)) }

    companion object {
        private const val TAG = "FST_LIVE"
        private const val LANG = "ko-KR"
        private const val CANCELLED = 99 // 앱이 스스로 듣기를 끊음
        /** 문제가 아닌 끝: 말이 없음·못 알아들음·스스로 끊음 */
        private val QUIET = setOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, CANCELLED)
        /** 인터넷·서비스 문제(말이 없거나 못 알아들은 것은 제외) */
        private val NET_ERRORS = setOf(SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, SpeechRecognizer.ERROR_TOO_MANY_REQUESTS, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)

        /** 이 오류면 온디바이스를 포기하고 기본 인식으로(말이 없거나 못 알아들은 것은 제외) */
        private val FALLBACK_ERRORS = setOf(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
            SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT, SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_TOO_MANY_REQUESTS, -1)

    }

    fun destroy() {
        recognizer?.destroy(); recognizer = null
        net?.destroy(); net = null
        tts?.shutdown()
    }
}
