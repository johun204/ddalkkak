package com.johun.ddalkkak.service

import android.Manifest
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.johun.ddalkkak.App
import com.johun.ddalkkak.R
import com.johun.ddalkkak.ui.MainActivity

/**
 * 화면 작업·음성 듣기 중에만 올라가는 포그라운드 서비스(상단바 알림: 명령 입력·멈춤). 할 일이 없으면 내려서 알림도 없앤다(배터리 절약).
 * 앱 자체는 접근성 서비스로 살아 있으므로 평소에는 필요 없다. 잠금/해제를 받아 작업을 일시정지·재개한다.
 */
class AgentService : Service() {
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val ctl = App.get(c).controller
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> ctl.onScreenOff()
                Intent.ACTION_USER_PRESENT -> ctl.onUnlocked()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        registerReceiver(screen, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT) })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { App.get(this).controller.stopNow(); return START_STICKY }
        val n = notification()
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && intent?.getBooleanExtra(EXTRA_MIC, false) == true
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or (if (mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        runCatching { startForeground(App.NOTI_RUN, n, type) }.onFailure { startForeground(App.NOTI_RUN, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) }
        starting = false
        if (stopAfterStart) { stopAfterStart = false; stopSelf() }
        return START_STICKY
    }

    private fun notification(): android.app.Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, AgentService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        // 알림의 '말하기': 투명 활동으로 열어 마이크를 쓸 수 있게(작업 중이면 멈추지 않고 고쳐 말하기를 듣는다)
        val talk = PendingIntent.getActivity(this, 2, Intent(this, com.johun.ddalkkak.ui.AssistActivity::class.java)
            .putExtra(com.johun.ddalkkak.ui.AssistActivity.EXTRA_TALK, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, App.CH_RUN).setSmallIcon(R.drawable.ic_fst)
            .setContentTitle("딸깍 작업 중").setContentText("'말하기'로 말을 보태거나 '멈춤'으로 멈춰요")
            .setContentIntent(open).addAction(0, "말하기", talk).addAction(0, "멈춤", stop).setOngoing(true).build()
    }

    override fun onDestroy() {
        unregisterReceiver(screen)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        /** 켜는 중(startForeground 전)에 끄면 안드로이드가 앱을 죽인다(듣는 중 측면 버튼을 다시 누르면 나던 것, 12-23) → 다 켜진 뒤에 끈다 */
        @Volatile private var starting = false
        @Volatile private var stopAfterStart = false
        const val ACTION_STOP = "com.johun.ddalkkak.STOP"
        const val EXTRA_MIC = "mic"
        /** 앞에 보이는 화면(활동·타일)에서 불러야 마이크 유형으로 올라간다. */
        fun start(c: Context, mic: Boolean) = runCatching { stopAfterStart = false; starting = true; c.startForegroundService(Intent(c, AgentService::class.java).putExtra(EXTRA_MIC, mic)) }
        fun stop(c: Context) = runCatching { if (starting) stopAfterStart = true else c.stopService(Intent(c, AgentService::class.java)) }
    }
}
