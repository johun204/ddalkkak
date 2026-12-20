package com.johun.ddalkkak.service

import android.app.Activity
import android.app.KeyguardManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/**
 * 잠겨서 화면이 꺼져 있을 때: 화면을 켜고(turnScreenOn) Android 에 잠금 해제를 부탁해 패턴·PIN 입력 칸을 바로 띄운다.
 * 접근성 서비스의 깨우기 잠금(ACQUIRE_CAUSES_WAKEUP)으로는 화면이 켜지지 않았다(폴드8 실측 12-20). 입력은 Unlocker 가 한다.
 */
class WakeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true); setTurnScreenOn(true)
        getSystemService(KeyguardManager::class.java).requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = finish()
            override fun onDismissCancelled() = finish()
            override fun onDismissError() = finish()
        })
        Handler(Looper.getMainLooper()).postDelayed({ if (!isFinishing) finish() }, 20_000)
    }
}
