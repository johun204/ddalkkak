package com.johun.ddalkkak.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams as LP
import android.graphics.Path
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.johun.ddalkkak.screen.Box

/**
 * 접근성 오버레이(TYPE_ACCESSIBILITY_OVERLAY) — 다른 앱 위 표시 권한 없이 그린다.
 * 테두리, 상단 배너, 탭·가리키기·분석 영역 표시, 음성 자막, 사용자 터치 감지, 확인 카드.
 */
class Overlay(private val ctx: Context) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    var onStopTap: () -> Unit = {}
    /** 통합 창 입력칸을 눌러 키보드 입력을 시작함(이때 음성 인식을 멈춘다) */
    var onTypingStart: () -> Unit = {}
    /** 입력칸에서 보냄 */
    var onSend: (String) -> Unit = {}
    /** 보내지 않고 키보드를 닫음 */
    var onTypingEnd: () -> Unit = {}
    /** 사용자 터치로 판단될 때. 인자는 진단 정보(장치·좌표) — 조작 기록에 남긴다 */
    var onUserTouch: (String) -> Unit = {}
    /**
     * 이 시각(elapsedRealtime)까지는 FST 자신의 동작 시간대(제스처·뒤로/홈·앱 실행·클릭·입력·스크롤 + 여유)라
     * 터치 감지를 무시한다. 창이 바뀌며 늦게 오는 바깥 터치 신호를 사용자 터치로 잘못 세던 문제(실기기 제보).
     */
    @Volatile var gestureUntil = 0L

    companion object {
        /** MotionEvent.FLAG_IS_ACCESSIBILITY_EVENT(숨김 상수 0x800). 폴드8 실측: FST 제스처는 dev=-1·flags=2048, 손가락은 dev=9·flags=0 */
        private const val FLAG_IS_ACCESSIBILITY_EVENT = 0x800
        /** AI 가 접근성 제스처로 보낸 터치(adb 시험 터치는 장치 번호가 없어도 사람이 누른 것으로 친다) */
        private fun byAi(e: MotionEvent) = (e.flags and FLAG_IS_ACCESSIBILITY_EVENT) != 0
        fun isInjected(deviceId: Int, flags: Int) = deviceId < 0 || (flags and FLAG_IS_ACCESSIBILITY_EVENT) != 0
    }

    fun markOwnAction(ms: Long) { gestureUntil = maxOf(gestureUntil, SystemClock.elapsedRealtime() + ms) }
    fun ownActionRecent() = SystemClock.elapsedRealtime() < gestureUntil

    private var border: EdgeFrameView? = null
    /**
     * 아래쪽 통합 창(사용자 12-22 시안 1): 평소엔 한 줄(움직이는 도형 + 시킨 말·진행 문구 + 멈춤)만. 누르면 파형·입력칸까지 펼쳐지고 다시 누르면 접힌다.
     * 작업 없이 듣는 동안엔 파형이, 답을 받을 땐 입력칸이 저절로 나온다.
     */
    private var banner: LinearLayout? = null
    private var bannerText: TextView? = null
    private var wave: WaveView? = null
    /** 조작 중 접힌 창 오른쪽의 작은 파형: 지금도 듣고 있다는 표시(사용자 12-23) */
    private var mini: WaveView? = null
    private var field: EditText? = null
    private var shape: ClickShape? = null
    private var goalText: TextView? = null
    private var foot: View? = null
    private var goal: String? = null
    private var expanded = false
    private var hearing = false
    private var typing = false
    /** 키보드 높이(px). 키보드가 올라오면 통합 창을 그 위로 */
    private var imeH = 0
    private var imeSeenAt = 0L
    /**
     * 마우스는 따로 된 스레드에서 붙이고 움직인다: 메인 스레드가 화면 읽기·AI 응답 처리로 바쁘면 이동 프레임이 끊겼다(사용자 12-22).
     * pointer 는 이 스레드에서만 만진다.
     */
    private val cursorThread = android.os.HandlerThread("ddalkkak-cursor", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val cursorH = Handler(cursorThread.looper)
    private var pointer: PointerView? = null
    private fun onCursor(f: () -> Unit) { cursorH.post(f) }
    private var marks: MarksView? = null
    private var subtitle: TextView? = null
    private var watcher: View? = null
    /** 확인 카드 내용(통합 창 안, 사용자 12-23 시안 1 '창이 그대로 커지기'). 있으면 창 윗줄이 질문이 된다 */
    private var card: LinearLayout? = null
    private var heard: TextView? = null
    private var stopBtn: View? = null
    /** 작업 표시 없이 카드만 물으려고 창을 만들었으면 닫을 때 창도 치운다 */
    private var cardOnly = false
    private var sayBefore: CharSequence = ""
    private var glow: EdgeFrameView? = null

    private fun lp(w: Int, h: Int, flags: Int, gravity: Int = Gravity.TOP or Gravity.START) =
        LP(w, h, LP.TYPE_ACCESSIBILITY_OVERLAY, flags or LP.FLAG_LAYOUT_IN_SCREEN or LP.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
            this.gravity = gravity
            layoutInDisplayCutoutMode = LP.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }

    private val passThrough = LP.FLAG_NOT_TOUCHABLE or LP.FLAG_NOT_FOCUSABLE

    private fun ui(f: () -> Unit) = if (Looper.myLooper() == Looper.getMainLooper()) f() else { main.post(f); Unit }

    /** 조작 시작: 테두리 + 배너 + 표시층 + 터치 감지. 작업 중에는 화면이 꺼지지 않게 유지. */
    fun showOperating() = ui {
        if (border == null) {
            border = EdgeFrameView(ctx, density, spin = false)
            wm.addView(border, lp(LP.MATCH_PARENT, LP.MATCH_PARENT, passThrough or LP.FLAG_KEEP_SCREEN_ON))
        }
        if (marks == null) {
            marks = MarksView(ctx)
            wm.addView(marks, lp(LP.MATCH_PARENT, LP.MATCH_PARENT, passThrough))
        }
        tempMarks = false
        if (banner == null) makePanel()
        // 마우스는 통합 창보다 나중에 붙여 위에 그린다(아래쪽 탭을 누를 때 창 뒤로 가려지던 것)
        onCursor { if (pointer == null) pointer = PointerView(ctx, density).also { wm.addView(it, lp(LP.MATCH_PARENT, LP.MATCH_PARENT, passThrough)) } }
        startWatcher()
    }

    /** 요즘 앱 느낌의 유리판: 위가 살짝 밝은 짙은 남색(기본 80% 불투명) + 하늘빛이 흐르는 그라데이션 테두리 */
    private fun glass(radius: Int = 28, opaque: Boolean = false) = GlassBg(dp(radius).toFloat(), 1.5f * density,
        Color.parseColor(if (opaque) "#F21A2433" else "#D91A2433"), Color.parseColor(if (opaque) "#F20B111A" else "#CC0B111A"))
    private val medium = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)

    /** 동그란 아이콘 버튼 */
    private fun iconButton(icon: Int, bg: Int, size: Int, onTap: () -> Unit) = android.widget.ImageView(ctx).apply {
        setImageResource(icon); scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(size / 5), dp(size / 5), dp(size / 5), dp(size / 5))
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply { marginStart = dp(10) }
        onRealTap(onTap)
    }

    /** 사람이 누른 것만(AI 가 보낸 터치는 무시). 예전엔 AI 동작 뒤 1초 남짓을 통째로 무시해 작업 중 '멈춤'이 잘 안 눌렸다 */
    @SuppressLint("ClickableViewAccessibility")
    private fun View.onRealTap(f: () -> Unit) {
        var fake = false
        setOnTouchListener { _, e -> fake = byAi(e); false }
        setOnClickListener { if (!fake) f() }
    }

    /** 알약 입력칸 */
    private fun pillField(h: String) = EditText(ctx).apply {
        hint = h; setHintTextColor(Color.parseColor("#80FFFFFF")); setTextColor(Color.WHITE); textSize = 15f
        isSingleLine = true; inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEND
        setPadding(dp(18), dp(11), dp(18), dp(11))
        background = GradientDrawable().apply { setColor(Color.parseColor("#14FFFFFF")); cornerRadius = dp(999).toFloat(); setStroke(dp(1), Color.parseColor("#1AFFFFFF")) }
    }

    /** 나타날 때 아래에서 살짝 떠오르기 */
    private fun View.rise() { alpha = 0f; translationY = dp(14).toFloat(); animate().alpha(1f).translationY(0f).setDuration(220).setInterpolator(android.view.animation.DecelerateInterpolator()).start() }

    private fun makePanel() {
        val sh = ClickShape(ctx).apply { layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(12) } }
        val gt = TextView(ctx).apply { setTextColor(Color.parseColor("#A9BACA")); textSize = 13f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; visibility = View.GONE }
        val tv = TextView(ctx).apply { setTextColor(Color.WHITE); textSize = 15f; typeface = medium; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setLineSpacing(0f, 1.1f) }
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(sh)
            addView(LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, -2, 1f); addView(gt); addView(tv) })
            stopBtn = iconButton(com.johun.ddalkkak.R.drawable.ic_ov_stop, Color.parseColor("#26FFFFFF"), 38) { onStopTap() }
            mini = WaveView(ctx, density, n = 11).apply { layoutParams = LinearLayout.LayoutParams(dp(40), dp(26)).apply { marginStart = dp(10) }; visibility = View.GONE }
            addView(mini); addView(stopBtn)
        }
        val w = WaveView(ctx, density).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(34)).apply { topMargin = dp(10) }; visibility = View.GONE }
        val et = pillField("말하거나 여기에 입력").apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnEditorActionListener { _, _, _ -> send(); true }
            // 창이 평소엔 포커스를 받지 않으므로(다른 앱 입력을 가로채지 않게) 입력칸을 누를 때만 받게 바꾼다
            setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_UP && !typing && !byAi(e)) startTyping(); false }
        }
        val bottom = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
            visibility = View.GONE
            addView(et); addView(iconButton(com.johun.ddalkkak.R.drawable.ic_ov_send, Brand.AZURE, 42) { send() })
        }
        banner = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(10), dp(10))
            background = glass()
            onRealTap { if (card != null) return@onRealTap; expanded = !expanded; if (!expanded) stopTyping(); layoutPanel() }
            addView(top); addView(w); addView(bottom)
            rise()
        }
        bannerText = tv; wave = w; field = et; shape = sh; goalText = gt; foot = bottom
        expanded = false
        layoutPanel()
        wm.addView(banner, lp(LP.MATCH_PARENT, LP.WRAP_CONTENT, LP.FLAG_NOT_FOCUSABLE, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            y = panelY(); width = (ctx.resources.displayMetrics.widthPixels * 0.75).toInt() // 예전 폭(94%)의 80%(사용자 12-22)
        })
        removeSubtitle()
        main.removeCallbacks(trackIme); main.post(trackIme)
    }

    /** 지금 상태에 맞는 줄만 보인다(새로 나오는 줄은 살짝 떠오르게) */
    private fun layoutPanel() {
        fun View.show(on: Boolean) { if (on != (visibility == View.VISIBLE)) { visibility = if (on) View.VISIBLE else View.GONE; if (on) rise() } }
        foot?.show(expanded || typing || answerTo != null || answering)
        val big = card == null && (goal == null || expanded)
        wave?.show(hearing && !typing && big)
        mini?.show(hearing && !typing && !big)
        if (answerTo == null) field?.hint = if (answering) "이어서 물어보세요" else if (goal == null) "말하거나 여기에 입력" else "더 시킬 일이 있나요?"
        goalText?.let { it.text = goal; it.visibility = if (goal == null || card != null) View.GONE else View.VISIBLE }
    }

    /** 통합 창 위치(아래에서): 키보드가 있으면 그 바로 위, 없으면 앱 하단 탭 막대를 덜 가리게 살짝 띄운다(사용자 12-22) */
    private fun panelY() = if (imeH > 0) imeH + dp(8) else dp(92)

    private fun setPanelFocusable(on: Boolean) {
        val v = banner ?: return
        val lp = v.layoutParams as? LP ?: return
        lp.flags = if (on) lp.flags and LP.FLAG_NOT_FOCUSABLE.inv() else lp.flags or LP.FLAG_NOT_FOCUSABLE
        lp.softInputMode = if (on) LP.SOFT_INPUT_STATE_VISIBLE else LP.SOFT_INPUT_STATE_UNSPECIFIED
        lp.y = panelY()
        runCatching { wm.updateViewLayout(v, lp) }
    }

    private fun startTyping() {
        typing = true; imeSeenAt = 0L
        layoutPanel()
        setPanelFocusable(true)
        onTypingStart()
        field?.let { f ->
            f.requestFocus()
            f.postDelayed({ ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(f, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT) }, 150)
        }
    }

    /** 보내기: 입력칸 글을 넘기고 키보드를 닫는다 */
    private fun send() {
        val t = field?.text?.toString()?.trim().orEmpty()
        field?.text?.clear()
        val was = typing
        stopTyping()
        expanded = false; layoutPanel()
        answerTo?.let { cb -> if (was) onTypingEnd(); cb(t); return }
        if (t.isNotEmpty()) onSend(t) else if (was) onTypingEnd()
    }

    private fun stopTyping() {
        if (!typing) return
        typing = false
        field?.let { ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0); it.clearFocus() }
        imeH = 0
        expanded = false; layoutPanel()
        setPanelFocusable(false)
        updateScrim()
    }

    /**
     * 입력 중 바깥을 누르면 키보드를 내린다(사용자 12-22: 한 번 켜면 취소할 수 없었음).
     * 오버레이는 키보드보다 위에 그려지므로 키보드를 덮지 않게, 통합 창·카드 윗부분까지만 덮는 투명 창을 둔다. 그 위를 누르면 입력을 그만둔다.
     */
    private var scrim: View? = null
    @SuppressLint("ClickableViewAccessibility")
    private fun updateScrim() {
        if (!typing) { scrim?.let { runCatching { wm.removeView(it) } }; scrim = null; return }
        val top = listOfNotNull(banner).filter { it.isAttachedToWindow }
            .minOfOrNull { IntArray(2).also(it::getLocationOnScreen)[1] }?.takeIf { it > 0 } ?: return
        val v = scrim ?: View(ctx).apply {
            setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_DOWN && typing) { stopTyping(); onTypingEnd() }; true }
        }.also { scrim = it; wm.addView(it, lp(LP.MATCH_PARENT, top, LP.FLAG_NOT_FOCUSABLE)) }
        val lp = v.layoutParams as? LP ?: return
        if (lp.height != top) { lp.height = top; runCatching { wm.updateViewLayout(v, lp) } }
    }

    /**
     * 키보드 높이 따라가기: 오버레이 창은 키보드가 와도 밀려 올라가지 않아, 접근성으로 보이는 키보드 창의 위치를 읽어 통합 창을 그 위로 옮긴다.
     * 통합 창이 떠 있는 동안 늘 — 다른 앱(예: 유튜브 검색창)의 키보드가 올라와도 가리지 않게(사용자 12-22).
     * 우리 입력칸에서 보내지 않고 키보드를 내리면(뒤로) 입력을 그만둔 것으로 본다.
     */
    private val trackIme: Runnable = object : Runnable {
        override fun run() {
            if (banner == null) return
            val r = android.graphics.Rect()
            val ime = (ctx as? android.accessibilityservice.AccessibilityService)?.windows
                ?.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.also { it.getBoundsInScreen(r) }
            val screenH = runCatching { wm.currentWindowMetrics.bounds.height() }.getOrDefault(ctx.resources.displayMetrics.heightPixels)
            val h = if (ime != null && r.height() > 0) (screenH - r.top).coerceAtLeast(0) else 0
            if (typing && h > 0) imeSeenAt = SystemClock.uptimeMillis()
            if (h != imeH) { imeH = h; setPanelFocusable(typing) }
            if (typing && h == 0 && imeSeenAt > 0 && SystemClock.uptimeMillis() - imeSeenAt > 600) { stopTyping(); onTypingEnd() }
            updateScrim()
            main.postDelayed(this, 150)
        }
    }

    /** 진행 문구. 여러 개면 오래 걸릴 때 2.6초마다 차례로(마지막에서 멈춤) */
    fun banner(text: String, vararg more: String) = ui { shape?.done = false; phrases = listOf(text, *more); phraseAt = 0; main.removeCallbacks(nextPhrase); val wait = holdUntil - SystemClock.uptimeMillis(); if (wait > 0) main.postDelayed(nextPhrase, wait) else nextPhrase.run() }
    /** 2초는 그대로 보이는 문구(작업 중 들은 새 말): 그사이 온 진행 문구는 그 뒤에 */
    fun hold(text: String) = ui { main.removeCallbacks(nextPhrase); phrases = emptyList(); setSay(text); holdUntil = SystemClock.uptimeMillis() + 2000 }
    private var holdUntil = 0L
    fun banner(texts: List<String>) = banner(texts.first(), *texts.drop(1).toTypedArray())
    private var phrases = emptyList<String>()
    private var phraseAt = 0
    private val nextPhrase: Runnable = object : Runnable {
        override fun run() {
            setSay(phrases.getOrNull(phraseAt) ?: return)
            if (++phraseAt < phrases.size) main.postDelayed(this, 2600)
        }
    }

    /** 문구 바꾸기: 새 문구가 아래에서 살짝 떠오른다 */
    private fun setSay(text: String, animate: Boolean = true) {
        val v = bannerText ?: return
        // 카드가 떠 있으면 윗줄은 질문 자리: 듣고 있는 말은 카드 안 작은 줄에
        if (card != null) { heard?.let { it.text = text; it.visibility = View.VISIBLE }; return }
        v.animate().cancel()
        if (!animate || v.text.isNullOrEmpty()) { v.text = text; v.alpha = 1f; v.translationY = 0f; return }
        if (v.text.toString() == text) { v.alpha = 1f; v.translationY = 0f; return }
        // 먼저 사라지게 하면 화면 읽기로 바쁠 때 빈 채로 멈춰 보인다 → 새 문구를 바로 놓고 떠오르게만
        v.text = text; v.alpha = 0.45f; v.translationY = dp(6).toFloat()
        v.animate().alpha(1f).translationY(0f).setDuration(220).start()
    }

    /** 문구 위에 작게 보이는 '시킨 말'. null 이면 작업이 없는 것 */
    fun goal(text: String?) = ui { if (goal != text) { goal = text; layoutPanel() } }

    /** 끝: 도형이 체크로 바뀌고 결과 한마디 */
    fun finish(text: String) = ui {
        main.removeCallbacks(nextPhrase)
        if (bannerText != null) { removeSubtitle(); setSay(text); shape?.done = true } else {
            subtitle(text)
            subtitle?.setCompoundDrawablesRelativeWithIntrinsicBounds(com.johun.ddalkkak.R.drawable.ic_ov_check, 0, 0, 0)
        }
    }

    /** 마이크 소리 크기(인식기 onRmsChanged) → 파형 */
    fun wave(rms: Float) = ui { wave?.push(rms); mini?.push(rms) }
    fun waveClear() = ui { wave?.clear(); mini?.clear() }

    /** 마우스를 (x,y)로 가속·감속하며 옮기고 도착을 기다린다. 표시 중이 아니면 바로 돌아온다 */
    suspend fun moveCursor(x: Int, y: Int) = kotlinx.coroutines.suspendCancellableCoroutine<Unit> { cont ->
        val done = { if (cont.isActive) cont.resumeWith(Result.success(Unit)) }
        onCursor { pointer?.moveTo(x.toFloat(), y.toFloat()) { done() } ?: done() }
    }
    /** 누르는 순간 물결 */
    fun cursorClick(ms: Long = 450) = onCursor { pointer?.click(ms) }
    /** 끌기(스와이프)하는 동안 마우스도 같은 속도로 따라간다 */
    fun dragCursor(x: Int, y: Int, ms: Long) = onCursor { pointer?.moveTo(x.toFloat(), y.toFloat(), ms, linear = true) }

    /**
     * FST 가 제스처를 보내는 동안 배너를 터치 통과로 둔다.
     * 화면 위쪽 버튼(예: 유튜브 검색)을 누르는 제스처가 배너에 맞아 '멈춤'이 되던 문제(실기기 확인).
     */
    fun bannerPassThrough(on: Boolean) = ui {
        val v = banner ?: return@ui
        val lp = v.layoutParams as? LP ?: return@ui
        lp.flags = if (on) lp.flags or LP.FLAG_NOT_TOUCHABLE else lp.flags and LP.FLAG_NOT_TOUCHABLE.inv()
        runCatching { wm.updateViewLayout(v, lp) }
    }

    fun hideOperating() = ui {
        border?.stop()
        stopTyping()
        listOf(border, marks, banner).forEach { v -> v?.let { runCatching { wm.removeView(it) } } }
        main.removeCallbacks(nextPhrase)
        border = null; marks = null; banner = null; bannerText = null; wave = null; mini = null; field = null; shape = null; goalText = null; foot = null; goal = null; expanded = false; card = null; heard = null; stopBtn = null; cardOnly = false; answering = false
        onCursor { pointer?.let { runCatching { wm.removeView(it) } }; pointer = null }
        stopWatcher()
    }

    /** 음성 모드에서 배너만(목표 없이) 보여 줄 때. */
    fun showVoiceBanner(text: String) { showOperating(); goal(null); banner(text); ui { border?.visibility = View.GONE } }

    /** 음성을 듣는 동안 화면 테두리를 따라 도는 빛(빅스비·제미나이의 듣는 중 표시처럼). 터치는 그대로 통과. */
    fun listening(on: Boolean) = ui {
        // 파형 줄: 인식기는 말 사이에 잠깐씩 끊겼다 다시 켜지므로, 꺼짐은 1초 뒤에 반영(창이 들썩이지 않게)
        main.removeCallbacks(hearOff)
        if (on) { if (!hearing) { hearing = true; layoutPanel() }; if (phrases == listOf(com.johun.ddalkkak.agent.Phrase.READY)) banner(com.johun.ddalkkak.agent.Phrase.LISTEN) }
        else main.postDelayed(hearOff, 1000)
        if (on && glow == null) {
            glow = EdgeFrameView(ctx, density, spin = true).also { wm.addView(it, lp(LP.MATCH_PARENT, LP.MATCH_PARENT, passThrough)) }
        } else if (!on) {
            glow?.let { it.stop(); runCatching { wm.removeView(it) } }
            glow = null
        }
    }

    private val hearOff: Runnable = Runnable { hearing = false; layoutPanel() }
    private fun removeSubtitle() { subtitle?.let { runCatching { wm.removeView(it) } }; subtitle = null }
    private val hideSubtitle: Runnable = Runnable { subtitle(null) }

    /** 자막. 4초 뒤 저절로 사라진다(결과 '확인 필요: 취소했어요'가 계속 떠 있던 것) */
    fun subtitle(text: String?): Unit = ui {
        // 통합 창이 있으면 그 상태 줄에(따로 떠서 겹치지 않게)
        // 그 전에 떠 있던 자막은 치운다(다음 작업을 바로 시작하면 "끝났어요"가 창 밑에 계속 남던 것, 12-22)
        if (bannerText != null) {
            if (!text.isNullOrBlank()) { main.removeCallbacks(nextPhrase); shape?.done = false; setSay(text, animate = false) }
            removeSubtitle(); return@ui
        }
        main.removeCallbacks(hideSubtitle)
        if (!text.isNullOrBlank()) main.postDelayed(hideSubtitle, 4000)
        if (text.isNullOrBlank()) { removeSubtitle(); return@ui }
        if (subtitle == null) {
            subtitle = TextView(ctx).apply {
                setTextColor(Color.WHITE); textSize = 16f; typeface = medium; setPadding(dp(20), dp(12), dp(20), dp(12)); gravity = Gravity.CENTER; compoundDrawablePadding = dp(8)
                background = glass(999)
                rise()
            }
            wm.addView(subtitle, lp(LP.WRAP_CONTENT, LP.WRAP_CONTENT, passThrough, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { y = dp(40) })
        }
        subtitle?.text = text
        subtitle?.setCompoundDrawablesRelative(null, null, null, null)
    }

    /** 후보 요소에 노란 테두리(없애려면 null) */
    fun focus(box: Box?) = ui { marksLayer(box != null)?.let { it.focus = box; it.invalidate() }; dropTempMarks() }
    /** 번호 붙은 후보 테두리(①②③). 빈 목록이면 지운다 */
    fun numbered(boxes: List<Box>) = ui { marksLayer(boxes.isNotEmpty())?.let { it.numbered = boxes; it.invalidate() }; dropTempMarks() }

    /** 모델 없이 바로 묻는 길(조작 표시 없음)에서도 테두리를 그릴 수 있게 표시층을 잠깐 만든다 */
    private var tempMarks = false
    private fun marksLayer(need: Boolean): MarksView? {
        if (marks == null && need) {
            marks = MarksView(ctx).also { wm.addView(it, lp(LP.MATCH_PARENT, LP.MATCH_PARENT, passThrough)) }
            tempMarks = true
        }
        return marks
    }
    private fun dropTempMarks() {
        val m = marks ?: return
        if (tempMarks && m.focus == null && m.numbered.isEmpty()) { runCatching { wm.removeView(m) }; marks = null; tempMarks = false }
    }
    fun pointing(x: Int, y: Int, ms: Long) = ui { marks?.point(x, y, ms) }
    fun clearPointing() = ui { marks?.pointAt = null; marks?.invalidate() }

    /** 스크린샷 직전에 잠깐 감춘다(요소 목록·화면에 오버레이가 섞이지 않게). */
    fun setCaptureHidden(hidden: Boolean) = ui {
        // 번호 표시층도 감춘다 → 화면 에이전트 스크린샷에는 사용자용 번호가 들어가지 않는다
        listOf(border, marks, banner, subtitle).forEach { it?.alpha = if (hidden) 0f else 1f }
        // 마우스는 제 스레드에서 — 캡처 전에 확실히 숨도록 잠깐(최대 0.1초) 기다린다
        val latch = java.util.concurrent.CountDownLatch(1)
        onCursor { pointer?.alpha = if (hidden) 0f else 1f; latch.countDown() }
        latch.await(100, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun startWatcher() {
        if (watcher != null) return
        watcher = View(ctx).apply {
            setOnTouchListener { _, e ->
                if (e.action == MotionEvent.ACTION_OUTSIDE) {
                    android.util.Log.w("FST", "바깥 터치 dev=${e.deviceId} src=${e.source} flags=${e.flags} tool=${e.getToolType(0)} 자기동작후=${SystemClock.elapsedRealtime() - gestureUntil}ms prompt=${card != null} xy=${e.rawX},${e.rawY}")
                    // 접근성으로 주입된 터치(FST 자신의 제스처: 장치 -1, 접근성 플래그)는 시간과 상관없이 사용자 터치가 아니다
                    // 좌표가 남아 있으면 FST 자신의 창(PiP·배너·카드)을 건드린 것(다른 앱 창이면 Android 가 좌표를 0 으로 지움) → 작업 화면 터치 아님
                    val ownWindow = e.rawX != 0f || e.rawY != 0f
                    if (!isInjected(e.deviceId, e.flags) && !ownWindow && SystemClock.elapsedRealtime() > gestureUntil && card == null)
                        onUserTouch("장치 ${e.deviceId}, 도구 ${e.getToolType(0)}")
                }
                false
            }
        }
        wm.addView(watcher, lp(1, 1, LP.FLAG_NOT_FOCUSABLE or LP.FLAG_NOT_TOUCH_MODAL or LP.FLAG_WATCH_OUTSIDE_TOUCH))
    }

    private fun stopWatcher() { watcher?.let { runCatching { wm.removeView(it) } }; watcher = null }

    /**
     * 확인 카드: 통합 창이 위로 커지며 묻는다. 버튼·줄을 누르면 onResult(번호, 입력값).
     * small·body 는 무엇에 대한 것인지(앱·상대, 보낼 글). 앞의 rows 개 버튼은 번호 붙은 줄로, 나머지는 아래 버튼으로.
     * input·password 면 창의 입력칸으로 답을 받는다 — 비밀번호는 가려지고 모델을 거치지 않는다.
     */
    fun prompt(title: String, small: String?, body: String, buttons: List<String>, rows: Int = 0, password: Boolean = false, input: Boolean = false,
               image: android.graphics.Bitmap? = null, keyboard: Boolean = true, onResult: (Int, String?) -> Unit) = ui {
        dismissPrompt()
        if (banner == null) { makePanel(); cardOnly = true }
        val panel = banner ?: return@ui
        val typed = password || input
        fun pick(i: Int) {
            val v = if (typed) field?.text?.toString() else null
            if (typed && typing) { stopTyping(); onTypingEnd() }
            dismissPrompt()
            onResult(i, v)
        }
        fun soft(color: String, radius: Int) = GradientDrawable().apply { setColor(Color.parseColor(color)); cornerRadius = dp(radius).toFloat() }
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(2), dp(6), dp(6)) }
        fun under(v: View, top: Int = 10) = box.addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) })
        // 이름 없는 버튼이면 그 주변 그림으로 무엇인지 보여 준다
        image?.let { b -> under(android.widget.ImageView(ctx).apply { setImageBitmap(b); adjustViewBounds = true; maxHeight = dp(120); clipToOutline = true; background = soft("#12FFFFFF", 14) }) }
        if (!small.isNullOrBlank() || body.isNotBlank()) under(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; background = soft("#14FFFFFF", 14); setPadding(dp(13), dp(10), dp(13), dp(11))
            if (!small.isNullOrBlank()) addView(TextView(ctx).apply { text = small; setTextColor(Color.parseColor("#9FB1C1")); textSize = 12.5f; maxLines = 2 })
            if (body.isNotBlank()) addView(TextView(ctx).apply { text = com.johun.ddalkkak.agent.Phrase.keep(body); setTextColor(Color.parseColor("#DCE6EE")); textSize = 14.5f; setLineSpacing(0f, 1.2f); maxLines = 8; ellipsize = android.text.TextUtils.TruncateAt.END })
        })
        for (i in 0 until rows) under(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = soft("#14FFFFFF", 14); setPadding(dp(12), dp(11), dp(12), dp(11))
            addView(TextView(ctx).apply { text = "${i + 1}"; setTextColor(Brand.INK); textSize = 13f; typeface = medium; gravity = Gravity.CENTER; background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Brand.AZURE) } }, LinearLayout.LayoutParams(dp(23), dp(23)).apply { marginEnd = dp(11) })
            addView(TextView(ctx).apply { text = buttons[i]; setTextColor(Color.WHITE); textSize = 14.5f; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
            onRealTap { pick(i) }
        }, if (i == 0) 10 else 6)
        val h = TextView(ctx).apply { setTextColor(Color.parseColor("#7DD3FC")); textSize = 13f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; visibility = View.GONE }
        under(h, 6)
        // 버튼은 줄 너비를 나눠 채운다. 첫 버튼(하겠다는 쪽)이 오른쪽 끝의 하늘색 버튼
        if (!typed && buttons.size > rows) under(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_RTL
            for (i in rows until buttons.size) addView(TextView(ctx).apply {
                val main = i == 0
                text = buttons[i]; textSize = 15f; typeface = medium; gravity = Gravity.CENTER; maxLines = 1
                setTextColor(if (main) Brand.INK else Color.WHITE); setPadding(dp(8), dp(12), dp(8), dp(12))
                background = GradientDrawable().apply { setColor(if (main) Brand.AZURE else Color.parseColor("#1FFFFFFF")); cornerRadius = dp(15).toFloat() }
                onRealTap { pick(i) }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > rows) marginStart = dp(8) })
        })
        if (typed) field?.let { f ->
            answerTo = { v -> dismissPrompt(); onResult(0, v) }
            f.text?.clear()
            f.hint = if (password) "비밀번호" else "말하거나 여기에 답을 써 주세요"
            if (password) f.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        main.removeCallbacks(nextPhrase)
        bannerText?.let { it.animate().cancel(); it.alpha = 1f; it.translationY = 0f; sayBefore = it.text; it.maxLines = 5; it.textSize = 16f; it.text = com.johun.ddalkkak.agent.Phrase.keep(title) }
        shape?.done = false
        expanded = false
        card = box; heard = h
        stopBtn?.visibility = if (typed) View.VISIBLE else View.GONE // 버튼이 있는 카드는 그 버튼으로 그만둔다
        panel.background = glass(opaque = true)
        panel.addView(box, 1)
        layoutPanel()
        box.rise()
        // 듣는 중이면 키보드를 저절로 열지 않는다: 열면 음성이 꺼져 "말하거나 써 주세요"라면서 말을 못 들었다(사용자 12-23). 칸을 누르면 열린다
        if (typed && keyboard && !typing) startTyping()
    }

    /** 정리한 답이 떠 있음(사용자 12-26: 조작으로 끝내지 말고 대화로 답하기). 닫거나 새로 시킬 때까지 남는다 */
    private var answering = false

    /** 답변 창: 통합 창이 커지며 물은 말과 답을 보여 준다. 길면 안에서 밀어 본다. 아래 입력칸으로 이어서 물을 수 있다 */
    fun answer(question: String, text: String, onClose: () -> Unit) = ui {
        dismissPrompt()
        if (banner == null) { makePanel(); cardOnly = true }
        val panel = banner ?: return@ui
        val most = (ctx.resources.displayMetrics.heightPixels * 0.45).toInt()
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), dp(6), dp(4)) }
        box.addView(object : android.widget.ScrollView(ctx) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(most, View.MeasureSpec.AT_MOST))
        }.apply {
            background = GradientDrawable().apply { setColor(Color.parseColor("#14FFFFFF")); cornerRadius = dp(14).toFloat() }
            addView(TextView(ctx).apply { this.text = com.johun.ddalkkak.agent.Phrase.keep(text); setTextColor(Color.parseColor("#E6EEF4")); textSize = 15f; setLineSpacing(0f, 1.3f); setPadding(dp(14), dp(12), dp(14), dp(13)) })
        }, LinearLayout.LayoutParams(-1, -2))
        val h = TextView(ctx).apply { setTextColor(Color.parseColor("#7DD3FC")); textSize = 13f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; visibility = View.GONE }
        box.addView(h, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        box.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            fun key(t: String, start: Int, f: () -> Unit) = addView(TextView(ctx).apply {
                this.text = t; textSize = 14.5f; typeface = medium; gravity = Gravity.CENTER; setTextColor(Color.WHITE); setPadding(dp(8), dp(10), dp(8), dp(10))
                background = GradientDrawable().apply { setColor(Color.parseColor("#1FFFFFFF")); cornerRadius = dp(14).toFloat() }
                onRealTap(f)
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(start) })
            key("복사", 0) { ctx.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("딸깍", text)) }
            key("닫기", 8) { closeAnswer(); onClose() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        main.removeCallbacks(nextPhrase)
        bannerText?.let { it.animate().cancel(); it.alpha = 1f; it.translationY = 0f; sayBefore = com.johun.ddalkkak.agent.Phrase.LISTEN; it.maxLines = 2; it.textSize = 15f; it.text = question }
        shape?.done = true
        expanded = false; answering = true
        card = box; heard = h
        stopBtn?.visibility = View.GONE
        panel.background = glass(opaque = true)
        panel.addView(box, 1)
        layoutPanel()
        box.rise()
    }

    fun closeAnswer() = ui { if (answering) dismissPrompt() }

    /** 듣기가 끝남: 답변 창이 떠 있으면 그 창만 남기고 나머지 표시(테두리·커서·터치 감지)를 걷는다 */
    fun rest() = ui {
        if (!answering || banner == null) { hideOperating(); return@ui }
        border?.stop()
        listOf(border, marks).forEach { v -> v?.let { runCatching { wm.removeView(it) } } }
        border = null; marks = null; goal = null; hearing = false; cardOnly = true
        heard?.visibility = View.GONE // "듣고 있어요"가 남지 않게
        onCursor { pointer?.let { runCatching { wm.removeView(it) } }; pointer = null }
        stopWatcher(); layoutPanel()
    }

    /** 카드가 통합 창 입력칸으로 답을 받는 중이면, 보낸 글을 여기로(모델·일반 명령으로 가지 않는다 — 비밀번호 포함) */
    private var answerTo: ((String) -> Unit)? = null

    fun dismissPrompt() = ui {
        val box = card ?: return@ui
        card = null; heard = null; answering = false
        banner?.let { it.removeView(box); it.background = glass() }
        bannerText?.let { it.maxLines = 2; it.textSize = 15f; it.text = sayBefore } // 답한 뒤 질문이 남아 있지 않게
        stopBtn?.visibility = View.VISIBLE
        if (answerTo != null) {
            answerTo = null
            if (typing) { stopTyping(); onTypingEnd() } // 말로 답했거나 작업이 멈춰 카드가 닫힘 → 열어 둔 키보드도
            field?.apply { text?.clear(); inputType = InputType.TYPE_CLASS_TEXT }
        }
        if (cardOnly) hideOperating() else layoutPanel()
    }

    fun destroy() { hideOperating(); subtitle(null); dismissPrompt(); cursorThread.quitSafely() }

    /** 분석 영역, 탭 위치(잠깐), 누르기 전 가리키기(원 + 남은 시간 호). */
    private class MarksView(ctx: Context) : View(ctx) {
        /** "이거 맞아요?"로 묻는 후보 요소 테두리 */
        var focus: Box? = null
        var numbered: List<Box> = emptyList()
        private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Brand.AZURE; setShadowLayer(8f, 0f, 3f, Color.parseColor("#66000000")) }
        private val badgeTxt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Brand.INK; textSize = 38f; typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD); textAlign = Paint.Align.CENTER }
        private val focusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 6f; color = Brand.AZURE }
        private val focusFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1F38BDF8") }
        var pointAt: Triple<Int, Int, Long>? = null // x, y, 끝나는 시각
        private var pointStart = 0L
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 5f; color = Brand.AZURE }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#5538BDF8") }

        fun point(x: Int, y: Int, ms: Long) { pointStart = SystemClock.uptimeMillis(); pointAt = Triple(x, y, pointStart + ms); invalidate() }

        override fun onDraw(c: Canvas) {
            val now = SystemClock.uptimeMillis()
            if (numbered.isNotEmpty()) {
                val loc = IntArray(2).also(::getLocationOnScreen)
                numbered.forEachIndexed { i, b ->
                    val l = b.l - 8f - loc[0]; val t = b.t - 8f - loc[1]
                    c.drawRoundRect(l, t, b.r + 8f - loc[0], b.b + 8f - loc[1], 24f, 24f, focusFill)
                    c.drawRoundRect(l, t, b.r + 8f - loc[0], b.b + 8f - loc[1], 24f, 24f, focusPaint)
                    c.drawCircle(l + 4f, t + 4f, 30f, badge)
                    c.drawText("${i + 1}", l + 4f, t + 18f, badgeTxt)
                }
            }
            focus?.let { val loc = IntArray(2).also(::getLocationOnScreen); val r = RectF(it.l - 8f - loc[0], it.t - 8f - loc[1], it.r + 8f - loc[0], it.b + 8f - loc[1])
                c.drawRoundRect(r, 24f, 24f, focusFill); c.drawRoundRect(r, 24f, 24f, focusPaint) }
            pointAt?.let { (x, y, end) ->
                val total = (end - pointStart).coerceAtLeast(1)
                val left = ((end - now).coerceAtLeast(0)).toFloat() / total
                c.drawCircle(x.toFloat(), y.toFloat(), 34f, fill)
                c.drawArc(RectF(x - 52f, y - 52f, x + 52f, y + 52f), -90f, 360f * left, false, stroke)
                if (now >= end) pointAt = null
            }
            if (pointAt != null) postInvalidateOnAnimation()
        }
    }
}

