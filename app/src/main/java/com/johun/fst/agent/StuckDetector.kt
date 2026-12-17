package com.johun.fst.agent

/** 막힘 감지(앱이 판단). 화면 서명과 동작 서명으로 본다. */
class StuckDetector {
    private val history = mutableListOf<Pair<Int, String>>() // (동작 전 화면, 동작)
    private val screens = mutableListOf<Int>()
    private var parseFails = 0
    var noChangeCount = 0
        private set

    fun parseFailed(): Boolean = ++parseFails >= 3
    fun parsed() { parseFails = 0 }

    /** 동작 한 번 기록. 반환: 막힘 이유(없으면 null). changed = 동작 후 1.5초 뒤 화면이 바뀌었는지. */
    fun record(screenBefore: Int, action: String, changed: Boolean): String? {
        if (!changed) noChangeCount++ else noChangeCount = 0
        val same = history.count { it.first == screenBefore && it.second == action }
        history += screenBefore to action
        if (screens.lastOrNull() != screenBefore) screens += screenBefore
        if (same >= 1 && !changed) return "같은 화면에서 같은 동작을 두 번 했어요"
        if (oscillations() >= 3) return "두 화면 사이를 오가고 있어요"
        return null
    }

    /** A→B→A 왕복 횟수. */
    fun oscillations(): Int = (2 until screens.size).count { screens[it] == screens[it - 2] && screens[it] != screens[it - 1] }

    fun reset() {
        history.clear(); screens.clear(); parseFails = 0; noChangeCount = 0
    }
}
