package com.johun.fst.service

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
import com.johun.fst.App
import com.johun.fst.screen.ScreenReader
import com.johun.fst.screen.ScreenState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** 화면 읽기·제스처·스크린샷·오버레이를 모두 맡는 접근성 서비스 하나. */
class FstAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var instance: FstAccessibilityService? = null
        val connected = MutableStateFlow(false)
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
        delay(40) // 창 플래그가 입력 시스템에 반영될 시간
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

    suspend fun tap(x: Int, y: Int) = run { overlay.tapMark(x, y); gesture(GestureDescription.Builder().addStroke(stroke(pt(x, y), 0, 60)).build(), 60) }
    suspend fun longPress(x: Int, y: Int) = run { overlay.tapMark(x, y); gesture(GestureDescription.Builder().addStroke(stroke(pt(x, y), 0, 900)).build(), 900) }
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long = 350) = gesture(GestureDescription.Builder().addStroke(stroke(line(x1, y1, x2, y2), 0, ms)).build(), ms)

    /** 끌기: 길게 눌러 잡은 뒤 옮긴다. */
    suspend fun drag(x1: Int, y1: Int, x2: Int, y2: Int): Boolean {
        val hold = stroke(pt(x1, y1), 0, 700, true)
        if (!gesture(GestureDescription.Builder().addStroke(hold).build(), 700)) return false
        return gesture(GestureDescription.Builder().addStroke(hold.continueStroke(line(x1, y1, x2, y2), 0, 600, false)).build(), 600)
    }

    /** 핀치 줌: out = 벌리기(확대). */
    suspend fun pinch(cx: Int, cy: Int, out: Boolean): Boolean {
        val near = 60; val far = 360
        val (a, b) = if (out) near to far else far to near
        return gesture(GestureDescription.Builder()
            .addStroke(stroke(line(cx - a, cy - a, cx - b, cy - b), 0, 450))
            .addStroke(stroke(line(cx + a, cy + a, cx + b, cy + b), 0, 450)).build(), 450)
    }

    fun global(a: Int): Boolean { overlay.markOwnAction(2000); return performGlobalAction(a) }

    fun setText(n: AccessibilityNodeInfo, text: String): Boolean {
        overlay.markOwnAction(1200)
        n.refresh()
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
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
    fun goalApp(goal: String) = AppResolver.goalApp(AppResolver.installed(this), goal)

    fun launch(pkg: String): Boolean {
        overlay.markOwnAction(2500)
        val i = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        return true
    }
}
