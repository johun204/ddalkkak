package com.johun.fst.agent

import android.app.KeyguardManager
import android.graphics.Bitmap
import com.johun.fst.screen.ScreenState
import com.johun.fst.screen.UiElement
import com.johun.fst.App
import com.johun.fst.Msg
import com.johun.fst.service.FstAccessibilityService
import com.johun.fst.voice.Voice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 대화·음성·화면 작업·끼어들기·확인을 묶는 중심. 프로세스에 하나(App 이 들고 있음).
 * - "멈춰/그만"·배너 탭은 모델 없이 즉시 중단
 * - 작업 중 말은 메인이 받아 방향 수정(우편함) 또는 바로 답
 */
class Controller(private val app: App) : AgentUi, MainAgent.Host {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val voice by lazy { Voice(app) }
    private val main = MainAgent(app, this)
    private val screenAgent = ScreenAgent(app, this)

    data class TaskUi(val goal: String, val step: Int, val last: String, val engine: String, val note: String?)
    data class PromptUi(val title: String, val body: String, val buttons: List<String>, val input: Boolean, val password: Boolean, val image: Bitmap? = null)

    val task = MutableStateFlow<TaskUi?>(null)
    val prompt = MutableStateFlow<PromptUi?>(null)
    val busy = MutableStateFlow(false)
    val voiceMode = MutableStateFlow(false)
    /** 지금 음성을 듣는 중(PiP 테두리 빛) */
    val listening = MutableStateFlow(false)
    /** 화면 작업 시작 → 대화 화면을 PiP 로 */
    val pipRequest = MutableSharedFlow<Boolean>(extraBufferCapacity = 4)

    /** FST 대화 화면이 전체 화면으로 앞에 있음(PiP 아님) → 화면 작업은 기다린다 */
    @Volatile var uiForeground = false
    @Volatile var locked = false

    @Volatile private var current: ScreenTask? = null
    private var taskJob: Job? = null
    private var mainJob: Job? = null
    @Volatile private var pending: CompletableDeferred<AgentUi.Answer>? = null
    private var pendingResume: Pair<String, String>? = null
    private var voiceLoop: Job? = null
    @Volatile private var awaitingFollow = false
    private val listenLock = Mutex()
    private var lastSttMs: Long? = null
    private var lastRequestAt = 0L
    /** "번호 보여줘"로 띄운 화면과 만료 시각(20초) */
    @Volatile private var shownMarks: Pair<ScreenState, Long>? = null
    /** 마지막 즉시 스크롤(방향·시각). 15초 안의 "조금 더"를 같은 방향으로. 다른 명령·멈춤이면 지운다. */
    @Volatile private var lastScroll: QuickCommand.LastScroll? = null

    private val svc get() = FstAccessibilityService.instance

    // ---------------- 입력 ----------------

    fun submit(text: String, fromVoice: Boolean = false, sttMs: Long? = null) {
        val t = text.trim()
        if (t.isEmpty()) return
        lastRequestAt = System.currentTimeMillis() - (sttMs ?: 0)
        lastSttMs = sttMs
        val cmd = QuickCommand.parse(t, lastScroll, System.currentTimeMillis())
        lastScroll = null // 스크롤이면 실행 뒤 다시 기록
        val p = pending
        if (p != null) {
            val pr = prompt.value
            if (pr?.password == true) { // 비밀번호는 대화로 받지 않는다(기록에 남지 않게)
                if (cmd == QuickCommand.Cmd.Stop) stopNow() else reply("비밀번호는 화면에 뜬 가려진 칸에 입력해 주세요")
                return
            }
            app.store.add(Msg("user", t, voice = fromVoice))
            answerFromText(p, t, cmd, pr)
            return
        }
        app.store.add(Msg("user", t, voice = fromVoice))
        when (cmd) {
            QuickCommand.Cmd.Stop -> { stopNow(); return }
            QuickCommand.Cmd.ShowMarks -> { scope.launch { showMarks() }; return }
            QuickCommand.Cmd.HideMarks -> { svc?.overlay?.hideMarkLabels(); shownMarks = null; reply("번호를 숨겼어요"); return }
            is QuickCommand.Cmd.TapMark -> {
                if (current != null) { amend("사용자 지시: ${cmd.mark}번 요소를 ${if (cmd.long) "길게 " else ""}누르기"); reply("작업에 반영할게요"); return }
                scope.launch { tapMark(cmd.mark, cmd.long) }
                return
            }
            QuickCommand.Cmd.NothingMore -> if (voiceMode.value) { reply("알겠어요."); endVoice(); return }
            QuickCommand.Cmd.Continue -> pendingResume?.let { (goal, facts) ->
                pendingResume = null
                runMain("계속해 줘. 막혔던 작업 \"$goal\" 을 지금 화면부터 이어서 해 줘. (알려진 사실: $facts / 사용자가 직접 조작함)")
                return
            }
            is QuickCommand.Cmd.Do -> {
                if (current != null) { amend("사용자 즉시 명령: $t"); reply("작업에 반영할게요"); return }
                scope.launch { runQuick(cmd.action) }
                return
            }
            else -> {}
        }
        // 앱과 할 일이 분명한 화면 명령 → 대화 모델을 거치지 않고 바로 화면 작업(첫 호출 하나 절약)
        if (current == null && QuickCommand.directScreenApp(t)?.let { svc?.resolveApp(it) } != null) {
            mainJob?.cancel()
            mainJob = scope.launch {
                busy.value = true
                val r = try { operateScreen(t, app.memory.promptBlock(), "") } finally { busy.value = false }
                reply(if (r.status == "완료") r.result.ifBlank { "했어요" } else "${r.status}: ${r.result}", followUp = true)
            }
            return
        }
        if (current != null) { // 작업 중 끼어든 말: 방향 수정 또는 상관없는 질문
            scope.launch {
                ensureVisibleForNano()
                val r = runCatching { main.turn(t, sideTurn = true).text }.getOrElse { "답하지 못했어요: ${it.message}" }
                reply(r)
            }
            return
        }
        runMain(t)
    }

