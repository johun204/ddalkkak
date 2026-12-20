package com.johun.ddalkkak.engine

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import com.johun.ddalkkak.Profile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/** 내 AI 서버(OpenAI 호환, 맥미니 등). 흘려 받기(stream)로 줄이 나오는 대로 넘긴다. */
class RemoteApiEngine(private val profile: () -> Profile?) : Engine {
    override val label = "서버"
    override val vision get() = profile()?.vision == true

    override suspend fun stream(req: EngineRequest, onDelta: (String) -> Unit): String {
        val p = profile()?.takeIf { it.baseUrl.isNotBlank() } ?: throw EngineException("서버 주소가 없어요", retry = false)
        return stream(p, req, onDelta)
    }

    companion object {
        fun jpegDataUrl(b: Bitmap, quality: Int = 80): String {
            val out = ByteArrayOutputStream()
            b.compress(Bitmap.CompressFormat.JPEG, quality, out)
            return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }

        /**
         * 요청 본문. 추론(생각) 모델이 답 전에 길게 생각하지 않게 끈다(qwen 0.5초 vs 켜면 2초+, 실기기 12-19).
         * 끄기 옵션을 모르는 서버가 400 을 주면 noThink=false 로 다시 보낸다.
         */
        fun body(p: Profile, req: EngineRequest, stream: Boolean, noThink: Boolean): JSONObject {
            val user: Any = if (req.image != null && p.vision) JSONArray()
                .put(JSONObject().put("type", "text").put("text", req.user))
                .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", jpegDataUrl(req.image))))
            else req.user
            val b = JSONObject().put("model", p.model)
                .put("messages", JSONArray().put(JSONObject().put("role", "system").put("content", req.system)).put(JSONObject().put("role", "user").put("content", user)))
                .put("temperature", 0.2).put("max_tokens", req.maxOutputTokens).put("stream", stream)
            if (noThink) b.put("chat_template_kwargs", JSONObject().put("enable_thinking", false)).put("reasoning_effort", "low")
            return b
        }

        /** 한 번에 받은 응답의 본문(추론 모델이 본문을 비우면 추론 글) */
        fun parseResponse(text: String): String {
            val choice = JSONObject(text).getJSONArray("choices").getJSONObject(0)
            val msg = choice.getJSONObject("message")
            fun str(k: String) = msg.optString(k).takeIf { it.isNotBlank() && it != "null" }
            str("content")?.let { return it }
            if (choice.optString("finish_reason") == "length") throw EngineException("빈 응답(추론이 출력 한도를 다 씀)")
            return str("reasoning_content") ?: str("reasoning") ?: throw EngineException("빈 응답")
        }

        /** 요청 헤더: Content-Type, Authorization(키가 있으면), 프로필의 커스텀 헤더(같은 이름이면 커스텀이 이김). */
        fun requestHeaders(p: Profile, json: Boolean): Map<String, String> {
            val h = linkedMapOf<String, String>()
            if (json) h["Content-Type"] = "application/json"
            if (p.apiKey.isNotBlank()) h["Authorization"] = "Bearer ${p.apiKey}"
            p.headers.filter { it.name.isNotBlank() }.forEach { hd ->
                h.keys.firstOrNull { it.equals(hd.name.trim(), true) }?.let { h.remove(it) }
                h[hd.name.trim()] = hd.value
            }
            return h
        }

        /** /v1/models 응답에서 모델 id 목록. */
        fun parseModels(body: String): List<String> {
            val j = JSONObject(body)
            val arr = j.optJSONArray("data") ?: j.optJSONArray("models") ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                when (val o = arr.get(i)) {
                    is JSONObject -> o.optString("id").ifBlank { o.optString("name") }.ifBlank { null }
                    is String -> o
                    else -> null
                }
            }.distinct().sorted()
        }

