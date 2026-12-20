package com.johun.ddalkkak.agent

/** 막힘 감지(앱이 판단). 화면 서명과 동작 서명으로 본다. */
class StuckDetector {
    private val history = mutableListOf<Pair<Int, String>>() // (동작 전 화면, 동작)
    private val screens = mutableListOf<Int>()
    private var parseFails = 0
    private var lastAction: String? = null
    private var lastChanged = true
    var noChangeCount = 0
        private set

    fun parseFailed(): Boolean = ++parseFails >= 3
    fun parsed() { parseFails = 0 }

    /** 동작 한 번 기록. 반환: 막힘 이유(없으면 null). changed = 동작 후 1.5초 뒤 화면이 바뀌었는지. */
    fun record(screenBefore: Int, action: String, changed: Boolean): String? {
        if (!changed) noChangeCount++ else noChangeCount = 0
        // 같은 행동이 두 번 연속 '화면 그대로'면 막힘(화면 서명이 조금씩 흔들려도 잡히게)
        val repeatNoChange = !changed && !lastChanged && action == lastAction
        lastAction = action; lastChanged = changed
        val same = history.count { it.first == screenBefore && it.second == action }
        history += screenBefore to action
        if (screens.lastOrNull() != screenBefore) screens += screenBefore
        if (repeatNoChange || (same >= 1 && !changed)) return "같은 동작을 두 번 했는데 화면이 그대로예요"
        if (oscillations() >= 3) return "두 화면 사이를 오가고 있어요"
        // 화면이 조금씩 달라 서명으로 못 잡는 맴돌기: 최근 8번 중 같은 동작 3번(3단계 주기 순환까지 잡게)
        if (history.takeLast(8).count { it.second == action } >= 3) return "같은 동작을 되풀이하고 있어요"
        return null
    }

    /** A→B→A 왕복 횟수. */
    fun oscillations(): Int = (2 until screens.size).count { screens[it] == screens[it - 2] && screens[it] != screens[it - 1] }

    fun reset() {
        history.clear(); screens.clear(); parseFails = 0; noChangeCount = 0; lastAction = null; lastChanged = true
    }
}
