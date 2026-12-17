package com.johun.fst.engine

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** 앱에 넣은 모델 목록. 크기·SHA-256 은 허깅페이스 LFS 정보에서 확인한 값. */
data class ModelFile(val file: String, val url: String, val bytes: Long, val sha256: String)

data class ModelEntry(
    val id: String, val name: String, val license: String, val use: String,
    val nonCommercial: Boolean, val files: List<ModelFile>,
    /** 좌표 형식: Qwen3-VL 은 0..999 상대 좌표(공식 cookbook rescale_coordinates: x/999*width) */
    val coordScale: Int = 999,
) {
    val totalBytes get() = files.sumOf { it.bytes }
}

object ModelCatalog {
    private const val QWEN = "https://huggingface.co/Qwen/Qwen3-VL-2B-Instruct-GGUF/resolve/main/"

    val QWEN3_VL_2B = ModelEntry(
        id = "qwen3-vl-2b",
        name = "Qwen3-VL-2B-Instruct (Q4_K_M + mmproj Q8_0)",
        license = "Apache-2.0",
        use = "화면 이해·요소 위치 찾기·한국어",
        nonCommercial = false,
        files = listOf(
            ModelFile("Qwen3VL-2B-Instruct-Q4_K_M.gguf", QWEN + "Qwen3VL-2B-Instruct-Q4_K_M.gguf", 1_107_409_952, "089d75c52f4b7ffc56ba998ffc50aae89fcafc755f9e7208aacca281dca6c2ae"),
            ModelFile("mmproj-Qwen3VL-2B-Instruct-Q8_0.gguf", QWEN + "mmproj-Qwen3VL-2B-Instruct-Q8_0.gguf", 445_053_216, "f9a68fabba69c3b81e153367b2c7521030b0fa8bb0de400c9599c8e6725f9c82"),
        ),
    )
    val all = listOf(QWEN3_VL_2B)

    fun dir(ctx: Context) = File(ctx.filesDir, "models").apply { mkdirs() }
    fun file(ctx: Context, f: ModelFile) = File(dir(ctx), f.file)
    fun installed(ctx: Context, m: ModelEntry) = m.files.all { file(ctx, it).length() == it.bytes }
    fun partialBytes(ctx: Context, m: ModelEntry) = m.files.sumOf { f -> file(ctx, f).takeIf { it.exists() }?.length() ?: File(dir(ctx), f.file + ".part").length() }
    fun delete(ctx: Context, m: ModelEntry) = m.files.forEach { file(ctx, it).delete(); File(dir(ctx), it.file + ".part").delete() }

    /**
     * 와이파이 전용은 '데이터 무제한(UNMETERED)'이 아니라 실제 와이파이 연결로 판단한다.
     * 숙소·포켓 와이파이처럼 '종량제'로 표시된 와이파이에서 영원히 대기하던 문제(실기기 확인).
     */
    fun download(ctx: Context, m: ModelEntry, wifiOnly: Boolean) {
        val req = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setInputData(workDataOf("id" to m.id, "wifiOnly" to wifiOnly))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(androidx.work.BackoffPolicy.LINEAR, 30, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("model-${m.id}", ExistingWorkPolicy.KEEP, req)
    }

    fun cancel(ctx: Context, m: ModelEntry) = WorkManager.getInstance(ctx).cancelUniqueWork("model-${m.id}")

    fun workInfo(ctx: Context, m: ModelEntry) = WorkManager.getInstance(ctx).getWorkInfosForUniqueWorkFlow("model-${m.id}")

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val buf = ByteArray(1 shl 20); while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}

/** Range 요청으로 이어받고, 다 받으면 SHA-256 을 확인한다. */
class ModelDownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    private fun onWifi(): Boolean {
        val cm = applicationContext.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val m = ModelCatalog.all.firstOrNull { it.id == inputData.getString("id") } ?: return@withContext Result.failure()
        if (inputData.getBoolean("wifiOnly", true) && !onWifi()) {
            setProgress(workDataOf("waitWifi" to true))
            return@withContext Result.retry()
        }
        val total = m.totalBytes
        var doneBefore = 0L
        for (f in m.files) {
            val dest = ModelCatalog.file(applicationContext, f)
            if (dest.length() == f.bytes) { doneBefore += f.bytes; continue }
            val part = File(dest.path + ".part")
            try {
                var have = part.length()
                val c = (URL(f.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000; readTimeout = 30_000
                    instanceFollowRedirects = true
                    if (have > 0) setRequestProperty("Range", "bytes=$have-")
                }
                if (c.responseCode == 200) have = 0 // 이어받기 거절 → 처음부터
                if (c.responseCode !in listOf(200, 206)) return@withContext Result.retry()
                RandomAccessFile(part, "rw").use { raf ->
                    raf.setLength(have); raf.seek(have)
                    c.inputStream.use { inp ->
                        val buf = ByteArray(1 shl 16)
                        var last = 0L
                        while (!isStopped) {
                            val n = inp.read(buf); if (n < 0) break
                            raf.write(buf, 0, n); have += n
                            if (have - last > 4_000_000) { last = have; setProgress(workDataOf("p" to (doneBefore + have).toFloat() / total)) }
                        }
                    }
                }
                if (isStopped) return@withContext Result.retry()
                setProgress(workDataOf("p" to (doneBefore + have).toFloat() / total, "verify" to true))
                if (part.length() != f.bytes || ModelCatalog.sha256(part) != f.sha256) {
                    part.delete()
                    return@withContext Result.failure(workDataOf("error" to "${f.file} 확인값(SHA-256)이 맞지 않아 지웠어요"))
                }
                part.renameTo(dest)
                doneBefore += f.bytes
            } catch (e: java.io.IOException) {
                return@withContext Result.retry()
            }
        }
        Result.success()
    }
}
