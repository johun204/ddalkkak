package com.johun.ddalkkak.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.johun.ddalkkak.App
import com.johun.ddalkkak.screen.ScreenReader
import com.johun.ddalkkak.screen.ScreenState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** 화면 읽기·제스처·스크린샷·오버레이를 모두 맡는 접근성 서비스 하나. */
class FstAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var instance: FstAccessibilityService? = null
        val connected = MutableStateFlow(false)
        const val NOT_TYPED = "입력하지 못했어요"
    }

    lateinit var overlay: Overlay
    /** 폴드 접힘·회전으로 화면 크기가 바뀔 때마다 증가 → 화면 에이전트가 다시 읽는다. */
    @Volatile var displayVersion = 0
    @Volatile var lastEventAt = 0L

    override fun onServiceConnected() {
        instance = this
        overlay = Overlay(this)
        connected.value = true
        App.get(this).prefs.a11yWasOn = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.packageName != packageName) lastEventAt = SystemClock.elapsedRealtime() // FST 자신의 창 변화는 빼고
    }
    override fun onInterrupt() {}

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        displayVersion++
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        connected.value = false
        runCatching { overlay.destroy() }
        return super.onUnbind(intent)
    }

    fun screenSize(): Pair<Int, Int> = runCatching { getSystemService(WindowManager::class.java).currentWindowMetrics.bounds.let { it.width() to it.height() } }
        .getOrElse { resources.displayMetrics.let { it.widthPixels to it.heightPixels } }

    /** 접근성 스크린샷(화면 녹화 허락 창 없음). 캡처가 막힌 화면(검은 화면)이면 (null, true). */
    suspend fun screenshot(): Pair<Bitmap?, Boolean> {
        overlay.setCaptureHidden(true)
        delay(60)
        try {
            repeat(3) {
                val r = suspendCancellableCoroutine<Result<Bitmap>> { cont ->
                    takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                        override fun onSuccess(s: ScreenshotResult) {
                            val hw = Bitmap.wrapHardwareBuffer(s.hardwareBuffer, s.colorSpace)
                            val b = hw?.copy(Bitmap.Config.ARGB_8888, false)
                            s.hardwareBuffer.close()
                            cont.resume(if (b != null) Result.success(b) else Result.failure(IllegalStateException("변환 실패")))
                        }
                        override fun onFailure(code: Int) { cont.resume(Result.failure(IllegalStateException("$code"))) }
                    })
                }
                r.getOrNull()?.let { b -> return if (isBlack(b)) null to true else b to false }
                if (r.exceptionOrNull()?.message == "$ERROR_TAKE_SCREENSHOT_SECURE_WINDOW") return null to true
                delay(400) // 호출 간격 제한
            }
            return null to false
        } finally {
            overlay.setCaptureHidden(false)
        }
    }

    private fun isBlack(b: Bitmap): Boolean {
        val s = Bitmap.createScaledBitmap(b, 8, 8, true)
        val px = IntArray(64).also { s.getPixels(it, 0, 8, 0, 0, 8, 8) }
        return px.all { (it shr 16 and 255) < 10 && (it shr 8 and 255) < 10 && (it and 255) < 10 }
    }

    suspend fun readScreen(withShot: Boolean): ScreenState {
        val t0 = System.currentTimeMillis()
        val (w, h) = screenSize()
        val (shot, blocked) = if (withShot) screenshot() else null to false
        return ScreenReader.read(this, packageName, w, h, shot, blocked, t0)
    }

    // ---- 제스처 ----
    suspend fun gesture(g: GestureDescription, totalMs: Long): Boolean {
        overlay.markOwnAction(totalMs + 1200)
        overlay.bannerPassThrough(true)
        delay(60) // 창 플래그가 입력 시스템에 반영될 시간(커서가 움직이는 동안 이미 켜 둠 — aim)
        try { return dispatch(g) } finally { overlay.bannerPassThrough(false) }
    }

    private suspend fun dispatch(g: GestureDescription): Boolean {
        return suspendCancellableCoroutine { cont ->
            val ok = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                override fun onCancelled(d: GestureDescription?) { if (cont.isActive) cont.resume(false) }
            }, null)
            if (!ok && cont.isActive) cont.resume(false)
        }
    }

    private fun stroke(path: Path, start: Long, dur: Long, cont: Boolean = false) = GestureDescription.StrokeDescription(path, start, dur, cont)
    private fun pt(x: Int, y: Int) = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
    private fun line(x1: Int, y1: Int, x2: Int, y2: Int) = Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }

    // 누르기·끌기 전에 작은 마우스가 그 자리로 미끄러져 간다(이전 자리에서 직선, 가속·감속 — 사용자 12-22)
    /** 커서를 옮기는 동안 미리 통합 창을 터치 통과로: 누르는 순간에 바꾸면 늦어, 계산기 숫자 대신 그 위 통합 창 입력칸이 눌렸다(12-22) */
    private suspend fun aim(x: Int, y: Int) {
        overlay.bannerPassThrough(true)
        try { overlay.moveCursor(x, y) } catch (e: Throwable) { overlay.bannerPassThrough(false); throw e }
    }
    suspend fun tap(x: Int, y: Int): Boolean { aim(x, y); overlay.cursorClick(); return gesture(GestureDescription.Builder().addStroke(stroke(pt(x, y), 0, 60)).build(), 60) }
    /** 두 번 누르기(좋아요·확대): 한 제스처에 0.15초 간격 두 번 — 따로 보내면 사이가 길어 두 번 누르기로 안 잡힌다 */
    suspend fun doubleTap(x: Int, y: Int): Boolean {
        aim(x, y); overlay.cursorClick()
        return gesture(GestureDescription.Builder().addStroke(stroke(pt(x, y), 0, 50)).addStroke(stroke(pt(x, y), 150, 50)).build(), 200)
    }
    suspend fun longPress(x: Int, y: Int): Boolean { aim(x, y); overlay.cursorClick(900); return gesture(GestureDescription.Builder().addStroke(stroke(pt(x, y), 0, 900)).build(), 900) }
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long = 350): Boolean {
        aim(x1, y1); overlay.dragCursor(x2, y2, ms)
        return gesture(GestureDescription.Builder().addStroke(stroke(line(x1, y1, x2, y2), 0, ms)).build(), ms)
    }

    /** 입력칸 같은 대상(노드)으로 마우스만 옮긴다 */
    suspend fun cursorTo(n: AccessibilityNodeInfo) {
        val r = android.graphics.Rect().also(n::getBoundsInScreen)
        if (!r.isEmpty) overlay.moveCursor(r.centerX(), r.centerY())
    }

    /** 여러 점을 잇는 한 번의 끌기(잠금 패턴) */
    suspend fun trace(pts: List<Pair<Int, Int>>, ms: Long): Boolean {
        val path = Path().apply { pts.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x.toFloat(), y.toFloat()) else lineTo(x.toFloat(), y.toFloat()) } }
        return gesture(GestureDescription.Builder().addStroke(stroke(path, 0, ms)).build(), ms)
    }

    private val BACK_LABELS = listOf("뒤로", "뒤로 가기", "뒤로가기", "Back", "Navigate up", "상위 메뉴로 이동", "위로 이동")

    fun global(a: Int): Boolean { overlay.markOwnAction(2000); return performGlobalAction(a) }

    /*
     * 홈·뒤로: 삼성 SystemUI 가 등록한 시스템 동작이 끊기면(오래 켜 둔 폰, logcat "canceled PendingIntent for global action")
     * performGlobalAction 이 false 를 준다(실기기 12-20). 그때 홈은 런처를 직접 열고, 뒤로는 왼쪽 가장자리에서 미는 제스처로.
     */
    fun home(): Boolean = global(GLOBAL_ACTION_HOME) || runCatching {
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    }.getOrDefault(false)

    /**
     * 뒤로: 시스템 뒤로 → 잠깐 뒤 한 번 더 → 화면의 '뒤로' 버튼(3버튼 내비게이션 바 먼저, 다음 앱의 '상위 메뉴로 이동').
     * 가장자리 스와이프는 쓰지 않는다(제스처 내비게이션을 안 쓰는 폰이 있음, 사용자 12-21).
     */
    suspend fun back(): Boolean {
        if (global(GLOBAL_ACTION_BACK)) return true
        delay(300)
        if (global(GLOBAL_ACTION_BACK)) return true
        val nodes = windows.sortedByDescending { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM }
            .mapNotNull { it.root }.flatMap { all(it) }
        val btn = nodes.firstOrNull { n -> (n.isClickable || n.parent?.isClickable == true) && BACK_LABELS.any { l -> label(n).equals(l, true) } }
            ?: return false
        return clickNode(if (btn.isClickable) btn else btn.parent)
    }

    private fun label(n: AccessibilityNodeInfo) = (n.contentDescription?.toString()?.takeIf { it.isNotBlank() } ?: n.text?.toString().orEmpty()).trim()
    private fun all(n: AccessibilityNodeInfo, d: Int = 0): List<AccessibilityNodeInfo> =
        if (d > 40) emptyList() else listOf(n) + (0 until n.childCount).mapNotNull { n.getChild(it) }.flatMap { all(it, d + 1) }

    fun setText(n: AccessibilityNodeInfo, text: String): Boolean {
        overlay.markOwnAction(1200)
        n.refresh()
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** 다른 앱의 입력칸에 커서가 있어 키보드처럼 글을 넣을 수 있음(딸깍 자신의 입력칸은 뺀다) */
    fun imeReady() = inputMethod?.let { it.currentInputStarted && it.currentInputConnection != null && it.currentInputEditorInfo?.packageName != packageName } == true

    /** 키보드는 붙어 있는데 어느 칸인지 앱이 알려 주지 않음(웹페이지 안 입력칸) */
    fun imeOnly() = imeReady() && focusedInput() == null

    /** 커서가 있는 칸에 키보드처럼 글을 넣는다(있던 글은 바꾼다). 안 들어갔으면 [NOT_TYPED], 넣지 않았으면 이유, 성공이면 null */
    suspend fun imeType(text: String, enter: Boolean, secret: Boolean): String? {
        val im = inputMethod ?: return NOT_TYPED
        val c = im.currentInputConnection ?: return NOT_TYPED
        val kind = (im.currentInputEditorInfo?.inputType ?: 0) and android.text.InputType.TYPE_MASK_VARIATION
        if (!secret && kind in setOf(android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD, android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)) return "비밀번호 칸이라 넣지 않았어요. 사용자가 직접 넣어야 해요"
        overlay.markOwnAction(1500)
        c.performContextMenuAction(android.R.id.selectAll)
        c.commitText(text, 1, null)
        delay(250) // 페이지가 글을 받아들일 시간(검색 제안 등)
        // 커서 앞 글을 읽을 수 있으면 정말 들어갔는지 본다(비밀번호는 읽지 않는다)
        if (!secret) c.getSurroundingText(text.length + 20, 0, 0)?.let { if (!it.text.contains(text.takeLast(20))) return NOT_TYPED }
        if (enter) {
            val act = (im.currentInputEditorInfo?.imeOptions ?: 0) and android.view.inputmethod.EditorInfo.IME_MASK_ACTION
            if (act > android.view.inputmethod.EditorInfo.IME_ACTION_NONE) c.performEditorAction(act)
            else for (d in listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP)) c.sendKeyEvent(android.view.KeyEvent(d, android.view.KeyEvent.KEYCODE_ENTER))
        }
        return null
    }

    /** 입력칸에서 엔터(검색·전송 키) */
    fun imeEnter(n: AccessibilityNodeInfo): Boolean {
        overlay.markOwnAction(1500)
        n.refresh()
        return n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    /**
     * 동작 뒤 화면이 자리 잡을 때까지: 다른 앱의 접근성 이벤트가 quietMs 동안 없으면 끝(최소 minMs, 최대 maxMs).
     * 고정 1.5초 대기를 대신한다. 영상처럼 계속 바뀌는 화면은 maxMs 에서 끝난다.
     */
    suspend fun settle(minMs: Long = 200, quietMs: Long = App.get(this).prefs.settleQuietMs, maxMs: Long = 2000): Long {
        val t0 = SystemClock.elapsedRealtime()
        delay(minMs)
        while (true) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastEventAt >= quietMs || now - t0 >= maxMs) return now - t0
            delay(50)
        }
    }

    /**
     * (x,y) 를 시스템 창(헤드업 알림·알림창 등, 시스템 UI)이 덮고 있으면 그 영역. 누를 앱이 맨 위면 null.
     * FST 자신의 창·키보드·접근성 오버레이는 덮개로 치지 않는다(PiP 는 실행기가 따로 피함).
     */
    fun coverAt(x: Int, y: Int, targetPkg: String?): android.graphics.Rect? {
        val ws = runCatching { windows }.getOrDefault(emptyList()).sortedByDescending { it.layer }
        for (w in ws) {
            val r = android.graphics.Rect().also { w.getBoundsInScreen(it) }
            if (!r.contains(x, y)) continue
            if (w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
                w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
            val p = w.root?.packageName?.toString() ?: continue
            if (p == packageName) continue
            return if (p == "com.android.systemui" && p != targetPkg) r else null
        }
        return null
    }

    /** 작은 창(PiP)을 가까운 화면 옆으로 밀어 숨긴다: 안쪽 가장자리를 잡고 화면 끝까지 끌면 살짝만 걸쳐 남는다(영상은 계속, 누르면 다시 나옴) */
    suspend fun stashPip(b: com.johun.ddalkkak.screen.Box, w: Int): Boolean =
        if (b.cx >= w / 2) swipe(b.l + 36, b.cy, w - 2, b.cy, 600) else swipe(b.r - 36, b.cy, 2, b.cy, 600)

    private val audio by lazy { getSystemService(android.media.AudioManager::class.java) }
    /** 이어폰 버튼처럼 재생 신호 보내기(화면 버튼이 사라져도 된다) */
    fun media(what: String) {
        val code = when (what) { "pause" -> android.view.KeyEvent.KEYCODE_MEDIA_PAUSE; "next" -> android.view.KeyEvent.KEYCODE_MEDIA_NEXT; "prev" -> android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS; else -> android.view.KeyEvent.KEYCODE_MEDIA_PLAY }
        audio.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code))
    }
    /** 지금 소리가 재생되는지(멈췄는지 확인용) */
    fun playing() = audio.isMusicActive

    /** 지금 입력 초점이 있는 칸 */
    fun focusedInput(): AccessibilityNodeInfo? = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable && it.packageName != packageName }

    /** 노드 클릭(가려진 대상용). 클릭 가능한 조상까지 올라간다. */
    fun clickNode(n: AccessibilityNodeInfo, long: Boolean = false): Boolean {
        overlay.markOwnAction(1500)
        var cur: AccessibilityNodeInfo? = n
        val act = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        repeat(5) {
            val c = cur ?: return false
            if ((if (long) c.isLongClickable else c.isClickable) && c.performAction(act)) return true
            cur = c.parent
        }
        return false
    }

    fun scrollNode(n: AccessibilityNodeInfo, forward: Boolean): Boolean {
        overlay.markOwnAction(1200)
        return n.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    }

    /** 앱 이름으로 실행할 앱 찾기. (패키지, 이름) */
    fun resolveApp(name: String): Pair<String, String>? = AppResolver.resolve(this, name)

    /** 설정 바로가기(Plan.SETTINGS 키) — 설정 안을 헤매지 않고 그 화면부터 */
    fun browsers(): List<String> = packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE), android.content.pm.PackageManager.MATCH_ALL).map { it.activityInfo.packageName }

    /** 웹 주소를 바로 연다: 지금 앱이 브라우저면 그 앱에서, 아니면 기본 브라우저에서. 같은 탭을 다시 쓰게 해 탭이 쌓이지 않게 한다 */
    fun openUrl(url: String, pkg: String?): Boolean {
        overlay.markOwnAction(2500)
        val uri = android.net.Uri.parse(if (url.startsWith("http")) url else "https://$url")
        fun go(p: String?) = runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(p).putExtra(android.provider.Browser.EXTRA_APPLICATION_ID, packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        return (pkg != null && pkg in browsers() && go(pkg)) || go(packageManager.resolveActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com")), 0)?.activityInfo?.packageName) || go(null)
    }

    fun openSetting(key: String): Boolean {
        overlay.markOwnAction(2500)
        val action = com.johun.ddalkkak.agent.Plan.SETTINGS[key]?.first ?: return false
        // 같은 화면을 여는 앱이 여럿이면 고르는 창이 뜬다(저장공간, 12-23) → 설정 앱으로 먼저
        return runCatching { startActivity(Intent(action).setPackage("com.android.settings").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)); true }
            .recoverCatching { startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)); true }
            .recoverCatching { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }
            .getOrDefault(false)
    }

    /** fresh 면 지난번 보던 화면이 아니라 앱 첫 화면부터(설정이 '무선 디버깅' 화면에서 열려 헤매던 것, 실기기 12-20) */
    fun launch(pkg: String, fresh: Boolean = false): Boolean {
        overlay.markOwnAction(2500)
        val i = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or (if (fresh) Intent.FLAG_ACTIVITY_CLEAR_TASK else Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)))
        return true
    }
}
