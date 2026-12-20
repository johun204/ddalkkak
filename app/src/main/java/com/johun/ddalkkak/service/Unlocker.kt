package com.johun.ddalkkak.service

import android.app.KeyguardManager
import android.os.PowerManager
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

/**
 * 작업 중 화면이 잠겼을 때: 화면을 켜고, 위로 밀어 잠금 입력을 띄우고, 저장된 PIN/비밀번호를 넣는다.
 * 코드는 앱 코드만 다룬다(모델·서버·로그·대화 기록·경로 저장에 들어가지 않음). 패턴 잠금은 지원하지 않는다.
 * 풀었으면 null, 아니면 이유.
 */
object Unlocker {
    suspend fun unlock(svc: FstAccessibilityService, code: String?): String? {
        val km = svc.getSystemService(KeyguardManager::class.java)
        if (!km.isKeyguardLocked) return null
        @Suppress("DEPRECATION")
        val wake = svc.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "fst:unlock")
        wake.acquire(15_000)
        try {
            delay(600)
            val (w, h) = svc.screenSize()
            svc.swipe(w / 2, h * 85 / 100, w / 2, h * 30 / 100, 250) // 잠금 화면 → 입력 화면
            delay(800)
            if (!km.isKeyguardLocked) return null
            if (!km.isDeviceSecure) return waitUnlocked(km)
            if (code.isNullOrEmpty()) return "저장된 잠금 PIN·비밀번호가 없어요"

            val nodes = svc.windows.mapNotNull { it.root }.flatMap { all(it) }
            val keys = nodes.filter { it.isClickable || it.parent?.isClickable == true }
                .mapNotNull { n -> keyDigit(n)?.let { it to n } }.toMap()
            val field = nodes.firstOrNull { it.isEditable }
            when {
                code.all { it.isDigit() } && code.all { it in keys } -> {
                    for (c in code) { svc.clickNode(keys.getValue(c)); delay(120) }
                }
                field != null -> { if (!svc.setText(field, code)) return "잠금 입력칸에 넣지 못했어요" }
                else -> return "잠금 입력 화면을 읽지 못했어요(패턴 잠금이거나 보안 키패드)"
            }
            delay(300)
            if (km.isKeyguardLocked) { // 자동 확인이 아니면 확인 버튼·엔터
                val ok = svc.windows.mapNotNull { it.root }.flatMap { all(it) }.firstOrNull { n ->
                    n.isClickable && listOf("확인", "OK", "Enter", "완료", "입력").any { w -> label(n).equals(w, true) }
                }
                if (ok != null) svc.clickNode(ok) else field?.let { svc.imeEnter(it) }
            }
            return waitUnlocked(km)
        } finally {
            runCatching { wake.release() }
        }
    }

    /** 숫자 키: 글자나 설명이 숫자 하나로 시작(삼성 키패드는 "2 ABC" 처럼 글자가 붙기도 함) */
    fun keyDigit(n: AccessibilityNodeInfo): Char? = keyDigit(label(n))
    fun keyDigit(label: String): Char? = label.trim().takeIf { it.isNotEmpty() && it[0].isDigit() && (it.length == 1 || !it[1].isDigit()) }?.get(0)

    private fun label(n: AccessibilityNodeInfo) = (n.text?.toString()?.takeIf { it.isNotBlank() } ?: n.contentDescription?.toString().orEmpty()).trim()

    private suspend fun waitUnlocked(km: KeyguardManager): String? {
        repeat(15) { if (!km.isKeyguardLocked) return null; delay(200) }
        return "잠금이 풀리지 않았어요(코드가 다르거나 잠금 방식이 달라요)"
    }

    private fun all(n: AccessibilityNodeInfo, depth: Int = 0): List<AccessibilityNodeInfo> =
        if (depth > 40) emptyList() else listOf(n) + (0 until n.childCount).mapNotNull { n.getChild(it) }.flatMap { all(it, depth + 1) }
}
