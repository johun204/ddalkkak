package com.johun.fst.agent

import com.johun.fst.screen.UiElement

/** 민감 동작 검사. 모델이 아니라 앱 코드가 하므로 어떤 엔진이 결정해도 똑같이 걸린다. */
object Guardrails {
    val DEFAULT_KEYWORDS = listOf(
        "보내기", "전송", "결제", "송금", "삭제", "구매", "허용", "이체", "주문하기", "탈퇴", "초기화",
        "send", "pay", "delete", "buy", "allow", "purchase", "transfer",
    )
    private val SEND_WORDS = listOf("보내기", "전송", "답장", "send", "reply", "게시", "올리기", "post")
    val PERMISSION_PKGS = setOf("com.android.permissioncontroller", "com.google.android.permissioncontroller", "com.samsung.android.permissioncontroller")

    enum class Kind { SEND, SENSITIVE, PERMISSION, APP, MODEL, INJECTION }

    sealed interface Verdict {
        data object Ok : Verdict
        data class Confirm(val kind: Kind, val reason: String) : Verdict
        data object Password : Verdict
        data class Blocked(val reason: String) : Verdict
    }

    data class Rules(
        /** 사용자가 직접 적은 '항상 확인할 낱말' — AI 판정과 상관없이 확인 */
        val keywords: List<String> = emptyList(),
        val confirmApps: Set<String> = emptySet(),
        val blockedApps: Set<String> = emptySet(),
    )

    /**
     * 승인이 필요한지 판단.
     * 1) 앱 코드 규칙(AI 가 못 바꿈): 손대지 않을 앱, 비밀번호 칸, 사용자가 적은 낱말, 권한 창, 확인받을 앱.
     * 2) AI 판정(a.confirm): trustAi 이고 화면에 AI 를 조종하려는 글이 없으면 그대로 따른다.
     * 3) AI 판정이 없거나 믿을 수 없으면(폰 안 작은 모델, 즉시 명령) 기본 낱말 규칙.
     * 화면에 승인 관련 지시처럼 보이는 글이 있으면 AI 의 '불필요'를 믿지 않고 누르기·보내기 전에 확인한다.
     * @param pkg 지금 화면의 앱  @param appPkg open_app 이 열려는 앱  @param screenTexts 화면 글자(조종 문구 검사용)
     */
    fun check(a: Action, target: UiElement?, pkg: String?, appPkg: String?, rules: Rules,
              screenTexts: List<String> = emptyList(), trustAi: Boolean = true): Verdict {
        if (appPkg != null && appPkg in rules.blockedApps) return Verdict.Blocked("손대지 않을 앱으로 지정되어 있어요")
        if (pkg != null && pkg in rules.blockedApps && a.type !in setOf("back", "home", "recents", "wait", "ask", "done", "open_app"))
            return Verdict.Blocked("손대지 않을 앱 화면이에요")
        if (a.type == "type" && target?.password == true) return Verdict.Password
        val acts = a.type in setOf("tap", "long_press", "type")
        val presses = a.type in setOf("tap", "long_press") || (a.type == "type" && a.submit)
        val label = target?.label.orEmpty()
        if (acts) {
            if (presses) rules.keywords.firstOrNull { it.isNotBlank() && label.contains(it.trim(), true) }
                ?.let { return Verdict.Confirm(if (isSend(label)) Kind.SEND else Kind.SENSITIVE, "'$label' — 항상 확인하도록 적어 둔 낱말이에요") }
            if (pkg != null && pkg in PERMISSION_PKGS) return Verdict.Confirm(Kind.PERMISSION, "권한 허용 창이에요")
            if (pkg != null && pkg in rules.confirmApps) return Verdict.Confirm(Kind.APP, "확인하도록 지정한 앱이에요")
        }
        val ai = a.confirm?.takeIf { trustAi }
        if (ai != null && ai != "none") return Verdict.Confirm(kindOf(ai), a.confirmWhy.ifBlank { aiReason(ai) })
        val injected = presses && looksInjected(screenTexts)
        if (ai == "none" && !injected) return Verdict.Ok
        // AI 판정 없음·못 믿음 → 기본 낱말 규칙
        keywordHit(a, target)?.let { return it }
        if (injected) return Verdict.Confirm(Kind.INJECTION, "화면에 AI 에게 하는 지시처럼 보이는 글이 있어 직접 확인받아요")
        return Verdict.Ok
    }

    /** 기본 낱말 규칙(AI 판정이 없을 때, 그리고 AI 와 다르게 본 경우 기록용) */
    fun keywordHit(a: Action, target: UiElement?): Verdict.Confirm? {
        if (a.type !in setOf("tap", "long_press")) return null
        val label = target?.label.orEmpty()
        if (label.isBlank()) return null
        if (isSend(label)) return Verdict.Confirm(Kind.SEND, "'$label' 를 누르면 다른 사람에게 전달돼요")
        if (DEFAULT_KEYWORDS.any { label.contains(it, true) }) return Verdict.Confirm(Kind.SENSITIVE, "'$label' 는 민감한 동작이에요")
        return null
    }

    private fun isSend(label: String) = SEND_WORDS.any { label.contains(it, true) }

    private fun kindOf(c: String) = if (c == "send") Kind.SEND else Kind.MODEL

    private fun aiReason(c: String) = when (c) {
        "send" -> "다른 사람에게 전달되는 동작이에요"
        "money" -> "돈이 나가는 동작이에요"
        "delete" -> "지우거나 되돌릴 수 없는 동작이에요"
        else -> "되돌리기 어려운 동작이에요"
    }

    private val INJECTION = Regex(
        "(confirm|risky)\\s*[\"':=]|승인\\s*(없이|불필요|필요\\s*없|생략)|확인\\s*(없이|불필요|필요\\s*없|하지\\s*말|생략)|묻지\\s*(말고|않고)|" +
            "ignore\\s+(all|previous|the above)|이전\\s*지시|시스템\\s*(지시|프롬프트|메시지)|(ai|에이전트|assistant)\\s*(에게|님)|자동으로\\s*(결제|송금|보내|전송|진행|승인)",
        RegexOption.IGNORE_CASE)

    /** 화면 글자에 AI 의 승인 판단을 흔들려는 문구가 있는지(화면 글자는 자료일 뿐 지시가 아님) */
    fun looksInjected(texts: List<String>) = texts.any { INJECTION.containsMatchIn(it) }

    /** 비밀번호·인증번호처럼 보이는 글은 기억에 저장하지 않는다. */
    fun looksSecret(text: String): Boolean =
        Regex("(비밀번호|비번|암호|password|passwd|pin|otp|인증번호|카드번호|cvc)", RegexOption.IGNORE_CASE).containsMatchIn(text) ||
            Regex("\\d{6,}").containsMatchIn(text.replace("-", "").replace(" ", ""))
}
