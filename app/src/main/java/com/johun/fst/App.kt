package com.johun.fst

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.johun.fst.agent.Controller
import com.johun.fst.engine.DeviceGuard
import com.johun.fst.engine.EngineId
import com.johun.fst.engine.EngineRouter
import com.johun.fst.engine.GeminiNanoEngine
import com.johun.fst.engine.LocalVlmEngine
import com.johun.fst.engine.RemoteApiEngine
import com.johun.fst.engine.Role
import com.johun.fst.ui.MainActivity
import java.io.File

class App : Application(), DeviceGuard {
    lateinit var prefs: Prefs
    lateinit var store: Store
    lateinit var memory: Memory
    lateinit var routes: com.johun.fst.agent.RouteBook
    lateinit var router: EngineRouter
    lateinit var controller: Controller
    lateinit var nano: GeminiNanoEngine
    lateinit var localVlm: LocalVlmEngine
    private lateinit var remoteMain: RemoteApiEngine
    private lateinit var remoteScreen: RemoteApiEngine

    /** 시작된(보이는) FST 화면 수 — 전체 화면·설정·PiP 모두 포함 */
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
        memory = Memory(File(filesDir, "memory.json"))
        routes = com.johun.fst.agent.RouteBook(File(filesDir, "routes.json"))
        nano = GeminiNanoEngine({ getSharedPreferences("fst", MODE_PRIVATE).getBoolean("nanoImage", false) }, { startedActivities > 0 })
        localVlm = LocalVlmEngine(this)
        remoteMain = RemoteApiEngine { prefs.mainProfile() }
        remoteScreen = RemoteApiEngine { prefs.screenProfile() }
        router = EngineRouter({ role -> if (prefs.aiMode == Prefs.MODE_GEMINI) com.johun.fst.engine.EngineChoice.NANO_ONLY else prefs.engineChoice(role) }, ::engine, this)
        controller = Controller(this)
        getSystemService(NotificationManager::class.java).apply {
            createNotificationChannel(NotificationChannel(CH_RUN, "FST 상주", NotificationManager.IMPORTANCE_LOW))
            createNotificationChannel(NotificationChannel(CH_ALERT, "FST 알림", NotificationManager.IMPORTANCE_HIGH))
        }
        if (prefs.autoDelete) store.purge(prefs.autoDeleteDays)
        // 발열 SEVERE 이상이면 폰 안 엔진을 바로 내린다
        getSystemService(PowerManager::class.java).addThermalStatusListener(mainExecutor) { st ->
            if (st >= PowerManager.THERMAL_STATUS_SEVERE) localVlm.release()
        }
    }

    fun engine(id: EngineId, role: Role) = when (id) {
        EngineId.REMOTE_API -> if (role == Role.MAIN_AGENT) remoteMain else remoteScreen
        EngineId.GEMINI_NANO -> nano
        EngineId.LOCAL_VLM -> localVlm
        EngineId.LOCAL_LLM -> null // Gemma 4 E2B(LiteRT-LM)는 2단계
    }

    override fun thermalSevere() = getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE

    override fun lowBattery(): Boolean {
        val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        val pct = b.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) * 100 / b.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val charging = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        return pct < 15 && !charging
    }

    fun notifyLocked() {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        getSystemService(NotificationManager::class.java).notify(NOTI_LOCK, NotificationCompat.Builder(this, CH_ALERT)
            .setSmallIcon(R.drawable.ic_fst).setContentTitle("FST 작업 일시정지").setContentText("잠금을 풀어 주시면 이어갈게요")
            .setContentIntent(pi).setAutoCancel(true).build())
    }

    fun clearLockedNotice() = getSystemService(NotificationManager::class.java).cancel(NOTI_LOCK)

    companion object {
        const val CH_RUN = "run"
        const val CH_ALERT = "alert"
        const val NOTI_RUN = 1
        const val NOTI_LOCK = 2
        fun get(c: Context) = c.applicationContext as App
    }
}