    /**
     * 폰 기본 Gemini 방식: Gemini Nano 는 FST 창(대화 화면·PiP)이 보일 때만 동작(폴드8 실측) →
     * 보이는 창이 없으면 대화 화면을 PiP 로 띄운다.
     */
    private suspend fun ensureVisibleForNano() {
        if (app.prefs.aiMode != com.johun.fst.Prefs.MODE_GEMINI || app.startedActivities > 0) return
        app.startActivity(android.content.Intent(app, com.johun.fst.ui.MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(com.johun.fst.ui.MainActivity.EXTRA_PIP, true))
        repeat(20) { if (app.startedActivities > 0) return; delay(100) }
    }

    private fun runMain(t: String) {
        mainJob?.cancel()
        mainJob = scope.launch {
            ensureVisibleForNano()
            busy.value = true
            val r = try {
                main.turn(t, sideTurn = false).also { it.blockedTwice?.let { b -> pendingResume = b } }.text
            } catch (e: CancellationException) { throw e } catch (e: Exception) { "오류가 났어요: ${e.message}" }
            finally { busy.value = false }
            reply(r, followUp = true)
        }
    }

    private fun answerFromText(p: CompletableDeferred<AgentUi.Answer>, t: String, cmd: QuickCommand.Cmd?, pr: PromptUi?) {
        val buttons = pr?.buttons.orEmpty()
        val idx = buttons.indexOfFirst { t.contains(it.replace(" ", "").take(2)) }
        when {
            cmd == QuickCommand.Cmd.Stop -> { p.complete(AgentUi.Answer(buttons.lastIndex, null)); stopNow() }
            pr?.input == true -> p.complete(AgentUi.Answer(0, t))
            idx >= 0 -> p.complete(AgentUi.Answer(idx, null))
            cmd == QuickCommand.Cmd.Yes || cmd == QuickCommand.Cmd.Continue -> p.complete(AgentUi.Answer(0, null))
            cmd == QuickCommand.Cmd.No -> p.complete(AgentUi.Answer(buttons.lastIndex, null))
            else -> reply("버튼을 누르거나 '네' / '아니'로 답해 주세요")
        }
    }

    fun answerPrompt(index: Int, text: String? = null) { pending?.complete(AgentUi.Answer(index, text)) }

    /** 음성 모드에서 말하기·"더 할 일 있으세요?" 듣기 — 멈춤이면 함께 끊는다 */
    private var speakJob: kotlinx.coroutines.Job? = null

    private fun reply(text: String, followUp: Boolean = false) {
        app.store.add(Msg("assistant", text))
        if (voiceMode.value) speakJob = scope.launch {
            svc?.overlay?.subtitle(text.take(80))
            if (followUp && current == null && pending == null) followUp(text) else voice.speak(text)
        }
    }

    /** "번호 보여줘": 화면 에이전트와 같은 번호를 20초 동안 띄운다(스크린샷에는 안 들어감). */
    private suspend fun showMarks() {
        val s = svc ?: return reply("접근성 서비스가 꺼져 있어요")
        val screen = s.readScreen(withShot = true)
        val items = screen.elements.filter { !it.covered }.map { it.mark to it.box }
        if (items.isEmpty()) return reply("누를 수 있는 요소를 찾지 못했어요")
        shownMarks = screen to System.currentTimeMillis() + MARKS_MS
        s.overlay.showMarkLabels(items, MARKS_MS)
        reply("번호 ${items.size}개를 20초 동안 보여 드려요. '2번 눌러'처럼 말해 주세요.")
    }

    /** "N번 눌러": 모델 호출 없이 바로 누른다. 확인 규칙은 그대로. */
    private suspend fun tapMark(n: Int, long: Boolean) {
        val s = svc ?: return reply("접근성 서비스가 꺼져 있어요")
        val (screen, until) = shownMarks ?: return reply("먼저 '번호 보여줘'라고 말해 주세요")
        if (System.currentTimeMillis() > until) { shownMarks = null; return reply("번호 표시 시간이 지났어요. 다시 '번호 보여줘'라고 해 주세요") }
        val el = screen.element(n)?.takeIf { !it.covered } ?: return reply("${n}번 요소가 없어요")
        s.overlay.hideMarkLabels()
        shownMarks = null
        runQuick(Action(if (long) "long_press" else "tap", mark = n), screen, el)
    }

    /** 즉시 명령: LLM 없이 실행. 확인 규칙은 그대로. */
    private suspend fun runQuick(a: Action, known: ScreenState? = null, knownEl: UiElement? = null) {
        val s = svc ?: return reply("접근성 서비스가 꺼져 있어요")
        val screen = known ?: s.readScreen(withShot = false)
        val el = knownEl ?: if (a.type == "type") screen.elements.firstOrNull { it.editable && !it.covered } else null
        val appPkg = if (a.type == "open_app") s.resolveApp(a.app.orEmpty())?.first else null
        when (val v = Guardrails.check(a, el, screen.pkg, appPkg, app.prefs.rules())) {
            is Guardrails.Verdict.Blocked -> return reply(v.reason)
            Guardrails.Verdict.Password -> return reply("비밀번호 칸이라 즉시 명령으로는 입력하지 않아요")
            is Guardrails.Verdict.Confirm -> {
                val (body, img) = Previews.confirmCard(a, el, screen, v.reason, "")
                if (ask("진행할까요?", body, listOf("진행", "취소"), image = img).index != 0) return reply("취소했어요")
            }
            Guardrails.Verdict.Ok -> {}
        }
        val t0 = System.currentTimeMillis()
        val err = Executor(s).exec(a, screen, el, null)
        if (err == null && a.type == "scroll") lastScroll = QuickCommand.LastScroll(a.direction ?: "down", System.currentTimeMillis())
        reply(err ?: "${a.describe()} 했어요 (${System.currentTimeMillis() - t0}ms)", followUp = true)
    }

    // ---------------- 화면 작업 ----------------

    override fun taskGoal() = current?.goal

    override fun amend(instruction: String): Boolean {
        val t = current ?: return false
        t.mailbox.add(instruction)
        return true
    }

    override suspend fun operateScreen(goal: String, facts: String, constraints: String): Report = operateScreen(goal, facts, constraints, true)

    /** allowReplay=false 면 저장된 경로를 쓰지 않고 모델로만(자동 채점에서 모델 실력 재기) */
    suspend fun operateScreen(goal: String, facts: String, constraints: String, allowReplay: Boolean): Report {
        if (current != null) return Report("막힘", "이미 다른 화면 작업이 진행 중이에요")
        val s = svc ?: return Report("막힘", "접근성 서비스가 꺼져 있어요")
        ensureVisibleForNano()
        val log = app.store.startTask(goal)
        log.sttMs = lastSttMs
        val t = ScreenTask(goal, facts, constraints, lastRequestAt.takeIf { it > 0 } ?: System.currentTimeMillis(), log, allowReplay)
        current = t
        app.store.add(Msg("assistant", "화면 작업 시작: $goal", taskId = log.id))
        s.overlay.onStopTap = { stopNow() }
        s.overlay.onUserTouch = { info -> t.lastTouch = info; t.userTouched = true }
        // 작업 중에는 화면이 꺼지거나 잠기지 않게(끝나거나 멈추면 finally 에서 해제)
        @Suppress("DEPRECATION")
        val wake = app.getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP, "fst:task")
            .apply { setReferenceCounted(false); acquire(30 * 60_000L) }
        // 상단바 알림은 작업 중에만. 음성 모드면 마이크용으로 이미 올라가 있다(다시 부르면 마이크 유형이 빠질 수 있어 건드리지 않음)
        if (!voiceMode.value) com.johun.fst.service.AgentService.start(app, mic = false)
        s.overlay.showOperating()
        progress(t)
        pipRequest.tryEmit(true)
        if (voiceMode.value) startVoiceLoop()
        val job = scope.async { screenAgent.run(t) }
        taskJob = job
        val rep = try { job.await() } catch (e: CancellationException) { Report("부분 완료", "사용자가 멈췄어요") }
        catch (e: Exception) { Report("막힘", "오류: ${e.message}") }
        finally {
            runCatching { wake.release() }
            if (!voiceMode.value) com.johun.fst.service.AgentService.stop(app)
            current = null
            task.value = null
            s.overlay.hideOperating()
            s.overlay.dismissPrompt()
        }
        app.store.finishTask(log, rep.status, rep.result)
        return rep
    }

