package com.johun.ddalkkak

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.johun.ddalkkak.agent.Controller
import com.johun.ddalkkak.engine.GeminiNanoEngine
import com.johun.ddalkkak.engine.RemoteApiEngine
import java.io.File

class App : Application() {
    lateinit var prefs: Prefs
    lateinit var store: Store
    lateinit var nano: GeminiNanoEngine
    lateinit var remote: RemoteApiEngine
    lateinit var controller: Controller

    /** 보이는 FST 화면 수(전체 화면·설정·작은 창). Gemini 는 이게 1 이상일 때만 동작한다. */
    @Volatile var startedActivities = 0
        private set

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: android.app.Activity) { startedActivities++ }
            override fun onActivityStopped(a: android.app.Activity) { startedActivities = (startedActivities - 1).coerceAtLeast(0) }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityResumed(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
        prefs = Prefs(this)
        store = Store(this)
        nano = GeminiNanoEngine { startedActivities > 0 }
        remote = RemoteApiEngine { prefs.server() }
        controller = Controller(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CH_RUN, "딸깍 작업 중", NotificationManager.IMPORTANCE_LOW))
        // v2.6 에서 없앤 기능의 남은 파일(폰 안 모델 1.5GB, 예전 대화 세션·기억·경로)
        listOf("models", "sessions").forEach { File(filesDir, it).deleteRecursively() }
        listOf("memory.json", "routes.json").forEach { File(filesDir, it).delete() }
    }

    companion object {
        const val CH_RUN = "run"
        const val NOTI_RUN = 1
        fun get(c: Context) = c.applicationContext as App
    }
}
