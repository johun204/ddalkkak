package com.johun.ddalkkak.service

import android.app.KeyguardManager
import android.os.PowerManager
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

/**
 * 작업 중 화면이 잠겼을 때: 화면을 켜고, 위로 밀어 잠금 입력을 띄우고, 저장된 PIN/비밀번호를 넣는다.
 * 코드는 앱 코드만 다룬다(모델·서버·로그·대화 기록에 들어가지 않음). 패턴은 "P:" + 점 번호(1~9, 왼쪽 위부터) — Pattern 참고.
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
            // 화면 켜기 + 잠금 해제 요청 → 입력 칸(패턴·PIN)이 바로 뜬다
            svc.startActivity(android.content.Intent(svc, WakeActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            val pm = svc.getSystemService(PowerManager::class.java)
            repeat(20) { if (pm.isInteractive) return@repeat; delay(100) }
            delay(900)
            if (!km.isKeyguardLocked) return null
            if (!km.isDeviceSecure) return waitUnlocked(km)
            if (code.isNullOrEmpty()) return "저장된 잠금 PIN·비밀번호·패턴이 없어요"
            // 입력 칸이 아직 안 보이면 그때만 위로 밀어 올린다(패턴 칸 위로 밀면 틀린 시도로 세어질 수 있음)
            // 입력 칸이 늦게 뜰 수 있어 잠깐 기다리고, 그래도 없으면 위로 한 번 밀고(오동작 방지 필터·잠금 화면) 다시 기다린다
            if (!waitInput(svc, 1500)) {
                val (w, h) = svc.screenSize()
                svc.swipe(w / 2, h * 85 / 100, w / 2, h * 30 / 100, 250)
                waitInput(svc, 2000)
            }
            // 삼성 '오동작 방지 필터'(근접 센서가 가려짐: 주머니·가방·엎어 둠) — 가려진 폰을 대신 조작하지 않고 이유를 알린다(12-22)
            if (svc.windows.mapNotNull { it.root }.flatMap { all(it) }.any { label(it).contains("오동작 방지") })
                return "폰 화면이 가려져 있어요(오동작 방지 화면). 꺼내거나 화면이 위로 오게 두면 풀 수 있어요"
            Pattern.parse(code)?.let { cells -> return drawPattern(svc, km, cells) }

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

    private suspend fun waitInput(svc: FstAccessibilityService, ms: Long): Boolean {
        repeat((ms / 250).toInt()) { if (inputShown(svc)) return true; delay(250) }
        return inputShown(svc)
    }

    /** 잠금 입력(패턴 칸·숫자 키·입력칸)이 보이는지 */
    private fun inputShown(svc: FstAccessibilityService): Boolean = svc.windows.mapNotNull { it.root }.flatMap { all(it) }.any { n ->
        n.className?.contains("LockPattern", true) == true || n.viewIdResourceName?.contains("lockPattern", true) == true ||
            n.isEditable || (n.isClickable && keyDigit(n) != null)
    }

    /** 잠금 화면의 패턴 칸(3×3)을 찾아 저장된 순서대로 한 번에 그린다 */
    private suspend fun drawPattern(svc: FstAccessibilityService, km: KeyguardManager, cells: List<Int>): String? {
        val pad = svc.windows.mapNotNull { it.root }.flatMap { all(it) }.firstOrNull { n ->
            n.className?.contains("LockPattern", true) == true || n.viewIdResourceName?.contains("lockPattern", true) == true
        } ?: return "잠금 화면에서 패턴 칸을 찾지 못했어요"
        val r = android.graphics.Rect().also(pad::getBoundsInScreen)
        if (!svc.trace(Pattern.points(cells, r.left, r.top, r.right, r.bottom), 120L * cells.size + 200)) return "패턴을 그리지 못했어요"
        return waitUnlocked(km)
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

/** 잠금 패턴: 점 1~9(왼쪽 위부터 가로로). 저장 형식 "P:1-5-9". */
object Pattern {
    fun encode(cells: List<Int>) = "P:" + cells.joinToString("-")
    fun parse(code: String): List<Int>? = code.takeIf { it.startsWith("P:") }?.removePrefix("P:")?.split("-")
        ?.mapNotNull { it.toIntOrNull()?.takeIf { c -> c in 1..9 } }?.takeIf { it.size >= 4 }

    /** 패턴 칸(3×3 고르게 나뉜 사각형) 안 각 점의 화면 좌표 */
    fun points(cells: List<Int>, l: Int, t: Int, r: Int, b: Int) = cells.map { c ->
        val i = c - 1
        l + (r - l) * (2 * (i % 3) + 1) / 6 to t + (b - t) * (2 * (i / 3) + 1) / 6
    }

    /**
     * 이미 그린 점 뒤에 새 점을 더한다. 사이를 건너뛰는 점(1→3 의 2 등)은 Android 처럼 저절로 들어간다.
     * 이미 쓴 점이면 그대로.
     */
    fun add(cells: List<Int>, c: Int): List<Int> {
        if (c in cells) return cells
        val last = cells.lastOrNull() ?: return listOf(c)
        val (r1, c1) = (last - 1) / 3 to (last - 1) % 3
        val (r2, c2) = (c - 1) / 3 to (c - 1) % 3
        val mid = if ((r1 + r2) % 2 == 0 && (c1 + c2) % 2 == 0) ((r1 + r2) / 2) * 3 + (c1 + c2) / 2 + 1 else null
        return cells + listOfNotNull(mid?.takeIf { it !in cells }) + c
    }
}
