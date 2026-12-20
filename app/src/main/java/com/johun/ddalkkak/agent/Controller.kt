package com.johun.ddalkkak.agent

import android.app.KeyguardManager
import android.graphics.Bitmap
import android.util.Log
import com.johun.ddalkkak.App
import com.johun.ddalkkak.Entry
import com.johun.ddalkkak.Prefs
import com.johun.ddalkkak.engine.EngineException
import com.johun.ddalkkak.engine.EngineRequest
import com.johun.ddalkkak.engine.call
import com.johun.ddalkkak.screen.Elements
import com.johun.ddalkkak.screen.ScreenState
import com.johun.ddalkkak.screen.SetOfMark
import com.johun.ddalkkak.screen.UiElement
import com.johun.ddalkkak.service.AgentService
import com.johun.ddalkkak.service.FstAccessibilityService
import com.johun.ddalkkak.service.Unlocker
import com.johun.ddalkkak.voice.Voice
import com.johun.ddalkkak.service.AppResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentLinkedQueue

/** 말 하나를 끝까지 하는 동안의 상태. 사용자가 끼어든 말은 mailbox 로 들어와 다음 단계에 반영된다. */
class Turn(val goal: String, val startedAt: Long) {
    val mailbox = ConcurrentLinkedQueue<String>()
    val amendments = mutableListOf<String>()
    val events = ConcurrentLinkedQueue<String>()
    val history = mutableListOf<String>()
    @Volatile var userTouched = false
    @Volatile var lastTouch = ""
    @Volatile var step = 0
    @Volatile var lastPkg: String? = null
    @Volatile var lastTitle = ""
    var modelCalls = 0
    var firstActionMs: Long? = null
}

data class Result(val status: String, val text: String, val steps: Int = 0, val modelCalls: Int = 0)

/** 작업 중 사용자 터치: 같은 앱·같은 창 제목이면 화면에 별 변화가 없던 것 → 묻지 않고 이어감. */
object TouchPolicy {
    fun resumeWithoutAsking(beforePkg: String?, beforeTitle: String, afterPkg: String?, afterTitle: String) =
        beforePkg != null && beforePkg == afterPkg && beforeTitle.trim() == afterTitle.trim()
}

/**
 * FST 의 중심. 듣기 → 말 하나 처리(즉시 명령 → 화면 글자 찾기 → 모델 줄 명령 반복) → 실행 → 다시 듣기.
 * 프로세스에 하나(App 이 들고 있음).
 */
