package com.johun.ddalkkak

import android.content.Context
import com.johun.ddalkkak.agent.Guardrails
import org.json.JSONArray
import org.json.JSONObject

/** API 호출에 붙일 사용자 지정 헤더. */
data class Header(val name: String, val value: String)

/** 내 AI 서버(OpenAI 호환). */
data class Profile(
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val vision: Boolean = true,
    val headers: List<Header> = emptyList(),
) {
    /** seal: 비밀값(API 키·헤더 값) 암호화 함수. 저장할 때만 쓴다. */
    fun toJson(seal: (String) -> String = { it }) = JSONObject().put("baseUrl", baseUrl).put("apiKey", seal(apiKey)).put("model", model).put("vision", vision)
        .put("headers", JSONArray(headers.map { JSONObject().put("name", it.name).put("value", seal(it.value)) }))

    companion object {
        fun from(j: JSONObject, open: (String) -> String = { it }) = Profile(
            j.optString("baseUrl"), open(j.optString("apiKey")), j.optString("model"), j.optBoolean("vision", true),
            j.optJSONArray("headers")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).let { h -> Header(h.optString("name"), open(h.optString("value"))) } } }.orEmpty(),
        )
    }
}

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("fst", Context.MODE_PRIVATE)

    /** 내 AI 서버. 예전 여러 프로필 목록이 있으면 메인(없으면 첫) 프로필을 옮겨 온다. */
    fun server(): Profile? = sp.getString("server", null)?.let { Profile.from(JSONObject(it), Secret::open) }
        ?: runCatching {
            val a = JSONArray(sp.getString("profiles", "[]"))
            val list = (0 until a.length()).map { a.getJSONObject(it) }
            (list.firstOrNull { it.optString("id") == sp.getString("mainProfile", null) } ?: list.firstOrNull())?.let { Profile.from(it, Secret::open) }
        }.getOrNull()

    fun setServer(p: Profile?) = sp.edit().apply { if (p == null) remove("server") else putString("server", p.toJson(Secret::seal).toString()) }.remove("profiles").apply()


    var blockedApps: Set<String>
        get() = sp.getStringSet("blockedApps", emptySet())!!
        set(v) = sp.edit().putStringSet("blockedApps", v).apply()
    var confirmApps: Set<String>
        get() = sp.getStringSet("confirmApps", emptySet())!!
        set(v) = sp.edit().putStringSet("confirmApps", v).apply()

    /** 항상 확인할 낱말(사용자가 적은 것만, 기본 비어 있음) */
    var keywords: List<String>
        get() = sp.getString("keywords", null)?.split('\n')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
        set(v) = sp.edit().putString("keywords", v.joinToString("\n")).apply()

    fun rules() = Guardrails.Rules(keywords, confirmApps, blockedApps)

    /** 동작 속도: 0 신중 · 1 보통 · 2 빠름 — 누르기 전 표시 시간과 화면이 자리 잡길 기다리는 시간 */
    var actionSpeed: Int
        get() = sp.getInt("actionSpeed", 1)
        set(v) = sp.edit().putInt("actionSpeed", v.coerceIn(0, 2)).apply()
    val pointDelayMs: Int get() = when (actionSpeed) { 0 -> 600; 1 -> 300; else -> 0 }
    val settleQuietMs: Long get() = when (actionSpeed) { 0 -> 400L; 1 -> 250L; else -> 150L }

    /** 화면이 잠기면 저장된 PIN/비밀번호로 풀고 이어감(기본 꺼짐) */
    /** 작업 결과를 소리로 읽기(끄면 질문까지 모두 글로만, 사용자 12-25) */
    var speakResults: Boolean
        get() = sp.getBoolean("speakResults", true)
        set(v) = sp.edit().putBoolean("speakResults", v).apply()

    /** 인터넷 음성 인식(꺼지면 폰 안에서만) */
    var sttOnline: Boolean
        get() = sp.getBoolean("sttOnline", true)
        set(v) = sp.edit().putBoolean("sttOnline", v).apply()

    /** 작업이 끝난 뒤 더 듣는 시간(초) */
    var afterDoneSec: Int
        get() = sp.getInt("afterDoneSec", 5)
        set(v) = sp.edit().putInt("afterDoneSec", v).apply()

    var unlockEnabled: Boolean
        get() = sp.getBoolean("unlockEnabled", false)
        set(v) = sp.edit().putBoolean("unlockEnabled", v).apply()

    /** 잠금 PIN/비밀번호 — Keystore 로 암호화해 이 폰에만. 모델·서버·로그·기록에 넣지 않는다 */
    var unlockCode: String
        get() = Secret.open(sp.getString("unlockCode", "").orEmpty())
        set(v) = sp.edit().putString("unlockCode", Secret.seal(v)).apply()

    /** 접근성이 한 번이라도 켜졌었는지(업데이트 후 꺼짐 감지). */
    var a11yWasOn: Boolean
        get() = sp.getBoolean("a11yWasOn", false)
        set(v) = sp.edit().putBoolean("a11yWasOn", v).apply()
}
