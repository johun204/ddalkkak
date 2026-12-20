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

    data class Release(val version: String, val apkUrl: String)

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
        return Release(j.optString("tag_name").removePrefix("v"), apk.optString("browser_download_url"))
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

    /** APK 를 앱 캐시에 받는다. onProgress(0~100) */
    suspend fun download(ctx: Context, url: String, onProgress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val f = File(ctx.cacheDir, "update.apk")
        val c = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 30_000; instanceFollowRedirects = true }
        val total = c.contentLengthLong
        c.inputStream.use { inp ->
            f.outputStream().use { out ->
                val buf = ByteArray(64 * 1024); var done = 0L; var n: Int
                while (inp.read(buf).also { n = it } >= 0) {
                    out.write(buf, 0, n); done += n
                    if (total > 0) onProgress((done * 100 / total).toInt())
                }
            }
        }
        f
    }

    /** 받은 APK 를 설치(Android 가 확인 창을 띄운다) */
    fun install(ctx: Context, apk: File) {
        val pi = ctx.packageManager.packageInstaller
        val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        pi.openSession(id).use { s ->
            s.openWrite("update.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            val cb = PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallResult::class.java), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            s.commit(cb.intentSender)
        }
    }

    /** 설치 진행 알림: 사용자 확인이 필요하면 Android 설치 창을 띄운다 */
    class InstallResult : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999) == PackageInstaller.STATUS_PENDING_USER_ACTION)
                i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)?.let { c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
}
