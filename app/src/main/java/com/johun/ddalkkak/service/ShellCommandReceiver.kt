package com.johun.ddalkkak.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.johun.ddalkkak.App
import kotlinx.coroutines.launch

/**
 * adb 셸 시험 통로. 매니페스트에서 android.permission.DUMP 로 보호 → 셸·시스템만 보낼 수 있다.
 *   --es text "로그인 눌러"   말한 것처럼 처리(logcat FST_LIVE 에 시간)
 *   --ez dump true            최근 기록(logcat FST_DUMP)
 *   --es eval all|id,id       자동 채점(logcat FST_EVAL)
 *   --es model 이름   (바꾸기 전 값을 FST_DUMP 에)
 *   --ei answer N             화면 카드 N번 버튼     --ez voice true   듣기 시작     --ez faketouch true   사용자 터치 흉내
 */
class ShellCommandReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = App.get(c)
        val ctl = app.controller
        when {
            i.getBooleanExtra("dump", false) -> {
                Log.i(TAG, "확인 대기: ${ctl.prompt.value?.title ?: "없음"} · 진행 중: ${ctl.task.value?.goal ?: "없음"}")
                Log.i(TAG, "서버: ${app.prefs.server()?.let { "${android.net.Uri.parse(it.baseUrl).host} · ${it.model} · 키 ${if (it.apiKey.isBlank()) "없음" else "있음"} · 헤더 ${it.headers.size}개" } ?: "없음"}") // 키 값은 남기지 않음
                val code = app.prefs.unlockCode // 값은 남기지 않고 종류만
                Log.i(TAG, "잠금 풀기: ${if (app.prefs.unlockEnabled) "켜짐" else "꺼짐"} · 코드: ${if (code.isEmpty()) "없음" else if (code.startsWith("P:")) "패턴" else "PIN·비밀번호"}")
                app.store.log.value.take(5).forEach { e -> Log.i(TAG, "기록 '${e.said}' → ${e.result} · ${e.ms}ms · ${e.steps.joinToString(" / ")}") }
            }
            i.hasExtra("eval") -> ctl.scope.launch { com.johun.ddalkkak.agent.Eval.run(app, i.getStringExtra("eval")?.takeIf { it != "all" }?.split(',')?.toSet()) }
            i.hasExtra("model") -> app.prefs.server()?.let { p -> Log.i(TAG, "model ${p.model} → ${i.getStringExtra("model")}"); app.prefs.setServer(p.copy(model = i.getStringExtra("model")!!)) }
            i.getBooleanExtra("faketouch", false) -> FstAccessibilityService.instance?.overlay?.onUserTouch?.invoke("adb 시험")
            i.hasExtra("readonly") -> { ctl.readOnly = i.getBooleanExtra("readonly", false); Log.i(TAG, "읽기 전용: ${ctl.readOnly}") }
            // 지금 화면을 AI 에 주는 그대로 로그로(시험용)
            i.getBooleanExtra("screen", false) -> ctl.scope.launch { FstAccessibilityService.instance?.readScreen(withShot = false)?.let { s -> Log.i(TAG, "화면 ${s.pkg} '${s.title}' 제목 ${s.heading} 요소 ${s.elements.size} 글자 ${s.texts.size}"); s.describe().lines().forEach { l -> Log.i(TAG, "화면| $l") } } }
            // 시험용: 다음 번 모델 답을 이 글로 바꾼다({글자}는 그 버튼 번호로, ';'는 줄바꿈)
            i.hasExtra("lines") -> { ctl.fakeLines = i.getStringExtra("lines"); Log.i(TAG, "다음 답: ${ctl.fakeLines}") }
            i.getBooleanExtra("voice", false) -> ctl.startLive()
            // 답을 쓰려고 읽는 글을 그대로(시험용)
            i.getBooleanExtra("page", false) -> FstAccessibilityService.instance?.let { s ->
                val m = app.resources.displayMetrics
                s.windows.sortedByDescending { it.layer }.forEach { w -> val r = android.graphics.Rect().also { w.getBoundsInScreen(it) }; Log.i(TAG, "창| ${w.layer} 종류 ${w.type} ${w.root?.packageName} '${w.title}' $r") }
                com.johun.ddalkkak.screen.ScreenReader.pageText(s, app.packageName, m.widthPixels, m.heightPixels).forEach { l -> Log.i(TAG, "글| $l") }; Log.i(TAG, "글 끝")
            }
            // AI 가 보는 그림(테두리·번호)을 앱 외부 파일 폴더에 drawn.png 로
            i.getBooleanExtra("drawn", false) -> ctl.scope.launch {
                val s = FstAccessibilityService.instance ?: return@launch
                val x = ctl.see(s, s.readScreen(withShot = false)).let { if (it.shot == null) it.withShot(s.screenshot().first) else it }
                x.shot?.let { b -> java.io.File(app.getExternalFilesDir(null), "drawn.png").outputStream().use { com.johun.ddalkkak.screen.SetOfMark.draw(b, x.elements, x.pip).compress(android.graphics.Bitmap.CompressFormat.PNG, 90, it) } }
                x.describe().lines().forEach { l -> Log.i(TAG, "화면| $l") }; Log.i(TAG, "그림 끝")
            }
            i.getBooleanExtra("models", false) -> ctl.scope.launch { app.prefs.server()?.let { p -> runCatching { com.johun.ddalkkak.engine.RemoteApiEngine.listModels(p) }.let { r -> Log.i("FST_EVAL", "모델 목록 ${r.getOrNull() ?: r.exceptionOrNull()?.javaClass?.simpleName}") } } }
            // 읽는 중 끊고 대답하기 시험(소리·화면 없음): over=파일,파일 saying='읽는 글' → 읽는 척하는 동안 그 소리를 듣게 한다
            i.hasExtra("over") -> ctl.scope.launch {
                Log.i("FST_EVAL", "메아리 지우기: ${android.media.audiofx.AcousticEchoCanceler.isAvailable()}")
                for (f in i.getStringExtra("over")!!.split(',')) {
                    ctl.voice.testAudio = java.util.concurrent.LinkedBlockingQueue(listOf(java.io.File(app.getExternalFilesDir(null), f).readBytes().let { it.copyOfRange(44, it.size) }))
                    val t0 = System.currentTimeMillis(); var stopped = 0L
                    val read = launch { ctl.voice.speak(i.getStringExtra("saying")!!); stopped = System.currentTimeMillis() - t0 }
                    kotlinx.coroutines.delay(100)
                    val h = ctl.voice.listen(7000)
                    val at = System.currentTimeMillis() - t0
                    ctl.voice.stopSpeaking(); read.join()
                    Log.i("FST_EVAL", "끊기 $f → '${h.text.orEmpty()}' 오류 ${h.error} · 읽기 멈춤 ${stopped}ms · 답 ${at}ms")
                    ctl.voice.testAudio = null; kotlinx.coroutines.delay(800)
                }
                Log.i("FST_EVAL", "인식 끝")
            }
            // 인식기 시험: stt=파일,파일 online=true(인터넷) service=패키지/클래스 → FST_EVAL 에 후보까지
            i.hasExtra("stt") -> ctl.scope.launch {
                for (f in i.getStringExtra("stt")!!.split(',')) {
                    val h = ctl.voice.testRecognize(java.io.File(app.getExternalFilesDir(null), f).readBytes().let { it.copyOfRange(44, it.size) }, i.getStringExtra("service"), !i.getBooleanExtra("online", false))
                    Log.i("FST_EVAL", "인식 $f → '${h.text}' 후보 ${h.alts} 점수 ${h.scores} 오류 ${h.error}")
                }
                Log.i("FST_EVAL", "인식 끝")
            }
            // '들린 말 가리기'만 채점: 앱 외부 파일 폴더의 글 파일, 한 줄 = 정답(지시|멈춤|아님)|작업 중(1|0)|하던 일|물어본 것|들린 말 → FST_EVAL
            i.hasExtra("ear") -> ctl.scope.launch {
                var ok = 0; var n = 0
                java.io.File(app.getExternalFilesDir(null), i.getStringExtra("ear")!!).readLines().map { it.split('|') }.filter { it.size == 5 }.forEach { (want, busy, doing, asked, t) ->
                    val t0 = System.currentTimeMillis()
                    val got = when (val k = ctl.ear(t, emptyList(), doing.ifBlank { null }, busy == "1", asked.ifBlank { null }, "?")) { null -> "모름"; else -> k.word }
                    n++; if (got == want) ok++
                    Log.i("FST_EVAL", "${if (got == want) "맞음" else "틀림"} $want→$got · ${System.currentTimeMillis() - t0}ms · [$doing${if (asked.isBlank()) "" else " ? $asked"}] '$t'")
                }
                Log.i("FST_EVAL", "가리기 요약: $ok/$n")
            }
            // 소리 없이 음성 시험: 이제부터 마이크 대신 앱 외부 파일 폴더의 wav(16kHz 모노 16비트)를 인식기에 넣는다. say=on 무음만, say=off 다시 마이크
            i.hasExtra("say") -> when (val f = i.getStringExtra("say")!!) {
                "off" -> ctl.voice.testAudio = null
                else -> {
                    val q = ctl.voice.testAudio ?: java.util.concurrent.LinkedBlockingQueue<ByteArray>().also { ctl.voice.testAudio = it }
                    if (f != "on") runCatching { java.io.File(app.getExternalFilesDir(null), f).readBytes().let { q.add(it.copyOfRange(44, it.size)) } }.onFailure { Log.w(TAG, "say 실패 $it") }
                }
            }
            // 음성 인식 시험: 앱 외부 파일 폴더의 소리 파일을 스피커로 튼다(듣는 중에 틀면 사람이 말한 것처럼)
            i.hasExtra("play") -> runCatching {
                android.media.MediaPlayer().apply {
                    setDataSource(java.io.File(app.getExternalFilesDir(null), i.getStringExtra("play")!!).path)
                    setOnCompletionListener { it.release() }; prepare(); start()
                }
            }.onFailure { Log.w(TAG, "play 실패 $it") }
            // 테두리만 잠깐 보여 준다(조작 없음): frame=work 조작 중, frame=listen 듣는 중
            i.hasExtra("frame") -> FstAccessibilityService.instance?.overlay?.let { o ->
                val listen = i.getStringExtra("frame") == "listen"
                if (listen) o.listening(true) else { o.showOperating(); o.banner("테두리 시험 중 · 3초 뒤 사라져요") }
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ if (listen) o.listening(false) else o.hideOperating() }, 3000)
            }
            i.hasExtra("answer") -> ctl.answerPrompt(i.getIntExtra("answer", 0))
            // --es alts '후보1|후보2' 로 음성 인식 후보도 함께(인식이 틀린 경우 시험).            // 점수는 '후보@0.51' 처럼
            else -> i.getStringExtra("text")?.let { t ->
                val parts = i.getStringExtra("alts")?.split('|')?.map { a -> a.trim() }?.filter { a -> a.isNotEmpty() }.orEmpty()
                ctl.hear(t, parts.map { it.substringBefore('@').trim() }, parts.mapNotNull { it.substringAfter('@', "").toFloatOrNull() }.takeIf { it.size == parts.size }.orEmpty())
            }
        }
    }

    private companion object { const val TAG = "FST_DUMP" }
}
