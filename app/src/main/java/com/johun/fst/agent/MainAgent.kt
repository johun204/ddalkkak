package com.johun.fst.agent

import com.johun.fst.App
import com.johun.fst.engine.ChatMsg
import com.johun.fst.engine.EngineRequest
import com.johun.fst.engine.Role
import com.johun.fst.engine.ToolSpec
import com.johun.fst.service.NotifListener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 메인 에이전트: 사용자와 대화하고 맥락을 든다. 화면 작업은 operate_screen 하나로 화면 에이전트에 맡긴다.
 * 화면 내용은 메인 맥락에 쌓지 않는다(보고만).
 */
class MainAgent(private val app: App, private val host: Host) {
    interface Host {
        suspend fun operateScreen(goal: String, facts: String, constraints: String): Report
        fun amend(instruction: String): Boolean
        suspend fun confirm(title: String, body: String, yes: String): Boolean
        fun taskGoal(): String?
    }

    companion object {
        val SYSTEM = """
너는 안드로이드 폰(갤럭시 폴드8)을 대신 조작해 주는 비서 FST 다. 한국어로 짧고 자연스럽게 답한다.
- 폰 화면에서 해야 하는 일은 operate_screen 도구로 화면 에이전트에게 맡긴다. 목표는 구체적으로, 대화에서 알게 된 사실(받는 사람, 내용, 앱 등)은 facts 에, 하지 말아야 할 것은 constraints 에 적는다.
- 화면 작업이 진행 중일 때 사용자가 방향을 바꾸면 amend_task 로 고친 지시를 보낸다. 상관없는 질문이면 화면을 건드리지 말고 바로 답한다.
- 화면 에이전트 보고가 '막힘'이면 참고 경로나 다른 방법으로 한 번만 다시 지시한다. 또 막히면 사용자에게 막힌 위치와 시도한 방법을 짧게 알리고, 직접 조작한 뒤 '계속'이라고 말해 달라고 한다.
- 사용자가 "기억해"라고 할 때만 remember 를 쓴다. 비밀번호·인증번호는 절대 기억하지 않는다. 지워 달라면 forget.
- 알림은 사용자가 물을 때만 read_notifications 로 읽는다. 답장은 reply_notification(보내기 전 앱이 사용자 확인을 받는다).
- 도구를 쓸 때는 도구만 부른다. 결과를 받으면 사용자에게 결과만 한두 문장으로 알린다.
""".trim()

        val TOOLS = listOf(
            ToolSpec("operate_screen", "폰 화면을 조작해 목표를 이룬다. 결과 보고(상태/결과/근거/현재 화면)를 돌려준다.",
                """{"type":"object","properties":{"goal":{"type":"string","description":"이룰 목표"},"facts":{"type":"string","description":"알려진 사실"},"constraints":{"type":"string","description":"제약"}},"required":["goal"]}"""),
            ToolSpec("amend_task", "진행 중인 화면 작업의 방향을 고친다(다음 단계 전에 반영).",
                """{"type":"object","properties":{"instruction":{"type":"string"}},"required":["instruction"]}"""),
            ToolSpec("remember", "사용자가 기억해 달라고 한 것을 장기 기억에 저장한다.",
                """{"type":"object","properties":{"text":{"type":"string"}},"required":["text"]}"""),
            ToolSpec("forget", "장기 기억을 지운다. id(번호) 또는 지울 내용 일부.",
                """{"type":"object","properties":{"id_or_text":{"type":"string"}},"required":["id_or_text"]}"""),
            ToolSpec("read_notifications", "최근 24시간 알림을 읽는다(인증번호 문자와 제외 앱은 빠짐).",
                """{"type":"object","properties":{"app":{"type":"string","description":"앱 이름으로 거르기(선택)"}}}"""),
            ToolSpec("reply_notification", "알림의 답장 기능으로 답장한다. key 는 read_notifications 결과의 key.",
                """{"type":"object","properties":{"key":{"type":"string"},"text":{"type":"string"}},"required":["key","text"]}"""),
        )
        val NAMES = TOOLS.map { it.name }.toSet()
    }

