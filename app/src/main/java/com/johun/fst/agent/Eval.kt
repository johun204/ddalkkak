package com.johun.fst.agent

import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
import android.util.Log
import com.johun.fst.App
import com.johun.fst.screen.ScreenReader
import com.johun.fst.service.FstAccessibilityService
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray

/**
 * 자동 채점(개발용, adb 로만): 정해 둔 작업(assets/eval_tasks.json, 읽기·이동만)을 차례로 돌려 통과·단계·모델 호출·시간을 잰다.
 * 실행: adb shell am broadcast -a com.johun.fst.CMD -p com.johun.fst --es eval all  → logcat FST_EVAL
 */
object Eval {
    data class Case(val id: String, val goal: String, val pkg: String?, val text: List<String>)

    fun cases(json: String): List<Case> = JSONArray(json).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            Case(o.getString("id"), o.getString("goal"), o.optString("pkg").ifEmpty { null },
                o.optJSONArray("text")?.let { t -> (0 until t.length()).map { t.getString(it) } }.orEmpty())
        }
    }

    /** 통과 = 스스로 '완료'로 끝냈고 + 끝 화면이 기대한 앱이며 기대 글자 중 하나가 보임 */
    fun pass(c: Case, status: String, pkg: String?, texts: List<String>) = status == "완료" &&
        (c.pkg == null || c.pkg == pkg) && (c.text.isEmpty() || c.text.any { t -> texts.any { it.contains(t, ignoreCase = true) } })

    @Volatile private var running = false

    suspend fun run(app: App, only: Set<String>?) {
        if (running) return
        running = true
        try {
            val list = cases(app.assets.open("eval_tasks.json").bufferedReader().use { it.readText() }).filter { only == null || it.id in only }
            Log.i(TAG, "시작: ${list.size}개 · AI ${app.prefs.aiMode}")
            var ok = 0
            for (c in list) {
                val svc = FstAccessibilityService.instance ?: return Log.i(TAG, "접근성 서비스 꺼짐 — 중단").let { }
                svc.global(GLOBAL_ACTION_HOME)
                delay(1500)
                val t0 = System.currentTimeMillis()
                val r = withTimeoutOrNull(150_000) { app.controller.runGoal(c.goal) } ?: run { app.controller.stopNow(); delay(1000); Result("막힘", "시간 초과") }
                val ms = System.currentTimeMillis() - t0
                val end = FstAccessibilityService.instance?.readScreen(withShot = false)
                val texts = end?.elements?.map { it.label }.orEmpty() + end?.title.orEmpty() + ScreenReader.allText(FstAccessibilityService.instance?.rootInActiveWindow)
                val pass = end != null && pass(c, r.status, end.pkg, texts)
                if (pass) ok++
                Log.i(TAG, "${if (pass) "통과" else "실패"} ${c.id} · ${r.status} · 단계 ${r.steps}(모델 ${r.modelCalls}) · ${ms / 1000.0}초 · 토큰 0 · ${r.text.take(80)}")
            }
            Log.i(TAG, "요약: 통과 $ok/${list.size}")
        } finally { running = false }
    }

    private const val TAG = "FST_EVAL"
}
