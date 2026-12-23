package com.johun.ddalkkak.agent

/** 폰에 할 동작 하나. 모델(줄 명령)이 내든, 즉시 명령·화면 글자 찾기가 내든 같은 모양. */
data class Action(
    /** tap · long_press · type · scroll · swipe · back · home · recents · notifications · open_app · wait · point */
    val type: String,
    /** 화면 요소 번호 */
    val mark: Int? = null,
    /**
     * scroll = 내용 쪽(down = 아래 내용 보기), swipe = 손가락이 가는 쪽(up = 쇼츠·릴스 다음 영상).
     * 둘을 섞으면 반대로 움직인다(실기기 12-19: "위로 스와이프"가 위로 스크롤이 됨).
     */
    val direction: String? = null,
    val text: String? = null,
    val app: String? = null,
    /** scroll 거리: null 보통, "end" 끝까지, "small" 조금 */
    val amount: String? = null,
    /** type 뒤 엔터(검색 실행) */
    val submit: Boolean = false,
    /**
     * AI 의 승인 판정: null = 판정 없음(AI 를 거치지 않은 직접 명령 → 낱말 규칙), "none" = 불필요,
     * send · money · delete · other = 사용자 승인 필요
     */
    val confirm: String? = null,
    val confirmWhy: String = "",
) {
    fun describe(): String = when (type) {
        "tap" -> "누르기 ${where()}"
        "long_press" -> "길게 누르기 ${where()}"
        "type" -> "입력 \"${text.orEmpty().take(30)}\"${if (submit) "+엔터" else ""} ${where()}"
        "scroll" -> "스크롤 ${direction ?: "down"}${when (amount) { "end" -> " 끝까지"; "small" -> " 조금"; else -> "" }}"
        "swipe" -> "스와이프 ${direction ?: "up"}"
        "back" -> "뒤로"
        "home" -> "홈"
        "recents" -> "최근 앱"
        "open_app" -> "앱 열기 ${app.orEmpty()}"
        "open_url" -> "주소 열기 ${text.orEmpty().take(40)}"
        "open_setting" -> "설정 열기 ${Plan.SETTINGS[app]?.second ?: app.orEmpty()}"
        "notifications" -> "알림창"
        "wait" -> "기다리기" + (amount?.let { " ${it}초" } ?: "")
        "media" -> "재생 " + when (direction) { "pause" -> "멈추기"; "next" -> "다음으로"; "prev" -> "이전으로"; else -> "하기" }
        "move_pip" -> "작은 창 옮기기"
        "double_tap" -> "두 번 누르기 ${where()}"
        "point" -> "가리키기 ${where()}"
        else -> type
    }.trim()

    private fun where() = mark?.let { "[$it]" }.orEmpty()

    companion object {
        val CONFIRM_KINDS = setOf("none", "send", "money", "delete", "other")
    }
}
