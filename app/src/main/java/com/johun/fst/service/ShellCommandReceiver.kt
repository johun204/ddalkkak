package com.johun.fst.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.johun.fst.App

/**
 * adb 셸에서 명령을 넣는 통로(테스트·자동화용).
 * 매니페스트에서 android.permission.DUMP 로 보호 → 셸·시스템만 보낼 수 있고 다른 앱은 못 보낸다.
 * 예: adb shell am broadcast -a com.johun.fst.CMD --es text "번호 보여줘"
 */
class ShellCommandReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val ctl = App.get(c).controller
        when {
            i.getBooleanExtra("voice", false) -> ctl.startVoice()
            i.hasExtra("answer") -> ctl.answerPrompt(i.getIntExtra("answer", 0))
            else -> i.getStringExtra("text")?.let { ctl.submit(it) }
        }
    }
}