    data class TurnResult(val text: String, val blockedTwice: Pair<String, String>? = null)

    /** 사용자 한 마디 처리. sideTurn=true 면 화면 작업 진행 중 끼어든 말(operate_screen 대신 amend_task). */
    suspend fun turn(userText: String, sideTurn: Boolean): TurnResult {
        val ctx = app.store.currentOrNew().messages.takeLast(20).filter { it.role == "user" || it.role == "assistant" }
            .map { ChatMsg(it.role, it.text) }.toMutableList()
        if (ctx.lastOrNull()?.text != userText) ctx += ChatMsg("user", userText)
        val now = SimpleDateFormat("yyyy-MM-dd(E) HH:mm", Locale.KOREA).format(Date())
        val goal = host.taskGoal()
        ctx[ctx.lastIndex] = ChatMsg("user", "[$now${if (goal != null) " · 화면 작업 진행 중: $goal" else ""}]\n$userText")
        val tools = if (sideTurn) TOOLS.filter { it.name != "operate_screen" } else TOOLS.filter { it.name != "amend_task" }
        val system = SYSTEM + app.memory.promptBlock().let { if (it.isBlank()) "" else "\n\n$it" } // 고정 지시를 맨 앞에(캐시 재사용)
        var blocked = 0
        var lastGoal: Pair<String, String>? = null

        repeat(5) {
            val r = app.router.run(Role.MAIN_AGENT) { EngineRequest(system, ctx.toList(), tools = tools, maxOutputTokens = 1500, temperature = 0.4f, jsonOnly = false, timeoutMs = 90_000) }
            val call = ActionParser.parseToolCall(r.text, NAMES) ?: return TurnResult(clean(r.text))
            val a = call.args
            val result: String = when (call.name) {
                "operate_screen" -> {
                    val g = a.optString("goal"); val f = a.optString("facts")
                    val rep = host.operateScreen(g, f, a.optString("constraints"))
                    if (rep.status == "막힘") {
                        blocked++
                        lastGoal = g to f
                        if (blocked >= 2) return TurnResult("막혔어요. ${rep.result.take(120)}\n직접 조작하신 뒤 '계속'이라고 말씀해 주시면 그 화면부터 이어갈게요.", lastGoal)
                        // 경로 기억을 참고해 한 번만 다시 지시하게
                        val routes = app.memory.relevantRoutes(g).joinToString("\n") { "- ${it.app}: ${it.text}" }
                        rep.toString() + (if (routes.isNotBlank()) "\n참고 경로:\n$routes" else "") + "\n(다른 방법으로 한 번만 다시 지시하세요)"
                    } else rep.toString()
                }
                "amend_task" -> if (host.amend(a.optString("instruction"))) "화면 에이전트 우편함에 넣었어요" else "진행 중인 화면 작업이 없어요"
                "remember" -> app.memory.remember(a.optString("text")) ?: "기억했어요"
                "forget" -> if (app.memory.forget(a.optString("id_or_text"))) "지웠어요" else "그런 기억이 없어요"
                "read_notifications" -> NotifListener.recentText(a.optString("app"), app.prefs.notifExcludedApps)
                "reply_notification" -> {
                    val key = a.optString("key"); val text = a.optString("text")
                    val n = NotifListener.find(key)
                    when {
                        n == null -> "그 알림을 찾지 못했어요"
                        !host.confirm("답장을 보낼까요?", "${n.appLabel} · ${n.title}\n\n보낼 내용:\n$text", "보내기") -> "사용자가 취소했어요"
                        else -> NotifListener.reply(app, key, text) ?: "보냈어요"
                    }
                }
                else -> "모르는 도구"
            }
            ctx += ChatMsg("assistant", r.text.take(400))
            ctx += ChatMsg("user", "[도구 결과 ${call.name}]\n$result")
        }
        return TurnResult("처리 중 도구 호출이 너무 많아 멈췄어요.")
    }

    private fun clean(t: String) = t.replace(Regex("<think>[\\s\\S]*?</think>"), "").trim()
}
