package com.johun.fst.screen

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF

/** 스크린샷을 긴 변 약 1080px 로 줄이고 요소 목록과 같은 번호 [n] 를 모서리에 그린다(Set-of-Mark). */
object SetOfMark {
    fun draw(shot: Bitmap, els: List<UiElement>, pip: Box?, longSide: Int = 1080): Bitmap {
        val s = (longSide.toFloat() / maxOf(shot.width, shot.height)).coerceAtMost(1f)
        val out = Bitmap.createScaledBitmap(shot, (shot.width * s).toInt(), (shot.height * s).toInt(), true).copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)
        val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f }
        val tagBg = Paint(Paint.ANTI_ALIAS_FLAG)
        val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 20f; isFakeBoldText = true }
        // FST 창은 회색으로 덮어 누를 대상이 아님을 표시
        pip?.let {
            c.drawRect(it.l * s, it.t * s, it.r * s, it.b * s, Paint().apply { color = Color.argb(200, 90, 90, 90) })
            c.drawText("Full Self Touch 창(누르지 않음)", it.l * s + 6, it.t * s + 26, txt)
        }
        for (e in els) {
            if (e.covered) continue
            val color = COLORS[e.mark % COLORS.size]
            box.color = color; tagBg.color = color
            val r = RectF(e.box.l * s, e.box.t * s, e.box.r * s, e.box.b * s)
            c.drawRect(r, box)
            val label = "${e.mark}"
            val tw = txt.measureText(label) + 8
            // 번호는 왼쪽 위 바깥(공간이 없으면 안쪽)에 붙여 글자를 가리지 않게
            val top = if (r.top >= 22) r.top - 22 else r.top
            c.drawRect(r.left, top, r.left + tw, top + 22, tagBg)
            c.drawText(label, r.left + 4, top + 18, txt)
        }
        return out
    }

    private val COLORS = intArrayOf(
        Color.rgb(229, 57, 53), Color.rgb(30, 136, 229), Color.rgb(67, 160, 71), Color.rgb(142, 36, 170),
        Color.rgb(251, 140, 0), Color.rgb(0, 137, 123), Color.rgb(216, 27, 96), Color.rgb(84, 110, 122),
    )
}
