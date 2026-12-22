package com.johun.ddalkkak.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/**
 * 진행 표시 '딸깍 커서'(사용자 12-22 시안 1): 커서가 다가와 콕 누르고 선 셋이 튀는 동작을 1.25초마다 되풀이한다. 앱 아이콘과 같은 모양.
 * 끝나면(done) 초록 체크가 그려진다. 26x26 좌표로 그려 보기 크기에 맞춘다.
 */
class ClickShape(ctx: Context) : View(ctx) {
    var done = false
        set(v) { if (field != v) { field = v; t0 = SystemClock.uptimeMillis(); invalidate() } }
    private var t0 = SystemClock.uptimeMillis()
    private val arrow = Path().apply {
        moveTo(0f, 0f); lineTo(0f, 13.4f); lineTo(3.3f, 10.4f); lineTo(5.8f, 15.4f); lineTo(7.8f, 14.4f); lineTo(5.5f, 9.6f); lineTo(9.8f, 9.6f); close()
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Brand.AZURE; style = Paint.Style.FILL_AND_STROKE; strokeWidth = 1.4f; strokeJoin = Paint.Join.ROUND }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val tick = PathMeasure(Path().apply { moveTo(5.2f, 14f); lineTo(11f, 19.5f); lineTo(21.3f, 7.3f) }, false)
    private val part = Path()

    private fun ease(x: Float) = if (x < 0.5f) 4 * x * x * x else 1 - (2 - 2 * x).let { it * it * it } / 2

    override fun onDraw(c: Canvas) {
        val s = (SystemClock.uptimeMillis() - t0) / 1000f
        c.scale(width / 26f, height / 26f)
        if (done) {
            val q = (s / 0.45f).coerceAtMost(1f)
            line.color = Color.parseColor("#4ADE80"); line.alpha = 255; line.strokeWidth = 3.2f
            part.reset(); tick.getSegment(0f, tick.length * ease(q), part, true); c.drawPath(part, line)
            if (q < 1f) postInvalidateOnAnimation()
            return
        }
        val p = s % 1.25f / 1.25f
        val hit = if (p < 0.28f) ease(p / 0.28f) else if (p < 0.42f) 1f else (1 - (p - 0.42f) / 0.2f).coerceAtLeast(0f)
        c.save(); c.translate(9 + (1 - hit) * 2, 8.5f + (1 - hit) * 2.6f); c.scale(1 - hit * 0.1f, 1 - hit * 0.1f); c.drawPath(arrow, fill); c.restore()
        if (p > 0.26f && p < 0.8f) {
            val q = (p - 0.26f) / 0.54f
            line.color = Color.parseColor("#BAE6FD"); line.alpha = (255 * (1 - q)).toInt(); line.strokeWidth = 1.9f
            for (i in 0..2) { // 왼쪽 · 왼쪽 위 · 위
                val a = Math.PI.toFloat() * (1 + i * 0.25f); val r = 3 + q * 3
                c.drawLine(9 + cos(a) * r, 8.5f + sin(a) * r, 9 + cos(a) * (r + 2.6f), 8.5f + sin(a) * (r + 2.6f), line)
            }
        }
        postInvalidateOnAnimation()
    }
}
