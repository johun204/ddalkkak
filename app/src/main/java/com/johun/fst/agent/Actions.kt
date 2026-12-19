package com.johun.fst.agent

import org.json.JSONObject

/** 화면 에이전트 한 단계 행동. 엔진과 상관없이 같은 형식. */
data class Action(
    val type: String,
    val mark: Int? = null,
    val x: Float? = null, // 정규화 0..1
    val y: Float? = null,
    val x2: Float? = null,
    val y2: Float? = null,
    val direction: String? = null,
    /** 스크롤 거리: null 보통, "end" 끝까지, "small" 조금(즉시 명령 전용) */
    val amount: String? = null,
    /** type 뒤 엔터(검색 실행) */
    val submit: Boolean = false,
    val text: String? = null,
    val app: String? = null,
    val target: String? = null, // 번호도 좌표도 없을 때 찾을 대상 설명(요소 위치 찾기 엔진으로)
    /**
     * AI 의 승인 판정: null = 판정 없음(→ 낱말 규칙), "none" = 승인 불필요,
     * "send"(남에게 전달) · "money"(결제·송금·구매) · "delete"(삭제·탈퇴·초기화) · "other"(그 밖에 되돌리기 어려움) = 사용자 승인 필요
     */
    val confirm: String? = null,
    val confirmWhy: String = "",
    val reason: String = "",
    val status: String? = null,
    val result: String? = null,
    val evidence: String? = null,
) {
    fun describe(): String = when (type) {
        "tap" -> "누르기 ${where()}"
        "long_press" -> "길게 누르기 ${where()}"
        "type" -> "입력 \"${text.orEmpty().take(30)}\"${if (submit) "+엔터" else ""} ${where()}"
        "scroll" -> "스크롤 ${direction ?: "down"}${when (amount) { "end" -> " 끝까지"; "small" -> " 조금"; else -> "" }} ${where()}"
        "swipe" -> "스와이프"
        "drag" -> "끌기"
        "pinch" -> "핀치 ${direction ?: "out"}"
        "back" -> "뒤로"
        "home" -> "홈"
        "recents" -> "최근 앱"
        "open_app" -> "앱 열기 ${app.orEmpty()}"
        "notifications" -> "알림창"
        "wait" -> "기다리기"
        "point" -> "가리키기 ${where()}"
        "ask" -> "질문: ${text.orEmpty()}"
        "done" -> "완료(${status.orEmpty()})"
        else -> type
    }.trim()

    private fun where() = mark?.let { "[$it]" } ?: if (x != null && y != null) "(%.2f,%.2f)".format(x, y) else ""

    /** 같은 동작 판정용 서명. */
    val signature get() = "$type:${mark ?: ""}:${x?.let { "%.2f".format(it) } ?: ""}:${y?.let { "%.2f".format(it) } ?: ""}:${direction ?: ""}:${text ?: ""}:${app ?: ""}"

    companion object {
        val CONFIRM_KINDS = setOf("none", "send", "money", "delete", "other")
        val TYPES = setOf(
            "tap", "long_press", "swipe", "scroll", "drag", "pinch", "type", "back", "home",
            "recents", "open_app", "notifications", "wait", "ask", "done", "point",
        )
    }
}

object ActionParser {
    /**
     * 응답 본문에서 JSON 객체 하나를 꺼낸다. 코드 블록, `<tool_call>` 태그, 앞뒤 잡담을 견딘다.
     * 로컬 모델이 도구 호출 형식을 깨뜨릴 때의 예비 파서.
     */
    fun extractJson(text: String): JSONObject? {
        var s = text.replace(Regex("<think>[\\s\\S]*?</think>"), "")
        Regex("<tool_call>([\\s\\S]*?)</tool_call>").find(s)?.let { s = it.groupValues[1] }
        Regex("```(?:json)?\\s*([\\s\\S]*?)```").find(s)?.let { s = it.groupValues[1] }
        var start = s.indexOf('{')
        while (start >= 0) {
            val end = matchBrace(s, start)
            if (end > 0) runCatching { return JSONObject(s.substring(start, end + 1)) }
            start = s.indexOf('{', start + 1)
        }
        return null
    }

