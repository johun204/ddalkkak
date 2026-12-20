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
        fun isInjected(deviceId: Int, flags: Int) = deviceId < 0 || (flags and FLAG_IS_ACCESSIBILITY_EVENT) != 0
    }

    fun markOwnAction(ms: Long) { gestureUntil = maxOf(gestureUntil, SystemClock.elapsedRealtime() + ms) }
    fun ownActionRecent() = SystemClock.elapsedRealtime() < gestureUntil

    private var border: EdgeFrameView? = null
    private var banner: LinearLayout? = null
    private var bannerText: TextView? = null
    private var marks: MarksView? = null
    private var subtitle: TextView? = null
    private var watcher: View? = null
    private var prompt: View? = null
    private var labels: LabelsView? = null
    private var glow: EdgeFrameView? = null
    private val hideLabels = Runnable { hideMarkLabels() }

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
        if (banner == null) {
            val dot = View(ctx).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Brand.AZURE) }
                layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(10) }
            }
            val tv = TextView(ctx).apply { setTextColor(Color.WHITE); textSize = 13f; maxLines = 2; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
            val stop = TextView(ctx).apply {
                text = "멈춤"; setTextColor(Color.WHITE); textSize = 13f; paint.isFakeBoldText = true
                setPadding(dp(14), dp(6), dp(14), dp(6))
                background = GradientDrawable().apply { setColor(Color.parseColor("#33FFFFFF")); cornerRadius = dp(999).toFloat() }
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) }
            }
            banner = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(8), dp(8), dp(8))
                background = GradientDrawable().apply { setColor(Color.parseColor("#EB0A1018")); cornerRadius = dp(999).toFloat(); setStroke(dp(1), Color.parseColor("#4038BDF8")) }
                elevation = dp(6).toFloat()
                addView(dot); addView(tv); addView(stop)
                // 배너(테두리 상단) 탭 = 즉시 중단. 단 FST 자신의 제스처가 배너에 맞은 것이면 무시
                setOnClickListener { if (!ownActionRecent()) onStopTap() }
            }
            bannerText = tv
            wm.addView(banner, lp(LP.MATCH_PARENT, LP.WRAP_CONTENT, LP.FLAG_NOT_FOCUSABLE, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { y = dp(36); width = (ctx.resources.displayMetrics.widthPixels * 0.92).toInt() })
        }
        startWatcher()
    }

    fun banner(text: String) = ui { bannerText?.text = text }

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
        listOf(border, marks, banner).forEach { v -> v?.let { runCatching { wm.removeView(it) } } }
        border = null; marks = null; banner = null; bannerText = null
        stopWatcher()
    }

    /** 음성 모드에서 배너만(목표 없이) 보여 줄 때. */
    fun showVoiceBanner(text: String) { showOperating(); banner(text); ui { border?.visibility = View.GONE } }

    /** 음성을 듣는 동안 화면 테두리를 따라 도는 빛(빅스비·제미나이의 듣는 중 표시처럼). 터치는 그대로 통과. */
    fun listening(on: Boolean) = ui {
        if (on && glow == null) {
            glow = EdgeFrameView(ctx, density, spin = true).also { wm.addView(it, lp(LP.MATCH_PARENT, LP.MATCH_PARENT, passThrough)) }
        } else if (!on) {
            glow?.let { it.stop(); runCatching { wm.removeView(it) } }
            glow = null
        }
    }

    private val hideSubtitle: Runnable = Runnable { subtitle(null) }

    /** 자막. 4초 뒤 저절로 사라진다(결과 '확인 필요: 취소했어요'가 계속 떠 있던 것) */
    fun subtitle(text: String?): Unit = ui {
        main.removeCallbacks(hideSubtitle)
        if (!text.isNullOrBlank()) main.postDelayed(hideSubtitle, 4000)
        if (text.isNullOrBlank()) { subtitle?.let { runCatching { wm.removeView(it) } }; subtitle = null; return@ui }
        if (subtitle == null) {
            subtitle = TextView(ctx).apply {
                setTextColor(Color.WHITE); textSize = 17f; setPadding(dp(16), dp(10), dp(16), dp(10)); gravity = Gravity.CENTER
                background = GradientDrawable().apply { setColor(Color.parseColor("#CC000000")); cornerRadius = dp(14).toFloat() }
            }
            wm.addView(subtitle, lp(LP.WRAP_CONTENT, LP.WRAP_CONTENT, passThrough, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { y = dp(120) })
        }
        subtitle?.text = text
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
    fun tapMark(x: Int, y: Int) = ui { marks?.tap(x, y) }
    fun pointing(x: Int, y: Int, ms: Long) = ui { marks?.point(x, y, ms) }
    fun clearPointing() = ui { marks?.pointAt = null; marks?.invalidate() }

    /** 스크린샷 직전에 잠깐 감춘다(요소 목록·화면에 오버레이가 섞이지 않게). */
    fun setCaptureHidden(hidden: Boolean) = ui {
        // 번호 표시층도 감춘다 → 화면 에이전트 스크린샷에는 사용자용 번호가 들어가지 않는다
        listOf(border, marks, banner, subtitle, prompt, labels).forEach { it?.alpha = if (hidden) 0f else 1f }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun startWatcher() {
        if (watcher != null) return
        watcher = View(ctx).apply {
            setOnTouchListener { _, e ->
                if (e.action == MotionEvent.ACTION_OUTSIDE) {
                    android.util.Log.w("FST", "바깥 터치 dev=${e.deviceId} src=${e.source} flags=${e.flags} tool=${e.getToolType(0)} 자기동작후=${SystemClock.elapsedRealtime() - gestureUntil}ms prompt=${prompt != null} xy=${e.rawX},${e.rawY}")
                    // 접근성으로 주입된 터치(FST 자신의 제스처: 장치 -1, 접근성 플래그)는 시간과 상관없이 사용자 터치가 아니다
                    // 좌표가 남아 있으면 FST 자신의 창(PiP·배너·카드)을 건드린 것(다른 앱 창이면 Android 가 좌표를 0 으로 지움) → 작업 화면 터치 아님
                    val ownWindow = e.rawX != 0f || e.rawY != 0f
                    if (!isInjected(e.deviceId, e.flags) && !ownWindow && SystemClock.elapsedRealtime() > gestureUntil && prompt == null)
                        onUserTouch("장치 ${e.deviceId}, 도구 ${e.getToolType(0)}")
                }
                false
            }
        }
        wm.addView(watcher, lp(1, 1, LP.FLAG_NOT_FOCUSABLE or LP.FLAG_NOT_TOUCH_MODAL or LP.FLAG_WATCH_OUTSIDE_TOUCH))
    }

    private fun stopWatcher() { watcher?.let { runCatching { wm.removeView(it) } }; watcher = null }

    /**
     * 확인 카드. 버튼을 누르면 onResult(버튼 번호, 비밀번호 입력값).
     * password=true 면 가려진 입력칸을 띄운다 — 값은 모델을 거치지 않고 바로 대상 칸에 넣는다.
     */
    fun prompt(title: String, body: String, buttons: List<String>, password: Boolean = false, input: Boolean = false,
               image: android.graphics.Bitmap? = null, onResult: (Int, String?) -> Unit) = ui {
        dismissPrompt()
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(12))
            background = GradientDrawable().apply { setColor(Color.parseColor("#F50A1018")); cornerRadius = dp(24).toFloat(); setStroke(dp(1), Color.parseColor("#3338BDF8")) }
        }
        box.addView(TextView(ctx).apply { text = title; setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true })
        // 누를 대상 미리보기(버튼 주변 크롭). 캡처가 막힌 화면이면 이름만.
        image?.let { b ->
            box.addView(android.widget.ImageView(ctx).apply {
                setImageBitmap(b); adjustViewBounds = true; maxHeight = dp(140)
                setPadding(0, dp(8), 0, dp(4))
            })
        }
        if (body.isNotBlank()) box.addView(TextView(ctx).apply { text = body; setTextColor(Color.parseColor("#DDDDDD")); textSize = 14f; setPadding(0, dp(6), 0, dp(6)); maxLines = 8 })
        val pw = if (password || input) EditText(ctx).apply {
            inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT
            setTextColor(Color.WHITE); hint = if (password) "비밀번호" else "답"; setHintTextColor(Color.GRAY)
            box.addView(this)
        } else null
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        buttons.forEachIndexed { i, label ->
            // 첫 버튼이 주 버튼(하늘색 채움), 나머지는 옅은 알약
            row.addView(TextView(ctx).apply {
                text = label; textSize = 15f; paint.isFakeBoldText = true; gravity = Gravity.CENTER
                setTextColor(if (i == 0) Brand.INK else Color.WHITE)
                setPadding(dp(18), dp(10), dp(18), dp(10))
                background = GradientDrawable().apply { setColor(if (i == 0) Brand.AZURE else Color.parseColor("#26FFFFFF")); cornerRadius = dp(999).toFloat() }
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8); topMargin = dp(8) }
                isClickable = true
                setOnClickListener {
                    val v = pw?.text?.toString()
                    pw?.text?.clear()
                    dismissPrompt()
                    onResult(i, v)
                }
            })
        }
        box.addView(row)
        prompt = FrameLayout(ctx).apply { addView(box); setPadding(dp(12), 0, dp(12), 0) }
        val focus = password || input
        val flags = if (focus) 0 else LP.FLAG_NOT_FOCUSABLE
        wm.addView(prompt, lp(LP.MATCH_PARENT, LP.WRAP_CONTENT, flags or LP.FLAG_NOT_TOUCH_MODAL, Gravity.BOTTOM).apply {
            y = dp(48)
            if (focus) softInputMode = LP.SOFT_INPUT_STATE_VISIBLE or LP.SOFT_INPUT_ADJUST_RESIZE
        })
        pw?.requestFocus()
    }

    fun dismissPrompt() = ui { prompt?.let { runCatching { wm.removeView(it) } }; prompt = null }

    /** "번호 보여줘": 요소 번호를 띄운다(터치 통과). ms 뒤 자동으로 사라진다. */
    fun showMarkLabels(items: List<Pair<Int, Box>>, ms: Long) = ui {
        if (labels == null) {
            labels = LabelsView(ctx)
            wm.addView(labels, lp(LP.MATCH_PARENT, LP.MATCH_PARENT, passThrough))
        }
        labels!!.items = items
        labels!!.invalidate()
        main.removeCallbacks(hideLabels)
        main.postDelayed(hideLabels, ms)
    }

    fun hideMarkLabels() = ui { labels?.let { runCatching { wm.removeView(it) } }; labels = null }

    fun destroy() { hideOperating(); subtitle(null); dismissPrompt(); hideMarkLabels() }

    /** 사용자에게 보여 주는 번호표 */
    private class LabelsView(ctx: Context) : View(ctx) {
        var items: List<Pair<Int, Box>> = emptyList()
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E6FFB300") }
        private val line = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.parseColor("#CCFFB300") }
        private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 34f; isFakeBoldText = true }
        override fun onDraw(c: Canvas) {
            val loc = IntArray(2).also(::getLocationOnScreen) // 화면 좌표 → 이 창 좌표
            for ((n, b) in items) {
                val l = (b.l - loc[0]).toFloat(); val t = (b.t - loc[1]).toFloat()
                c.drawRect(l, t, (b.r - loc[0]).toFloat(), (b.b - loc[1]).toFloat(), line)
                val w = txt.measureText("$n") + 16
                c.drawRoundRect(RectF(l, t, l + w, t + 42), 10f, 10f, bg)
                c.drawText("$n", l + 8, t + 33, txt)
            }
        }
    }

    /** 분석 영역, 탭 위치(잠깐), 누르기 전 가리키기(원 + 남은 시간 호). */
    private class MarksView(ctx: Context) : View(ctx) {
        /** "이거 맞아요?"로 묻는 후보 요소 테두리 */
        var focus: Box? = null
        var numbered: List<Box> = emptyList()
        private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFD600") }
        private val badgeTxt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 40f; isFakeBoldText = true; textAlign = Paint.Align.CENTER }
        private val focusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 10f; color = Color.parseColor("#FFD600") }
        var pointAt: Triple<Int, Int, Long>? = null // x, y, 끝나는 시각
        private var pointStart = 0L
        private val taps = ArrayDeque<Triple<Int, Int, Long>>()
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 5f; color = Brand.AZURE }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#5538BDF8") }

        fun tap(x: Int, y: Int) { taps += Triple(x, y, SystemClock.uptimeMillis() + 600); invalidate() }
        fun point(x: Int, y: Int, ms: Long) { pointStart = SystemClock.uptimeMillis(); pointAt = Triple(x, y, pointStart + ms); invalidate() }

        override fun onDraw(c: Canvas) {
            val now = SystemClock.uptimeMillis()
            if (numbered.isNotEmpty()) {
                val loc = IntArray(2).also(::getLocationOnScreen)
                numbered.forEachIndexed { i, b ->
                    val l = b.l - 8f - loc[0]; val t = b.t - 8f - loc[1]
                    c.drawRoundRect(l, t, b.r + 8f - loc[0], b.b + 8f - loc[1], 18f, 18f, focusPaint)
                    c.drawCircle(l + 4f, t + 4f, 30f, badge)
                    c.drawText("${i + 1}", l + 4f, t + 18f, badgeTxt)
                }
            }
            focus?.let { val loc = IntArray(2).also(::getLocationOnScreen); c.drawRoundRect(it.l - 8f - loc[0], it.t - 8f - loc[1], it.r + 8f - loc[0], it.b + 8f - loc[1], 18f, 18f, focusPaint) }
            while (taps.isNotEmpty() && taps.first().third < now) taps.removeFirst()
            taps.forEach { (x, y, end) ->
                val k = (end - now) / 600f
                c.drawCircle(x.toFloat(), y.toFloat(), 40f + (1 - k) * 40f, fill)
            }
            pointAt?.let { (x, y, end) ->
                val total = (end - pointStart).coerceAtLeast(1)
                val left = ((end - now).coerceAtLeast(0)).toFloat() / total
                c.drawCircle(x.toFloat(), y.toFloat(), 34f, fill)
                c.drawArc(RectF(x - 52f, y - 52f, x + 52f, y + 52f), -90f, 360f * left, false, stroke)
                if (now >= end) pointAt = null
            }
            if (taps.isNotEmpty() || pointAt != null) postInvalidateOnAnimation()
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
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 12 * density
        maskFilter = android.graphics.BlurMaskFilter(12 * density, android.graphics.BlurMaskFilter.Blur.NORMAL) }
    private val frame = Path()
    private val inner = RectF()
    private val m = android.graphics.Matrix()
    private var t = 0f
    private val thick get() = (if (spin) 5f else 4f) * density
    private val anim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
        duration = if (spin) 2400 else 1800; repeatCount = android.animation.ValueAnimator.INFINITE
        if (!spin) repeatMode = android.animation.ValueAnimator.REVERSE
        interpolator = if (spin) android.view.animation.LinearInterpolator() else android.view.animation.AccelerateDecelerateInterpolator()
        addUpdateListener { t = it.animatedValue as Float; invalidate() }
    }

    init { setLayerType(LAYER_TYPE_SOFTWARE, null); anim.start() }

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
        glow.alpha = if (spin) 150 else (70 + 90 * t).toInt()
        c.drawRoundRect(inner, innerR, innerR, glow)
        c.drawPath(frame, band)
    }
}

/** 딸깍 색: 하늘·파랑(보라 AI 색은 쓰지 않음), 바탕은 짙은 잉크 */
object Brand {
    val AZURE = Color.parseColor("#38BDF8")
    val SKY = Color.parseColor("#7DD3FC")
    val BLUE = Color.parseColor("#60A5FA")
    val INK = Color.parseColor("#0A1018")
}
