package com.johun.fst.service

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 알림 읽기(요청 시에만 꺼내 씀). 최근 24시간·최대 50개만 메모리에, 장기 기억에는 저장하지 않는다.
 * 인증번호 문자와 제외 앱은 담지 않는다. 앱을 열지 않으므로 읽음 표시가 뜨지 않는다.
 */
class NotifListener : NotificationListenerService() {
    data class N(val key: String, val pkg: String, val appLabel: String, val title: String, val text: String, val time: Long, val reply: Notification.Action?)

    companion object {
        private val items = ArrayDeque<N>()
        @Volatile var connected = false
        private val OTP = Regex("(인증\\s*번호|인증코드|확인\\s*코드|verification|otp|passcode|보안코드)", RegexOption.IGNORE_CASE)

        fun isOtp(title: String, text: String) = OTP.containsMatchIn("$title $text") && Regex("\\d{4,8}").containsMatchIn(text)

        @Synchronized fun add(n: N) {
            items.removeAll { it.key == n.key }
            items.addFirst(n)
            prune()
        }

        @Synchronized private fun prune() {
            val cut = System.currentTimeMillis() - 86_400_000
            items.removeAll { it.time < cut }
            while (items.size > 50) items.removeLast()
        }

        @Synchronized fun find(key: String) = items.firstOrNull { it.key == key }

        @Synchronized fun recentText(app: String, excluded: Set<String>): String {
            if (!connected) return "알림 접근 권한이 꺼져 있어요. 설정 > 권한 점검표에서 켜 주세요."
            prune()
            val fmt = SimpleDateFormat("M/d HH:mm", Locale.KOREA)
            val list = items.filter { it.pkg !in excluded && (app.isBlank() || it.appLabel.contains(app) || it.pkg.contains(app, true)) }.take(20)
            if (list.isEmpty()) return "최근 알림이 없어요"
            return list.joinToString("\n") { "key=${it.key} · ${fmt.format(Date(it.time))} · ${it.appLabel} · ${it.title}: ${it.text.take(150)}${if (it.reply != null) " (답장 가능)" else ""}" }
        }

        /** 알림 답장(RemoteInput). 실패하면 이유. */
        fun reply(ctx: Context, key: String, text: String): String? {
            val n = find(key) ?: return "알림이 사라졌어요"
            val act = n.reply ?: return "이 알림은 답장 기능이 없어요"
            val inputs = act.remoteInputs ?: return "답장 칸이 없어요"
            val intent = Intent()
            val bundle = Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, text) } }
            RemoteInput.addResultsToIntent(inputs, intent, bundle)
            return runCatching { act.actionIntent.send(ctx, 0, intent); null }.getOrElse { "보내지 못했어요: ${it.message}" }
        }
    }

    override fun onListenerConnected() {
        connected = true
        runCatching { activeNotifications?.forEach(::onNotificationPosted) }
    }

    override fun onListenerDisconnected() { connected = false }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName || sbn.isOngoing) return
        val ex = sbn.notification.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        if (isOtp(title, text)) return
        val label = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString() }.getOrDefault(sbn.packageName)
        val reply = sbn.notification.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        add(N(sbn.key, sbn.packageName, label, title, text, sbn.postTime, reply))
    }
}
