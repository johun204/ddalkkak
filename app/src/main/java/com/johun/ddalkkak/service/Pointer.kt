package com.johun.ddalkkak.service

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.hypot
import kotlin.random.Random

/**
 * 딸깍의 작은 마우스(화면 전체 창, 터치 통과). 누르기 전에 이전 자리에서 목표까지 직선으로 가속·감속하며 미끄러져 가고,
 * 누른 뒤에도 그 자리에 남는다(사용자 12-22). 화살표 끝(뾰족한 곳)이 누르는 점이다.
 * 부드럽게: 커서는 미리 그린 그림 한 장이고 위치(translation)만 바꾼다 — 렌더 스레드가 화면 주사율대로 그린다(예전엔 매 프레임 전체를 다시 그려 끊김).
 */
class PointerView(ctx: Context, private val density: Float) : FrameLayout(ctx) {
    /** 지금 화살표 끝 위치(화면 좌표). 처음엔 아직 안 보임 */
    var px = Float.NaN; private set
    var py = Float.NaN; private set
    private val margin = 6 * density // 그림 안에서 화살표 끝까지(그림자 자리)
    private val img = ImageView(ctx).apply { setImageBitmap(cursorBitmap(density)); alpha = 0f }
    private val ripple = View(ctx).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke((3 * density).toInt(), Brand.AZURE) }
        alpha = 0f
    }
    private val rippleSize = (44 * density).toInt()

    init {
        addView(ripple, LayoutParams(rippleSize, rippleSize))
        addView(img, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    private fun origin(): IntArray = IntArray(2).also(::getLocationOnScreen)

    /** 이동 시간: 가까우면 짧게, 멀면 길게(0.22~0.6초) */
    fun moveMs(tx: Float, ty: Float): Long = if (px.isNaN()) 280 else (220 + hypot(tx - px, ty - py) / density * 0.9f).toLong().coerceIn(220, 600)

    /** (tx,ty)로 직선 이동. 가속·감속(처음 천천히 → 빨라짐 → 도착 때 느려짐). 끝나면 onEnd */
    fun moveTo(tx: Float, ty: Float, ms: Long = moveMs(tx, ty), linear: Boolean = false, onEnd: () -> Unit = {}) {
        val o = origin()
        if (px.isNaN()) { // 처음 나타날 때는 화면 가운데 아래쪽에서 출발
            px = width / 2f + o[0]; py = height * 0.6f + o[1]
            img.translationX = px - o[0] - margin; img.translationY = py - o[1] - margin
        }
        img.animate().cancel()
        img.animate().alpha(1f) // 처음엔 움직이며 나타난다(따로 띄우면 바로 아래 cancel 에 지워져 안 보이던 것)
            .translationX(tx - o[0] - margin).translationY(ty - o[1] - margin)
            .setDuration(ms).setInterpolator(if (linear) LinearInterpolator() else AccelerateDecelerateInterpolator())
            .setListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(a: Animator) { cancelled = true }
                override fun onAnimationEnd(a: Animator) {
                    img.animate().setListener(null)
                    if (cancelled) { px = img.translationX + o[0] + margin; py = img.translationY + o[1] + margin } else { px = tx; py = ty }
                    onEnd()
                }
            })
            .start()
    }

    /** 누르는 순간의 물결(길게 누르기는 길게) */
    fun click(ms: Long = 450) {
        val o = origin()
        ripple.animate().cancel()
        ripple.translationX = px - o[0] - rippleSize / 2f; ripple.translationY = py - o[1] - rippleSize / 2f
        ripple.scaleX = 0.35f; ripple.scaleY = 0.35f; ripple.alpha = 1f
        ripple.animate().scaleX(1.25f).scaleY(1.25f).alpha(0f).setDuration(ms).setInterpolator(DecelerateInterpolator()).start()
        // 누를 때 살짝 눌리는 느낌
        img.animate().scaleX(0.86f).scaleY(0.86f).setDuration(80).withEndAction { img.animate().scaleX(1f).scaleY(1f).setDuration(120).start() }.start()
    }

    companion object {
        /**
         * 입체 커서 한 장(흰 테두리 없음): 흐린 그림자 + 위→아래 하늘빛→짙은 파랑 + 빛 받는 왼쪽 면(밝게) + 그늘진 오른쪽 면(어둡게) + 얇은 짙은 윤곽.
         * 화살표 끝은 그림의 (margin, margin).
         */
        fun cursorBitmap(d: Float): Bitmap {
            val m = 6 * d
            val w = (16 * d + 2 * m).toInt(); val h = (25 * d + 2 * m).toInt()
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val arrow = Path().apply {
                moveTo(0f, 0f); lineTo(0f, 20f); lineTo(5f, 15.5f); lineTo(8.6f, 23f)
                lineTo(11.6f, 21.6f); lineTo(8.2f, 14.4f); lineTo(14.6f, 14.4f); close()
            }
            c.translate(m, m); c.scale(d, d)
            // 그림자(아래 오른쪽으로 흐리게)
            c.save(); c.translate(1.3f, 2.2f)
            c.drawPath(arrow, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#66000000"); maskFilter = BlurMaskFilter(2.2f, BlurMaskFilter.Blur.NORMAL) })
            c.restore()
            // 몸통: 위 밝은 하늘빛 → 아래 짙은 파랑
            c.drawPath(arrow, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, 0f, 9f, 23f, intArrayOf(Color.parseColor("#BAE6FD"), Brand.AZURE, Color.parseColor("#0369A1")), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            })
            // 빛 받는 왼쪽 면
            c.drawPath(Path().apply { moveTo(0f, 0f); lineTo(0f, 20f); lineTo(2.6f, 17.6f); lineTo(2.2f, 4f); close() },
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#55FFFFFF") })
            // 그늘진 오른쪽 아래 면
            c.drawPath(Path().apply { moveTo(0f, 0f); lineTo(14.6f, 14.4f); lineTo(8.2f, 14.4f); lineTo(11.6f, 21.6f); lineTo(8.6f, 23f); lineTo(7f, 16f); close() },
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#33003355") })
            // 얇은 짙은 윤곽(흰 테두리 대신, 밝은 화면에서도 모양이 보이게)
            c.drawPath(arrow, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.7f; strokeJoin = Paint.Join.ROUND; color = Color.parseColor("#CC075985") })
            return bmp
        }
    }
}

