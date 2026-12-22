package com.johun.ddalkkak.agent

import com.johun.ddalkkak.screen.UiElement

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
     * 2) AI 가 판정한 동작(a.confirm 있음)은 AI 판정만으로 정한다(버튼 낱말로 뒤집지 않음, 사용자 결정 2026-12-18).
     *    AI 를 거치지 않은 동작(라이브 화면 글자 찾기·즉시 명령·판정 빠짐)은 보내기·결제·삭제처럼 보이면 확인받는다(사용자 결정 2026-12-19).
     * 3) 화면에 AI 의 승인 판단을 조종하려는 글이 있으면 AI 의 '불필요'를 믿지 않고 누르기·보내기 전에 확인한다(보안 장치).
     * @param pkg 지금 화면의 앱  @param appPkg open_app 이 열려는 앱  @param screenTexts 화면 글자(조종 문구 검사용)
     */
    fun check(a: Action, target: UiElement?, pkg: String?, appPkg: String?, rules: Rules,
              screenTexts: List<String> = emptyList()): Verdict {
        if (appPkg != null && appPkg in rules.blockedApps) return Verdict.Blocked("손대지 않을 앱으로 지정되어 있어요")
        if (pkg != null && pkg in rules.blockedApps && a.type !in setOf("back", "home", "recents", "wait", "ask", "done", "open_app"))
            return Verdict.Blocked("손대지 않을 앱 화면이에요")
        if (a.type == "type" && target?.password == true) return Verdict.Password
        val acts = a.type in setOf("tap", "long_press", "double_tap", "type")
        val presses = a.type in setOf("tap", "long_press", "double_tap") || (a.type == "type" && a.submit)
        val label = target?.label.orEmpty()
        if (acts) {
            if (presses) rules.keywords.firstOrNull { it.isNotBlank() && label.contains(it.trim(), true) }
                ?.let { return Verdict.Confirm(if (isSend(label)) Kind.SEND else Kind.SENSITIVE, "'$label' — 항상 확인하도록 적어 둔 낱말이에요") }
            if (pkg != null && pkg in PERMISSION_PKGS) return Verdict.Confirm(Kind.PERMISSION, "권한 허용 창이에요")
            if (pkg != null && pkg in rules.confirmApps) return Verdict.Confirm(Kind.APP, "확인하도록 지정한 앱이에요")
        }
        // AI 가 괜찮다고 해도 꼭 확인(사용자 결정 2026-12-23: 계정 연결·로그인·초기화·결제 등). TV 계정 연결 창에서 "○○님의 계정 사용"을 그냥 누른 일
        if (a.type in setOf("tap", "long_press", "double_tap") && !looksInjected(screenTexts)) mustAsk(label, pkg, screenTexts)?.let { return it }
        val ai = a.confirm
        if (ai != null && ai != "none") return Verdict.Confirm(kindOf(ai), a.confirmWhy.ifBlank { aiReason(ai) })
        if (ai == null) keywordHit(a, target)?.let { return it }
        if (presses && looksInjected(screenTexts)) return Verdict.Confirm(Kind.INJECTION, "화면에 AI 에게 하는 지시처럼 보이는 글이 있어 직접 확인받아요")
        return Verdict.Ok
    }

    private val MUST = Regex("로그인|다른 (아이디|계정)|아이디로 |로그아웃|회원 ?가입|탈퇴|계정(으로|을|를)? ?(사용|연결|추가|선택|계속|전환|삭제)|계정 연동|결제|구매|송금|이체|주문하기|초기화|재설정|" +
        "sign ?(in|out|up)|log ?(in|out)|purchase|checkout|factory reset|\\bpay\\b|\\bbuy\\b", RegexOption.IGNORE_CASE)
    private val GO_ON = Regex("^(계속|확인|동의|동의하고 계속|허용|예|네|다음|완료|연결|continue|ok|yes|agree|allow|next)$", RegexOption.IGNORE_CASE)
    /** 시계의 스톱워치·타이머 '초기화'는 되돌리기 어려운 일이 아니다 */
    private val CLOCKS = setOf("com.sec.android.app.clockpackage", "com.google.android.deskclock")

    /** 버튼 이름이 그런 것이거나, 그런 안내가 뜬 작은 화면(대화 상자)의 '계속·확인' 버튼 */
    fun mustAsk(label: String, pkg: String?, texts: List<String>): Verdict.Confirm? {
        if (pkg in CLOCKS) return null
        val l = label.trim()
        if (l.length <= 40 && MUST.containsMatchIn(l)) return Verdict.Confirm(Kind.SENSITIVE, "계정·결제·초기화처럼 되돌리기 어려운 동작이라 확인받아요")
        if (GO_ON.matches(l) && texts.distinct().size <= 25) texts.firstOrNull { it.length <= 120 && MUST.containsMatchIn(it) }
            ?.let { return Verdict.Confirm(Kind.SENSITIVE, "'${it.take(40)}' 창의 버튼이라 확인받아요") }
        return null
    }

    /** 기본 낱말 규칙 — AI 판정이 없는 동작의 확인, 그리고 AI 가 이것과 다르게 본 경우를 조작 기록에 남기는 데 쓴다 */
    fun keywordHit(a: Action, target: UiElement?): Verdict.Confirm? {
        if (a.type !in setOf("tap", "long_press", "double_tap")) return null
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
}
