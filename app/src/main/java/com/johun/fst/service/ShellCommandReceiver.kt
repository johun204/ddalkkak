package com.johun.fst.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.launch
import com.johun.fst.App

/**
 * adb 셸에서 명령을 넣는 통로(시험·자동화용).
 * 매니페스트에서 android.permission.DUMP 로 보호 → 셸·시스템만 보낼 수 있고 다른 앱은 못 보낸다.
 * 예: adb shell am broadcast -a com.johun.fst.CMD --es text "번호 보여줘"
 *     adb shell am broadcast -a com.johun.fst.CMD --ez dump true   → 마지막 작업 기록을 logcat(FST_DUMP)으로
 *     adb shell am broadcast -a com.johun.fst.CMD --es eval all       → 자동 채점(logcat FST_EVAL)
 */
class ShellCommandReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = App.get(c)
        val ctl = app.controller
        when {
            i.getBooleanExtra("dump", false) -> dump(app)
            // 자동 채점: --es eval all | id1,id2  [--ez replay true]
            i.hasExtra("eval") -> kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
                com.johun.fst.agent.Eval.run(app, i.getStringExtra("eval")?.takeIf { it != "all" }?.split(',')?.toSet(), i.getBooleanExtra("replay", false))
            }
            i.hasExtra("lean") -> app.prefs.leanImages = i.getBooleanExtra("lean", false)
            // 시험용: AI 연결 방식(gemini|server)과 화면용 서버 프로필의 모델 바꾸기(바꾸기 전 값을 logcat 에 남겨 되돌리기 쉽게)
            i.hasExtra("mode") -> { Log.i(TAG, "mode ${app.prefs.aiMode} → ${i.getStringExtra("mode")}"); app.prefs.aiMode = i.getStringExtra("mode")!! }
            i.hasExtra("model") -> app.prefs.screenProfile()?.let { p ->
                Log.i(TAG, "model ${p.model} → ${i.getStringExtra("model")}")
                app.prefs.profiles = app.prefs.profiles.map { if (it.id == p.id) it.copy(model = i.getStringExtra("model")!!) else it }
            }
            // 시험용: 실제 손가락 대신 '사용자 터치 감지'를 일으킨다(adb input 은 주입 터치라 걸러지므로)
            i.getBooleanExtra("faketouch", false) -> FstAccessibilityService.instance?.overlay?.onUserTouch?.invoke("adb 시험")
            i.hasExtra("vlm") -> vlmProbe(app, i.getIntExtra("vlm", 0))
            i.getBooleanExtra("voice", false) -> ctl.startLive()
            i.hasExtra("answer") -> ctl.answerPrompt(i.getIntExtra("answer", 0))
            i.hasExtra("live") -> ctl.liveTestTurn(i.getStringExtra("live").orEmpty())
            else -> i.getStringExtra("text")?.let { ctl.submit(it) }
        }
    }

    private fun dump(app: App) {
        val s = app.store.current.value ?: run { Log.i(TAG, "세션 없음"); return }
        val task = app.controller.task.value
        Log.i(TAG, "진행 중: ${task?.let { "${it.goal} 단계 ${it.step}" } ?: "없음"} · 확인 대기: ${app.controller.prompt.value?.title ?: "없음"} · 생각 중: ${app.controller.busy.value}")
        s.messages.takeLast(6).forEach { Log.i(TAG, "msg ${it.role}: ${it.text.take(300)}") }
        s.tasks.takeLast(3).forEach { t ->
            Log.i(TAG, "task ${t.status} · ${t.result.take(200)} · 첫동작 ${t.firstActionMs}ms · 단계 ${t.steps.size}")
            t.steps.forEach { st ->
                Log.i(TAG, "step ${st.n} ${st.action} → ${st.note} | ${st.engine} 모델 ${st.modelMs}ms 읽기 ${st.readMs}ms 가리키기 ${st.pointMs}ms 터치 ${st.actMs}ms 토큰 ${st.tokens} | 이유: ${st.reason}")
            }
        }
    }

    /** 폰 안 모델 점검: size=0 이면 글만, 아니면 size×size 회색 이미지. 결과·시간을 logcat 으로. */
    private fun vlmProbe(app: App, size: Int) {
        val pending = goAsync()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            try {
                val img = if (size > 0) android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.GRAY) } else null
                val t0 = System.currentTimeMillis()
                Log.i(TAG, "vlm 시작 size=$size")
                val r = app.localVlm.generate(com.johun.fst.engine.EngineRequest("짧게 답하세요.", listOf(com.johun.fst.engine.ChatMsg("user", if (img != null) "이 이미지의 색은?" else "1+1은?")),
                    listOfNotNull(img), maxOutputTokens = 16, temperature = 0f, timeoutMs = 120_000))
                Log.i(TAG, "vlm 끝 ${System.currentTimeMillis() - t0}ms: $r")
            } catch (e: Exception) { Log.i(TAG, "vlm 오류 ${e.message}") } finally { pending.finish() }
        }
    }

    private companion object { const val TAG = "FST_DUMP" }
}
