package com.johun.ddalkkak.agent

/**
 * 진행 문구(사용자 12-22: "1단계·계획 세우는 중"이 딱딱함 → 시안 B '하는 일 그대로'). 단계 번호·응답 시간 같은 개발용 정보는 보여 주지 않는다.
 * 여러 줄이면 오래 걸릴 때 차례로 바뀐다.
 */
object Phrase {
    const val LISTEN = "듣고 있어요"
    const val READY = "잠시만요"
    const val TYPING = "쓰는 동안은 듣지 않을게요"
    val PLAN = listOf("무엇부터 할지 보고 있어요", "어디서 하면 좋을지 찾고 있어요")
    val NEXT = listOf("어디를 누를지 찾는 중", "화면을 꼼꼼히 보는 중")
    val CHECK = listOf("화면이 제대로 떴는지 보는 중", "빠진 게 없는지 보는 중")
    val AGAIN = listOf("이 길이 아니어서 다른 길로 가요", "다른 방법을 찾고 있어요")
    const val MORE = "방금 하신 말도 반영할게요"
    const val DONE = "다 했어요"

    /** 지금 하는 동작 그대로: ‘검색’ 누르는 중, ‘고양이’ 쓰는 중 */
    fun doing(a: Action, label: String?): String {
        val name = label?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }?.let { "‘${if (it.length > 14) it.take(14) + "…" else it}’ " }.orEmpty()
        return when (a.type) {
            "tap" -> "${name.ifEmpty { "버튼 " }}누르는 중"
            "long_press" -> "${name}길게 누르는 중"
            "double_tap" -> "${name}두 번 누르는 중"
            "type" -> "‘${a.text.orEmpty().take(14)}’ 쓰는 중"
            "scroll" -> when (a.direction) { "up" -> "위쪽을 보는 중"; "left", "right" -> "옆쪽을 보는 중"; else -> "아래쪽을 보는 중" }
            "swipe" -> when (a.direction) { "down" -> "아래로 넘기는 중"; "left", "right" -> "옆으로 넘기는 중"; else -> "위로 넘기는 중" }
            "back" -> "뒤로 가는 중"
            "home" -> "홈으로 가는 중"
            "recents" -> "최근 앱 보는 중"
            "notifications" -> "알림창 내리는 중"
            "open_app" -> "‘${a.app.orEmpty()}’ 여는 중"
            "open_setting" -> "‘${Plan.SETTINGS[a.app]?.second?.substringBefore('·') ?: "설정"}’ 설정 여는 중"
            "wait" -> a.amount?.let { "${it}초 기다리는 중" } ?: "잠깐 기다리는 중"
            "media" -> when (a.direction) { "pause" -> "재생을 멈추는 중"; "next" -> "다음 걸로 넘기는 중"; "prev" -> "이전 걸로 돌아가는 중"; else -> "재생하는 중" }
            "move_pip" -> "작은 창을 옮기는 중"
            else -> "하는 중"
        }
    }

    /** 끝났을 때 한마디. 못 끝냈으면 못 끝냈다고 그대로 */
    fun end(r: Result): String = when (r.status) {
        "완료" -> r.text.ifBlank { DONE }.take(80)
        "막힘" -> "끝까지 못 했어요. ${r.text.take(60)}"
        else -> r.text.take(60)
    }
}
