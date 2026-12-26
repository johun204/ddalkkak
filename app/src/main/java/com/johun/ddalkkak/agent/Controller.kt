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
class Turn(goal: String, val startedAt: Long) {
    /** 하려는 말. 애매해서 사용자에게 되물어 고르면 바뀐다 */
    @Volatile var goal: String = goal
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
    /** 이번 작업에서 성공한 동작과 횟수(끝 확인에 준다) */
    val counts = linkedMapOf<String, Int>()
    /** 작은 창을 이미 치워 봤음(한 작업에 한 번) */
    var pipDone = false
    var firstActionMs: Long? = null
    /** 행동 설계(말을 이해한 계획). 실행·끝 확인은 이것을 기준으로 */
    var plan: Plan = Plan.fallback(goal)
    /** 계획을 (다시) 세워야 함 — 처음, 또는 중간에 어긋난 걸 발견했을 때 */
    var needPlan = true
    /** 다시 세운 횟수와 그 이유(다음 계획에 피드백으로) */
    var replans = 0
    var replanWhy: String? = null
    /** 작업 중 사용자가 새로 말해 다시 설계하는 중(다시 세운 횟수에 세지 않고, 새 계획의 목표로 바꾼다) */
    var userSaid = false
    /** 이름이 맞는지 물은 횟수, 잘못 들었는지 이미 물었는지 */
    var nameAsked = 0
    var nameChecked = false
    /** 마지막 점검이 '아직'이었으면 그 이유(없으면 빈 글), 끝났거나 점검 전이면 null */
    var notYet: String? = null
    /** 점검은 아직인데 AI 가 끝났다고 한 횟수 */
    var doubted = 0
    /** 사용자에게 정리해 알려 줄 것(없으면 빈 글)과 지금까지 화면에서 읽은 글 */
    var want = ""
    val notes = mutableListOf<String>()
}

