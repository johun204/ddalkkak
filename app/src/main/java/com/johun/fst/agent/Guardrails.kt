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

    enum class Kind { SEND, SENSITIVE, PERMISSION, APP, MODEL }

    sealed interface Verdict {
        data object Ok : Verdict
        data class Confirm(val kind: Kind, val reason: String) : Verdict
        data object Password : Verdict
        data class Blocked(val reason: String) : Verdict
    }

    data class Rules(
        val keywords: List<String> = DEFAULT_KEYWORDS,
        val confirmApps: Set<String> = emptySet(),
        val blockedApps: Set<String> = emptySet(),
    )

    /**
     * @param pkg 지금 화면의 앱
     * @param appPkg open_app 이 열려는 앱(없으면 null)
     */
    fun check(a: Action, target: UiElement?, pkg: String?, appPkg: String?, rules: Rules): Verdict {
        if (appPkg != null && appPkg in rules.blockedApps) return Verdict.Blocked("손대지 않을 앱으로 지정되어 있어요")
        if (pkg != null && pkg in rules.blockedApps && a.type !in setOf("back", "home", "recents", "wait", "ask", "done", "open_app"))
            return Verdict.Blocked("손대지 않을 앱 화면이에요")
        val acts = a.type in setOf("tap", "long_press", "type")
        if (a.type == "type" && target?.password == true) return Verdict.Password
        if (acts) {
            val label = target?.label.orEmpty().lowercase()
            if (label.isNotEmpty()) {
                if (a.type != "type" && SEND_WORDS.any { label.contains(it) }) return Verdict.Confirm(Kind.SEND, "'${target!!.label}' 를 누르면 다른 사람에게 전달돼요")
                rules.keywords.firstOrNull { it.isNotBlank() && label.contains(it.lowercase()) }?.let {
                    if (a.type != "type") return Verdict.Confirm(Kind.SENSITIVE, "'${target!!.label}' 는 민감한 동작이에요")
                }
            }
            if (pkg != null && pkg in PERMISSION_PKGS) return Verdict.Confirm(Kind.PERMISSION, "권한 허용 창이에요")
            if (pkg != null && pkg in rules.confirmApps) return Verdict.Confirm(Kind.APP, "확인하도록 지정한 앱이에요")
        }
        if (a.risky) return Verdict.Confirm(Kind.MODEL, a.reason.ifBlank { "AI가 위험하다고 표시한 동작이에요" })
        return Verdict.Ok
    }

    /** 비밀번호·인증번호처럼 보이는 글은 기억에 저장하지 않는다. */
    fun looksSecret(text: String): Boolean =
        Regex("(비밀번호|비번|암호|password|passwd|pin|otp|인증번호|카드번호|cvc)", RegexOption.IGNORE_CASE).containsMatchIn(text) ||
            Regex("\\d{6,}").containsMatchIn(text.replace("-", "").replace(" ", ""))
}
