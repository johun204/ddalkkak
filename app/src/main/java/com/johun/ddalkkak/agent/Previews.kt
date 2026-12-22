package com.johun.ddalkkak.agent

import android.graphics.Bitmap
import com.johun.ddalkkak.screen.Elements
import com.johun.ddalkkak.screen.ScreenState
import com.johun.ddalkkak.screen.UiElement

/** 확인 카드에 넣을 것: 보낼 상대(대화방), 이름 없는 버튼의 주변 그림. */
object Previews {
    /** 캡처가 막힌 화면(FLAG_SECURE)이면 이미지 없이 이름만. */
    fun crop(s: ScreenState, el: UiElement?): Bitmap? {
        val shot = s.shot ?: return null
        if (s.captureBlocked || el == null) return null
        val c = Elements.cropBox(el.box, minOf(s.w, shot.width), minOf(s.h, shot.height))
        if (c.w <= 0 || c.h <= 0) return null
        val b = Bitmap.createBitmap(shot, c.l, c.t, c.w, c.h)
        val scale = (480f / maxOf(b.width, b.height)).coerceAtMost(1f)
        return if (scale < 1f) Bitmap.createScaledBitmap(b, (b.width * scale).toInt().coerceAtLeast(1), (b.height * scale).toInt().coerceAtLeast(1), true) else b
    }

    /** 대화방 이름(짐작): 화면 위쪽 첫 글자, 없으면 맨 앞 일반 글자. 너무 길면 이름이 아니다 */
    fun room(s: ScreenState): String? = (s.heading ?: s.texts.firstOrNull())?.trim()?.takeIf { it.length in 1..20 }
}