/** info = 화면을 읽고 정리한 답(답변 창에 보여 준다) */
data class Result(val status: String, val text: String, val steps: Int = 0, val modelCalls: Int = 0, val info: Boolean = false)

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
    init { Reply.battery = { app.getSystemService(android.os.BatteryManager::class.java)?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 1..100 } } }
    val voice by lazy { Voice(app) { app.prefs.sttOnline } }

    data class TaskUi(val goal: String, val step: Int, val last: String, val engine: String)
    data class PromptUi(val title: String, val body: String, val buttons: List<String>, val input: Boolean, val password: Boolean, val focus: Boolean = false, val numbered: Int = 0)
    data class Answer(val index: Int, val text: String?)

    val task = MutableStateFlow<TaskUi?>(null)
    val prompt = MutableStateFlow<PromptUi?>(null)
    val listening = MutableStateFlow(false)
    val liveOn = MutableStateFlow(false)
    /** 화면 작업 시작 → 딸깍 화면이 앞에 있으면 뒤로 비켜 준다 */
    val stepAside = MutableSharedFlow<Unit>(extraBufferCapacity = 4)

    /** FST 화면이 전체 화면으로 앞에 있음(작은 창 아님) → 화면 작업은 기다린다 */
    @Volatile var uiForeground = false
    /** 시험용 읽기 전용(adb --ez readonly true): 켜고 끄는 스위치·체크 상자는 절대 누르지 않는다(사용자 12-21: 시험 때 설정을 바꾸지 말 것) */
    @Volatile var readOnly = false
    /** 시험용: 다음 실행 답을 모델 대신 이것으로(adb --es lines) */
    @Volatile var fakeLines: String? = null
    @Volatile var locked = false

    @Volatile private var live = false
    private var liveJob: Job? = null
    @Volatile private var turn: Turn? = null
    private var turnJob: Job? = null
    /** 키보드 입력 중이거나, 입력으로 시작한 작업이 끝나기 전 — 이 동안은 음성 인식을 하지 않는다(사용자 12-21) */
    @Volatile private var typing = false
    /** 작업이 끝난 뒤 더 듣는 시간(설정) */
    private val afterDoneMs get() = app.prefs.afterDoneSec * 1000L
    /** 이전 대화(말·한 동작·결과) 3개 — 이어지는 말의 맥락("인스타 켜 줘" 다음 "릴스 눌러", "위로 스와이프" 다음 "한 번 더") */
    private val recent = ArrayDeque<String>()
    private var lastGoal: String? = null
    /** 바로 앞 대화들에 나온 사람 이름(소리가 비슷한 이름으로 잘못 들었는지 견주는 데만) */
    private val recentNames = ArrayDeque<String>()
    /** 마지막으로 들은 말의 인식 후보들(계획 모델이 화면과 맞춰 바로잡게) */
    @Volatile private var lastAlts: List<String> = emptyList()
    @Volatile private var lastScores: List<Float> = emptyList()
    /** 이 시각까지 말이 없으면 듣기를 끝낸다(작업·질문 중엔 무시) */
    @Volatile private var idleUntil = 0L
    @Volatile private var pending: CompletableDeferred<Answer>? = null
    private var speakJob: Job? = null
    private val listenLock = Mutex()
    @Volatile private var prefetched: Pair<ScreenState, Long>? = null

    private val svc get() = FstAccessibilityService.instance
    /** AI 는 내 서버(OpenAI 호환) 하나. 폰 Gemini 는 판단이 약해 뺐다(12-21: 끝 확인이 같은 화면에 다른 답) */
    private val engine get() = app.remote

    // ---------------- 듣기 ----------------

    /** 측면 버튼·타일·앱의 '말하기': 듣기 시작(이미 듣고 있으면 끝, 작업 중이면 멈춤). */
    fun startLive(stopTask: Boolean = true) {
        if (turn != null && stopTask) { stopNow(); return }
        if (live) { endVoice(); return }
        live = true; liveOn.value = true
        svc?.overlay?.onStopTap = { stopNow() }
        svc?.overlay?.let(::wireTyping)
        svc?.overlay?.showVoiceBanner(Phrase.READY)
        scope.launch { app.prefs.server()?.let { runCatching { com.johun.ddalkkak.engine.RemoteApiEngine.listModels(it) } } }
        if (uiForeground) stepAside.tryEmit(Unit)
        // 듣기: 처음엔 7초 안에 말을 기다리고, 작업·질문 중엔 계속 듣고(멈춤·고쳐 말하기), 끝나면 5초만 더 듣는다(사용자 12-21).
        // 계속 열어 두면 주변 말을 명령으로 듣는다(공항에서 Wi-Fi 를 네 번 누른 일, 12-20).
        idleUntil = System.currentTimeMillis() + FIRST_LISTEN_MS
        liveJob = scope.launch {
            var first = true // 버튼을 누르고 처음 한 말은 가리지 않는다(누른 사람이 한 말, 바로 시작)
            while (live) {
                val over = voice.speaking // 읽어 주는 중: 듣다가 말하면 읽기를 멈춘다(사용자 12-25)
                if (typing || over && !(voice.canInterrupt && (pending != null || turn != null || afterDoneMs > 0))) { delay(150); continue }
                if (over) idleUntil = maxOf(idleUntil, System.currentTimeMillis() + afterDoneMs) // 읽는 시간이 '더 듣는 시간'을 깎지 않게
                val busy = over || pending != null || turn != null
                val left = if (busy) 7000 else idleUntil - System.currentTimeMillis()
                if (left < 500) break
                val h = listenOnce(left.coerceAtMost(7000))
                if (!live) break
                val t = h?.text?.trim().orEmpty()
                Log.i("FST_LIVE", "듣기: ${if (t.isEmpty()) "못 들음(${h?.error})" else "'$t'"}${if (pending != null) " · 질문 중" else if (turn != null) " · 작업 중" else ""}")
                if (t.isEmpty()) continue
                if (!first && QuickCommand.parse(t) == null) {
                    // 작업 중엔 가리는 동안에도 계속 듣는다. 쉬는 중엔 가린 뒤에 이어 간다(주변 대화가 듣는 시간을 늘리지 않게)
                    if (turn != null && pending == null) { scope.launch { sift(t, h!!)?.let { take(it, h) } }; continue }
                    val mine = sift(t, h!!)
                    if (mine == null) { if (turn == null) svc?.overlay?.banner(Phrase.LISTEN); continue }
                    take(mine, h)
                } else { first = false; take(t, h!!) }
                if (pending == null && turn == null) idleUntil = System.currentTimeMillis() + afterDoneMs
            }
            if (live) endVoice()
        }
    }

    /**
     * 통합 창의 입력칸: 누르면 듣기를 멈추고(입력 중엔 음성 인식 안 함), 보낸 말은 말한 것과 똑같이 처리한다.
     * 그 말로 시작한(또는 고쳐 말한) 작업이 끝날 때까지 음성 입력을 받지 않고, 끝나면 정한 시간만큼 더 듣는다.
     */
    private fun wireTyping(o: com.johun.ddalkkak.service.Overlay) {
        o.onTypingStart = { typing = true; voice.cancelListening(); if (turn == null) o.banner(Phrase.TYPING) }
        o.onTypingEnd = { typing = false; idleUntil = System.currentTimeMillis() + afterDoneMs; if (turn == null && live) o.banner(Phrase.LISTEN) }
        o.onSend = { text ->
            // 보내자마자 반응: 상태를 먼저 바꾸고, 무거운 일(화면 읽기 등)은 입력칸이 비워진 화면이 그려진 뒤에 — 누른 자리에서 바로 하면 그 동안 화면이 멈춰 렉처럼 보였다(사용자 12-22)
            if (turn == null) { o.goal(text); o.banner(Phrase.PLAN) }
            scope.launch {
                try { delay(50); lastAlts = emptyList(); lastScores = emptyList(); handle(text, 0); turnJob?.join() }
                finally { typing = false; idleUntil = System.currentTimeMillis() + afterDoneMs }
            }
        }
    }

    /** 알림의 '말하기': 듣고 있으면 그대로, 아니면 듣기 시작(작업 중이어도 멈추지 않고 고쳐 말하기를 받는다). */
    fun talk() {
        if (live) svc?.overlay?.banner(Phrase.LISTEN)
        else startLive(stopTask = false)
    }

    private suspend fun take(t: String, h: Voice.Heard) { lastAlts = h.alts; lastScores = h.scores; handle(t, h.sttMs) }

    /** 들린 말이 딸깍에게 한 말인지 모델에게 묻는다(0.5초쯤). 처리할 말을 돌려주고(그만하라는 말이면 "그만"), 흘려들을 말이면 null. 답을 못 받으면 예전처럼 지시로 본다 */
    private suspend fun sift(t: String, h: Voice.Heard): String? {
        val pr = prompt.value
        if (pr != null && Pick.number(t, pr.numbered) != null) return t
        val doing = turn?.goal
        val asked = pr?.let { p -> p.title + p.buttons.takeIf { !p.input }?.joinToString(" / ", " (", ")").orEmpty() }
        val t0 = System.currentTimeMillis()
        val kind = ear(t, h.alts, doing ?: lastGoal, doing != null, asked, turn?.let { appName(it.lastPkg) } ?: "?")
        Log.i("FST_LIVE", "가리기 '$t' → ${kind?.word ?: "모름 → 지시로"} · ${System.currentTimeMillis() - t0}ms")
        return when (kind) { Ear.Kind.Not -> null; Ear.Kind.Stop -> "그만"; else -> t }
    }

    /** 채점에서도 같은 길로 부른다 */
    suspend fun ear(t: String, alts: List<String>, doing: String?, busy: Boolean, asked: String?, where: String): Ear.Kind? =
        runCatching { engine.call(EngineRequest(if (Ear.STOP_WORDS.containsMatchIn(t)) Ear.STOP else Ear.SYSTEM, Ear.user(t, alts, doing, busy, asked, where), maxOutputTokens = 8, timeoutMs = 4000)) }.getOrNull()?.let(Ear::parse)

    /** 한 번 듣기(말이 끝날 때까지). 말이 시작되면 화면을 미리 읽어 둔다. */
    private suspend fun listenOnce(silenceMs: Long): Voice.Heard? = listenLock.withLock {
        var first = true
        try {
            // '듣는 중' 표시(테두리 빛)는 인식기가 준비된 뒤에 켠다 — 먼저 켜면 그걸 보고 말한 첫 낱말이 잘렸다("릴스 켜 줘" → "켜 줘", 12-22)
            voice.listen(silenceMs, onReady = { svc?.overlay?.listening(true); listening.value = true }, onRms = { svc?.overlay?.wave(it) }) { part ->
                svc?.overlay?.subtitle(part)
                if (first) { first = false; scope.launch { svc?.let { prefetched = it.readScreen(withShot = false) to System.currentTimeMillis() } } }
            }.also { svc?.overlay?.subtitle(it.text) }
        } finally { svc?.overlay?.listening(false); svc?.overlay?.waveClear(); listening.value = false }
    }

    /** 설치된 앱 이름(한 번만 읽음) */
    private val appLabels by lazy { AppResolver.described(app).map { it.second } }
    /** 앱에 덧붙이는 정보: 점검 모델이 '삼성 브라우저'를 '삼성 인터넷'이 아니라고 보지 않게(12-24) */
    private val notes by lazy { AppResolver.installed(app).associate { it.pkg to it.label }.let { names -> AppResolver.described(app).associate { (p, d) -> p to d.removePrefix(names[p].orEmpty()) } } }

    private suspend fun freshScreen(s: FstAccessibilityService): ScreenState =
        prefetched?.takeIf { System.currentTimeMillis() - it.second < 1500 }?.first?.also { prefetched = null } ?: s.readScreen(withShot = false)

    /** 들은 말(또는 시험용 adb 글) 하나 처리. */
    fun hear(text: String, alts: List<String> = emptyList(), scores: List<Float> = emptyList()) { lastAlts = alts; lastScores = scores; scope.launch { handle(text.trim(), 0) } }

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
            ?: if (com.johun.ddalkkak.ui.LogText.failed(e.result)) "막힘" else "완료"
        return Result(status, e.result, e.steps.count { !it.startsWith("계획") }) // 단계 = 실제 동작 수(계획 줄 제외)
    }

    /**
     * 말 하나 처리. 바로 누르지 않는다: 멈춤·질문 답 같은 제어 말이 아니면 언제나 계획(행동 설계) → 실행(runGoal).
     * 사용자 12-21: "명령 즉시 실행보다 무조건 행동을 설계하고 실행, 딜레이는 감수".
     */
    private suspend fun handle(t: String, sttMs: Long) {
        if (t.isEmpty()) return
        val start = System.currentTimeMillis() - sttMs
        pending?.let { p -> answer(p, t); return }
        val cmd = QuickCommand.parse(t)
        turn?.let { running ->
            if (cmd == QuickCommand.Cmd.Stop) stopNow() else if (cmd == null) { running.mailbox += t; svc?.overlay?.hold(Phrase.more(t)) }
            return
        }
        when (cmd) {
            QuickCommand.Cmd.Stop, QuickCommand.Cmd.NothingMore -> { if (live) endVoice(); svc?.overlay?.hideOperating(); return }
            QuickCommand.Cmd.Yes, QuickCommand.Cmd.No, QuickCommand.Cmd.Continue -> return
            null -> {}
        }
        val s = svc ?: return say("접근성 서비스가 꺼져 있어요")
        s.overlay.closeAnswer()
        s.overlay.goal(t); s.overlay.banner(Phrase.PLAN)
        if (!unlockIfNeeded(s)) return
        val screen = freshScreen(s)
        turnJob = scope.launch {
            val r = runGoal(t, start, screen)
            if (r.info) tell(t, r.text) else say(Phrase.end(r), done = r.status == "완료")
        }
    }

    suspend fun runGoal(goal: String, start: Long = System.currentTimeMillis(), firstScreen: ScreenState? = null): Result {
        if (turn != null) return Result("막힘", "이미 다른 일을 하고 있어요")
        val s0 = svc ?: return Result("막힘", "접근성 서비스가 꺼져 있어요")
        if (app.prefs.server() == null) return Result("막힘", "설정에서 AI 서버를 먼저 넣어 주세요")
        val t = Turn(goal, start)
        turn = t
        s0.overlay.onStopTap = { stopNow() }
        wireTyping(s0.overlay)
        s0.overlay.onUserTouch = { info -> t.lastTouch = info; t.userTouched = true }
        @Suppress("DEPRECATION")
        val wake = app.getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP, "fst:task")
            .apply { setReferenceCounted(false); acquire(30 * 60_000L) }
        if (!live) AgentService.start(app, mic = false)
        s0.overlay.showOperating()
        if (uiForeground) stepAside.tryEmit(Unit)
        val steps = mutableListOf<String>()
        val r = try {
            var r = loop(t, firstScreen, steps)
            // 알고 싶은 것이 있는 부탁이면 화면을 연 것으로 끝내지 않고, 읽고 정리해 답한다(사용자 12-26)
            var moves = 0
            while (t.want.isNotEmpty() && !r.info && (r.status == "완료" || r.status == "확인 필요" && r.text != "취소했어요")) {
                val more = gather(t, steps, last = moves >= 2) { r = it } ?: break
                moves++; t.needPlan = true; t.notYet = null
                if (more.isNotEmpty()) t.replanWhy = "지금까지 읽은 것으로는 답하기에 모자라다. 더 필요한 것: $more. 지금 화면에서 이어서 그것을 연다(시작 지금)"
                r = loop(t, null, steps)
            }
            r
        }
        catch (e: CancellationException) { Result("부분 완료", "멈췄어요") }
        catch (e: Exception) { Result("막힘", "오류: ${e.message}") }
        finally {
            runCatching { wake.release() }
            if (!live) AgentService.stop(app)
            turn = null
            task.value = null
            svc?.overlay?.let { if (live) it.showVoiceBanner(Phrase.LISTEN) else it.hideOperating(); it.dismissPrompt() }
            idleUntil = System.currentTimeMillis() + afterDoneMs // 작업이 끝나면 5초만 더 듣는다
        }
        val res = r.copy(steps = t.step, modelCalls = t.modelCalls)
        lastGoal = goal + if (r.info) " ${Ear.ANSWERED} ${r.text.lines().joinToString(" ").take(150)})" else ""
        synchronized(recent) {
            // 대화 한 쌍: 사용자가 한 말 / 딸깍이 실제로 한 동작과 결과(동작까지 있어야 "한 번 더" 같은 짧은 말을 모델이 이어받는다, 12-22)
            val did = steps.filterNot { s -> listOf("계획", "새 말", "고름", "작은 창 옆").any { s.startsWith(it) } }.take(6).joinToString(", ").ifBlank { "(조작 없음)" }
            recent.addLast("사용자: \"$goal\" / 딸깍: $did → ${res.status}${res.text.takeIf { it.isNotBlank() }?.let { ": ${it.take(if (res.info) 700 else 60)}" }.orEmpty()}")
            while (recent.size > 3) recent.removeFirst()
        }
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
                if (ask(Phrase.LONG_ASK, "", listOf("계속하기", "멈추기")).index != 0)
                    return Result("부분 완료", "${limit}단계까지 했지만 끝내지 못했어요")
                limit += MAX_STEPS
            }
            if (!awaitResumable(t)) return Result("부분 완료", "멈췄어요")
            val s = svc ?: return Result("막힘", "접근성 서비스 연결이 끊겼어요")
            // 작업 중 새로 말함 → 이어서 하기 전에 그 말로 다시 설계(고치는 말이면 지금 일에 반영, 새 일이면 그 일로). 바로 다음 동작부터 반영된다(사용자 12-22)
            val news = generateSequence { t.mailbox.poll() }.toList()
            if (news.isNotEmpty()) {
                val said = news.joinToString(" / ")
                t.amendments += news
                t.history += "(사용자가 작업 중에 새로 말함: $said)"; steps += "새 말: $said"
                t.replanWhy = "작업 중에 사용자가 새로 말했다: \"$said\". 이전 계획을 고치거나 덧붙이는 말이면 지금까지 한 것에 이어서(대개 시작 지금) 반영하고, 다른 일이면 그 일로 설계한다. 목표는 새 말을 반영해 다시 쓴다"
                t.goal = said; t.needPlan = true; t.userSaid = true
            }
            while (true) t.events.poll()?.let { t.history += "(${it})" } ?: break
            var screen = cached ?: s.readScreen(withShot = false)
            cached = null
            // 이미지는 서버가 볼 수 있을 때, 화면 글자가 빈약하거나 막혔을 때만(글만이면 서버 0.5초, 이미지면 3.5~5초 — 실기기 12-19)
            screen = see(s, screen)
            if (engine.vision && screen.shot == null && (!Elements.isRich(screen.elements) || stuckSig != null)) screen = screen.withShot(s.screenshot().first)
            // 시킨 일과 상관없는 작은 창(PiP 영상)이 떠 있으면 작업 전에 한 번 화면 옆으로 치운다(닫지 않음, 사용자 12-23)
            screen.pip?.takeIf { !t.pipDone && it.w > screen.w / 6 && !PIP_TALK.containsMatchIn(t.goal) }?.let { b ->
                t.pipDone = true
                s.overlay.goal(t.goal); s.overlay.banner("작은 영상을 옆으로 치우는 중")
                if (s.stashPip(b, screen.w)) { delay(700); steps += "작은 창 옆으로 치움"; screen = s.readScreen(withShot = false) }
            }
            t.lastPkg = screen.pkg; t.lastTitle = screen.title
            val appName = appName(screen.pkg)
            progress(t, Phrase.NEXT)

            // 행동 설계(계획) → 계획의 시작 위치로 이동. 처음과, 중간에 어긋나 다시 세울 때. 화면 요소 목록 없이 말만 보고 설계한다
            if (t.needPlan) {
                t.needPlan = false
                progress(t, if (t.userSaid || t.replans == 0) Phrase.PLAN else Phrase.AGAIN)
                // 방금 답을 해 준 뒤 이어서 묻는 말은 점수로 되묻지 않는다: 날씨 답 뒤의 "우산/오산 필요할까"는 맥락으로 안다(12-26)
                t.plan = Judge.ambiguous(lastAlts, lastScores)?.takeIf { t.replans == 0 && lastGoal?.contains(Ear.ANSWERED) != true }
                    ?.let { Plan(t.goal, Plan.Start.Here, emptyList(), "", choices = it) } ?: makePlan(t, screen, appName).fromAddress { n -> s.resolveApp(n)?.first in s.browsers() }
                    // 앱을 말하지 않은 "온 알림 요약해 줘"는 알림창이다: 카톡이 열려 있으면 카톡 알림으로 알아듣던 것(12-26)
                    .let { p -> if (p.want.isNotEmpty() && p.start != Plan.Start.Shade && t.goal.contains("알림") && !AppResolver.mentioned(app, t.goal)) p.copy(goal = "알림창의 알림: ${t.goal}", want = t.goal, start = Plan.Start.Shade, steps = listOf("알림 읽기"), end = "알림 목록이 보임") else p }
                // 새 말로 다시 세운 계획의 목표(이전 일 + 새 말)가 이제 이 작업의 목표
                if (t.userSaid) {
                    t.userSaid = false
                    if (t.plan.choices.isEmpty() && t.plan.answer == null) t.goal = t.plan.goal
                    // 이어서 하는 일이면 이미 열린 앱을 새로 열지 않는다(하던 화면을 잃지 않게)
                    (t.plan.start as? Plan.Start.App)?.let { st -> if (s.resolveApp(st.name)?.first == screen.pkg) t.plan = t.plan.copy(start = Plan.Start.Here) }
                }
                // 이름을 잘못 들었을 수 있음: 바로 앞 대화의 이름·인식 후보·들린 말과 소리만 살짝 다르면 찾기 전에 묻는다
                if (lastAlts.isNotEmpty() && !t.nameChecked && t.plan.name.isNotEmpty() && t.plan.choices.isEmpty()) {
                    val name = t.plan.name
                    val heard = if (Names.seen(name, listOf(t.goal))) name else Names.near(name, listOf(t.goal)).firstOrNull()
                    val other = if (heard != null && heard != name) name else Names.near(name, recentNames + lastAlts).firstOrNull { !Names.seen(it, listOf(t.goal)) }
                    if (heard != null && other != null) {
                        t.nameChecked = true
                        val two = listOf(heard, other)
                        val a = ask(Phrase.heardAsk(two), "", two + "멈추기", numbered = 2)
                        if (a.index !in 0..1) return Result("부분 완료", "멈췄어요")
                        steps += "이름 확인: ${two[a.index]}"
                        if (two[a.index] != name) { t.goal = t.goal.replace(heard, two[a.index]).let { if (two[a.index] in it) it else "$it (이름은 ${two[a.index]})" }; lastAlts = emptyList(); t.needPlan = true; continue }
                    }
                }
                t.plan.name.takeIf { it.isNotEmpty() }?.let { n -> recentNames.remove(n); recentNames.addLast(n); while (recentNames.size > 3) recentNames.removeFirst() }
                if (t.mailbox.isNotEmpty()) continue // 계획 세우는 사이 또 말함 → 그 말까지 넣어 다시
                steps += "계획: ${t.plan.summary()}"
                Log.i("FST_LIVE", "계획 '${t.goal}'${if (t.plan.name.isEmpty()) "" else " [이름 ${t.plan.name}]"}: ${t.plan.text().replace('\n', '⏎')} · 시작 ${t.plan.start}")
                t.plan.answer?.let { return Result("완료", it, info = it.length > 40) }
                if (t.userSaid || t.plan.want.isNotEmpty()) t.want = t.plan.want
                // 들린 말이 애매하면 실행하지 않고 되묻는다 → 고른 말로 다시 설계
                if (t.plan.choices.isNotEmpty()) {
                    val a = ask(Phrase.heardAsk(t.plan.choices), "", t.plan.choices + "멈추기", numbered = t.plan.choices.size)
                    if (a.index !in t.plan.choices.indices) return Result("부분 완료", "멈췄어요")
                    t.goal = t.plan.choices[a.index]; lastAlts = emptyList(); lastScores = emptyList(); t.needPlan = true
                    t.history += "(사용자가 고름: ${t.goal})"; steps += "고름: ${t.goal}"
                    continue
                }
                val a = when (val st = t.plan.start) {
                    Plan.Start.Here -> null
                    Plan.Start.Home -> Action("home")
                    Plan.Start.Shade -> Action("notifications")
                    is Plan.Start.App -> Action("open_app", app = st.name, amount = "fresh")
                    is Plan.Start.Url -> Action("open_url", text = st.url, app = st.app)
                    is Plan.Start.Setting -> Action("open_setting", app = st.key)
                }
                if (a != null) {
                    val err = act(s, a, screen, null, t)
                    t.history += "${t.step}. ${a.describe()} → ${err ?: "열림"}"; steps += a.describe() + (err?.let { " → $it" } ?: "")
                    // 시작 위치로 못 감(앱이 없음 등) → 그 이유를 들고 다시 설계
                    if (err != null && err != CANCELLED) { replan(t, "시작 '${a.describe()}' 실패: $err", steps)?.let { return it }; continue }
                    s.settle(maxMs = 3000)
                    // 새 화면이 다 뜰 때까지(앱·제목이 바뀌고 요소가 보일 때까지, 최대 3초) — 덜 뜬 화면('?')으로 끝 확인하던 것
                    var now = s.readScreen(withShot = false)
// 여는 앱을 알면 그 앱이 뜰 때까지(처음 켤 때 3초 넘게 걸려 "안 열렸다"고 다시 열던 것, 12-23). 다른 앱으로 넘어갔으면 3초에서 그만
                    val want = (t.plan.start as? Plan.Start.App)?.let { s.resolveApp(it.name)?.first }
                    for (i in 0 until 40) {
                        val moved = now.pkg != null && !(now.pkg == screen.pkg && now.title == screen.title)
                        if (now.elements.isNotEmpty() && (if (want != null) now.pkg == want || (i >= 15 && moved && now.pkg?.contains("launcher") != true) else moved || i >= (if (t.plan.start is Plan.Start.Url) 5 else 15))) break
                        delay(200); now = s.readScreen(withShot = false)
                    }
                    now = see(s, stableScreen(s, now, if (t.plan.start is Plan.Start.Url) 8000 else 3000))
                    // 시작 위치로 간 것만으로 끝났을 수 있다("와이파이 설정 열어 줘", "유튜브 켜 줘") → 바로 끝 확인
                    cached = now
                    // 시작 위치로 간 직후엔 '끝났나'만 본다. 아직 아무 동작도 안 했으니 '어긋남'은 '아직'으로(다시 설계 기회를 헛쓰지 않게, 12-21)
                    if (err == null && check(t, now) == Lines.Verdict.Done && t.mailbox.isEmpty())
                        return Result("완료", t.plan.done)
                    continue
                }
            }

            // 모델 한 번: 줄이 끝나는 대로 실행
            val shot = screen.shot
            val req = EngineRequest(Lines.SYSTEM,
                Lines.user(t.goal, t.plan.text(), t.history, t.amendments, where(screen),
                    AppTips.of(app, screen.pkg), (if (s.imeOnly()) "키보드가 열려 있고 커서가 페이지 안 입력칸에 있다. 또 누르지 말고 바로 type - 글 enter. " else "") + Judge.goalHint(t.goal, appName, screen.elements), screen.describe()),
                picture(screen))
            val done = mutableListOf<Action>()
            var result: String? = null
            var said = ""
            var question: String? = null
            var err: String? = null
            var lastEl: UiElement? = null
            var wantReplan: String? = null
            var noName: String? = null
            var cut = false // 이어서 하던 중 화면이 바뀌어 나머지를 멈춤
            val t0 = System.currentTimeMillis()
            var turn = 0 // 앞 동작이 화면을 바꿀 것 같은지(Judge.turns)
            // 동작 하나(모델이 쓴 줄 또는 keys 의 한 글자)
            suspend fun runAct(a: Action) {
                if (a.type == "point") { screen.element(a.mark)?.let { point(s, it, a.text ?: "여기예요") }; return }
                // 화면이 바뀔 것 같은 동작을 했으면 나머지는 하지 않고 새 화면을 보고 다시 묻는다(늦게 바뀌는 화면에서 옛 버튼 자리를 누르지 않게)
                if (done.isNotEmpty() && turn == 2 && a.type != "wait") { cut = true; return }
                // 알아보기만 하는 일에서는 무언가를 켜고 끄는 것을 누르지 않는다(스마트홈 기기 등, 12-26)
                if (t.want.isNotEmpty() && a.type in setOf("tap", "long_press", "double_tap") && screen.element(a.mark)?.let { Judge.changes(it) } == true) {
                    err = "알아보기만 하는 일이라 켜고 끄는 것은 누르지 않아요. 화면에 적힌 상태를 읽거나 다른 곳에서 찾으세요"; return
                }
                // 동작 사이 간격: 화면이 자리 잡을 때까지(0.2~1.2초)
                if (done.isNotEmpty()) s.settle(maxMs = 1200)
                // 번호는 처음 읽은 화면 기준(바뀌었으면 실행기가 거부), 번호 없는 동작은 지금 화면으로
                var known = if (done.isEmpty()) screen else s.readScreen(withShot = false)
                if (done.isNotEmpty() && turn == 1 && a.type != "wait") {
                    known = stableScreen(s, known, 1500) // 바뀔지 모르는 버튼 뒤엔 화면이 멎은 뒤에 견준다
                    if (!Judge.sameFlow(screen.pkg, screen.title, screen.elements, known.pkg, known.title, known.elements)) { cut = true; return }
                }
                var el = screen.element(a.mark)
                // 둘째 동작부터: 같은 화면이고 누를 것이 그대로 있을 때만 이어서, 아니면 나머지를 버리고 새 화면으로 다시 묻는다
                if (done.isNotEmpty() && a.mark != null) {
                    if (!Judge.sameFlow(screen.pkg, screen.title, screen.elements, known.pkg, known.title, known.elements)) { cut = true; return }
                    el = el?.let { Judge.again(it, known.elements) } ?: run { cut = true; return }
                }
                // 켜고 끄는 스위치를 말에 이름이 없는데 누르려 하면 묻는다(안전장치)
                if (a.type == "tap" && el != null && Judge.unsureSwitch(t.goal, el)) {
                    el = pickNumbered(s, known, listOf(el)) ?: run { err = CANCELLED; null }
                    if (el == null) return
                }
                err = act(s, if (el != null) a.copy(mark = el.mark) else a, known, el, t)
                if (err == null) { done += a; lastEl = el; turn = maxOf(if (a.type == "wait") turn else 0, Judge.turns(a, el)) }
                steps += a.describe() + (el?.label?.takeIf { it.isNotBlank() }?.let { " '${it.take(20)}'" } ?: "") + (err?.let { " → $it" } ?: "")
            }
            // 줄은 이 작업의 자식에서 실행: 멈춤(작업 취소)·실패면 남은 줄은 실행하지 않는다(예전엔 전역 scope 라 '멈춤' 뒤에도 실행될 수 있었음)
            val raw = try {
                streamLines({ onDelta ->
                    t.modelCalls++
                    // {글자} → 그 버튼 번호
                    val fake = fakeLines?.also { fakeLines = null }?.split(';')?.joinToString(System.lineSeparator()) { l ->
                        val k = l.substringAfter('{', "").substringBefore('}')
                        if (k.isEmpty()) l else l.replace("{$k}", (screen.elements.firstOrNull { it.label == k }?.mark ?: 0).toString())
                    }
                    if (fake != null) onDelta(fake)
                    fake ?: engine.call(req, onDelta)
                }) onLine@{ l ->
                    // 새 말이 들어오면 이전 계획의 남은 줄은 실행하지 않는다
                    if (err != null || result != null || question != null || cut || t.mailbox.isNotEmpty()) return@onLine
                    when (val c = Lines.parse(l) ?: return@onLine) {
                        is Lines.Cmd.Done -> result = c.result
                        is Lines.Cmd.Replan -> wantReplan = c.why
                        is Lines.Cmd.Say -> said = (said + " " + c.text).trim()
                        is Lines.Cmd.Ask -> question = c.question
                        // 사람을 찾는 일이 아니면(메뉴 '웹툰'을 이름처럼 되묻던 것) 이름을 묻지 않는다
                        is Lines.Cmd.NoName -> if (t.plan.name.isEmpty() || web(screen)) err = "사람 이름을 찾는 일이 아니에요. scroll 이나 다른 메뉴로 찾거나, 없으면 replan" else noName = t.plan.name
                        is Lines.Cmd.Find -> {
                            // 모델이 확실하지 않은 대상: 후보에 번호를 붙여 보여 주고 사용자가 고른 것을 누른다
                            Log.i("FST_LIVE", "고르기 카드: " + c.marks.joinToString { "[$it] ${screen.element(it)?.label?.take(20)}" })
                            // 사람이 고를 수 없는 후보(목록 전체·이름 없는 것)뿐이면 묻지 않는다: 안 보이는 것을 찾을 땐 스크롤(12-23)
                            val cands = Judge.pickable(c.marks.mapNotNull { screen.element(it) })
                            // 알아보는 일이면 묻지 않고 그럴듯한 것부터 눌러 본다(캘린더에서 "12월 / 26 중 어느 걸"을 묻고 기다리던 것, 12-26). 스위치는 빼고, 확인받을 버튼은 아래 규칙이 묻는다
                            val look = t.want.isNotEmpty() && t.plan.name.isEmpty()
                            val el = cands?.let { l -> if (look) l.firstOrNull { !Judge.changes(it) } else pickNumbered(s, screen, l) }
                            if (cands == null) err = "고를 만한 후보가 아니에요. 찾는 것이 목록에 없으면 scroll 이나 검색으로 찾으세요" else if (el == null) err = if (look) "고를 만한 후보가 아니에요. 다른 방법으로 찾으세요" else CANCELLED else {
                                val a = Action("tap", mark = el.mark, confirm = if (look) null else "none")
                                err = act(s, a, screen, el, t)
                                if (err == null) { done += a; lastEl = el }
                                steps += a.describe() + " '${el.label.take(20)}' (고름)"
                            }
                        }
                        is Lines.Cmd.Act -> runAct(Judge.flick(t.goal, c.action))
                        // 목록에 없는 것(빈 검색창·아이콘)을 그림에서 보고 누르기: 이름과 그 자리 글자로 확인 규칙을 그대로 거친다
                        is Lines.Cmd.Spot -> if (screen.shot == null) err = "그림이 없는 화면이라 위치로는 누를 수 없어요. 목록의 번호를 쓰세요" else if (done.isNotEmpty()) cut = true else {
                            val x = (c.x * screen.w).toInt(); val y = (c.y * screen.h).toInt()
                            val on = screen.elements.firstOrNull { !it.scrollable && it.box.contains(x, y) }
                            val el = on ?: UiElement(-1, com.johun.ddalkkak.screen.Box(x - 24, y - 24, x + 24, y + 24), c.name, "", "Spot", clickable = true, editable = false, scrollable = false)
                            val a = Action("tap", mark = el.mark, confirm = c.confirm)
                            err = act(s, a, screen, el, t)
                            if (err == null) { done += a; lastEl = el; turn = 2 }
                            steps += "누르기 '${el.label.take(20)}' (그림에서 봄)" + (err?.let { " → $it" } ?: "")
                        }
                        is Lines.Cmd.Keys -> for (k in Judge.splitKeys(c.labels, screen.elements)) {
                            if (err != null || cut || t.mailbox.isNotEmpty()) break
                            val el = Judge.byLabel(k, screen.elements)
                            if (el == null) { err = "'$k' 버튼이 화면 목록에 없거나 둘 이상이에요(그 앞까지는 눌렀음)"; break }
                            runAct(Action("tap", mark = el.mark))
                        }
                    }
                }
            } catch (e: EngineException) { return Result("막힘", e.message ?: "AI 오류") }
            if (cut) Log.i("FST_LIVE", "이어서 하다 화면이 바뀜 → 다시 묻기 (한 것 ${done.size}개)")
            Log.i("FST_LIVE", "모델 답: " + raw.replace('\n', '⏎').take(200))
            Log.i("FST_LIVE", "'${t.goal}' ${t.step}단계 · 말끝→모델 끝 ${System.currentTimeMillis() - t.startedAt}ms · ${engine.label} · 동작 ${done.size}개 · ${err ?: "성공"}")
            if (err == CANCELLED) return Result("확인 필요", "취소했어요")
            if (t.mailbox.isNotEmpty()) {
                if (done.isNotEmpty()) t.history += "${t.step}. ${done.joinToString(", ") { it.describe() }} (새 말을 듣고 멈춤)"
                continue
            }
            // 아무것도 안 하고 '다시 설계'만 답한 것도 그대로 따른다(못 알아들은 것으로 쳐 세 번이면 포기하던 것, 12-23)
            if (done.isEmpty() && err == null && wantReplan != null && question == null && result == null && said.isBlank()) {
                detector.parsed(); replan(t, "실행 중 발견: $wantReplan", steps)?.let { return it }; continue
            }
            if (done.isEmpty() && err == null && noName != null) {
                askName(t, noName!!, screen, steps)?.let { return it }
                continue
            }
            if (done.isEmpty() && err == null) {
                question?.let { q ->
                    val a = ask(q, "", listOf("답하기", "멈추기"), input = true)
                    if (a.index != 0) return Result("부분 완료", "멈췄어요")
                    t.history += "${t.step}. 질문 \"$q\" → 답: ${a.text.orEmpty()}"
                    continue
                }
                if (result != null || said.isNotBlank()) {
                    // 점검은 '아직'인데 끝났다고 함(웹툰을 못 열고도 "열었어요"라고 끝낸 일, 12-24) → 화면을 새로 보고 확인, 그래도 아니면 했다고 하지 않는다
                    if (said.isBlank() && t.notYet != null) {
                        val now = see(s, stableScreen(s, see(s, s.readScreen(withShot = false))))
                        if (check(t, now) != Lines.Verdict.Done) {
                            if (t.doubted++ >= 1) return Result("확인 필요", "끝까지 됐는지 확실하지 않아요. 화면을 봐 주세요")
                            t.history += "${t.step}. (done 이라고 했지만 점검은 아직: ${t.notYet.orEmpty()} — 덜 된 것을 이어서 하고, 할 길이 없으면 replan)"
                            cached = now; continue
                        }
                    }
                    return Result("완료", said.ifBlank { if (t.replans == 0 && t.plan.done != Phrase.DONE) t.plan.done else result.orEmpty().ifBlank { t.plan.done } })
                }
                if (detector.parseFailed()) return Result("막힘", "AI 답을 3번 연속 알아듣지 못했어요")
                t.history += "${t.step}. (답을 줄 명령으로 알아듣지 못함 — 한 줄에 명령 하나로)"
                continue
            }
            detector.parsed()
            // 끝났다고 했으면 바로 끝(화면을 다시 읽지 않아 빠름)
            // 여러 동작을 이어서 했으면 믿지 않고 끝을 한 번 확인한다
            if (result != null && err == null && done.size < 2 && (t.notYet == null || done.last().type !in SHOWS)) return Result("완료", said.ifBlank { if (t.replans == 0 && t.plan.done != Phrase.DONE) t.plan.done else result.orEmpty().ifBlank { t.plan.done } })

            s.settle(maxMs = if (done.lastOrNull()?.type == "open_app") 3000 else 2000)
            val after0 = see(s, s.readScreen(withShot = false))
            val changed = !after0.sameAs(screen)
            // 바뀌는 중이면 다 바뀔 때까지 보고 나서 끝 확인('빠름'에서 검색 결과가 뜨기 전에 확인해 검색을 되풀이하던 것, 12-22)
            val url = done.lastOrNull()?.type == "open_url" // 새 페이지는 뜨는 데 오래 걸린다
            val after = if (changed || url) see(s, stableScreen(s, after0, if (url) 8000 else 3000)) else after0
            cached = after
            val media = done.lastOrNull()?.type == "media" // 재생 신호는 화면이 안 바뀔 수 있어 소리로 확인
            val edge = !changed && done.lastOrNull()?.let { it.type == "scroll" && it.amount == "end" } == true // 이미 끝이라 그대로
            val outcome = err ?: if (media) "지금 재생 소리: ${if (s.playing()) "나는 중" else "멈춤"}" else if (edge) "더 움직이지 않음: 이미 ${if (done.last().direction == "up") "맨 위" else "맨 아래"}" else if (changed) Judge.changeText(where(screen),
                where(after), screen.allLabels, after.allLabels) else "화면 그대로"
            t.history += "${t.step}. ${done.joinToString(", ") { it.describe() + (if (it.mark != null) " '${screen.element(it.mark)?.label?.take(15).orEmpty()}'" else "") }} → $outcome${if (done.lastOrNull()?.type == "tap" && lastEl?.editable == true) " (입력칸에 커서가 있음 — 또 누르지 말고 type 으로 글을 넣는다)" else ""}${if (cut) " (화면이 바뀌어 나머지는 멈춤)" else ""}${missing(t, done, after)}"
            val last = done.lastOrNull() ?: Action("wait")
            // 끝 판정은 모델에게 따로 묻는다(글자 규칙 대신, 정확도 우선 — 사용자 12-21)
            if (wantReplan != null) { replan(t, "실행 중 발견: $wantReplan", steps)?.let { return it }; continue }
            if (err == null && (changed || media || edge)) when (val v = check(t, after)) {
                Lines.Verdict.Done -> if (t.mailbox.isEmpty()) {
                    // 찾는 이름이 결과에 없는데 끝났다고 하면(검색은 했으니까) 끝내지 말고 이름이 맞는지 묻는다(사용자 12-23)
                    var now = after
                    for (i in 0 until 6) { if (missing(t, done, now).isEmpty() || t.nameAsked > 0) break; delay(500); now = s.readScreen(withShot = false) } // 결과가 늦게 뜰 수 있다
                    if (missing(t, done, now).isEmpty() || t.nameAsked > 0) return Result("완료", t.plan.done)
                    cached = null
                    askName(t, t.plan.name, now, steps)?.let { return it }
                }
                is Lines.Verdict.Off -> { replan(t, v.why, steps)?.let { return it }; recovered = false; stuckSig = null; detector.reset(); continue }
                Lines.Verdict.NotYet -> {}
            }
            // 화면은 그대로지만 모델이 다 했다고 한 이어서-동작(마지막이 기다리기 등)
            if (result != null && err == null && !changed && !cut && (t.notYet == null || last.type !in SHOWS)) return Result("완료", if (t.replans == 0 && t.plan.done != Phrase.DONE) t.plan.done else result.orEmpty().ifBlank { t.plan.done })
            val sig = Judge.sig(last, lastEl)
            // 막힘(같은 동작 되풀이·두 화면 오가기) → 끝내지 않고 이유를 들고 다시 설계(최대 MAX_REPLANS 번)
            if (stuckSig != null && sig == stuckSig) {
                replan(t, "같은 곳에서 막힘(${last.describe()})", steps)?.let { return it }
                recovered = false; stuckSig = null; detector.reset(); continue
            }
            detector.record(screen.sig, sig, changed)?.let { why ->
                if (recovered) { replan(t, why, steps)?.let { return it }; recovered = false; stuckSig = null; detector.reset(); return@let }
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
        val el = el0 ?: if (a.type == "type" && !s.imeOnly()) screen.elements.firstOrNull { it.editable && !it.covered } else null
        val appPkg = if (a.type == "open_app") (s.resolveApp(a.app.orEmpty())?.first ?: return "'${a.app}' 앱이 설치돼 있지 않거나 꺼져 있어요") else null
        val texts = if (a.type in setOf("tap", "long_press", "double_tap", "type")) screen.elements.map { it.label } + com.johun.ddalkkak.screen.ScreenReader.allText(s.rootInActiveWindow) else emptyList()
        if (readOnly && el?.checked != null && a.type in setOf("tap", "long_press", "double_tap")) return "시험 중(읽기 전용)이라 스위치는 누르지 않아요"
        if (t != null && el?.checked != null && a.type in setOf("tap", "long_press", "double_tap") && Judge.lookOnly(t.goal)) return "보여 달라는 말이라 스위치·선택지는 바꾸지 않아요. 화면이 보이면 done"
        when (val v = Guardrails.check(a, el, screen.pkg, appPkg, app.prefs.rules(), texts)) {
            is Guardrails.Verdict.Blocked -> return v.reason
            Guardrails.Verdict.Password -> {
                // 비밀번호는 모델에 넘기지 않는다: 통합 창의 가려진 입력칸으로 받아 그 칸에 바로 넣고, 기록·로그에도 남기지 않는다(사용자 12-23 시안)
                val pw = ask(Phrase.PASSWORD_ASK, "", listOf("넣기", "멈추기"), password = true)
                if (pw.index != 0 || pw.text.isNullOrEmpty()) return CANCELLED
                return Executor(s).exec(a, screen, el, password = pw.text)
            }
            is Guardrails.Verdict.Confirm -> {
                if (readOnly) { Log.i("FST_LIVE", "확인받을 동작(시험이라 하지 않음): '${el?.label.orEmpty().take(30)}' — ${v.reason}"); return "시험 중이라 확인이 필요한 버튼은 누르지 않아요" }
                val shot = screen.shot ?: s.screenshot().first
                val send = v.kind == Guardrails.Kind.SEND
                val label = el?.label.orEmpty()
                val room = if (send) Previews.room(screen) else null
                val name = appName(screen.pkg)
                val r = if (send) ask(Phrase.sendAsk(room), draftOf(screen).ifBlank { a.text ?: "‘${label.take(20)}’ 버튼" }, listOf("보내기", "그만두기"), small = listOfNotNull(name, room).joinToString(" · "))
                    else ask(Phrase.riskAsk(label, v.reason.takeIf { it.contains("창의 버튼") }.orEmpty(), v.kind == Guardrails.Kind.PERMISSION), if (label.isBlank()) "" else "‘${label.take(30)}’ 버튼",
                        listOf("누르기", "누르지 않기"), small = name, image = if (label.isBlank()) Previews.crop(screen.withShot(shot), el) else null)
                if (r.index != 0) return CANCELLED
            }
            Guardrails.Verdict.Ok -> {}
        }
        // 시험 중엔 되돌리기 어려운 버튼도 누르지 않는다(12-22 시험에서 TV 계정 연결 버튼을 누른 일)
        if (readOnly && a.type in setOf("tap", "long_press", "double_tap") && el != null && TEST_BLOCK.containsMatchIn(el.label) && !el.label.endsWith("탭")) return "시험 중이라 '${el.label.take(20)}' 버튼은 누르지 않아요"
        if (t != null) progress(t, listOf(Phrase.doing(a, el?.label)))
        // 누르기 전 가리키기(동작 속도 설정). 그 사이 화면을 만지면 취소
        val delayMs = app.prefs.pointDelayMs
        val p = el?.let { Elements.visiblePoint(it.box, screen.pip) }
        if (delayMs > 0 && p != null && a.type in setOf("tap", "long_press", "double_tap")) {
            s.overlay.pointing(p.first, p.second, delayMs.toLong())
            val p0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - p0 < delayMs) { delay(40); if (t?.userTouched == true) break }
            s.overlay.clearPointing()
            if (t?.userTouched == true) return "화면을 만져서 누르지 않았어요"
        }
        val err = Executor(s).exec(a, screen, el)
        if (err == null && t != null) (a.copy(mark = null).describe() + el?.label?.takeIf { it.isNotBlank() && a.mark != null }?.let { " '${it.take(15)}'" }.orEmpty()).let { k -> t.counts[k] = (t.counts[k] ?: 0) + 1 }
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
                val a = ask("이거 맞아요?", name, listOf("맞아요", "다른 거", "멈추기"), focus = true, small = "‘다른 거’나 ‘위·아래·왼쪽·오른쪽’으로 말해도 돼요")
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
            val a = ask(Phrase.pickAsk(list.size), "", list.map { it.label.ifBlank { "이름 없음" }.take(30) } + listOf("다른 거 보기", "멈추기"), numbered = list.size)
            return when {
                a.index in list.indices -> list[a.index]
                a.index == list.size -> { s.overlay.numbered(emptyList()); pickTarget(s, screen, list.first(), list.drop(1)) }
                else -> null
            }
        } finally { s.overlay.numbered(emptyList()) }
    }

    /** 행동 설계: 말과 지금 앱만 보고 짧은 계획을 받는다. 틀을 못 지키면 말 그대로 지금 화면에서(fallback) */
    private suspend fun makePlan(t: Turn, screen: ScreenState, appName: String): Plan {
        val raw = runCatching {
            t.modelCalls++
            val feedback = t.replanWhy?.let { why -> Plan.feedback(t.plan, t.history, why) }.orEmpty()
            val ctx = Plan.context(Judge.altsText(lastAlts, lastScores).filter { it != t.goal }, screen.describe(), synchronized(recent) { recent.toList() })
            Log.i("FST_LIVE", "계획 맥락: " + ctx.replace('\n', '⏎').take(400))
            engine.call(EngineRequest(Plan.SYSTEM, Plan.user(t.goal + Judge.altsText(lastAlts, lastScores).filter { it != t.goal }.takeIf { it.isNotEmpty() }?.let { "   (음성 인식, 다른 후보: ${it.joinToString(" / ")})" }.orEmpty(),
                where(screen), appLabels) + ctx + feedback, maxOutputTokens = 360, timeoutMs = 15_000))
        }.getOrNull().orEmpty()
        val plan = Plan.parse(raw, t.goal) ?: return Plan.fallback(t.goal).also { Log.i("FST_LIVE", "계획 틀 못 지킴: ${raw.take(120)}") }
        if (plan.choices.isEmpty()) return plan
        // 되묻기는 실제로 들린 후보가 둘 이상이고, 고른 후보가 그 안에 있을 때만. 아니면(예시 베낌·지어낸 후보) 되묻지 말고 계획하라고 한 번 더
        val real = Judge.realChoices(plan.choices, (lastAlts + t.goal).distinct())
        if (lastAlts.size >= 2 && real.size >= 2) return plan.copy(choices = real)
        Log.i("FST_LIVE", "되묻기 무시(들린 후보 아님): ${plan.choices}")
        val again = runCatching {
            t.modelCalls++
            engine.call(EngineRequest(Plan.SYSTEM, Plan.user(t.goal, where(screen), appLabels) +
                System.lineSeparator() + "[문제] 되묻지 말고 계획을 세운다(들린 말은 하나뿐이다). 대상이 불분명하면 지금 화면·[이전 대화]로 짐작하고, 정말 모르면 답 한 줄로 무엇을 할지 묻는다.",
                maxOutputTokens = 160, timeoutMs = 12_000))
        }.getOrNull().orEmpty()
        return Plan.parse(again, t.goal)?.takeIf { it.choices.isEmpty() } ?: Plan.fallback(t.goal)
    }

    /**
     * 점검: 지금 화면이 계획의 끝 조건을 이뤘는지(끝남) / 아직인지 / 계획에서 어긋났는지(다른 앱·엉뚱한 곳, 이유와 함께) 모델에게 묻는다.
     * 어긋남이면 다시 설계한다(크롬 대신 Google Home 이 열리고도 그 안에서 이것저것 시도하던 것, 12-21). 알아듣지 못하면 '아직'.
     */
    private suspend fun check(t: Turn, now: ScreenState): Lines.Verdict {
        val where = where(now)
        progress(t, Phrase.CHECK)
        val raw = runCatching {
            t.modelCalls++
            engine.call(EngineRequest(Lines.VERIFY, Lines.verifyUser(t.goal, t.plan.text(), t.history, where, now.describe(), t.counts),
                picture(now), maxOutputTokens = 40, timeoutMs = if (now.shot != null) 20_000 else 9000))
        }.getOrNull().orEmpty()
        Log.i("FST_LIVE", "점검 '${t.goal}' ($where): ${raw.trim().take(60)}")
        return (Lines.verdict(raw) ?: Lines.Verdict.NotYet).also { v -> t.notYet = if (v == Lines.Verdict.NotYet) raw.trim().lines().drop(1).joinToString(" ").trim().take(80) else null }
    }

    /** 찾는 이름이 안 보임: 화면·앞 대화에 소리가 비슷한 이름이 있으면 후보로, 없으면 이름이 맞는지 묻는다. null 이 아니면 그 결과로 끝 */
    private suspend fun askName(t: Turn, name: String, now: ScreenState, steps: MutableList<String>): Result? {
        if (t.nameAsked++ >= 2) return Result("막힘", "‘$name’${Phrase.eul(name)} 찾지 못했어요")
        val near = Names.near(name, now.allLabels + recentNames + lastAlts)
        val a = ask(Phrase.noName(name, near.isNotEmpty()), "", near + listOf("답하기", "멈추기"), input = true, numbered = near.size)
        val said = a.text?.trim()?.takeIf { it.isNotEmpty() } ?: near.getOrNull(a.index) ?: return Result("부분 완료", "멈췄어요")
        steps += "이름 확인: $said"
        if (YES_NAME.containsMatchIn(said) || said == name) t.history += "${t.step}. (사용자가 이름 ‘$name’${Phrase.iga(name)} 맞다고 함 — 다른 탭이나 이름 일부로 한 번 더 찾아보고, 그래도 없으면 say 로 못 찾았다고 알린다)"
        else { lastAlts = emptyList(); t.mailbox += "찾는 이름은 ‘$name’${Phrase.iga(name)} 아니라: $said" }
        return null
    }

    /** 앱이 내용을 주지 않아 그림에서 글자를 읽은 화면(브라우저의 웹페이지) */
    private fun web(x: ScreenState) = x.elements.any { it.cls == "Ocr" }

    /** 이름을 쳐 넣었는데 화면(입력칸 빼고)에 그 이름이 없으면 실행 모델에게 알려 준다 */
    private fun missing(t: Turn, done: List<Action>, now: ScreenState): String {
        if (web(now)) return "" // 웹페이지는 사람 목록이 아니다(위키백과에서 '세종대왕'이 맞는지 되묻던 것, 12-24)
        val name = t.plan.name.takeIf { n -> n.isNotEmpty() && done.any { it.type == "type" && Names.seen(n, listOf(it.text.orEmpty())) } } ?: return ""
        val shown = now.elements.filter { !it.editable }.map { it.label } + now.texts
        if (Names.seen(name, shown)) return ""
        return " (화면에 ‘$name’ 없음" + Names.near(name, shown).takeIf { it.isNotEmpty() }?.let { ", 소리가 비슷한 이름: ${it.joinToString(", ")}" }.orEmpty() + ")"
    }

    /** 다시 설계 표시: 이유를 피드백으로 남기고 다음 단계에서 새 계획. 이미 MAX_REPLANS 번 했으면 막힘으로 끝(null 이 아니면 그 결과로 끝) */
    private fun replan(t: Turn, why: String, steps: MutableList<String>): Result? {
        if (t.replans >= MAX_REPLANS) return Result("막힘", why)
        t.replans++; t.needPlan = true; t.replanWhy = why
        t.history += "(계획 다시 ${t.replans}: $why)"
        steps += "계획 다시: ${why.take(60)}"
        Log.i("FST_LIVE", "계획 다시 ${t.replans} '${t.goal}': $why")
        progress(t, Phrase.AGAIN)
        return null
    }

    /** 대신 하지 않고 안내: 그 요소를 3초 가리키고 설명을 자막으로 */
    private fun point(s: FstAccessibilityService, el: UiElement, note: String) {
        s.overlay.pointing(el.box.cx, el.box.cy, 3000)
        s.overlay.subtitle(note.take(60))
    }

    /** 잠금 화면에서 불렀으면: '잠겨 있어도 작업'이 켜져 있으면 풀고, 아니면 부탁. 풀렸으면 true */
    private suspend fun unlockIfNeeded(s: FstAccessibilityService): Boolean {
        if (!app.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return true
        if (!app.prefs.unlockEnabled) { say("잠금을 풀어 주시면 할게요"); return false }
        Unlocker.unlock(s, app.prefs.unlockCode.ifEmpty { null })?.let { say("잠금을 풀지 못했어요: $it"); return false }
        return true
    }

    // ---------------- 묻기·멈추기 ----------------

    /** 화면 위 카드로 묻고(말로도 답할 수 있음) 기다린다. timeoutMs 안에 답이 없으면 defaultIndex. */
    private suspend fun ask(title: String, body: String, buttons: List<String>, password: Boolean = false, input: Boolean = false,
                            image: Bitmap? = null, timeoutMs: Long = 0, defaultIndex: Int = 0, focus: Boolean = false, numbered: Int = 0, small: String? = null): Answer {
        val d = CompletableDeferred<Answer>()
        pending = d
        prompt.value = PromptUi(title, body, buttons, input, password, focus, numbered)
        svc?.overlay?.prompt(title, small, body, buttons, numbered, password, input, image, keyboard = password || !live || typing) { i, v -> d.complete(Answer(i, v)) }
        // '결과 읽어 주기'를 끄면 질문도 읽지 않는다(사용자 12-25). 번호는 "하나, 둘"로 읽어 사용자가 말한 "1번"과 섞이지 않게 한다
        val reading = if (!live || password || !app.prefs.speakResults) null else scope.launch { voice.speak(title + (if (numbered > 0) buttons.take(numbered).mapIndexed { i, b -> " ${listOf("하나", "둘", "셋", "넷").getOrElse(i) { "" }}, $b." }.joinToString("") else if (body.isNotBlank()) " ${body.take(120)}" else "")) }
        return try {
            if (timeoutMs > 0) withTimeoutOrNull(timeoutMs) { d.await() } ?: Answer(defaultIndex, null) else d.await()
        } finally {
            reading?.cancel() // 답했으면 그만 읽는다: 읽는 동안은 듣지 않으므로 다음 말을 놓쳤다(12-23)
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
            // 되묻기처럼 버튼이 말 자체인 카드: 그 말(의 일부)을 말해도 고른다("캘린더" → '캘린더 켜 줘')
            // "아니 박민우"처럼 앞에 붙은 말은 떼고 본다
            n > 0 && Pick.byWords(t, buttons.take(n)) != null -> p.complete(Answer(Pick.byWords(t, buttons.take(n))!!, null))
            n > 0 && pr?.input != true && Regex("^(아니|아냐|없어|다른|그거 말고)").containsMatchIn(t) -> p.complete(Answer(n, null))
            n > 0 && pr?.input != true -> {} // 번호 카드에선 '1' 같은 버튼 이름 부분 일치로 고르지 않는다
            dir != null -> p.complete(Answer(DIR_BASE + DIRS.indexOf(dir), null))
            pr?.focus == true && Regex("^(아니|아냐|다른|다음|그거 말고)").containsMatchIn(t) -> p.complete(Answer(1, null))
            pr?.focus == true && Regex("^(맞아|응|네|그거|어|예|ㅇㅇ|좋아|그래)").containsMatchIn(t) -> p.complete(Answer(0, null))
            pr?.input == true -> p.complete(Answer(0, t))
            QuickCommand.refuses(t) -> p.complete(Answer(buttons.lastIndex, null)) // 버튼 이름보다 먼저: "보내지 말아 줘"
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
                    val a = ask(Phrase.TOUCH_ASK, "5초 안에 답이 없으면 이어서 할게요", listOf("계속하기", "멈추기"), timeoutMs = 5_000, defaultIndex = 0)
                    if (a.index != 0) return false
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
        endVoice()
        svc?.overlay?.let { it.hideOperating(); it.dismissPrompt() }
        turn = null
        task.value = null
    }

    fun endVoice() {
        live = false; liveOn.value = false
        speakJob?.cancel()
        voice.cancelListening()
        voice.stopSpeaking()
        svc?.overlay?.subtitle(null)
        svc?.overlay?.listening(false)
        if (turn == null) { svc?.overlay?.rest(); AgentService.stop(app) } // 답변 창은 닫을 때까지 남긴다
    }

    /** 정리한 답을 답변 창에 보여 주고(닫을 때까지 남는다), 켜져 있으면 읽어 준다. 읽을 시간만큼 더 듣는다 */
    private fun tell(q: String, text: String) {
        Log.i("FST_LIVE", "답변: ${text.length}자 ${text.lines().size}줄")
        svc?.overlay?.let { o -> wireTyping(o); o.onStopTap = { stopNow() }; o.answer(q, text); if (!live) o.rest() }
        if (live && afterDoneMs > 0) idleUntil = System.currentTimeMillis() + afterDoneMs + (text.length * 50L).coerceAtMost(15_000)
        if (live && app.prefs.speakResults) speakJob = scope.launch { voice.speak(text) }
    }

    /**
     * 화면을 읽고 답을 쓴다. 답이 나오면 done 으로 넘기고 null. 다른 화면이 필요하면 무엇이 필요한지, 그사이 사용자가 새로 말했으면 빈 글.
     */
    private suspend fun gather(t: Turn, steps: MutableList<String>, last: Boolean, done: (Result) -> Unit): String? {
        var front: String? = null
        for (page in 0 until PAGES) {
            if (t.mailbox.isNotEmpty()) return ""
            val s = svc ?: return null.also { done(Result("막힘", "접근성 서비스 연결이 끊겼어요")) }
            progress(t, Phrase.READ)
            val x = stableScreen(s, see(s, s.readScreen(withShot = false)))
            val shot = x.shot ?: if (engine.vision) s.screenshot().first else null // 안 읽음 표시·고른 탭은 그림으로만 알 수 있다
            val lines = if (web(x) && shot != null) com.johun.ddalkkak.screen.ScreenReader.rows(com.johun.ddalkkak.screen.Ocr.words(shot).sortedWith(compareBy({ it.box.cy / 24 }, { it.box.l })).map { it.text to it.box })
                else com.johun.ddalkkak.screen.ScreenReader.pageText(s, app.packageName, x.w, x.h)
            // 이미 읽은 줄만 빼고 더한다. 같은 값이 여러 번 나와도("-6°") 줄이 다르면 남는다
            val seen = t.notes.toSet()
            // 내려 보다가 알림창이 닫혔거나 다른 앱으로 넘어갔으면 그 글은 읽지 않는다(알림 요약에 카톡 대화가 섞인 일, 12-26)
            val top = com.johun.ddalkkak.screen.ScreenReader.frontPkg(s, app.packageName, x.w, x.h)
            val gone = page > 0 && top != front
            if (page == 0) front = top
            suspend fun down() = if (top == "com.android.systemui") com.johun.ddalkkak.screen.ScreenReader.scrollFront(s, app.packageName, x.w, x.h) else Executor(s).exec(Action("scroll", direction = "down"), x, null) == null
            val new = if (gone) emptyList() else lines.filter { it !in seen && !CLOCK.containsMatchIn(it) }
            val fresh = new.isNotEmpty()
            if (fresh) { t.notes += "— ${where(x)}"; t.notes += new }
            // 요약·정리는 첫 화면만 보고 쓰지 않는다: 새 글이 나오는 동안 세 쪽까지 먼저 읽는다(아래쪽 알림을 빠뜨린 일, 12-26)
            if (page < 2 && fresh && WIDE.containsMatchIn(t.goal) && down()) { steps += "더 읽기"; s.settle(maxMs = 1200); continue }
            val end = gone || last && (page == PAGES - 1 || !fresh) || page == PAGES - 1 || page > 0 && !fresh // 더 내려도 새 글이 없으면 그만 본다
            val talk = synchronized(recent) { recent.toList() }
            val read = t.notes.joinToString(System.lineSeparator()).takeLast(9000)
            suspend fun write(odd: List<String> = emptyList(), giveUp: Boolean = false) = runCatching {
                t.modelCalls++
                engine.call(EngineRequest(Reply.SYSTEM, Reply.user(t.goal, t.want, talk, read, end && !giveUp, odd, giveUp), shot?.takeIf { engine.vision && !gone }?.let { SetOfMark.draw(it, emptyList(), x.pip, 864) }, maxOutputTokens = 700, timeoutMs = 45_000))
            }.getOrNull()?.let(Reply::parse)
            var next = write() ?: return null.also { done(Result("막힘", "화면은 열었는데 내용을 정리하지 못했어요")) }
            // 숫자·날짜가 읽은 글에 정말 있는지 앱이 대조한다. 없으면 다시 쓰게 하고, 그래도 있으면 더 읽거나 밝힌다
            val known = (listOf(read, t.goal, Reply.now()) + talk).joinToString(" ")
            for (k in 0 until 2) {
                val bad = (next as? Reply.Next.Say)?.let { Reply.odd(it.text, known) + Reply.foreign(it.text, known) }.orEmpty()
                if (bad.isEmpty()) break
                Log.i("FST_LIVE", "읽은 글에 없는 값 ${bad.size}개 → 다시 쓰기")
                next = write(bad) ?: break
            }
            // "못 찾았어요, 탭을 눌러 보세요"는 답이 아니다: 더 볼 길이 있으면 직접 간다
            if (!last && (next as? Reply.Next.Say)?.let { Reply.gaveUp(it.text) } == true) {
                val again = write(giveUp = true)
                // 핵심(첫 줄)을 답했으면 나머지를 못 찾았어도 그 답으로 끝낸다(영업시간을 답하고도 90초를 더 헤맨 일)
                next = if (again == null || again is Reply.Next.Say && Reply.gaveUp(again.text.lines().first())) Reply.Next.Go("${t.want} (지금 화면에는 없음 — 알맞은 탭·항목을 누르거나 검색)") else again
                Log.i("FST_LIVE", "못 찾았다는 답 → 더 찾기")
            }
            val left = (next as? Reply.Next.Say)?.let { Reply.odd(it.text, known) }.orEmpty()
            if (left.isNotEmpty()) next = if (!end) Reply.Next.Down else Reply.Next.Say((next as Reply.Next.Say).text + System.lineSeparator() + "※ ${left.joinToString(", ")}: 읽은 글에 그대로 적혀 있던 값은 아니에요.")
            Log.i("FST_LIVE", "정리 ${page + 1}쪽(글 ${t.notes.size}줄, $top): " + when (val n = next) { is Reply.Next.Say -> "답 ${n.text.length}자"; is Reply.Next.Go -> "이동 ${n.why}"; Reply.Next.Down -> "아래"; Reply.Next.Wait -> "기다림" })
            when (val n = next) {
                is Reply.Next.Say -> { steps += "읽고 정리"; done(Result("완료", n.text, info = true)); return null }
                is Reply.Next.Go -> if (!last) return n.why
                Reply.Next.Wait -> if (!end) { delay(2000); steps += "기다리기"; continue }
                Reply.Next.Down -> {}
            }
            if (end) break
            steps += "더 읽기"
            down()
            s.settle(maxMs = 1500)
        }
        done(Result("막힘", "필요한 내용을 찾지 못했어요"))
        return null
    }

    /** 자막으로 보여 주고, 듣는 중이면 소리로도(quiet 면 자막만 — 동작만 한 '했어요'는 말하지 않아 다음 말을 바로 받는다). */
    private fun say(text: String, quiet: Boolean = false, done: Boolean = false) {
        Log.i("FST_LIVE", "말함: $text")
        svc?.overlay?.let { if (done) it.finish(text.take(80)) else it.subtitle(text.take(80)) }
        if (live && !quiet && app.prefs.speakResults) speakJob = scope.launch { voice.speak(text) }
    }

    /** AI 에게 보낼 그림(번호 박스). 글자를 목록으로도 주는 화면이면 작게 보내 빨리 답하게 한다 */
    private fun picture(x: ScreenState) = x.shot?.takeIf { engine.vision }?.let { SetOfMark.draw(it, x.elements, x.pip, if (x.elements.count { e -> e.cls == "Ocr" } >= 5) 864 else 1080) }

    /** 지금 어디인지: 앱·제목, 브라우저면 주소창의 주소까지(네이버에 와 있는 줄 모르고 자꾸 다시 들어가던 것, 12-24) */
    private fun where(x: ScreenState) = Judge.whereText(appName(x.pkg) + (if (x.pkg != null && web(x)) notes[x.pkg].orEmpty() else ""), x.title, listOfNotNull(x.heading)) + Judge.address(x.elements, x.h)?.let { " · 지금 열린 페이지 $it" }.orEmpty()

    /** 내용을 못 읽는 화면이면 그림을 붙인다(서버가 그림을 볼 수 있을 때만) */
    suspend fun see(s: FstAccessibilityService, x: ScreenState): ScreenState {
        if (x.shot != null || !Elements.blind(x.elements, x.texts, x.h)) return x
        val shot = s.screenshot().first ?: return x
        val t0 = System.currentTimeMillis()
        val words = com.johun.ddalkkak.screen.Ocr.words(shot)
        val shapes = kotlinx.coroutines.withContext(Dispatchers.Default) { com.johun.ddalkkak.screen.Shapes.find(shot) }
        Log.i("FST_LIVE", "화면 읽기: 글자 ${words.size}개 모양 ${shapes.size}개 · ${System.currentTimeMillis() - t0}ms")
        return x.withShot(shot).withWords(words, shapes)
    }

    /**
     * 화면이 다 바뀔 때까지 기다린 화면: 0.4초 간격으로 두 번 읽어 요소가 같으면 그것(최대 maxMs).
     * 동작 속도 '빠름'은 접근성 이벤트가 0.15초만 조용해도 다 됐다고 봐, 검색 결과가 불러와지기 전에 끝 확인을 했다(12-22).
     */
    private suspend fun stableScreen(s: FstAccessibilityService, first: ScreenState, maxMs: Long = 3000): ScreenState {
        var cur = first
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < maxMs) {
            delay(400)
            val next = see(s, s.readScreen(withShot = false))
            // 웹페이지가 아직 하얗게 비어 있으면(막대만 보임) 뜰 때까지
            val blank = Elements.blind(next.elements, next.texts, next.h)
            // 웹페이지는 광고·그림이 계속 바뀌어 똑같아지지 않는다 → 내용이 보이면 두 번 보고 넘어간다
            // 새로 연 주소는 글이 몇 개만 떴으면 아직 뜨는 중
            val loading = maxMs > 3000 && next.elements.count { it.cls == "Ocr" } < 8 && System.currentTimeMillis() - t0 < 5000
            if (!blank && !loading && (next.sameAs(cur) || next.shot != null && cur.shot != null)) return next
            cur = next
        }
        return cur
    }

    private fun progress(t: Turn, notes: List<String>) {
        task.value = TaskUi(t.goal, t.step, t.history.lastOrNull().orEmpty(), notes.first())
        svc?.overlay?.let { it.goal(t.goal); it.banner(notes) }
    }

    fun onScreenOff() { if (turn != null) locked = true }
    fun onUnlocked() { locked = false }

    private fun appName(pkg: String?) = pkg?.let { p -> runCatching { app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(p, 0)).toString() }.getOrDefault(p) } ?: "?"

    /** 보내기 직전 초안: 화면 입력칸 글자 */
    private fun draftOf(s: ScreenState) = s.nodes.filterKeys { m -> s.element(m)?.editable == true }.values
        .mapNotNull { it.text?.toString()?.takeIf { t -> t.isNotBlank() } }.joinToString("\n").take(500)

    companion object {
        const val MAX_STEPS = 25
        /** 답을 쓰려고 한 화면을 내려 보는 최대 쪽수 */
        private const val PAGES = 4
        /** 초까지 나오는 시계 줄: 볼 때마다 달라 새 글로 보인다 */
        private val CLOCK = Regex("^[0-9]{1,2}:[0-9]{2}:[0-9]{2}")
        private val WIDE = Regex("요약|정리")
        const val CANCELLED = "취소했어요"
        /** 결과가 화면에 나타나는 동작: 끝났다고 해도 화면으로 확인한다(밀기·기다리기는 화면으로 알 수 없다) */
        private val SHOWS = setOf("tap", "type", "long_press", "open_url", "open_app", "open_setting")
        private val YES_NAME = Regex("^(응|네|예|어|맞아|맞아요|그래|맞습니다)( |$|[.!,])")
        private val PIP_TALK = Regex("작은 ?(창|영상|화면)|팝업|미니|pip|피아이피", RegexOption.IGNORE_CASE)
        private val TEST_BLOCK = Regex("전원|켜기|끄기|켜짐|꺼짐|실행|레슨|계정|로그인|연결하기|동의|허용|설치|구매|결제|보내기|전송|통화|전화 걸기|삭제|구독하|좋아요|싫어요|팔로우|저장(?!공간)|공유|게시|초기화|재설정|reset|install|buy|sign in|allow", RegexOption.IGNORE_CASE)
        private const val DIR_BASE = 100
        private const val FIRST_LISTEN_MS = 7000L
        /** 한 작업에서 다시 설계하는 최대 횟수(끝없이 돌지 않게) */
        private const val MAX_REPLANS = 2
        private val DIRS = listOf("up", "down", "left", "right")
    }
}
