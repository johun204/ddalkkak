package com.johun.fst.engine

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import com.johun.fst.Profile
import com.johun.fst.agent.ActionParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/** v1 의 OpenAI 호환 호출을 그대로 감싼 엔진(맥미니 oMLX 등). */
class RemoteApiEngine(private val profile: () -> Profile?) : ReasoningEngine {
    override val id = EngineId.REMOTE_API
    override val caps get() = EngineCaps(true, profile()?.vision == true, true, 32_000, false, false)

    override suspend fun status(): EngineStatus =
        if (profile()?.baseUrl.isNullOrBlank()) EngineStatus.Unsupported("제공자 프로필 없음") else EngineStatus.Ready

    /** 마지막 요청의 입력 토큰(서버가 usage 를 주면). 조작 기록에 남긴다. */
    @Volatile var lastPromptTokens: Int = -1
        private set

    override suspend fun generateStream(req: EngineRequest, onDelta: (String) -> Unit): String {
        val p = profile() ?: throw EngineException(BlockReason.ERROR, "제공자 프로필 없음")
        return stream(p, req, onDelta)
    }

    override suspend fun generate(req: EngineRequest): String {
        val p = profile() ?: throw EngineException(BlockReason.ERROR, "제공자 프로필 없음")
        val (text, tokens) = callWithUsage(p, req)
        lastPromptTokens = tokens
        return text
    }