    /** 모델 없이 즉시 중단(1초 이내). */
    fun stopNow() {
        android.util.Log.w("FST", "stopNow 호출", Throwable("호출 위치"))
        val wasRunning = current != null || mainJob?.isActive == true
        lastScroll = null
        pending?.complete(AgentUi.Answer(-1, null))
        taskJob?.cancel()
        mainJob?.cancel()
        voice.stopSpeaking()
        // 멈춤(화면 버튼·진행 표시·알림·"멈춰")은 음성 듣기도 끝낸다. 예전엔 "멈췄어요" 뒤 "더 할 일 있으세요?"로 다시 듣기 시작했다
        endVoice()
        svc?.overlay?.let { it.hideOperating(); it.dismissPrompt() }
        current = null
        task.value = null
        if (wasRunning) reply("멈췄어요.")
    }

    override suspend fun confirm(title: String, body: String, yes: String) = ask(title, body, listOf(yes, "취소")).index == 0

    override suspend fun ask(title: String, body: String, buttons: List<String>, password: Boolean, input: Boolean, image: Bitmap?): AgentUi.Answer =
        askTimed(title, body, buttons, password, input, image, 0, 0)

    /** timeoutMs 안에 답이 없으면 defaultIndex 로 답한 것으로 본다(0 이면 끝까지 기다림). */
    private suspend fun askTimed(title: String, body: String, buttons: List<String>, password: Boolean = false, input: Boolean = false,
                                 image: Bitmap? = null, timeoutMs: Long, defaultIndex: Int): AgentUi.Answer {
        val d = CompletableDeferred<AgentUi.Answer>()
        pending = d
        prompt.value = PromptUi(title, body, buttons, input, password, image)
        app.store.add(Msg("assistant", "$title\n$body"))
        svc?.overlay?.prompt(title, body, buttons, password, input, image) { i, v -> d.complete(AgentUi.Answer(i, v)) }
        if (voiceMode.value && !password) scope.launch { voice.speak("$title. ${body.take(200)}"); startVoiceLoop() }
        return try {
            if (timeoutMs > 0) kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { d.await() } ?: AgentUi.Answer(defaultIndex, null)
            else d.await()
        } finally {
            pending = null
            prompt.value = null
            svc?.overlay?.dismissPrompt()
        }
    }

