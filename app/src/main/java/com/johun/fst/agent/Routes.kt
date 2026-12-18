package com.johun.fst.agent

import com.johun.fst.screen.UiElement
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 성공한 화면 작업의 동작 순서를 저장해 같은 목표가 오면 모델 없이 다시 실행한다.
 * 단계마다 지금 화면(앱 + 같은 글자의 요소)이 저장 때와 맞는지 확인하고, 다르면 그 자리에서 모델로 넘긴다.
 * 모델이 끝까지 성공하면 새 경로로 덮어쓰고, 경로가 [MAX_FAILS]번 연속 어긋나면 버린다.
 */
class RouteBook(private val file: File) {
    data class Step(
        val pkg: String?, val type: String, val label: String = "", val cls: String = "",
        /** 저장 때 요소 가운데(화면 비율 0..1) — 같은 글자가 여럿이면 가까운 것 */
        val cx: Float = 0f, val cy: Float = 0f,
        val app: String? = null, val text: String? = null, val direction: String? = null, val amount: String? = null, val submit: Boolean = false,
        /** 저장 때 AI 의 승인 판정(다시 실행할 때도 그대로 확인받음). null 이면 낱말 규칙 */
        val confirm: String? = null,
    )
    data class Route(val goal: String, val steps: List<Step>, val fails: Int = 0, val time: Long = System.currentTimeMillis())

    private val routes = mutableMapOf<String, Route>()

    init {
        runCatching {
            val a = JSONArray(file.readText())
            for (i in 0 until a.length()) fromJson(a.getJSONObject(i)).let { routes[key(it.goal)] = it }
        }
    }

    @Synchronized fun all(): List<Route> = routes.values.sortedByDescending { it.time }
    @Synchronized fun find(goal: String): Route? = routes[key(goal)]

    @Synchronized fun save(goal: String, steps: List<Step>) {
        if (steps.isEmpty()) return
        routes[key(goal)] = Route(goal, steps)
        while (routes.size > MAX_ROUTES) routes.remove(routes.minBy { it.value.time }.key)
        write()
    }

    /** 경로가 지금 화면과 어긋남. 연속 [MAX_FAILS]번이면 지우고 true. */
    @Synchronized fun failed(goal: String): Boolean {
        val k = key(goal)
        val r = routes[k] ?: return false
        val removed = r.fails + 1 >= MAX_FAILS
        if (removed) routes.remove(k) else routes[k] = r.copy(fails = r.fails + 1)
        write()
        return removed
    }

    @Synchronized fun remove(goal: String) { routes.remove(key(goal)); write() }
    @Synchronized fun clear() { routes.clear(); write() }

    private fun write() = file.writeText(JSONArray(routes.values.map(::toJson)).toString())

    companion object {
        const val MAX_FAILS = 2
        const val MAX_ROUTES = 100

        /** 같은 목표 판정: 띄어쓰기·문장부호·대소문자 무시 */
        fun key(goal: String) = goal.lowercase().filter { it.isLetterOrDigit() }

        /** 요소 없이도 되는 동작(앱 확인 안 함) */
        private val ANYWHERE = setOf("open_app", "home", "recents", "notifications")
        /** 저장할 수 있는 동작 */
        private val REPLAYABLE = setOf("tap", "long_press", "type", "scroll", "back", "home", "recents", "open_app", "notifications")

        /** 실행한 동작을 경로 단계로. 다시 실행하기 어려운 것(좌표만 있는 터치, 글자 없는 요소, 끌기 등)은 null → 이 작업은 경로로 저장 안 함 */
        fun stepOf(a: Action, el: UiElement?, pkg: String?, w: Int, h: Int): Step? {
            if (a.type !in REPLAYABLE) return null
            if (a.type in setOf("tap", "long_press") && (el == null || el.label.isBlank())) return null
            return Step(pkg, a.type, el?.label?.trim().orEmpty(), el?.cls.orEmpty(),
                el?.let { it.box.cx / w.toFloat() } ?: 0f, el?.let { it.box.cy / h.toFloat() } ?: 0f,
                a.app, a.text, a.direction, a.amount, a.submit, a.confirm)
        }

        /**
         * 지금 화면에서 이 단계를 할 수 있으면 (동작, 대상 요소), 화면이 저장 때와 다르면 null.
         * 확인: 같은 앱 + (누르기면) 같은 글자·같은 종류의 요소가 보임.
         */
        fun locate(s: Step, pkg: String?, elements: List<UiElement>, w: Int, h: Int): Pair<Action, UiElement?>? {
            if (s.type !in ANYWHERE && s.pkg != null && s.pkg != pkg) return null
            val base = Action(s.type, app = s.app, text = s.text, direction = s.direction, amount = s.amount, submit = s.submit, confirm = s.confirm, reason = "저장된 경로")
            return when (s.type) {
                "tap", "long_press" -> {
                    val el = elements.filter { !it.covered && it.label.trim() == s.label && (s.cls.isEmpty() || it.cls == s.cls) }
                        .minByOrNull { val dx = it.box.cx / w.toFloat() - s.cx; val dy = it.box.cy / h.toFloat() - s.cy; dx * dx + dy * dy }
                        ?: return null
                    base.copy(mark = el.mark) to el
                }
                "type" -> {
                    val edits = elements.filter { it.editable }
                    val el = edits.firstOrNull { it.label.trim() == s.label } ?: edits.firstOrNull() ?: return null
                    base.copy(mark = el.mark) to el
                }
                else -> base to null
            }
        }

        fun toJson(r: Route) = JSONObject().put("goal", r.goal).put("fails", r.fails).put("time", r.time).put("steps", JSONArray(r.steps.map { s ->
            JSONObject().put("pkg", s.pkg).put("type", s.type).put("label", s.label).put("cls", s.cls).put("cx", s.cx.toDouble()).put("cy", s.cy.toDouble())
                .put("app", s.app).put("text", s.text).put("direction", s.direction).put("amount", s.amount).put("submit", s.submit).put("confirm", s.confirm)
        }))

        fun fromJson(j: JSONObject) = Route(j.getString("goal"), j.getJSONArray("steps").let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
                fun str(k: String) = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotEmpty() }
                Step(str("pkg"), o.getString("type"), o.optString("label"), o.optString("cls"), o.optDouble("cx").toFloat(), o.optDouble("cy").toFloat(),
                    str("app"), str("text"), str("direction"), str("amount"), o.optBoolean("submit"), str("confirm"))
            }
        }, j.optInt("fails"), j.optLong("time"))
    }
}
