package com.johun.fst.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.johun.fst.App

/**
 * adb 셸에서 명령을 넣는 통로(시험·자동화용).
 * 매니페스트에서 android.permission.DUMP 로 보호 → 셸·시스템만 보낼 수 있고 다른 앱은 못 보낸다.
 * 예: adb shell am broadcast -a com.johun.fst.CMD --es text "번호 보여줘"
 *     adb shell am broadcast -a com.johun.fst.CMD --ez dump true   → 마지막 작업 기록을 logcat(FST_DUMP)으로
 */
class ShellCommandReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = App.get(c)
        val ctl = app.controller
        when {
            i.getBooleanExtra("dump", false) -> dump(app)
            i.getBooleanExtra("voice", false) -> ctl.startVoice()
            i.hasExtra("answer") -> ctl.answerPrompt(i.getIntExtra("answer", 0))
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
                Log.i(TAG, "step ${st.n} ${st.action} → ${st.note} | ${st.engine} 모델 ${st.modelMs}ms 읽기 ${st.readMs}ms 가리키기 ${st.pointMs}ms 터치 ${st.actMs}ms 토큰 ${st.tokens}")
            }
        }
    }

    private companion object { const val TAG = "FST_DUMP" }
}
