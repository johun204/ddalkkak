package com.johun.ddalkkak.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import com.johun.ddalkkak.App
import com.johun.ddalkkak.service.AgentService

/**
 * 기본 디지털 어시스턴트 호출(측면 버튼 길게 등) → 화면 없이 바로 음성 듣기.
 * 앞에 보이는 활동에서 불러야 마이크 포그라운드 서비스를 올릴 수 있어 투명 활동으로 받고 곧바로 닫는다.
 */
class AssistActivity : Activity() {
    companion object { const val EXTRA_TALK = "talk" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = App.get(this)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // 마이크 허용이 없으면 앱을 열어 허용부터
            startActivity(android.content.Intent(this, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        } else {
            AgentService.start(this, mic = true)
            if (intent.getBooleanExtra(EXTRA_TALK, false)) app.controller.talk() else app.controller.startLive()
        }
        finish()
        overridePendingTransition(0, 0)
    }
}
