package com.johun.fst.service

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
import com.johun.fst.App
import com.johun.fst.R
import com.johun.fst.ui.MainActivity

/** 포그라운드 서비스로 상주. 잠금/해제를 받아 작업을 일시정지·재개한다. */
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
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, AgentService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, App.CH_RUN).setSmallIcon(R.drawable.ic_fst)
            .setContentTitle("FST 대기 중").setContentText("타일이나 채팅으로 부르세요")
            .setContentIntent(open).addAction(0, "멈춤", stop).setOngoing(true).build()
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && intent?.getBooleanExtra(EXTRA_MIC, false) == true
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or (if (mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        runCatching { startForeground(App.NOTI_RUN, n, type) }.onFailure { startForeground(App.NOTI_RUN, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) }
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterReceiver(screen)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.johun.fst.STOP"
        const val EXTRA_MIC = "mic"
        /** 앞에 보이는 화면(활동·타일)에서 불러야 마이크 유형으로 올라간다. */
        fun start(c: Context, mic: Boolean) = runCatching { c.startForegroundService(Intent(c, AgentService::class.java).putExtra(EXTRA_MIC, mic)) }
    }
}
