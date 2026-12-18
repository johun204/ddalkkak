package com.johun.fst.agent

import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
import android.util.Log
import com.johun.fst.App
import com.johun.fst.service.FstAccessibilityService
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 자동 채점: 정해 둔 작업(assets/eval_tasks.json)을 차례로 돌려 성공률·단계·시간·토큰을 잰다.
 * 고칠 때마다 같은 목록을 돌려 좋아졌는지 숫자로 본다. 되돌리기 어려운 동작은 목록에 넣지 않는다(읽기·이동만).
 * 실행: adb shell am broadcast -a com.johun.fst.CMD -p com.johun.fst --es eval all [--ez replay true]
 * 결과: logcat FST_EVAL 과 앱 내부 eval/결과.json
 */
object Eval {
    data class Case(val id: String, val goal: String, val pkg: String?, val text: List<String>)
    data class Result(val id: String, val pass: Boolean, val status: String, val steps: Int, val modelCalls: Int, val ms: Long, val tokens: Int, val note: String)

    fun cases(json: String): List<Case> = JSONArray(json).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            Case(o.getString("id"), o.getString("goal"), o.optString("pkg").ifEmpty { null },
                o.optJSONArray("text")?.let { t -> (0 until t.length()).map { t.getString(it) } }.orEmpty())
        }
    }

    /** 성공 판정: 끝 화면이 기대한 앱이고, 기대 글자 중 하나가 화면 요소에 보임 */
    fun pass(c: Case, pkg: String?, labels: List<String>) =
        (c.pkg == null || c.pkg == pkg) && (c.text.isEmpty() || c.text.any { t -> labels.any { it.contains(t, ignoreCase = true) } })

    @Volatile var running = false

    private fun allText(n: android.view.accessibility.AccessibilityNodeInfo?, depth: Int = 0): List<String> {
        if (n == null || depth > 40) return emptyList()
        val own = listOfNotNull(n.text?.toString(), n.contentDescription?.toString()).filter { it.isNotBlank() }
        return own + (0 until n.childCount).flatMap { allText(n.getChild(it), depth + 1) }
    }

    suspend fun run(app: App, only: Set<String>?, replay: Boolean) {
        if (running) { Log.i(TAG, "이미 채점 중"); return }
        running = true
        val results = mutableListOf<Result>()
        try {
            val all = cases(app.assets.open("eval_tasks.json").bufferedReader().use { it.readText() })
            val list = all.filter { only == null || it.id in only }
            Log.i(TAG, "시작: ${list.size}개 · 저장된 경로 ${if (replay) "사용" else "끔"} · AI ${app.prefs.aiMode} · 이미지 아끼기 ${app.prefs.leanImages}")
            for (c in list) {
                val svc = FstAccessibilityService.instance ?: run { Log.i(TAG, "접근성 서비스 꺼짐 — 중단"); return }
                svc.global(GLOBAL_ACTION_HOME)
                delay(1500)
                val t0 = System.currentTimeMillis()
                val rep = withTimeoutOrNull(TIMEOUT_MS) { app.controller.operateScreen(c.goal, "", "", replay) }
                    ?: run { app.controller.stopNow(); delay(1000); Report("막힘", "시간 초과") }
                val ms = System.currentTimeMillis() - t0
                val end = FstAccessibilityService.instance?.readScreen(withShot = false)
                val log = app.store.current.value?.tasks?.lastOrNull()
                val steps = log?.steps?.filter { it.engine.isNotEmpty() }.orEmpty()
                // 판정은 화면의 모든 글자로(제목처럼 누를 수 없는 글자도)
                val texts = end?.elements?.map { it.label }.orEmpty() + end?.title.orEmpty() + allText(FstAccessibilityService.instance?.rootInActiveWindow)
                val r = Result(c.id, end != null && pass(c, end.pkg, texts), rep.status, steps.size,
                    log?.modelCalls ?: 0, ms, steps.sumOf { it.tokens.coerceAtLeast(0) }, rep.result.take(80))
                results += r
                Log.i(TAG, "${if (r.pass) "통과" else "실패"} ${c.id} · ${r.status} · 단계 ${r.steps}(모델 ${r.modelCalls}) · ${r.ms / 1000.0}초 · 토큰 ${r.tokens} · ${r.note}")
            }
        } finally {
            running = false
            if (results.isNotEmpty()) {
                val ok = results.count { it.pass }
                Log.i(TAG, "요약: 통과 $ok/${results.size} · 평균 ${"%.1f".format(results.map { it.ms }.average() / 1000)}초 · 평균 단계 ${"%.1f".format(results.map { it.steps }.average())}" +
                    " · 평균 모델 호출 ${"%.1f".format(results.map { it.modelCalls }.average())} · 평균 토큰 ${results.map { it.tokens }.average().toInt()}")
                File(app.filesDir, "eval").apply { mkdirs() }.resolve("${System.currentTimeMillis()}.json").writeText(JSONArray(results.map {
                    JSONObject().put("id", it.id).put("pass", it.pass).put("status", it.status).put("steps", it.steps).put("modelCalls", it.modelCalls)
                        .put("ms", it.ms).put("tokens", it.tokens).put("note", it.note)
                }).toString())
            }
        }
    }

    private const val TAG = "FST_EVAL"
    private const val TIMEOUT_MS = 150_000L
}