    override suspend fun awaitResumable(task: ScreenTask): Boolean {
        while (true) {
            // 접근성 서비스가 잠깐 끊긴 경우(다른 접근성 도구·uiautomator 등) 10초까지 다시 붙기를 기다린다
            val s = svc ?: run {
                repeat(20) { delay(500); if (svc != null) return@run svc }
                null
            } ?: return false
            when {
                locked || app.getSystemService(KeyguardManager::class.java).isKeyguardLocked -> {
                    if (!locked) locked = true
                    if (app.prefs.unlockEnabled) {
                        s.overlay.banner("화면 잠금을 푸는 중")
                        val err = com.johun.fst.service.Unlocker.unlock(s, app.prefs.unlockCode.ifEmpty { null })
                        if (err == null) { locked = false; task.events += "화면이 잠겨 있어 잠금을 풀고 이어감"; continue }
                        s.overlay.banner("잠금을 풀지 못했어요: $err · 직접 풀어 주시면 이어갈게요")
                    } else s.overlay.banner("잠금을 풀어 주시면 이어갈게요")
                    app.notifyLocked()
                    while (app.getSystemService(KeyguardManager::class.java).isKeyguardLocked) delay(500)
                    locked = false
                    app.clearLockedNotice()
                }
                uiForeground -> { s.overlay.banner("FST 화면이 열려 있어 잠시 멈춤 · PiP 로 돌아가면 이어가요"); delay(500) }
                task.userTouched -> {
                    task.userTouched = false
                    // 손을 뗄 때까지 잠깐 기다린 뒤 화면을 다시 본다.
                    // 같은 앱·같은 화면이면 묻지 않고 이어감. 바뀌었으면 '멈출까요?'를 묻고 5초 안에 답이 없으면 계속.
                    delay(1500)
                    if (task.userTouched) continue
                    val now = s.readScreen(withShot = false)
                    if (TouchPolicy.resumeWithoutAsking(task.lastPkg, task.lastTitle, now.pkg, now.title)) {
                        task.events += "사용자 터치(${task.lastTouch}), 화면 그대로 → 이어감"
                        continue
                    }
                    val a = askTimed("화면을 만지셨어요", "멈출까요? 5초 안에 답이 없으면 지금 화면부터 계속해요.", listOf("멈춤", "계속"), timeoutMs = 5_000, defaultIndex = 1)
                    if (a.index == 0 || a.index < 0) return false
                    task.events += "사용자 터치(${task.lastTouch}) 뒤 화면 바뀜 → 계속(또는 5초 무응답) — 지금 화면부터 이어감"
                }
                else -> return true
            }
        }
    }

