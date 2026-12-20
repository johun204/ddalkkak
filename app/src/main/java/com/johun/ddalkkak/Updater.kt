package com.johun.ddalkkak

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 업데이트: GitHub 공개 저장소의 최신 릴리스와 앱 버전을 비교하고, 새 버전이면 APK 를 받아 Android 설치 창을 띄운다.
 * (저장소가 공개여야 로그인 없이 읽힌다)
 */
object Updater {
    private const val LATEST = "https://api.github.com/repos/johun204/ddalkkak/releases/latest"

    /** sha256 = GitHub 이 주는 파일 해시(소문자 16진수, 없으면 null) */
    data class Release(val version: String, val apkUrl: String, val sha256: String? = null)

    /** 설치 결과(설정 화면이 보여 줌). null = 아직 없음 */
    val installState = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    /** 최신 릴리스(태그 "v3.4.0" → "3.4.0", 첫 .apk 파일). 못 읽으면 null */
    suspend fun latest(): Release? = withContext(Dispatchers.IO) {
        runCatching {
            val c = (URL(LATEST).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000; readTimeout = 10_000; setRequestProperty("Accept", "application/vnd.github+json")
            }
            c.inputStream.bufferedReader().use { parse(it.readText()) }
        }.getOrNull()
    }

    fun parse(json: String): Release? {
        val j = JSONObject(json)
        val assets = j.optJSONArray("assets") ?: return null
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("name").endsWith(".apk") } ?: return null
        val sha = apk.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase()
        return Release(j.optString("tag_name").removePrefix("v"), apk.optString("browser_download_url"), sha)
    }

    /** a 가 b 보다 새 버전인지("3.10.0" > "3.9.1") */
    fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    /**
     * APK 를 앱 캐시에 받는다. onProgress(0~100). 응답 코드·종류를 확인하고 .part 로 받은 뒤 해시가 맞을 때만 update.apk 로.
     * (공항·호텔 와이파이 로그인 페이지 같은 200 HTML 이 APK 로 저장돼 설치가 조용히 실패하던 것 대비)
     */
    suspend fun download(ctx: Context, r: Release, onProgress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val part = File(ctx.cacheDir, "update.apk.part")
        val f = File(ctx.cacheDir, "update.apk")
        f.delete()
        try {
            val c = (URL(r.apkUrl).openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 30_000; instanceFollowRedirects = true }
            if (c.responseCode !in 200..299) throw java.io.IOException("서버 응답 ${c.responseCode}")
            if (c.contentType?.contains("text/html", true) == true) throw java.io.IOException("APK 가 아닌 웹 페이지가 왔어요(와이파이 로그인 필요?)")
            val total = c.contentLengthLong
            val md = java.security.MessageDigest.getInstance("SHA-256")
            c.inputStream.use { inp ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var done = 0L; var n: Int
                    while (inp.read(buf).also { n = it } >= 0) {
                        out.write(buf, 0, n); md.update(buf, 0, n); done += n
                        if (total > 0) onProgress((done * 100 / total).toInt())
                    }
                }
            }
            if (total > 0 && part.length() != total) throw java.io.IOException("덜 받았어요(${part.length()}/$total)")
            r.sha256?.let { want -> hex(md.digest()).let { got -> if (got != want) throw java.io.IOException("파일 확인 실패(해시가 달라요)") } }
            if (!part.renameTo(f)) throw java.io.IOException("파일을 저장하지 못했어요")
            f
        } catch (e: Exception) { part.delete(); throw e }
    }

    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    /** 받은 APK 를 설치(Android 가 확인 창을 띄운다) */
    fun install(ctx: Context, apk: File) {
        val pi = ctx.packageManager.packageInstaller
        val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        installState.value = "설치 준비 중…"
        pi.openSession(id).use { s ->
            try {
                s.openWrite("update.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; s.fsync(out) }
                val cb = PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallResult::class.java), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                s.commit(cb.intentSender)
            } catch (e: Exception) { s.abandon(); installState.value = "설치하지 못했어요: ${e.message}"; throw e }
        }
    }

    /** 설치 결과 상태 → 사용자에게 보여 줄 말(성공이면 앱이 바로 새로 시작돼 보통 못 봄) */
    fun statusText(st: Int, msg: String?): String = when (st) {
        PackageInstaller.STATUS_SUCCESS -> "설치했어요"
        PackageInstaller.STATUS_FAILURE_ABORTED -> "설치를 취소했어요"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "서명이 달라 설치할 수 없어요(지우고 새로 설치해야 해요)"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "이 폰과 맞지 않는 설치 파일이에요"
        PackageInstaller.STATUS_FAILURE_INVALID -> "설치 파일이 망가졌어요"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "저장 공간이 부족해요"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "설치가 막혔어요"
        else -> "설치하지 못했어요" + (msg?.takeIf { it.isNotBlank() }?.let { ": ${it.take(80)}" } ?: "")
    }

    /** 설치 진행 알림: 사용자 확인이 필요하면 Android 설치 창을 띄운다 */
    class InstallResult : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)
            if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                installState.value = "설치 확인 창을 띄웠어요"
                i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)?.let { c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                return
            }
            installState.value = statusText(st, i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        }
    }
}