/**
 * 마이크 파형(녹음기처럼): 인식기의 소리 크기 값은 띄엄띄엄 오므로 그 사이를 매 화면 프레임마다 이어 그린다.
 * 커질 땐 빠르게, 작아질 땐 천천히. 막대는 오른쪽이 지금이고 왼쪽으로 흘러간다.
 */
class WaveView(ctx: Context, private val density: Float) : View(ctx) {
    private val n = 56
    private val hist = FloatArray(n)
    private var head = 0
    private var target = 0f
    private var level = 0f
    private var lastShift = 0L
    private var active = false
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    /** rms: SpeechRecognizer.onRmsChanged 값(대략 -2~10 dB) → 0~1, 작은 소리도 크게 보이게 */
    fun push(rms: Float) {
        val v = ((rms + 2f) / 10f).coerceIn(0f, 1f)
        target = maxOf(target, Math.pow(v.toDouble(), 0.7).toFloat())
        if (!active) { active = true; postInvalidateOnAnimation() }
    }

    fun clear() { target = 0f }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        // 다가가기: 커질 땐 빠르게, 작아질 땐 천천히 / 다음 값이 올 때까지 목표도 서서히 줄인다
        level += (target - level) * (if (target > level) 0.55f else 0.18f)
        target *= 0.90f
        if (now - lastShift >= 22) { // 약 45칸/초로 흘러간다
            lastShift = now
            hist[head] = (level * (0.7f + Random.nextFloat() * 0.6f)).coerceIn(0f, 1f)
            head = (head + 1) % n
        }
        val step = width / n.toFloat()
        bar.strokeWidth = (step * 0.6f).coerceAtMost(3.2f * density)
        val mid = height / 2f
        val maxH = height * 0.5f - bar.strokeWidth / 2
        var any = false
        for (i in 0 until n) {
            val v = hist[(head + i) % n]
            if (v > 0.02f) any = true
            val h = maxOf(v * maxH, 1.2f * density)
            bar.color = if (v > 0.02f) Brand.AZURE else Color.parseColor("#5538BDF8")
            val cx = step * (i + 0.5f)
            c.drawLine(cx, mid - h, cx, mid + h, bar)
        }
        // 소리가 있거나 막대가 아직 흘러가는 동안만 계속 그린다
        active = any || level > 0.01f || target > 0.01f
        if (active) postInvalidateOnAnimation()
    }
}
