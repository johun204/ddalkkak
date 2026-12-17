package com.johun.fst

import com.johun.fst.engine.RemoteApiEngine
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** LLM 제공자 설정: 커스텀 헤더, 모델 목록, 비밀값 저장 */
class ProfileTest {
    @Test fun headersMergedAndOverride() {
        val p = Profile(apiKey = "k1", headers = listOf(Header("X-Team", "fst"), Header("authorization", "Basic abc"), Header(" ", "무시")))
        val h = RemoteApiEngine.requestHeaders(p, json = true)
        assertEquals("application/json", h["Content-Type"])
        assertEquals("fst", h["X-Team"])
        assertEquals("Basic abc", h["authorization"]) // 같은 이름이면 커스텀이 이김(대소문자 무시)
        assertFalse(h.containsKey("Authorization"))
        assertFalse(h.keys.any { it.isBlank() })
        assertFalse(RemoteApiEngine.requestHeaders(Profile(), json = false).containsKey("Authorization")) // 키 없으면 안 붙임
    }

    @Test fun parseModelList() {
        assertEquals(listOf("inkling-2-mini", "qwen4-35b"), RemoteApiEngine.parseModels(
            """{"object":"list","data":[{"id":"qwen4-35b","object":"model"},{"id":"inkling-2-mini"},{"id":"qwen4-35b"}]}"""))
        assertEquals(listOf("llama3"), RemoteApiEngine.parseModels("""{"models":[{"name":"llama3"}]}"""))
        assertTrue(RemoteApiEngine.parseModels("""{"error":"x"}""").isEmpty())
    }

    @Test fun secretsSealedInJsonAndOldFormatReadable() {
        val seal = { s: String -> if (s.isEmpty()) "" else "enc:" + s.reversed() }
        val open = { s: String -> if (s.startsWith("enc:")) s.removePrefix("enc:").reversed() else s }
        val p = Profile(name = "맥미니", apiKey = "sk-123", model = "inkling-2-mini", headers = listOf(Header("X-Key", "v-9")))
        val j = p.toJson(seal)
        assertFalse(j.toString().contains("sk-123")); assertFalse(j.toString().contains("v-9"))
        assertEquals(p, Profile.from(JSONObject(j.toString()), open))
        // v1.0.0 저장 형식(헤더 없음, 평문 키)
        val old = Profile.from(JSONObject("""{"id":"a","name":"n","baseUrl":"u","apiKey":"plain","model":"m","vision":true}"""), open)
        assertEquals("plain", old.apiKey); assertTrue(old.headers.isEmpty())
    }

    @Test fun reasoningModelResponses() {
        assertEquals("안녕", RemoteApiEngine.parseResponse("""{"choices":[{"message":{"content":"안녕"},"finish_reason":"stop"}]}"""))
        // 본문이 비고 추론 글에 답 JSON 이 있으면 그것을 쓴다
        val r = RemoteApiEngine.parseResponse("""{"choices":[{"message":{"content":"","reasoning_content":"생각… {\"action\":\"tap\",\"mark\":3}"},"finish_reason":"stop"}]}""")
        assertTrue(r.contains("\"mark\":3"))
        // 추론만 하다 한도에서 잘리면 이유가 드러나는 오류
        val e = runCatching { RemoteApiEngine.parseResponse("""{"choices":[{"message":{"content":null,"reasoning_content":"아직 생각 중"},"finish_reason":"length"}]}""") }.exceptionOrNull()
        assertTrue(e!!.message!!.contains("출력 한도"))
        // 도구 호출
        val tc = RemoteApiEngine.parseResponse("""{"choices":[{"message":{"content":null,"tool_calls":[{"function":{"name":"remember","arguments":"{\"text\":\"x\"}"}}]}}]}""")
        assertEquals("x", com.johun.fst.agent.ActionParser.parseToolCall(tc, setOf("remember"))!!.args.getString("text")) // JSON 키 순서는 보장되지 않음
    }
}
