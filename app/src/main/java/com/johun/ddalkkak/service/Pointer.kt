package com.johun.ddalkkak.service

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import kotlin.math.hypot

/**
 * 딸깍의 작은 마우스(화면 전체, 터치 통과). 누르기 전에 이전 자리에서 목표까지 직선으로 가속·감속하며 미끄러져 가고,
 * 누른 뒤에도 그 자리에 남는다(사용자 12-22). 화살표 끝(뾰족한 곳)이 누르는 점이다.
 */
class PointerView(ctx: Context, private val density: Float) : View(ctx) {
    /** 지금 화살표 끝 위치(화면 좌표). 처음엔 아직 안 보임 */
    var px = Float.NaN; private set
    var py = Float.NaN; private set
    private var clickAt = 0L
    private var clickMs = 0L
    private var anim: ValueAnimator? = null

    private val s get() = density
    private val arrow = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE; strokeJoin = Paint.Join.ROUND }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#55000000") }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Brand.AZURE }

    init {
        // 화살표 모양(끝이 0,0) — 22dp 남짓
        arrow.moveTo(0f, 0f); arrow.lineTo(0f, 20f); arrow.lineTo(5f, 15.5f); arrow.lineTo(8.6f, 23f)
        arrow.lineTo(11.6f, 21.6f); arrow.lineTo(8.2f, 14.4f); arrow.lineTo(14.6f, 14.4f); arrow.close()
        fill.shader = LinearGradient(0f, 0f, 14f, 22f, Brand.SKY, Brand.AZURE, Shader.TileMode.CLAMP)
        edge.strokeWidth = 1.6f
    }

    /** 이동 시간: 가까우면 짧게, 멀면 길게(0.2~0.6초) */
    fun moveMs(tx: Float, ty: Float): Long = if (px.isNaN()) 260 else (200 + hypot(tx - px, ty - py) / density * 0.9f).toLong().coerceIn(200, 600)

    /** (tx,ty)로 직선 이동. 가속·감속(처음 천천히 → 빨라짐 → 도착 때 느려짐). 끝나면 onEnd */
    fun moveTo(tx: Float, ty: Float, ms: Long = moveMs(tx, ty), linear: Boolean = false, onEnd: () -> Unit = {}) {
        anim?.cancel()
        if (px.isNaN()) { px = width / 2f; py = height * 0.6f } // 처음 나타날 때는 화면 가운데 아래쪽에서 출발
        val sx = px; val sy = py
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = if (linear) LinearInterpolator() else AccelerateDecelerateInterpolator()
            addUpdateListener { val k = it.animatedValue as Float; px = sx + (tx - sx) * k; py = sy + (ty - sy) * k; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(a: android.animation.Animator) { if (!cancelled) { px = tx; py = ty }; onEnd() }
            })
            start()
        }
    }

    /** 누르는 순간의 물결(길게 누르기는 길게) */
    fun click(ms: Long = 450) { clickAt = SystemClock.uptimeMillis(); clickMs = ms; invalidate() }

    override fun onDraw(c: Canvas) {
        if (px.isNaN()) return
        val loc = IntArray(2).also(::getLocationOnScreen)
        val ax = px - loc[0]; val ay = py - loc[1]
        val t = SystemClock.uptimeMillis() - clickAt
        if (t < clickMs) {
            val k = t / clickMs.toFloat()
            ring.alpha = (255 * (1 - k)).toInt(); ring.strokeWidth = 3 * s
            c.drawCircle(ax, ay, (8 + 22 * k) * s, ring)
            postInvalidateOnAnimation()
        }
        c.save(); c.translate(ax + 1.2f * s, ay + 1.6f * s); c.scale(s, s); c.drawPath(arrow, shadow); c.restore()
        c.save(); c.translate(ax, ay); c.scale(s, s); c.drawPath(arrow, fill); c.drawPath(arrow, edge); c.restore()
    }
}

/** 마이크 파형: 최근 소리 크기를 막대로(오른쪽이 지금). 조용하면 낮게 깔린다 */
class WaveView(ctx: Context, private val density: Float) : View(ctx) {
    private val levels = FloatArray(36)
    private var head = 0
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Brand.AZURE; strokeCap = Paint.Cap.ROUND }

    /** rms: SpeechRecognizer.onRmsChanged 값(대략 -2~10 dB) */
    fun push(rms: Float) {
        levels[head] = ((rms + 2f) / 12f).coerceIn(0.06f, 1f)
        head = (head + 1) % levels.size
        invalidate()
    }

    fun clear() { levels.fill(0f); invalidate() }

    override fun onDraw(c: Canvas) {
        val n = levels.size
        val step = width / n.toFloat()
        bar.strokeWidth = (step * 0.55f).coerceAtMost(4 * density)
        val mid = height / 2f
        for (i in 0 until n) {
            val v = levels[(head + i) % n]
            val h = (v.coerceAtLeast(0.06f)) * (height * 0.48f)
            bar.alpha = (110 + 145 * v).toInt().coerceAtMost(255)
            val cx = step * (i + 0.5f)
            c.drawLine(cx, mid - h, cx, mid + h, bar)
        }
    }
}
