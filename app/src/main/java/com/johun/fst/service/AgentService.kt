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
        if (intent?.action == ACTION_SAY) {
            // 알림에서 바로 입력한 명령 → 글 명령 입력(메인 에이전트)으로
            androidx.core.app.RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_TEXT)?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() }?.let { App.get(this).controller.submit(it) }
            // 다시 올려야 입력칸의 '보내는 중' 표시가 사라진다
            runCatching { getSystemService(android.app.NotificationManager::class.java).notify(App.NOTI_RUN, notification()) }
            return START_STICKY
        }
        val n = notification()
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && intent?.getBooleanExtra(EXTRA_MIC, false) == true
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or (if (mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        runCatching { startForeground(App.NOTI_RUN, n, type) }.onFailure { startForeground(App.NOTI_RUN, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) }
        return START_STICKY
    }

    private fun notification(): android.app.Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, AgentService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        // 직접 답장처럼 알림에서 바로 명령 입력(RemoteInput 은 MUTABLE 이어야 함 — 이 앱의 내보내지 않은 서비스만 대상)
        val say = PendingIntent.getService(this, 2, Intent(this, AgentService::class.java).setAction(ACTION_SAY),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val input = androidx.core.app.RemoteInput.Builder(KEY_TEXT).setLabel("예: 유튜브에서 고양이 검색해 줘").build()
        val sayAction = NotificationCompat.Action.Builder(0, "명령 입력", say).addRemoteInput(input).setAllowGeneratedReplies(false).build()
        return NotificationCompat.Builder(this, App.CH_RUN).setSmallIcon(R.drawable.ic_fst)
            .setContentTitle("FST 작업 중").setContentText("알림에서 바로 명령을 넣거나 멈출 수 있어요")
            .setContentIntent(open).addAction(sayAction).addAction(0, "멈춤", stop).setOngoing(true).build()
    }

    override fun onDestroy() {
        unregisterReceiver(screen)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.johun.fst.STOP"
        const val ACTION_SAY = "com.johun.fst.SAY"
        private const val KEY_TEXT = "text"
        const val EXTRA_MIC = "mic"
        /** 앞에 보이는 화면(활동·타일)에서 불러야 마이크 유형으로 올라간다. */
        fun start(c: Context, mic: Boolean) = runCatching { c.startForegroundService(Intent(c, AgentService::class.java).putExtra(EXTRA_MIC, mic)) }
        fun stop(c: Context) = runCatching { c.stopService(Intent(c, AgentService::class.java)) }
    }
}
