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
    val READ = listOf("내용을 읽는 중", "읽은 걸 정리하는 중")
    /** 작업 중에 새로 들은 말(사용자 12-23 시안 B) */
    fun more(said: String) = "‘${if (said.length > 20) said.take(20) + "…" else said}’ 이어서 할게요"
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
            "open_url" -> "‘${a.text.orEmpty().removePrefix("https://").take(20)}’ 여는 중"
            "open_setting" -> "‘${Plan.SETTINGS[a.app]?.second?.substringBefore('·') ?: "설정"}’ 설정 여는 중"
            "wait" -> a.amount?.let { "${it}초 기다리는 중" } ?: "잠깐 기다리는 중"
            "media" -> when (a.direction) { "pause" -> "재생을 멈추는 중"; "next" -> "다음 걸로 넘기는 중"; "prev" -> "이전 걸로 돌아가는 중"; else -> "재생하는 중" }
            "move_pip" -> "작은 창을 옮기는 중"
            else -> "하는 중"
        }
    }

    /** 낱말 중간에서 줄이 바뀌지 않게("누를까 / 요?"): 낱말 안 글자 사이에 폭 없는 이음 글자를 넣는다. 보여 줄 때만 쓴다 */
    fun keep(t: String): String { val wj = 0x2060.toChar(); return t.split(' ').joinToString(" ") { w -> if (w.length > 14) w else w.toList().joinToString(wj.toString()) } }

    private fun batchim(w: String) = w.trim().lastOrNull()?.let { if (it in '가'..'힣') (it - '가') % 28 else 0 } ?: 0
    fun eul(w: String) = if (batchim(w) != 0) "을" else "를"
    /** 받침이 없거나 ㄹ이면 '로' */
    fun ro(w: String) = if (batchim(w).let { it != 0 && it != 8 }) "으로" else "로"
    fun iga(w: String) = if (batchim(w) != 0) "이" else "가"
    fun yeyo(w: String) = if (batchim(w) != 0) "이에요" else "예요"

    // ---- 확인 카드(사용자 12-23 시안 문구 B: 무슨 일인지까지)

    fun sendAsk(room: String?) = room?.trim()?.takeIf { it.isNotEmpty() }?.let { "${it.take(14)}에게 이렇게 보낼까요?" } ?: "이대로 보낼까요?"

    /** 되돌리기 어려운 버튼: 누르면 어떻게 되는지까지. window = 그런 안내가 뜬 창의 글(버튼이 '계속'일 때) */
    fun riskAsk(label: String, window: String = "", permission: Boolean = false): String {
        val n = label.replace(Regex(" +"), " ").trim().let { if (it.length > 16) it.take(16) + "…" else it }
        fun effect(t: String) = when {
            permission -> "권한을 허용하게 돼요"
            Regex("로그아웃|탈퇴|log ?out|sign ?out", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "계정에서 나가게 돼요"
            Regex("결제|구매|송금|이체|주문|purchase|checkout|buy|pay", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "돈이 나갈 수 있어요"
            Regex("초기화|재설정|삭제|지우기|reset|delete", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "되돌릴 수 없어요"
            Regex("로그인|계정|아이디|가입|log ?in|sign ?(in|up)", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "계정이 연결돼요"
            else -> null
        }
        val e = effect(n) ?: effect(window) ?: "되돌리기 어려울 수 있어요"
        return if (n.isEmpty()) "이 버튼을 누르면 $e. 누를까요?" else "‘$n’${eul(n)} 누르면 $e. 누를까요?"
    }

    fun pickAsk(n: Int) = "비슷한 게 ${n}개 있어요. 어느 걸 누를까요?"
    /** 인식 후보가 둘이면 "‘뉴스’로 들렸는데, 혹시 ‘릴스’예요?" */
    fun heardAsk(c: List<String>) = if (c.size == 2) "‘${c[0]}’${ro(c[0])} 들렸는데, 혹시 ‘${c[1]}’${yeyo(c[1])}?" else "이 중에 어느 말씀이세요?"
    /** 검색했는데 그 이름이 없음(사용자 12-23) */
    fun noName(name: String, some: Boolean) = "‘$name’${iga(name)} 안 보여요. " + if (some) "혹시 이 이름이에요?" else "이름이 맞아요?"
    const val PASSWORD_ASK = "비밀번호 칸이에요. 넣으신 건 AI에 보내지 않아요"
    const val TOUCH_ASK = "화면을 만지셨네요. 여기서 멈출까요?"
    const val LONG_ASK = "생각보다 오래 걸리네요. 계속할까요?"

    /** 끝났을 때 한마디. 못 끝냈으면 못 끝냈다고 그대로 */
    fun end(r: Result): String = when (r.status) {
        "완료" -> r.text.ifBlank { DONE }.take(80)
        "막힘" -> "끝까지 못 했어요. ${r.text.take(60)}"
        else -> r.text.take(60)
    }
}
