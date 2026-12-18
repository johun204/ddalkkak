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
    /** 앱에 넣어 둔 모델(나중에 내려받기가 안 될 수 있어 직접 추가도 받는다) */
    val builtIn = listOf(QWEN3_VL_2B)

    private fun sp(ctx: Context) = ctx.getSharedPreferences("fst_models", Context.MODE_PRIVATE)

    /** 사용자가 허깅페이스 저장소를 직접 입력해 추가한 모델 */
    fun custom(ctx: Context): List<ModelEntry> = runCatching {
        val a = org.json.JSONArray(sp(ctx).getString("custom", "[]"))
        (0 until a.length()).map { fromJson(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun all(ctx: Context) = builtIn + custom(ctx)
    fun find(ctx: Context, id: String?) = all(ctx).firstOrNull { it.id == id }

    fun addCustom(ctx: Context, m: ModelEntry) {
        val list = custom(ctx).filter { it.id != m.id } + m
        sp(ctx).edit().putString("custom", org.json.JSONArray(list.map(::toJson)).toString()).apply()
    }

    fun removeCustom(ctx: Context, m: ModelEntry) {
        delete(ctx, m)
        sp(ctx).edit().putString("custom", org.json.JSONArray(custom(ctx).filter { it.id != m.id }.map(::toJson)).toString()).apply()
        if (activeId(ctx) == m.id) setActive(ctx, QWEN3_VL_2B.id)
    }

    /** 폰 안 모델로 쓸 것 */
    fun activeId(ctx: Context) = sp(ctx).getString("active", QWEN3_VL_2B.id)!!
    fun setActive(ctx: Context, id: String) = sp(ctx).edit().putString("active", id).apply()
    fun active(ctx: Context) = find(ctx, activeId(ctx)) ?: QWEN3_VL_2B

    fun toJson(m: ModelEntry) = org.json.JSONObject().put("id", m.id).put("name", m.name).put("license", m.license).put("use", m.use)
        .put("nonCommercial", m.nonCommercial).put("coordScale", m.coordScale)
        .put("files", org.json.JSONArray(m.files.map { org.json.JSONObject().put("file", it.file).put("url", it.url).put("bytes", it.bytes).put("sha256", it.sha256) }))

    fun fromJson(j: org.json.JSONObject) = ModelEntry(
        j.getString("id"), j.getString("name"), j.optString("license"), j.optString("use"), j.optBoolean("nonCommercial"),
        j.getJSONArray("files").let { a -> (0 until a.length()).map { a.getJSONObject(it).let { f -> ModelFile(f.getString("file"), f.getString("url"), f.getLong("bytes"), f.getString("sha256")) } } },
        j.optInt("coordScale", 999),
    )

    data class HfFile(val path: String, val bytes: Long, val sha256: String)

    /** 허깅페이스 저장소의 GGUF 파일 목록(크기·SHA-256 은 LFS 정보). repo 예: "Qwen/Qwen3-VL-2B-Instruct-GGUF" */
    suspend fun listRepo(repo: String): Pair<List<HfFile>, String> = withContext(Dispatchers.IO) {
        val r = repo.trim().removePrefix("https://huggingface.co/").trimEnd('/')
        val c = (URL("https://huggingface.co/api/models/$r/tree/main").openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 15000 }
        try {
            if (c.responseCode != 200) throw java.io.IOException("저장소를 찾지 못했어요(HTTP ${c.responseCode})")
            val a = org.json.JSONArray(c.inputStream.bufferedReader().use { it.readText() })
            val files = (0 until a.length()).map { a.getJSONObject(it) }
                .filter { it.optString("type") == "file" && it.optString("path").endsWith(".gguf", true) }
                .mapNotNull { o -> o.optJSONObject("lfs")?.let { HfFile(o.getString("path"), it.optLong("size", o.optLong("size")), it.optString("oid")) } }
            val license = runCatching {
                val c2 = (URL("https://huggingface.co/api/models/$r").openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 15000 }
                org.json.JSONObject(c2.inputStream.bufferedReader().use { it.readText() }).optJSONObject("cardData")?.optString("license").orEmpty()
            }.getOrDefault("")
            files to license
        } finally { c.disconnect() }
    }

    /** 고른 파일로 모델 항목 만들기. mmproj(이미지 처리 파일)가 있어야 화면 이미지를 본다. */
    fun customEntry(repo: String, model: HfFile, mmproj: HfFile, license: String): ModelEntry {
        val r = repo.trim().removePrefix("https://huggingface.co/").trimEnd('/')
        val base = "https://huggingface.co/$r/resolve/main/"
        return ModelEntry(
            id = "custom-" + (r + "/" + model.path).hashCode().toUInt().toString(16),
            name = "$r · ${model.path.substringAfterLast('/')}",
            license = license.ifBlank { "저장소에서 확인 필요" },
            use = "직접 추가한 모델",
            nonCommercial = license.contains("nc", true),
            files = listOf(ModelFile(model.path.substringAfterLast('/'), base + model.path, model.bytes, model.sha256),
                ModelFile(mmproj.path.substringAfterLast('/'), base + mmproj.path, mmproj.bytes, mmproj.sha256)),
        )
    }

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
        val m = ModelCatalog.find(applicationContext, inputData.getString("id")) ?: return@withContext Result.failure()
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