        private fun open(p: Profile, path: String, json: Boolean, readMs: Long) =
            (URL(p.baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000; readTimeout = readMs.toInt()
                requestHeaders(p, json).forEach { (k, v) -> setRequestProperty(k, v) }
            }

        /** 주소·키·커스텀 헤더로 모델 목록을 받아 온다. 끝까지 읽어 연결을 다음 요청이 다시 쓰게 둔다(미리 연결 겸). */
        suspend fun listModels(p: Profile): List<String> = withContext(Dispatchers.IO) {
            val c = open(p, "/models", json = false, readMs = 10_000)
            try {
                if (c.responseCode !in 200..299) throw EngineException("HTTP ${c.responseCode} " + (c.errorStream?.bufferedReader()?.readText()?.take(120) ?: ""))
                parseModels(c.inputStream.bufferedReader().use { it.readText() })
            } catch (e: java.io.IOException) {
                c.disconnect(); throw EngineException("연결 실패: ${e.message}")
            }
        }

        /** SSE 한 줄("data: {...}")에서 본문 조각. 추론 글(reasoning)은 넘기지 않는다. 끝("[DONE]")·빈 줄은 null */
        fun sseDelta(line: String): String? {
            if (!line.startsWith("data:")) return null
            val d = line.removePrefix("data:").trim()
            if (d.isEmpty() || d == "[DONE]") return null
            return runCatching { JSONObject(d).getJSONArray("choices").getJSONObject(0).optJSONObject("delta")?.optString("content") }
                .getOrNull()?.takeIf { it.isNotEmpty() && it != "null" }
        }

        /** 생각 끄기 옵션을 거부한 서버(주소별) */
        private val noThinkRefused = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

        /** 흘려 받기. 서버가 흘려 주지 않고 한 번에 주면 그대로. 성공한 연결은 끊지 않아 다음 요청이 TLS 손잡기 없이 다시 쓴다. */
        suspend fun stream(p: Profile, req: EngineRequest, onDelta: (String) -> Unit): String = withContext(Dispatchers.IO) {
            val noThink = p.baseUrl !in noThinkRefused
            val c = open(p, "/chat/completions", json = true, readMs = req.timeoutMs).apply {
                requestMethod = "POST"; doOutput = true; setRequestProperty("Accept", "text/event-stream")
            }
            coroutineContext.job.invokeOnCompletion { if (it != null) c.disconnect() }
            try {
                c.outputStream.use { it.write(body(p, req, stream = true, noThink).toString().toByteArray()) }
                val code = c.responseCode
                if (code == 400 && noThink) { noThinkRefused += p.baseUrl; c.disconnect(); return@withContext stream(p, req, onDelta) }
                if (code !in 200..299) throw EngineException("HTTP $code " + (c.errorStream?.bufferedReader()?.readText()?.take(200) ?: ""), retry = code == 429 || code >= 500)
                if (c.contentType?.contains("event-stream") != true) {
                    return@withContext parseResponse(c.inputStream.bufferedReader().use { it.readText() }).also(onDelta)
                }
                val sb = StringBuilder()
                c.inputStream.bufferedReader().useLines { lines -> lines.forEach { l -> sseDelta(l)?.let { d -> sb.append(d); onDelta(d) } } }
                sb.toString()
            } catch (e: java.io.IOException) {
                c.disconnect(); throw EngineException(if (e is java.net.SocketTimeoutException) "응답 시간 초과" else "연결 실패: ${e.message}")
            }
        }

        /** 설정 > 연결 확인: 모델 목록, 응답 속도, 이미지 지원. */
        suspend fun test(p: Profile): String {
            val lines = mutableListOf<String>()
            lines += runCatching { listModels(p) }.fold({ "모델 목록: ${it.size}개" + (if (p.model !in it && it.isNotEmpty()) " (고른 모델 '${p.model}' 이 목록에 없음)" else "") }, { "모델 목록: 받지 못함 (${it.message?.take(60)})" })
            if (p.model.isBlank()) return (lines + "모델을 먼저 골라 주세요").joinToString("\n")
            val t0 = System.currentTimeMillis()
            val ok = runCatching { stream(p, EngineRequest("짧게 답하세요.", "안녕? 한 단어로.", timeoutMs = 30_000)) {} }
            if (ok.isFailure) return (lines + "응답 실패: ${ok.exceptionOrNull()?.message}" + "주소·키·커스텀 헤더와 서버 상태를 확인해 주세요.").joinToString("\n")
            lines += "응답 속도: ${System.currentTimeMillis() - t0}ms"
            val img = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
            val vision = runCatching { stream(p.copy(vision = true), EngineRequest("짧게 답하세요.", "이 이미지의 색은? 한 단어.", img, timeoutMs = 30_000)) {} }
            lines += "이미지: " + vision.fold({ if (it.contains("빨") || it.contains("red", true)) "지원 ✓" else "응답은 옴(\"${it.take(20)}\")" }, { "지원 안 함 (${it.message?.take(60)})" })
            return lines.joinToString("\n")
        }
    }
}