class Controller(private val app: App) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val voice by lazy { Voice(app) }

    data class TaskUi(val goal: String, val step: Int, val last: String, val engine: String)
    data class PromptUi(val title: String, val body: String, val buttons: List<String>, val input: Boolean, val password: Boolean, val focus: Boolean = false, val numbered: Int = 0)
    data class Answer(val index: Int, val text: String?)

    val task = MutableStateFlow<TaskUi?>(null)
    val prompt = MutableStateFlow<PromptUi?>(null)
    val listening = MutableStateFlow(false)
    val liveOn = MutableStateFlow(false)
    /** 화면 작업 시작 → FST 화면을 비켜 준다(Gemini 면 작은 창, 아니면 뒤로) */
    val pipRequest = MutableSharedFlow<Boolean>(extraBufferCapacity = 4)
    /** 조작이 끝남 → 작은 창 닫기 */
    val pipClose = MutableSharedFlow<Unit>(extraBufferCapacity = 4)

    /** FST 화면이 전체 화면으로 앞에 있음(작은 창 아님) → 화면 작업은 기다린다 */
    @Volatile var uiForeground = false
    @Volatile var locked = false

    @Volatile private var live = false
    private var liveJob: Job? = null
    @Volatile private var turn: Turn? = null
    private var turnJob: Job? = null
    /** 이 시각까지 말이 없으면 듣기를 끝낸다(작업·질문 중엔 무시) */
    @Volatile private var idleUntil = 0L
    @Volatile private var pending: CompletableDeferred<Answer>? = null
    private var speakJob: Job? = null
    private val listenLock = Mutex()
    /** "번호 보여줘"로 띄운 화면과 만료 시각(20초) */
    @Volatile private var shownMarks: Pair<ScreenState, Long>? = null
    /** 마지막 즉시 스크롤(15초 안의 "조금 더"용) */
    @Volatile private var lastScroll: QuickCommand.LastScroll? = null
    /** 바로 전 동작("다시"용)과 그때 대상 글자 */
    @Volatile private var lastAct: Pair<Action, String?>? = null
    @Volatile private var prefetched: Pair<ScreenState, Long>? = null

    private val svc get() = FstAccessibilityService.instance
    private val gemini get() = app.prefs.aiMode == Prefs.MODE_GEMINI
    private val engine get() = if (gemini) app.nano else app.remote

    // ---------------- 듣기 ----------------

    /** 측면 버튼·타일·앱의 '말하기': 듣기 시작(이미 듣고 있으면 끝, 작업 중이면 멈춤). */
    fun startLive(stopTask: Boolean = true) {
        if (turn != null && stopTask) { stopNow(); return }
        if (live) { endVoice(); return }
        live = true; liveOn.value = true
        svc?.overlay?.onStopTap = { stopNow() }
        svc?.overlay?.showVoiceBanner("말씀하세요 · 끝내려면 '끝'")
        scope.launch { if (gemini) app.nano.warm() else app.prefs.server()?.let { runCatching { com.johun.ddalkkak.engine.RemoteApiEngine.listModels(it) } } }
        if (uiForeground) pipRequest.tryEmit(true)
        // 듣기: 처음엔 7초 안에 말을 기다리고, 작업·질문 중엔 계속 듣고(멈춤·고쳐 말하기), 끝나면 5초만 더 듣는다(사용자 12-21).
        // 계속 열어 두면 주변 말을 명령으로 듣는다(공항에서 Wi-Fi 를 네 번 누른 일, 12-20).
        idleUntil = System.currentTimeMillis() + FIRST_LISTEN_MS
        liveJob = scope.launch {
            while (live) {
                if (voice.speaking) { delay(150); continue }
                val busy = pending != null || turn != null
                val left = if (busy) 7000 else idleUntil - System.currentTimeMillis()
                if (left < 500) break
                val h = listenOnce(left.coerceAtMost(7000), early = if (!busy) LiveMatcher::completeEnough else null)
                if (!live) break
                val t = h?.text?.trim().orEmpty()
                if (t.isNotEmpty()) handle(t, h!!.sttMs)
                if (pending == null && turn == null && t.isNotEmpty()) idleUntil = System.currentTimeMillis() + AFTER_DONE_MS
            }
            if (live) endVoice()
        }
    }

    /** 알림의 '말하기': 듣고 있으면 그대로, 아니면 듣기 시작(작업 중이어도 멈추지 않고 고쳐 말하기를 받는다). */
    fun talk() {
        if (live) svc?.overlay?.banner("듣고 있어요 · 말씀하세요")
        else startLive(stopTask = false)
    }

    /**
     * 한 번 듣기. early 가 있으면 부분 인식 글자가 바로 실행할 만한 말이 되고 0.3초 더 이어지지 않으면 끝까지 기다리지 않는다
     * (말을 다 끝내기 전에 시작). 말이 시작되면 화면을 미리 읽어 둔다.
     */
    private suspend fun listenOnce(silenceMs: Long, early: ((String) -> Boolean)? = null): Voice.Heard? = listenLock.withLock {
        svc?.overlay?.listening(true)
        listening.value = true
        var accept: Job? = null
        var first = true
        try {
            voice.listen(silenceMs, biasStrings()) { part ->
                svc?.overlay?.subtitle(part)
                if (first) { first = false; scope.launch { svc?.let { prefetched = it.readScreen(withShot = false) to System.currentTimeMillis() } } }
                accept?.cancel()
                if (early != null && early(part)) accept = scope.launch { delay(300); voice.acceptPartial(part) }
            }.also { svc?.overlay?.subtitle(it.text) }
        } finally { accept?.cancel(); svc?.overlay?.listening(false); listening.value = false }
    }

    /** 설치된 앱 이름(인식 힌트용, 한 번만 읽음) */
    private val appLabels by lazy { AppResolver.installed(app).map { it.label } }

    /**
     * 인식 힌트: 지금 화면 글자(0.15초 안에 읽히면, 읽은 화면은 바로 쓰게 남겨 둠) + 묻는 카드 버튼 + 자주 쓰는 명령 + 앱 이름.
     */
    private suspend fun biasStrings(): List<String> {
        val screen = svc?.let { s -> withTimeoutOrNull(150) { s.readScreen(withShot = false) } }
        screen?.let { prefetched = it to System.currentTimeMillis() }
        val buttons = prompt.value?.buttons.orEmpty().filter { it.length > 1 }
        return Voice.biasList(screen?.elements?.filter { !it.covered }?.map { it.label }.orEmpty(), buttons + Voice.COMMANDS, appLabels)
    }

    private suspend fun freshScreen(s: FstAccessibilityService): ScreenState =
        prefetched?.takeIf { System.currentTimeMillis() - it.second < 1500 }?.first?.also { prefetched = null } ?: s.readScreen(withShot = false)

    /** 들은 말(또는 시험용 adb 글) 하나 처리. */
    fun hear(text: String) { scope.launch { handle(text.trim(), 0) } }

    /**
     * 자동 채점용: 사람이 말한 것과 똑같은 길(바로 명령 → 화면 글자 → 후보 → 모델)로 처리하고 끝날 때까지 기다린다.
     * 예전 채점은 runGoal 을 바로 불러 규칙 길을 건너뛰어, 점수가 실제 쓰는 경험과 달랐다.
     */
    suspend fun hearAndWait(text: String): Result {
        val before = app.store.log.value.firstOrNull()?.time ?: 0L
        handle(text.trim(), 0)
        turnJob?.join()
        val e = app.store.log.value.firstOrNull()?.takeIf { it.time > before } ?: return Result("막힘", "처리 기록 없음")
        val status = e.result.substringBefore(": ", "").takeIf { it in setOf("막힘", "부분 완료", "확인 필요") }
            ?: if (e.result.contains("실패") || e.result.contains("못")) "막힘" else "완료"
        return Result(status, e.result, e.steps.size)
    }

    private suspend fun handle(t: String, sttMs: Long) {
        if (t.isEmpty()) return
        val start = System.currentTimeMillis() - sttMs
        pending?.let { p -> answer(p, t); return }
        val cmd = QuickCommand.parse(t, lastScroll, System.currentTimeMillis())
        turn?.let { running ->
            if (cmd == QuickCommand.Cmd.Stop) stopNow() else { running.mailbox += t; say("반영할게요", quiet = true) }
            return
        }
        lastScroll = null
        when (cmd) {
            QuickCommand.Cmd.Stop, QuickCommand.Cmd.NothingMore -> { if (live) endVoice(); return }
            QuickCommand.Cmd.Yes, QuickCommand.Cmd.No, QuickCommand.Cmd.Continue -> return
            else -> {}
        }
        val s = svc ?: return say("접근성 서비스가 꺼져 있어요")
        s.overlay.banner("“$t”")
        if (!unlockIfNeeded(s)) return
        val screen = freshScreen(s)
        // 모델 없이 바로 할 수 있는 말
        val quick: Pair<Action, UiElement?>? = when {
            cmd == QuickCommand.Cmd.ShowMarks -> { showMarks(s); return }
            cmd == QuickCommand.Cmd.HideMarks -> { s.overlay.hideMarkLabels(); shownMarks = null; return }
            cmd is QuickCommand.Cmd.TapMark -> {
                val (shown, until) = shownMarks?.takeIf { System.currentTimeMillis() < it.second } ?: return say("먼저 '번호 보여줘'라고 말해 주세요")
                val el = shown.element(cmd.mark) ?: return say("${cmd.mark}번이 없어요")
                s.overlay.hideMarkLabels(); shownMarks = null
                return quickAct(t, start, Action(if (cmd.long) "long_press" else "tap", mark = cmd.mark), shown, el)
            }
            REPEAT.matches(t.trimEnd('.', '!')) -> {
                val (a, label) = lastAct ?: return say("다시 할 동작이 없어요")
                val el = label?.let { l -> screen.elements.firstOrNull { it.label == l && !it.covered } }
                if (a.mark != null && el == null) return say("아까 누른 '${label.orEmpty().take(15)}'이 지금 화면에 없어요")
                (if (el != null) a.copy(mark = el.mark) else a) to el
            }
            // 화면에 정확히 같은 글자가 하나뿐이면 바로, 아니면 짧은 명령(홈·뒤로·스크롤·앱 열기), 그 밖에는 모델
            else -> LiveMatcher.match(t, screen.elements)
                // 앱 열기는 그 이름의 앱이 실제로 있을 때만("크롬에서 naver.com 열기" 같은 말은 모델로)
                ?: (cmd as? QuickCommand.Cmd.Do)?.action?.takeIf { it.type != "open_app" || s.resolveApp(it.app.orEmpty()) != null }?.let { it to screen.element(it.mark) }
        }
        if (quick != null) return quickAct(t, start, quick.first, screen, quick.second)
        turnJob = scope.launch {
            val r = runGoal(t, start, screen)
            if (r.status != "완료" || r.text.isNotBlank()) say(if (r.status == "완료") r.text.take(80) else "${r.status}: ${r.text.take(60)}")
        }
    }

    private suspend fun quickAct(said: String, start: Long, a: Action, screen: ScreenState, el: UiElement?) {
        val s = svc ?: return
        var err = act(s, a, screen, el, null)
        if (err == Executor.STALE) { // 읽은 사이 화면이 바뀜 → 다시 읽어 한 번 더 찾기
            val now = s.readScreen(withShot = false)
            err = LiveMatcher.match(said, now.elements)?.let { (a2, el2) -> act(s, a2, now, el2, null) } ?: err
        }
        if (err == null) {
            lastAct = a to el?.label
            if (a.type == "scroll") lastScroll = QuickCommand.LastScroll(a.direction ?: "down", System.currentTimeMillis())
        } else say(err)
        val ms = System.currentTimeMillis() - start
        app.store.add(Entry(said = said, result = err ?: "했어요", steps = listOf(a.describe() + (el?.label?.takeIf { it.isNotBlank() }?.let { " '${it.take(20)}'" } ?: "")), ms = ms))
        Log.i("FST_LIVE", "'$said' 모델 없이 ${ms}ms · ${a.describe()} · ${err ?: "성공"}")
    }

    // ---------------- 목표 하나(모델 줄 명령 반복) ----------------

    /**
     * 말 하나를 끝까지: 매 단계 화면을 읽고 모델이 줄 명령(1~3줄)을 쓰면 줄이 끝나는 대로 실행.
     * done 이면 끝, 아니면 바뀐 화면으로 다시. 한도(25단계)는 계획이 아니라 안전장치 — 다 쓰면 더 할지 묻는다.
     */
    suspend fun runGoal(goal: String, start: Long = System.currentTimeMillis(), firstScreen: ScreenState? = null): Result {
        if (turn != null) return Result("막힘", "이미 다른 일을 하고 있어요")
        val s0 = svc ?: return Result("막힘", "접근성 서비스가 꺼져 있어요")
        val t = Turn(goal, start)
        turn = t
        s0.overlay.onStopTap = { stopNow() }
        s0.overlay.onUserTouch = { info -> t.lastTouch = info; t.userTouched = true }
        @Suppress("DEPRECATION")
        val wake = app.getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP, "fst:task")
            .apply { setReferenceCounted(false); acquire(30 * 60_000L) }
        if (!live) AgentService.start(app, mic = false)
        s0.overlay.showOperating()
        pipRequest.tryEmit(true)
        val steps = mutableListOf<String>()
        val r = try { loop(t, firstScreen, steps) }
        catch (e: CancellationException) { Result("부분 완료", "멈췄어요") }
        catch (e: Exception) { Result("막힘", "오류: ${e.message}") }
        finally {
            runCatching { wake.release() }
            if (!live) AgentService.stop(app)
            turn = null
            task.value = null
            svc?.overlay?.let { if (live) it.showVoiceBanner("말씀하세요") else it.hideOperating(); it.dismissPrompt() }
            // 조작이 끝나면 작은 창을 닫는다. 연속 듣기 중엔 다음 말에 바로 쓰도록 두고 듣기가 끝날 때 닫는다(endVoice)
            if (!live) pipClose.tryEmit(Unit)
            idleUntil = System.currentTimeMillis() + AFTER_DONE_MS // 작업이 끝나면 5초만 더 듣는다
        }
        val res = r.copy(steps = t.step, modelCalls = t.modelCalls)
        app.store.add(Entry(said = goal, result = (if (res.status == "완료") "" else "${res.status}: ") + res.text.ifBlank { "했어요" }, steps = steps, ms = t.firstActionMs ?: -1))
        return res
    }

    private suspend fun loop(t: Turn, firstScreen: ScreenState?, steps: MutableList<String>): Result {
        val detector = StuckDetector()
        var recovered = false
        var stuckSig: String? = null
        var cached = firstScreen
        var limit = MAX_STEPS
        while (true) {
            t.step++
            if (t.step > limit) {
                if (ask("${limit}단계를 했어요", "아직 끝나지 않았어요. 이어서 더 할까요?", listOf("계속", "멈춤")).index != 0)
                    return Result("부분 완료", "${limit}단계까지 했지만 끝내지 못했어요")
                limit += MAX_STEPS
            }
            if (!awaitResumable(t)) return Result("부분 완료", "멈췄어요")
            val s = svc ?: return Result("막힘", "접근성 서비스 연결이 끊겼어요")
            while (true) t.mailbox.poll()?.let { t.amendments += it } ?: break
            while (true) t.events.poll()?.let { t.history += "(${it})" } ?: break
            var screen = cached ?: s.readScreen(withShot = false)
            cached = null
            // 이미지는 서버가 볼 수 있고, 화면 글자가 빈약하거나 막혔을 때만(글만이면 Gemini 0.4초·서버 0.5초, 이미지면 3.5~5초 — 실기기 12-19)
            if (!gemini && engine.vision && (!Elements.isRich(screen.elements) || stuckSig != null)) screen = screen.withShot(s.screenshot().first)
            t.lastPkg = screen.pkg; t.lastTitle = screen.title
            val appName = appName(screen.pkg)
            progress(t, "")

            // 첫 단계: 말이 앱 이름으로 시작하고 지금 그 앱이 아니면 모델 없이 그 앱부터 연다
            if (t.step == 1) s.goalApp(t.goal)?.takeIf { it.pkg != screen.pkg }?.let { opener ->
                val a = Action("open_app", app = opener.label, amount = "fresh") // "설정에서 X" 는 설정 첫 화면부터
                act(s, a, screen, null, t)?.let { return Result("막힘", it) }
                t.history += "${t.step}. ${a.describe()} → 앱 열림"; steps += a.describe()
                s.settle(maxMs = 3000)
                val opened = s.readScreen(withShot = false)
                cached = opened
                if (finished(t, opened)) return Result("완료", "'${opener.label}' 을(를) 열었어요")
                continue
            }

            // 모델 한 번: 줄이 끝나는 대로 실행
            val shot = screen.shot
            val req = EngineRequest(Lines.SYSTEM,
                Lines.user(t.goal, t.history, t.amendments, Judge.whereText(appName, screen.title, screen.elements.map { it.label }),
                    AppTips.of(app, screen.pkg), Judge.goalHint(t.goal, appName, screen.elements), Elements.compact(screen.elements, screen.w, screen.h)),
                shot?.let { SetOfMark.draw(it, screen.elements, screen.pip) })
            val done = mutableListOf<Action>()
            var result: String? = null
            var said = ""
            var question: String? = null
            var err: String? = null
            var lastEl: UiElement? = null
            val t0 = System.currentTimeMillis()
            // 줄은 이 작업의 자식에서 실행: 멈춤(작업 취소)·실패면 남은 줄은 실행하지 않는다(예전엔 전역 scope 라 '멈춤' 뒤에도 실행될 수 있었음)
            val raw = try {
                streamLines({ onDelta ->
                    ensureVisibleForGemini()
                    t.modelCalls++
                    try { engine.call(req, onDelta) } catch (e: EngineException) {
                        if (!e.background) throw e
                        // Gemini: 창이 안 보여 거부 → 작은 창을 띄우고 한 번 더
                        ensureVisibleForGemini(force = true); engine.call(req, onDelta)
                    }
                }) onLine@{ l ->
                    if (err != null || result != null || question != null) return@onLine
                    when (val c = Lines.parse(l) ?: return@onLine) {
                        is Lines.Cmd.Done -> result = c.result
                        is Lines.Cmd.Say -> said = (said + " " + c.text).trim()
                        is Lines.Cmd.Ask -> question = c.question
                        is Lines.Cmd.Find -> {
                            // 모델이 확실하지 않은 대상: 후보에 번호를 붙여 보여 주고 사용자가 고른 것을 누른다
                            val el = c.marks.mapNotNull { screen.element(it) }.takeIf { it.isNotEmpty() }?.let { pickNumbered(s, screen, it) }
                            if (el == null) err = CANCELLED else {
                                val a = Action("tap", mark = el.mark, confirm = "none")
                                err = act(s, a, screen, el, t)
                                if (err == null) { done += a; lastEl = el; lastAct = a to el.label }
                                steps += a.describe() + " '${el.label.take(20)}' (고름)"
                            }
                        }
                        is Lines.Cmd.Act -> {
                            val a = c.action
                            if (a.type == "point") { screen.element(a.mark)?.let { point(s, it, a.text ?: "여기예요") }; return@onLine }
                            if (done.isNotEmpty()) s.settle(maxMs = 1200)
                            // 번호는 처음 읽은 화면 기준(바뀌었으면 실행기가 거부), 번호 없는 동작은 지금 화면으로
                            val known = if (done.isEmpty() || a.mark != null) screen else s.readScreen(withShot = false)
                            var el = known.element(a.mark)
                            // "X 눌러" 인데 모델이 X 와 다른 글자를 누르려 하면 짐작으로 누르지 않고 후보를 보여 묻는다
                            if (a.type == "tap" && el != null && (Judge.unsureTap(t.goal, el.label) || Judge.unsureSwitch(t.goal, el))) {
                                el = pickNumbered(s, known, listOf(el)) ?: run { err = CANCELLED; null }
                                if (el == null) return@onLine
                            }
                            err = act(s, if (el != null) a.copy(mark = el.mark) else a, known, el, t)
                            if (err == null) { done += a; lastEl = el; lastAct = a to el?.label }
                            steps += a.describe() + (el?.label?.takeIf { it.isNotBlank() }?.let { " '${it.take(20)}'" } ?: "") + (err?.let { " → $it" } ?: "")
                        }
                    }
                }
            } catch (e: EngineException) { return Result("막힘", e.message ?: "AI 오류") }
            Log.i("FST_LIVE", "모델 답: " + raw.replace('\n', '⏎').take(200))
            progress(t, "${engine.label} ${System.currentTimeMillis() - t0}ms")
            Log.i("FST_LIVE", "'${t.goal}' ${t.step}단계 · 말끝→모델 끝 ${System.currentTimeMillis() - t.startedAt}ms · ${engine.label} · 동작 ${done.size}개 · ${err ?: "성공"}")
            if (err == CANCELLED) return Result("확인 필요", "취소했어요")
            if (done.isEmpty() && err == null) {
                question?.let { q ->
                    val a = ask("딸깍이 묻습니다", q, listOf("답하기", "멈춤"), input = true)
                    if (a.index != 0) return Result("부분 완료", "멈췄어요")
                    t.history += "${t.step}. 질문 \"$q\" → 답: ${a.text.orEmpty()}"
                    continue
                }
                if (result != null || said.isNotBlank()) return Result("완료", said.ifBlank { result.orEmpty() })
                if (detector.parseFailed()) return Result("막힘", "AI 답을 3번 연속 알아듣지 못했어요")
                t.history += "${t.step}. (답을 줄 명령으로 알아듣지 못함 — 한 줄에 명령 하나로)"
                continue
            }
            detector.parsed()
            // 끝났다고 했으면 바로 끝(화면을 다시 읽지 않아 빠름)
            if (result != null && err == null) return Result("완료", said.ifBlank { result.orEmpty() })

            s.settle(maxMs = if (done.lastOrNull()?.type == "open_app") 3000 else 2000)
            val after = s.readScreen(withShot = false)
            val changed = !after.sameAs(screen)
            cached = after
            val outcome = err ?: if (changed) Judge.changeText(Judge.whereText(appName, screen.title, screen.elements.map { it.label }),
                Judge.whereText(appName(after.pkg), after.title, after.elements.map { it.label }), screen.elements.map { it.label }, after.elements.map { it.label }) else "화면 그대로"
            t.history += "${t.step}. ${done.joinToString(", ") { it.describe() + (if (it.mark != null) " '${screen.element(it.mark)?.label?.take(15).orEmpty()}'" else "") }} → $outcome"
            val last = done.lastOrNull() ?: Action("wait")
            // 끝 판정은 모델에게 따로 묻는다(글자 규칙 대신, 정확도 우선 — 사용자 12-21)
            if (err == null && changed && finished(t, after)) return Result("완료", "끝났어요 (${Judge.whereText(appName(after.pkg), after.title, after.elements.map { it.label })})")
            val sig = Judge.sig(last, lastEl)
            if (stuckSig != null && sig == stuckSig) return Result("막힘", "같은 곳에서 막혔어요(${last.describe()})")
            detector.record(screen.sig, sig, changed)?.let { why ->
                if (recovered) return Result("막힘", why)
                recovered = true; stuckSig = sig
                val closed = Executor(s).closePopup(after)
                t.history += "※ 막힘: $why. ${if (closed) "팝업을 닫았어요. " else ""}다른 방법(스크롤, 뒤로, 검색)을 쓰세요."
                if (closed) cached = null
                detector.reset()
            }
        }
    }

    /**
     * 동작 하나 실행: 승인 판단(앱 코드 규칙 + AI 판정 / AI 를 거치지 않았으면 낱말 규칙) → 누르기 전 가리키기 → 실행.
     * 실패면 이유(취소면 [CANCELLED]), 성공이면 null.
     */
    private suspend fun act(s: FstAccessibilityService, a: Action, screen: ScreenState, el0: UiElement?, t: Turn?): String? {
        val el = el0 ?: if (a.type == "type") screen.elements.firstOrNull { it.editable && !it.covered } else null
        val appPkg = if (a.type == "open_app") (s.resolveApp(a.app.orEmpty())?.first ?: return "'${a.app}' 앱을 찾지 못했어요") else null
        val texts = if (a.type in setOf("tap", "long_press", "type")) screen.elements.map { it.label } + com.johun.ddalkkak.screen.ScreenReader.allText(s.rootInActiveWindow) else emptyList()
        when (val v = Guardrails.check(a, el, screen.pkg, appPkg, app.prefs.rules(), texts)) {
            is Guardrails.Verdict.Blocked -> return v.reason
            Guardrails.Verdict.Password -> {
                // 비밀번호는 모델에도 FST 에도 넘기지 않는다: 직접 입력받고 이어감
                return if (ask("비밀번호 칸이에요", "직접 입력하고 '계속'을 눌러 주세요.", listOf("계속", "멈춤")).index == 0) null else CANCELLED
            }
            is Guardrails.Verdict.Confirm -> {
                val shot = screen.shot ?: s.screenshot().first
                val (body, img) = Previews.confirmCard(a, el, screen.withShot(shot), v.reason, if (v.kind == Guardrails.Kind.SEND) draftOf(screen) else "")
                val send = v.kind == Guardrails.Kind.SEND
                if (ask(if (send) "보낼까요?" else "진행할까요?", body, listOf(if (send) "보내기" else "진행", "취소"), image = img).index != 0) return CANCELLED
            }
            Guardrails.Verdict.Ok -> {}
        }
        // 누르기 전 가리키기(동작 속도 설정). 그 사이 화면을 만지면 취소
        val delayMs = app.prefs.pointDelayMs
        val p = el?.let { Elements.visiblePoint(it.box, screen.pip) }
        if (delayMs > 0 && p != null && a.type in setOf("tap", "long_press")) {
            s.overlay.pointing(p.first, p.second, delayMs.toLong())
            val p0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - p0 < delayMs) { delay(40); if (t?.userTouched == true) break }
            s.overlay.clearPointing()
            if (t?.userTouched == true) return "화면을 만져서 누르지 않았어요"
        }
        val err = Executor(s).exec(a, screen, el)
        if (err == null && t != null && t.firstActionMs == null) t.firstActionMs = System.currentTimeMillis() - t.startedAt
        return err
    }

    /**
     * 후보 고르기: 노란 테두리로 보여 주고 "이거 맞아요?". "맞아"면 그 요소, "다른 거"면 다음 후보,
     * "위·아래·왼쪽·오른쪽"이면 그쪽 가장 가까운 요소로 옮겨 다시 묻는다. 멈추면 null.
     */
    private suspend fun pickTarget(s: FstAccessibilityService, screen: ScreenState, first: UiElement, others: List<UiElement>): UiElement? {
        var cur = first
        val queue = ArrayDeque(others)
        val seen = mutableSetOf(first.mark)
        try {
            repeat(20) {
                s.overlay.focus(cur.box)
                val name = cur.label.ifBlank { "이름 없는 항목" }.take(30)
                val a = ask("이거 맞아요?", "'$name' — 맞으면 '맞아', 아니면 '다른 거'나 '위·아래·왼쪽·오른쪽'", listOf("맞아", "다른 거", "멈춤"), focus = true)
                when {
                    a.index == 0 -> return cur
                    a.index >= DIR_BASE -> Focus.neighbor(cur, screen.elements, DIRS[a.index - DIR_BASE])?.let { cur = it; seen += it.mark } ?: say("그쪽엔 더 없어요")
                    a.index == 1 -> {
                        while (queue.isNotEmpty() && queue.first().mark in seen) queue.removeFirst()
                        val next = queue.removeFirstOrNull() ?: Focus.neighbor(cur, screen.elements, "down")?.takeIf { it.mark !in seen }
                        if (next == null) say("다른 후보가 없어요. 위·아래·왼쪽·오른쪽으로 말해 주세요") else { cur = next; seen += next.mark }
                    }
                    else -> return null
                }
            }
            return null
        } finally { s.overlay.focus(null) }
    }

    /**
     * 확실하지 않을 때 후보(최대 4개)에 ①②③ 번호를 붙여 테두리로 보여 주고 "이걸 누를까요?".
     * 번호를 말하거나 카드의 번호 버튼을 누르면 그것, '다른 거'면 테두리 하나씩 옮겨 가며 찾기(pickTarget), 멈추면 null.
     */
    private suspend fun pickNumbered(s: FstAccessibilityService, screen: ScreenState, cands: List<UiElement>): UiElement? {
        val list = cands.distinctBy { it.mark }.take(4)
        if (list.size <= 1) return list.firstOrNull()?.let { pickTarget(s, screen, it, emptyList()) }
        try {
            s.overlay.numbered(list.map { it.box })
            val body = list.mapIndexed { i, e -> "${i + 1} '${e.label.ifBlank { "이름 없음" }.take(14)}'" }.joinToString("  ·  ")
            val a = ask("이걸 누를까요?", "$body\n번호를 말하거나 눌러 주세요", list.indices.map { "${it + 1}" } + listOf("다른 거", "멈춤"), numbered = list.size)
            return when {
                a.index in list.indices -> list[a.index]
                a.index == list.size -> { s.overlay.numbered(emptyList()); pickTarget(s, screen, list.first(), list.drop(1)) }
                else -> null
            }
        } finally { s.overlay.numbered(emptyList()) }
    }

    /**
     * 끝 확인: 말한 일이 지금 화면에서 다 이뤄졌는지 모델에게 '예/아니오'로 묻는다(짧은 답이라 빠름).
     * "인스타 켜봐"에 앱을 연 뒤 팔로잉·게시물을 누르며 헤매던 것처럼 모델이 done 을 빼먹을 때를 막는다. 모르면 '아니오'로.
     */
    private suspend fun finished(t: Turn, now: ScreenState): Boolean {
        val raw = runCatching {
            ensureVisibleForGemini()
            t.modelCalls++
            engine.call(EngineRequest(Lines.VERIFY, Lines.verifyUser(t.goal, t.history, Judge.whereText(appName(now.pkg), now.title, now.elements.map { it.label }),
                Elements.compact(now.elements, now.w, now.h)), maxOutputTokens = 4, timeoutMs = 6000))
        }.getOrNull().orEmpty()
        Log.i("FST_LIVE", "끝 확인 '${t.goal}': ${raw.trim().take(20)}")
        return Lines.verdict(raw) == true
    }

    /** 대신 하지 않고 안내: 그 요소를 3초 가리키고 설명을 자막으로 */
    private fun point(s: FstAccessibilityService, el: UiElement, note: String) {
        s.overlay.pointing(el.box.cx, el.box.cy, 3000)
        s.overlay.subtitle(note.take(60))
    }

    /** "번호 보여줘": 화면 요소 번호를 20초 동안 띄운다. */
    private suspend fun showMarks(s: FstAccessibilityService) {
        val screen = s.readScreen(withShot = false)
        val items = screen.elements.filter { !it.covered }.map { it.mark to it.box }
        if (items.isEmpty()) return say("누를 수 있는 요소를 찾지 못했어요")
        shownMarks = screen to System.currentTimeMillis() + MARKS_MS
        s.overlay.showMarkLabels(items, MARKS_MS)
    }

    /** 잠금 화면에서 불렀으면: '잠겨 있어도 작업'이 켜져 있으면 풀고, 아니면 부탁. 풀렸으면 true */
    private suspend fun unlockIfNeeded(s: FstAccessibilityService): Boolean {
        if (!app.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return true
        if (!app.prefs.unlockEnabled) { say("잠금을 풀어 주시면 할게요"); return false }
        Unlocker.unlock(s, app.prefs.unlockCode.ifEmpty { null })?.let { say("잠금을 풀지 못했어요: $it"); return false }
        return true
    }

    /** Gemini 는 FST 창이 보일 때만 동작(폴드8 실측) → 안 보이면 작은 창을 띄우고 뜰 때까지 기다린다. */
    private suspend fun ensureVisibleForGemini(force: Boolean = false) {
        if (!gemini || (!force && app.startedActivities > 0)) return
        app.startActivity(android.content.Intent(app, com.johun.ddalkkak.ui.MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(com.johun.ddalkkak.ui.MainActivity.EXTRA_PIP, true))
        repeat(20) { if (app.startedActivities > 0) { delay(800); return }; delay(100) }
    }

    // ---------------- 묻기·멈추기 ----------------

    /** 화면 위 카드로 묻고(말로도 답할 수 있음) 기다린다. timeoutMs 안에 답이 없으면 defaultIndex. */
    private suspend fun ask(title: String, body: String, buttons: List<String>, password: Boolean = false, input: Boolean = false,
                            image: Bitmap? = null, timeoutMs: Long = 0, defaultIndex: Int = 0, focus: Boolean = false, numbered: Int = 0): Answer {
        val d = CompletableDeferred<Answer>()
        pending = d
        prompt.value = PromptUi(title, body, buttons, input, password, focus, numbered)
        svc?.overlay?.prompt(title, body, buttons, password, input, image) { i, v -> d.complete(Answer(i, v)) }
        if (live && !password) scope.launch { voice.speak("$title. ${body.take(120)}") }
        return try {
            if (timeoutMs > 0) withTimeoutOrNull(timeoutMs) { d.await() } ?: Answer(defaultIndex, null) else d.await()
        } finally {
            pending = null
            prompt.value = null
            svc?.overlay?.dismissPrompt()
        }
    }

    /** 말로 한 답: 버튼 이름이 들어 있으면 그 버튼, "네·보내"는 첫 버튼, "아니·멈춰"는 마지막 버튼. */
    private fun answer(p: CompletableDeferred<Answer>, t: String) {
        val pr = prompt.value
        if (pr?.password == true) return
        val buttons = pr?.buttons.orEmpty()
        val cmd = QuickCommand.parse(t)
        val idx = buttons.indexOfFirst { t.contains(it.replace(" ", "").take(2)) }
        val dir = if (pr?.focus == true) Focus.direction(t) else null
        val n = pr?.numbered ?: 0
        when {
            cmd == QuickCommand.Cmd.Stop -> { p.complete(Answer(buttons.lastIndex, null)); stopNow() }
            n > 0 && Pick.number(t, n) != null -> p.complete(Answer(Pick.number(t, n)!!, null))
            n > 0 && Regex("^(아니|아냐|없어|다른|그거 말고)").containsMatchIn(t) -> p.complete(Answer(n, null))
            n > 0 -> {} // 번호 카드에선 '1' 같은 버튼 이름 부분 일치로 고르지 않는다
            dir != null -> p.complete(Answer(DIR_BASE + DIRS.indexOf(dir), null))
            pr?.focus == true && Regex("^(아니|아냐|다른|다음|그거 말고)").containsMatchIn(t) -> p.complete(Answer(1, null))
            pr?.focus == true && Regex("^(맞아|응|네|그거|어|예|ㅇㅇ|좋아|그래)").containsMatchIn(t) -> p.complete(Answer(0, null))
            pr?.input == true -> p.complete(Answer(0, t))
            idx >= 0 -> p.complete(Answer(idx, null))
            cmd == QuickCommand.Cmd.Yes || cmd == QuickCommand.Cmd.Continue -> p.complete(Answer(0, null))
            cmd == QuickCommand.Cmd.No -> p.complete(Answer(buttons.lastIndex, null))
        }
    }

    fun answerPrompt(index: Int, text: String? = null) { pending?.complete(Answer(index, text)) }

    /** 잠금·FST 전체 화면·사용자 터치면 기다린다. false 면 멈춤. */
    private suspend fun awaitResumable(t: Turn): Boolean {
        while (true) {
            val s = svc ?: run { repeat(20) { delay(500); if (svc != null) return@run svc }; null } ?: return false
            when {
                locked || app.getSystemService(KeyguardManager::class.java).isKeyguardLocked -> {
                    locked = true
                    if (app.prefs.unlockEnabled && Unlocker.unlock(s, app.prefs.unlockCode.ifEmpty { null }) == null) {
                        locked = false; t.events += "화면이 잠겨 있어 잠금을 풀고 이어감"; continue
                    }
                    s.overlay.banner("잠금을 풀어 주시면 이어갈게요")
                    while (app.getSystemService(KeyguardManager::class.java).isKeyguardLocked) delay(500)
                    locked = false
                }
                uiForeground -> { s.overlay.banner("딸깍 화면이 열려 있어 잠시 멈춤"); delay(500) }
                t.userTouched -> {
                    t.userTouched = false
                    // 손을 뗄 때까지 잠깐 기다린 뒤 화면을 다시 본다. 같은 화면이면 이어가고, 바뀌었으면 '멈출까요?'(5초 뒤 계속)
                    delay(1500)
                    if (t.userTouched) continue
                    val now = s.readScreen(withShot = false)
                    if (TouchPolicy.resumeWithoutAsking(t.lastPkg, t.lastTitle, now.pkg, now.title)) { t.events += "사용자 터치, 화면 그대로 → 이어감"; continue }
                    val a = ask("화면을 만지셨어요", "멈출까요? 5초 안에 답이 없으면 지금 화면부터 계속해요.", listOf("멈춤", "계속"), timeoutMs = 5_000, defaultIndex = 1)
                    if (a.index <= 0) return false
                    t.events += "사용자가 화면을 바꿈 → 지금 화면부터 이어감"
                }
                else -> return true
            }
        }
    }

    /** 모델 없이 즉시 중단. 듣기·말하기도 끝낸다. */
    fun stopNow() {
        pending?.complete(Answer(-1, null))
        turnJob?.cancel()
        lastScroll = null
        endVoice()
        svc?.overlay?.let { it.hideOperating(); it.dismissPrompt() }
        turn = null
        task.value = null
        pipClose.tryEmit(Unit)
    }

    fun endVoice() {
        live = false; liveOn.value = false
        speakJob?.cancel()
        voice.cancelListening()
        voice.stopSpeaking()
        svc?.overlay?.subtitle(null)
        svc?.overlay?.listening(false)
        if (turn == null) { svc?.overlay?.hideOperating(); AgentService.stop(app); pipClose.tryEmit(Unit) }
    }

    /** 자막으로 보여 주고, 듣는 중이면 소리로도(quiet 면 자막만 — 동작만 한 '했어요'는 말하지 않아 다음 말을 바로 받는다). */
    private fun say(text: String, quiet: Boolean = false) {
        svc?.overlay?.subtitle(text.take(80))
        if (live && !quiet) speakJob = scope.launch { voice.speak(text) }
    }

    private fun progress(t: Turn, note: String) {
        task.value = TaskUi(t.goal, t.step, t.history.lastOrNull().orEmpty(), note)
        svc?.overlay?.banner("${t.goal.take(30)} · ${t.step}단계" + (if (note.isNotBlank()) " · $note" else ""))
    }

    fun onScreenOff() { if (turn != null) locked = true }
    fun onUnlocked() { locked = false }

    private fun appName(pkg: String?) = pkg?.let { p -> runCatching { app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(p, 0)).toString() }.getOrDefault(p) } ?: "?"

    /** 보내기 직전 초안: 화면 입력칸 글자 */
    private fun draftOf(s: ScreenState) = s.nodes.filterKeys { m -> s.element(m)?.editable == true }.values
        .mapNotNull { it.text?.toString()?.takeIf { t -> t.isNotBlank() } }.joinToString("\n").take(500)

    companion object {
        const val MAX_STEPS = 25
        const val MARKS_MS = 20_000L
        const val CANCELLED = "취소했어요"
        private const val DIR_BASE = 100
        private const val FIRST_LISTEN_MS = 7000L
        private const val AFTER_DONE_MS = 5000L
        private val DIRS = listOf("up", "down", "left", "right")
        private val REPEAT = Regex("^(다시|다시 해|다시 해줘|한 ?번 더|또|또 해|again|once more)$", RegexOption.IGNORE_CASE)
    }
}
