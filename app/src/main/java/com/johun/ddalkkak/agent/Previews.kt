package com.johun.ddalkkak.agent

import android.graphics.Bitmap
import com.johun.ddalkkak.screen.Elements
import com.johun.ddalkkak.screen.ScreenState
import com.johun.ddalkkak.screen.UiElement

/** 민감 동작 확인 카드: 긴 설명 대신 누를 버튼 주변 크롭 + 버튼 이름. */
object Previews {
    /** 카드 본문(짧게). */
    fun cardText(a: Action, el: UiElement?, reason: String, draft: String): String {
        val name = el?.label?.takeIf { it.isNotBlank() }?.let { "'${it.take(30)}'" } ?: a.describe()
        val verb = when (a.type) { "long_press" -> "길게 누르기"; "type" -> "입력"; else -> "누르기" }
        return "$name $verb" + (if (draft.isNotBlank()) "\n보낼 내용: ${draft.take(200)}" else "") + "\n($reason)"
    }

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

    fun confirmCard(a: Action, el: UiElement?, s: ScreenState, reason: String, draft: String): Pair<String, Bitmap?> {
        // 보내기면 어디로 가는지도(대화방 이름은 보통 화면 맨 앞의 일반 글자) — 엉뚱한 사람에게 보내기 전에 알아채게
        val room = if (draft.isBlank()) null else s.texts.firstOrNull()?.take(30)
        return (room?.let { "지금 화면: $it\n" }.orEmpty() + cardText(a, el, reason, draft)) to crop(s, el)
    }
}