/**
 * 화면 가장자리 테두리. 화면 끝까지 채운 띠(바깥 사각형 − 안쪽 둥근 사각형)라 폰의 둥근 모서리에도 빈틈이 없고,
 * 안쪽 곡선은 이 폰의 실제 모서리 반지름(WindowInsets.getRoundedCorner)을 따른다.
 * spin=true 면 빛이 돈다(듣는 중), 아니면 천천히 숨 쉰다(조작 중).
 */
private class EdgeFrameView(ctx: Context, private val density: Float, private val spin: Boolean) : View(ctx) {
    private val colors = intArrayOf(Brand.AZURE, Brand.SKY, Brand.AZURE, Brand.BLUE, Brand.AZURE)
    private val band = Paint(Paint.ANTI_ALIAS_FLAG)
    /** 안쪽 번짐: 흐림 필터(소프트웨어로 매 프레임 전체 화면을 그려 앱 전체 프레임이 61ms 로 끊김, 12-22) 대신 굵기가 다른 선 열둘을 아주 옅게 겹친다 — GPU 로 그린다 */
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val frame = Path()
    private val inner = RectF()
    private val m = android.graphics.Matrix()
    private var t = 0f
    private val thick get() = (if (spin) 3f else 2f) * density
    private val anim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
        duration = if (spin) 2400 else 1800; repeatCount = android.animation.ValueAnimator.INFINITE
        if (!spin) repeatMode = android.animation.ValueAnimator.REVERSE
        interpolator = if (spin) android.view.animation.LinearInterpolator() else android.view.animation.AccelerateDecelerateInterpolator()
        addUpdateListener { t = it.animatedValue as Float; invalidate() }
    }

    init { anim.start() }

    fun stop() = anim.cancel()

    /** 화면 모서리 반지름(px). 모르면 24dp */
    private fun cornerRadius(): Float = rootWindowInsets?.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat()
        ?.takeIf { it > 0 } ?: (24 * density)

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = rebuild()
    override fun onAttachedToWindow() { super.onAttachedToWindow(); rebuild() }

    private fun rebuild() {
        if (width == 0) return
        val shader = android.graphics.SweepGradient(width / 2f, height / 2f, colors, null)
        band.shader = shader; glow.shader = shader
        val r = (cornerRadius() - thick).coerceAtLeast(thick)
        inner.set(thick, thick, width - thick, height - thick)
        frame.reset(); frame.fillType = Path.FillType.EVEN_ODD
        frame.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        frame.addRoundRect(inner, r, r, Path.Direction.CW)
        innerR = r
    }
    private var innerR = 0f

    override fun onDraw(c: Canvas) {
        if (spin) { m.setRotate(t * 360f, width / 2f, height / 2f); band.shader?.setLocalMatrix(m); glow.shader?.setLocalMatrix(m) }
        val base = if (spin) 150 else (70 + 90 * t).toInt()
        for (i in 1..12) { glow.strokeWidth = i * 3.2f * density; glow.alpha = base / 11; c.drawRoundRect(inner, innerR, innerR, glow) }
        c.drawPath(frame, band)
    }
}