    companion object {
        fun jpegDataUrl(b: Bitmap, quality: Int = 80): String {
            val out = ByteArrayOutputStream()
            b.compress(Bitmap.CompressFormat.JPEG, quality, out)
            return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }

        fun body(p: Profile, req: EngineRequest): JSONObject {
            val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", req.system))
            req.messages.forEachIndexed { i, m ->
                val last = i == req.messages.lastIndex
                if (last && m.role == "user" && req.images.isNotEmpty() && p.vision) {
                    val parts = JSONArray().put(JSONObject().put("type", "text").put("text", m.text))
                    req.images.forEach { parts.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", jpegDataUrl(it)))) }
                    msgs.put(JSONObject().put("role", "user").put("content", parts))
                } else msgs.put(JSONObject().put("role", m.role).put("content", m.text))
            }
            val b = JSONObject().put("model", p.model).put("messages", msgs)
                .put("temperature", req.temperature.toDouble()).put("max_tokens", req.maxOutputTokens).put("stream", false)
            if (req.tools.isNotEmpty()) b.put("tools", JSONArray(req.tools.map {
                JSONObject().put("type", "function").put("function", JSONObject().put("name", it.name).put("description", it.description).put("parameters", JSONObject(it.params)))
            }))
            return b
        }

        /** 응답을 본문 글 또는 `{"tool":..,"args":..}` 로. */
        fun parseResponse(text: String): String {
            val choice = JSONObject(text).getJSONArray("choices").getJSONObject(0)
            val msg = choice.getJSONObject("message")
            msg.optJSONArray("tool_calls")?.takeIf { it.length() > 0 }?.getJSONObject(0)?.getJSONObject("function")?.let { f ->
                val args = f.opt("arguments").let { if (it is String) runCatching { JSONObject(it) }.getOrDefault(JSONObject()) else it as? JSONObject ?: JSONObject() }
                return JSONObject().put("tool", f.getString("name")).put("args", args).toString()
            }
            fun str(k: String) = msg.optString(k).takeIf { it.isNotBlank() && it != "null" }
            str("content")?.let { return it }
            // 추론 모델(inkling 등): 본문이 비면 추론 글에서 답(JSON)을 찾는다
            val reasoning = str("reasoning_content") ?: str("reasoning")
            if (reasoning != null && ActionParser.extractJson(reasoning) != null) return reasoning
            val finish = choice.optString("finish_reason")
            throw EngineException(BlockReason.ERROR, if (finish == "length") "빈 응답(추론이 출력 한도를 다 씀)" else "빈 응답($finish)")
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

        /** 주소·키·커스텀 헤더로 모델 목록을 받아 온다. */
        suspend fun listModels(p: Profile): List<String> = withContext(Dispatchers.IO) {
            val c = (URL(p.baseUrl.trimEnd('/') + "/models").openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000; readTimeout = 10_000
                requestHeaders(p, json = false).forEach { (k, v) -> setRequestProperty(k, v) }
            }
            try {
                val code = c.responseCode
                if (code !in 200..299) throw EngineException(BlockReason.ERROR, "HTTP $code " + (c.errorStream?.bufferedReader()?.readText()?.take(120) ?: ""))
                parseModels(c.inputStream.bufferedReader().use { it.readText() })
            } catch (e: java.io.IOException) {
                throw EngineException(BlockReason.ERROR, "연결 실패: ${e.message}")
            } finally { c.disconnect() }
        }

        fun promptTokens(body: String): Int = runCatching { JSONObject(body).optJSONObject("usage")?.optInt("prompt_tokens", -1) ?: -1 }.getOrDefault(-1)

        suspend fun call(p: Profile, req: EngineRequest): String = callWithUsage(p, req).first

        suspend fun callWithUsage(p: Profile, req: EngineRequest): Pair<String, Int> = withContext(Dispatchers.IO) {
            val c = (URL(p.baseUrl.trimEnd('/') + "/chat/completions").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 4000
                readTimeout = req.timeoutMs.toInt()
                requestHeaders(p, json = true).forEach { (k, v) -> setRequestProperty(k, v) }
            }
            coroutineContext.job.invokeOnCompletion { if (it != null) c.disconnect() }
            try {
                c.outputStream.use { it.write(body(p, req).toString().toByteArray()) }
                val code = c.responseCode
                if (code == 429) throw EngineException(BlockReason.BUSY, "원격 혼잡(429)")
                if (code !in 200..299) throw EngineException(BlockReason.ERROR, "HTTP $code " + (c.errorStream?.bufferedReader()?.readText()?.take(200) ?: ""))
                val body = c.inputStream.bufferedReader().use { it.readText() }
                parseResponse(body) to promptTokens(body) // 끝까지 읽었으니 연결은 풀로 돌아가 다음 요청이 다시 씀(끊지 않음)
            } catch (e: java.net.SocketTimeoutException) {
                c.disconnect(); throw EngineException(BlockReason.TIMEOUT, "응답 시간 초과")
            } catch (e: java.io.IOException) {
                c.disconnect(); throw EngineException(BlockReason.ERROR, "연결 실패: ${e.message}")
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

        /** stream:true 로 요청해 본문 조각을 나오는 대로 넘긴다. 서버가 흘려 주지 않고 한 번에 주면 그대로 처리 */
        suspend fun stream(p: Profile, req: EngineRequest, onDelta: (String) -> Unit): String = withContext(Dispatchers.IO) {
            val c = (URL(p.baseUrl.trimEnd('/') + "/chat/completions").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; doOutput = true; connectTimeout = 4000; readTimeout = req.timeoutMs.toInt()
                requestHeaders(p, json = true).forEach { (k, v) -> setRequestProperty(k, v) }
                setRequestProperty("Accept", "text/event-stream")
            }
            coroutineContext.job.invokeOnCompletion { if (it != null) c.disconnect() }
            try {
                c.outputStream.use { it.write(body(p, req).put("stream", true).also { b -> noThink(p, b, req) }.toString().toByteArray()) }
                val code = c.responseCode
                if (code == 429) throw EngineException(BlockReason.BUSY, "원격 혼잡(429)")
                if (code == 400 && req.noThink && thinkOffOk[p.id] != false) {
                    // 생각 끄기 옵션을 모르는 서버 → 기억하고 옵션 없이 다시
                    thinkOffOk[p.id] = false; c.disconnect(); return@withContext stream(p, req, onDelta)
                }
                if (code !in 200..299) throw EngineException(BlockReason.ERROR, "HTTP $code " + (c.errorStream?.bufferedReader()?.readText()?.take(200) ?: ""))
                if (req.noThink) thinkOffOk[p.id] = true
                if (c.contentType?.contains("event-stream") != true) {
                    val text = parseResponse(c.inputStream.bufferedReader().use { it.readText() })
                    onDelta(text); return@withContext text
                }
                val sb = StringBuilder()
                c.inputStream.bufferedReader().useLines { lines -> lines.forEach { l -> sseDelta(l)?.let { d -> sb.append(d); onDelta(d) } } }
                if (sb.isEmpty()) throw EngineException(BlockReason.ERROR, "빈 응답(스트림)")
                sb.toString()
            } catch (e: java.net.SocketTimeoutException) {
                c.disconnect(); throw EngineException(BlockReason.TIMEOUT, "응답 시간 초과")
            } catch (e: java.io.IOException) {
                c.disconnect(); throw EngineException(BlockReason.ERROR, "연결 실패: ${e.message}")
            }
        }

        /** 프로필별 '생각 끄기' 옵션을 서버가 받는지(null 모름, false 거부) */
        private val thinkOffOk = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

        /** 추론 모델이 답 전에 길게 생각하지 않게(라이브 모드): Qwen 계열 enable_thinking=false, OpenAI 계열 reasoning_effort */
        private fun noThink(p: Profile, b: JSONObject, req: EngineRequest) {
            if (!req.noThink || thinkOffOk[p.id] == false) return
            b.put("chat_template_kwargs", JSONObject().put("enable_thinking", false)).put("reasoning_effort", "low")
        }

        /** 라이브 모드 시작 때 미리 연결(TLS 손잡기)을 열어 둔다 — 다음 요청이 같은 연결을 다시 씀 */
        suspend fun warm(p: Profile) = withContext(Dispatchers.IO) {
            runCatching {
                val c = (URL(p.baseUrl.trimEnd('/') + "/models").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 3000; readTimeout = 5000
                    requestHeaders(p, json = false).forEach { (k, v) -> setRequestProperty(k, v) }
                }
                c.inputStream.use { it.readBytes() } // 끝까지 읽어야 연결이 풀로 돌아감
            }
        }

        /** 설정 > 연결 테스트: 응답 속도, 이미지 지원, 도구 호출 성공 여부. */
        suspend fun test(p: Profile): String {
            val lines = mutableListOf<String>()
            lines += runCatching { listModels(p) }.fold({ "모델 목록: ${it.size}개" + (if (p.model !in it && it.isNotEmpty()) " (고른 모델 '${p.model}' 이 목록에 없음)" else "") }, { "모델 목록: 받지 못함 (${it.message?.take(60)})" })
            if (p.model.isBlank()) return (lines + "모델을 먼저 골라 주세요").joinToString("\n")
            val t0 = System.currentTimeMillis()
            val ok = runCatching { call(p, EngineRequest("짧게 답하세요.", listOf(ChatMsg("user", "안녕? 한 단어로.")), maxOutputTokens = 256, timeoutMs = 30_000)) }
            if (ok.isFailure) return (lines + "대화 호출 실패: ${ok.exceptionOrNull()?.message}" + "주소·키·커스텀 헤더와 맥미니 상태를 확인해 주세요.").joinToString("\n")
            lines += "응답 속도: ${System.currentTimeMillis() - t0}ms"
            val img = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
            val vision = runCatching {
                call(p.copy(vision = true), EngineRequest("짧게 답하세요.", listOf(ChatMsg("user", "이 이미지의 색은? 한 단어.")), listOf(img), maxOutputTokens = 256, timeoutMs = 30_000))
            }
            lines += "이미지: " + vision.fold({ if (it.contains("빨") || it.contains("red", true)) "지원 ✓" else "응답은 옴(\"${it.take(20)}\")" }, { "지원 안 함 (${it.message?.take(60)})" })
            val tool = ToolSpec("get_time", "현재 시각을 알려준다", """{"type":"object","properties":{"city":{"type":"string"}},"required":["city"]}""")
            val tc = runCatching {
                call(p, EngineRequest("필요하면 도구를 부르세요.", listOf(ChatMsg("user", "서울 지금 몇 시야? 도구를 써.")), tools = listOf(tool), maxOutputTokens = 512, timeoutMs = 30_000))
            }
            lines += "도구 호출: " + tc.fold({ r ->
                when {
                    ActionParser.parseToolCall(r, setOf("get_time")) == null -> "실패 (\"${r.take(40)}\")"
                    r.startsWith("{\"tool\"") -> "성공 ✓"
                    else -> "본문 JSON 으로 성공(예비 파서) ✓"
                }
            }, { "오류 ${it.message?.take(60)}" })
            return lines.joinToString("\n")
        }
    }
}
