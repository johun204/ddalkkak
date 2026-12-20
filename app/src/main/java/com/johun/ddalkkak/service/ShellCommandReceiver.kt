package com.johun.ddalkkak.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.johun.ddalkkak.App
import kotlinx.coroutines.launch

/**
 * adb 셸 시험 통로. 매니페스트에서 android.permission.DUMP 로 보호 → 셸·시스템만 보낼 수 있다.
 *   --es text "로그인 눌러"   말한 것처럼 처리(logcat FST_LIVE 에 시간)
 *   --ez dump true            최근 기록(logcat FST_DUMP)
 *   --es eval all|id,id       자동 채점(logcat FST_EVAL)
 *   --es mode gemini|server   --es model 이름   (바꾸기 전 값을 FST_DUMP 에)
 *   --ei answer N             화면 카드 N번 버튼     --ez voice true   듣기 시작     --ez faketouch true   사용자 터치 흉내
 */
class ShellCommandReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = App.get(c)
        val ctl = app.controller
        when {
            i.getBooleanExtra("dump", false) -> {
                Log.i(TAG, "확인 대기: ${ctl.prompt.value?.title ?: "없음"} · 진행 중: ${ctl.task.value?.goal ?: "없음"}")
                app.store.log.value.take(5).forEach { e -> Log.i(TAG, "기록 '${e.said}' → ${e.result} · ${e.ms}ms · ${e.steps.joinToString(" / ")}") }
            }
            i.hasExtra("eval") -> ctl.scope.launch { com.johun.ddalkkak.agent.Eval.run(app, i.getStringExtra("eval")?.takeIf { it != "all" }?.split(',')?.toSet()) }
            i.hasExtra("mode") -> { Log.i(TAG, "mode ${app.prefs.aiMode} → ${i.getStringExtra("mode")}"); app.prefs.aiMode = i.getStringExtra("mode")!! }
            i.hasExtra("model") -> app.prefs.server()?.let { p -> Log.i(TAG, "model ${p.model} → ${i.getStringExtra("model")}"); app.prefs.setServer(p.copy(model = i.getStringExtra("model")!!)) }
            i.getBooleanExtra("faketouch", false) -> FstAccessibilityService.instance?.overlay?.onUserTouch?.invoke("adb 시험")
            i.getBooleanExtra("voice", false) -> ctl.startLive()
            i.hasExtra("answer") -> ctl.answerPrompt(i.getIntExtra("answer", 0))
            else -> i.getStringExtra("text")?.let { ctl.hear(it) }
        }
    }

    private companion object { const val TAG = "FST_DUMP" }
}