    private fun matchBrace(s: String, start: Int): Int {
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until s.length) {
            val c = s[i]
            if (inStr) {
                if (esc) esc = false else if (c == '\\') esc = true else if (c == '"') inStr = false
                continue
            }
            when (c) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> if (--depth == 0) return i
            }
        }
        return -1
    }

    /** 0..1 이 아니라 0..999(Qwen3-VL 상대 좌표, 모델 카드 cookbook 기준 /999)나 0..1000 로 오면 정규화. */
    fun normCoord(v: Double): Float = when {
        v <= 1.5 -> v.toFloat()
        else -> (v / 999.0).toFloat()
    }.coerceIn(0f, 1f)

    fun parseAction(text: String): Action? {
        val j = extractJson(text) ?: return null
        // {"tool":"x","args":{...}} 로 감싸 온 경우
        val o = j.optJSONObject("args") ?: j.optJSONObject("arguments") ?: j
        val type = (o.optString("action").ifEmpty { o.optString("type") }).lowercase().replace('-', '_').let {
            when (it) {
                "click", "press" -> "tap"
                "longpress", "long_click" -> "long_press"
                "input", "type_text" -> "type"
                "open", "launch" -> "open_app"
                "finish", "complete", "answer", "terminate" -> "done"
                "press_back" -> "back"
                "press_home" -> "home"
                else -> it
            }
        }
        if (type !in Action.TYPES) return null
        var x = o.optNum("x")
        var y = o.optNum("y")
        // [x, y] 배열 형식("coordinate", "point")
        (o.optJSONArray("coordinate") ?: o.optJSONArray("point"))?.let {
            if (it.length() >= 2) { x = it.getDouble(0); y = it.getDouble(1) }
        }
        var x2 = o.optNum("x2")
        var y2 = o.optNum("y2")
        o.optJSONArray("coordinate2")?.let { if (it.length() >= 2) { x2 = it.getDouble(0); y2 = it.getDouble(1) } }
        return Action(
            type = type,
            mark = if (o.has("mark") && !o.isNull("mark")) o.optInt("mark").takeIf { it > 0 } else null,
            x = x?.let(::normCoord), y = y?.let(::normCoord),
            x2 = x2?.let(::normCoord), y2 = y2?.let(::normCoord),
            direction = o.optStr("direction"),
            text = o.optStr("text"),
            app = o.optStr("app"),
            target = o.optStr("target"),
            confirm = (o.optStr("confirm")?.lowercase()?.let { c -> if (c in Action.CONFIRM_KINDS) c else if (c in setOf("false", "no")) "none" else "other" }
                ?: if (o.has("risky")) (if (o.optBoolean("risky")) "other" else "none") else null),
            confirmWhy = o.optStr("confirm_reason").orEmpty(),
            submit = o.optBoolean("submit", false),
            reason = o.optString("reason"),
            status = o.optStr("status"),
            result = o.optStr("result"),
            evidence = o.optStr("evidence"),
        )
    }

    data class ToolCall(val name: String, val args: JSONObject)

    /** 메인 에이전트 응답에서 도구 호출을 꺼낸다(원격 엔진은 네이티브 tool_calls 를 이 형식으로 바꿔 준다). */
    fun parseToolCall(text: String, known: Set<String>): ToolCall? {
        val j = extractJson(text) ?: return null
        val name = j.optString("tool").ifEmpty { j.optString("name") }.ifEmpty { j.optJSONObject("function")?.optString("name").orEmpty() }
        if (name !in known) return null
        val raw = j.opt("args") ?: j.opt("arguments") ?: j.optJSONObject("function")?.opt("arguments")
        val args = when (raw) {
            is JSONObject -> raw
            is String -> runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
            else -> JSONObject()
        }
        return ToolCall(name, args)
    }

    private fun JSONObject.optNum(k: String): Double? = if (has(k) && !isNull(k)) optDouble(k).takeIf { !it.isNaN() } else null
    private fun JSONObject.optStr(k: String): String? = if (has(k) && !isNull(k)) optString(k).takeIf { it.isNotEmpty() } else null
}