/**
 * 오버레이 창 바탕: 위→아래 그라데이션 채움 + 대각선으로 하늘빛이 밝았다 옅어지는 얇은 테두리(왼쪽 위·오른쪽 아래 모서리가 빛남).
 * 반지름이 높이의 반보다 크면 알약 모양.
 */
private class GlassBg(private val r: Float, private val sw: Float, private val top: Int, private val bottom: Int) : android.graphics.drawable.Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = sw }
    private val rect = RectF()

    override fun onBoundsChange(b: android.graphics.Rect) {
        rect.set(b); rect.inset(sw / 2, sw / 2)
        fill.shader = android.graphics.LinearGradient(0f, b.top.toFloat(), 0f, b.bottom.toFloat(), top, bottom, android.graphics.Shader.TileMode.CLAMP)
        edge.shader = android.graphics.LinearGradient(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(),
            intArrayOf(Color.parseColor("#D97DD3FC"), Color.parseColor("#3338BDF8"), Color.parseColor("#1F60A5FA"), Color.parseColor("#B338BDF8")),
            floatArrayOf(0f, 0.35f, 0.65f, 1f), android.graphics.Shader.TileMode.CLAMP)
    }

    override fun draw(c: Canvas) {
        val rr = minOf(r, rect.height() / 2)
        c.drawRoundRect(rect, rr, rr, fill)
        c.drawRoundRect(rect, rr, rr, edge)
    }

    override fun setAlpha(a: Int) { fill.alpha = a; edge.alpha = a }
    override fun setColorFilter(cf: android.graphics.ColorFilter?) { fill.colorFilter = cf; edge.colorFilter = cf }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** 딸깍 색: 하늘·파랑(보라 AI 색은 쓰지 않음), 바탕은 짙은 잉크 */
object Brand {
    val AZURE = Color.parseColor("#38BDF8")
    val SKY = Color.parseColor("#7DD3FC")
    val BLUE = Color.parseColor("#60A5FA")
    val INK = Color.parseColor("#0A1018")
}