    override fun progress(task: ScreenTask) {
        this.task.value = TaskUi(task.goal, task.step, task.lastAction, task.engineNote, null)
        svc?.overlay?.banner("${task.goal.take(30)} · ${task.step}단계" + (if (task.engineNote.isNotBlank()) " · ${task.engineNote}" else ""))
    }

    override fun pointDelayMs() = app.prefs.pointDelayMs

    fun onScreenOff() { if (current != null) locked = true }
    fun onUnlocked() { locked = false }

    // ---------------- 음성 ----------------

    /** 빠른 설정 타일·마이크 버튼. 음성으로 시작한 대화만 음성 모드. */
    fun startVoice() {
        if (current != null) { stopNow(); return } // 작업 중 타일 = 끼어들기(중단)
        app.store.newSession()
        voiceMode.value = true
        scope.launch {
            svc?.overlay?.showVoiceBanner("듣고 있어요…")
            val h = listenOnce(8000)
            if (!voiceMode.value) return@launch // 듣는 사이 멈춤
            if (h?.text.isNullOrBlank()) { endVoice(); return@launch }
            svc?.overlay?.banner("“${h!!.text}”")
            submit(h.text!!, fromVoice = true, sttMs = h.sttMs)
        }
    }

    private suspend fun listenOnce(silenceMs: Long): Voice.Heard? = listenLock.withLock {
        svc?.overlay?.listening(true) // 듣는 동안 화면 테두리 빛
        listening.value = true
        try { voice.listen(silenceMs) { svc?.overlay?.subtitle(it) }.also { svc?.overlay?.subtitle(it.text) } }
        finally { svc?.overlay?.listening(false); listening.value = false }
    }

    /** 작업 중·확인 대기 중에는 계속 듣는다(말하는 동안은 듣지 않음). */
    private fun startVoiceLoop() {
        if (voiceLoop?.isActive == true) return
        voiceLoop = scope.launch {
            while (voiceMode.value && (current != null || pending != null)) {
                if (voice.speaking || awaitingFollow) { delay(200); continue }
                val h = listenOnce(8000)
                if (!voiceMode.value) break
                h?.text?.takeIf { it.isNotBlank() }?.let { submit(it, fromVoice = true, sttMs = h.sttMs) }
            }
        }
    }

    /** 작업 완료 후 "더 할 일 있으세요?" → TTS 끝난 뒤 5초 무응답이거나 "없어"면 마이크·배너 종료. */
    private suspend fun followUp(answer: String) {
        awaitingFollow = true
        try {
            voice.speak(answer)
            voice.speak("더 할 일 있으세요?")
            svc?.overlay?.showVoiceBanner("더 할 일 있으세요? (5초)")
            val h = listenOnce(5000)
            val text = h?.text
            if (!voiceMode.value) return
            if (text.isNullOrBlank() || QuickCommand.parse(text) == QuickCommand.Cmd.NothingMore) {
                if (!text.isNullOrBlank()) app.store.add(Msg("user", text, voice = true))
                endVoice()
            } else submit(text, fromVoice = true, sttMs = h.sttMs)
        } finally { awaitingFollow = false }
    }

    companion object { const val MARKS_MS = 20_000L }

    fun endVoice() {
        voiceMode.value = false
        voiceLoop?.cancel()
        speakJob?.cancel()
        voice.cancelListening()
        voice.stopSpeaking()
        svc?.overlay?.subtitle(null)
        svc?.overlay?.listening(false)
        if (current == null) { svc?.overlay?.hideOperating(); com.johun.fst.service.AgentService.stop(app) }
    }
}
