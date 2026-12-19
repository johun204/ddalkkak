package com.johun.fst

import android.content.Context
import com.johun.fst.agent.Guardrails
import com.johun.fst.engine.EngineChoice
import com.johun.fst.engine.Role
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** API 호출에 붙일 사용자 지정 헤더. */
data class Header(val name: String, val value: String)

/** OpenAI 호환 제공자 프로필. */
data class Profile(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "맥미니",
    val baseUrl: String = "http://192.168.0.10:8000/v1",
    val apiKey: String = "",
    val model: String = "",
    val vision: Boolean = true,
    val headers: List<Header> = emptyList(),
) {
    /** seal: 비밀값(API 키·헤더 값) 암호화 함수. 저장할 때만 쓴다. */
    fun toJson(seal: (String) -> String = { it }) = JSONObject().put("id", id).put("name", name).put("baseUrl", baseUrl)
        .put("apiKey", seal(apiKey)).put("model", model).put("vision", vision)
        .put("headers", JSONArray(headers.map { JSONObject().put("name", it.name).put("value", seal(it.value)) }))

    companion object {
        fun from(j: JSONObject, open: (String) -> String = { it }) = Profile(
            j.getString("id"), j.optString("name"), j.optString("baseUrl"), open(j.optString("apiKey")), j.optString("model"), j.optBoolean("vision", true),
            j.optJSONArray("headers")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).let { h -> Header(h.optString("name"), open(h.optString("value"))) } } }.orEmpty(),
        )
    }
}

/** 저장된 자주 쓰는 명령. */
data class SavedCommand(val label: String, val text: String)

class Prefs(ctx: Context) {
    companion object {
        const val MODE_GEMINI = "gemini"
        const val MODE_SERVER = "server"
    }

    private val sp = ctx.getSharedPreferences("fst", Context.MODE_PRIVATE)

    var profiles: List<Profile>
        get() = JSONArray(sp.getString("profiles", "[]")).let { a -> (0 until a.length()).map { Profile.from(a.getJSONObject(it), Secret::open) } }
        set(v) = sp.edit().putString("profiles", JSONArray(v.map { it.toJson(Secret::seal) }).toString()).apply()

    var mainProfileId: String? by str("mainProfile")
    var screenProfileId: String? by str("screenProfile")

    fun mainProfile() = profiles.firstOrNull { it.id == mainProfileId } ?: profiles.firstOrNull()
    fun screenProfile() = profiles.firstOrNull { it.id == screenProfileId } ?: mainProfile()

    /** AI 연결 방식: "gemini"(폰 기본 Gemini, 설정 불필요) / "server"(내 AI 서버). 정한 적 없으면 서버 프로필이 있을 때만 server */
    var aiMode: String
        get() = sp.getString("aiMode", null) ?: if (profiles.isNotEmpty()) MODE_SERVER else MODE_GEMINI
        set(v) = sp.edit().putString("aiMode", v).apply()

    var blockedApps: Set<String>
        get() = sp.getStringSet("blockedApps", emptySet())!!
        set(v) = sp.edit().putStringSet("blockedApps", v).apply()
    var confirmApps: Set<String>
        get() = sp.getStringSet("confirmApps", emptySet())!!
        set(v) = sp.edit().putStringSet("confirmApps", v).apply()
    /** 알림 읽기에서 뺄 앱 */
    var notifExcludedApps: Set<String>
        get() = sp.getStringSet("notifExcluded", emptySet())!!
        set(v) = sp.edit().putStringSet("notifExcluded", v).apply()

    var keywords: List<String>
        // 기본은 비어 있음: 승인 판단은 AI 가 한다. 여기 적은 낱말은 AI 판정과 상관없이 항상 확인
        get() = sp.getString("keywords", null)?.split('\n')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
        set(v) = sp.edit().putString("keywords", v.joinToString("\n")).apply()

    fun rules() = Guardrails.Rules(keywords, confirmApps, blockedApps)

    var autoDelete: Boolean
        get() = sp.getBoolean("autoDelete", true)
        set(v) = sp.edit().putBoolean("autoDelete", v).apply()
    var autoDeleteDays: Int
        get() = sp.getInt("autoDeleteDays", 30)
        set(v) = sp.edit().putInt("autoDeleteDays", v).apply()

    /**
     * 동작 속도(Skydive 의 Deliberate/Balanced/Fast 처럼 모델 속도와 따로): 0 신중 · 1 보통 · 2 빠름.
     * 누르기 전 가리키기 시간과 동작 뒤 화면이 자리 잡길 기다리는 시간을 정한다.
     */
    var actionSpeed: Int
        get() = sp.getInt("actionSpeed", 1)
        set(v) = sp.edit().putInt("actionSpeed", v.coerceIn(0, 2)).apply()

    /** 누르기 전 가리키기 시간(ms) — 동작 속도에서 정해짐 */
    val pointDelayMs: Int get() = when (actionSpeed) { 0 -> 600; 1 -> 300; else -> 0 }

    /** 동작 뒤 이 시간 동안 화면 변화가 없으면 자리 잡은 것으로 봄 */
    val settleQuietMs: Long get() = when (actionSpeed) { 0 -> 400L; 1 -> 250L; else -> 150L }

    /** 작업 중 작은 창(PiP). 꺼도 꼭 필요할 때(폰 기본 Gemini — FST 창이 보여야 Nano 가 동작, 사용자가 'PiP로 이어가기')는 켠다 */
    var pipEnabled: Boolean
        get() = sp.getBoolean("pipEnabled", true)
        set(v) = sp.edit().putBoolean("pipEnabled", v).apply()

    /** 작업 중 화면이 잠기면 저장된 PIN/비밀번호로 풀고 이어감(기본 꺼짐) */
    var unlockEnabled: Boolean
        get() = sp.getBoolean("unlockEnabled", false)
        set(v) = sp.edit().putBoolean("unlockEnabled", v).apply()

    /** 잠금 PIN/비밀번호 — Keystore 로 암호화해 이 폰에만. 모델·서버·로그·기록에 넣지 않는다 */
    var unlockCode: String
        get() = Secret.open(sp.getString("unlockCode", "").orEmpty())
        set(v) = sp.edit().putString("unlockCode", Secret.seal(v)).apply()

    /** 성공했던 경로를 모델 없이 다시 실행 */
    var replayRoutes: Boolean
        get() = sp.getBoolean("replayRoutes", true)
        set(v) = sp.edit().putBoolean("replayRoutes", v).apply()

    /** 화면 정보(접근성 트리)가 충분하면 이미지를 보내지 않음(빠르고 토큰 적음, 아이콘만 있는 화면엔 이미지) */
    var leanImages: Boolean
        get() = sp.getBoolean("leanImages", false)
        set(v) = sp.edit().putBoolean("leanImages", v).apply()

    var wifiOnlyDownloads: Boolean
        get() = sp.getBoolean("wifiOnly", true)
        set(v) = sp.edit().putBoolean("wifiOnly", v).apply()

    fun engineChoice(role: Role): EngineChoice =
        runCatching { EngineChoice.valueOf(sp.getString("engine_${role.name}", "")!!) }.getOrDefault(EngineChoice.AUTO)

    fun setEngineChoice(role: Role, c: EngineChoice) = sp.edit().putString("engine_${role.name}", c.name).apply()

    var savedCommands: List<SavedCommand>
        get() = JSONArray(sp.getString("saved", "[]")).let { a -> (0 until a.length()).map { a.getJSONObject(it).let { o -> SavedCommand(o.getString("label"), o.getString("text")) } } }
        set(v) = sp.edit().putString("saved", JSONArray(v.map { JSONObject().put("label", it.label).put("text", it.text) }).toString()).apply()

    /** 접근성이 한 번이라도 켜졌었는지(업데이트 후 꺼짐 감지). */
    var a11yWasOn: Boolean
        get() = sp.getBoolean("a11yWasOn", false)
        set(v) = sp.edit().putBoolean("a11yWasOn", v).apply()

    var nanoGate: String
        get() = sp.getString("nanoGate", "") ?: ""
        set(v) = sp.edit().putString("nanoGate", v).apply()

    var benchResult: String
        get() = sp.getString("bench", "") ?: ""
        set(v) = sp.edit().putString("bench", v).apply()

    private fun str(key: String) = object : kotlin.properties.ReadWriteProperty<Any, String?> {
        override fun getValue(thisRef: Any, property: kotlin.reflect.KProperty<*>) = sp.getString(key, null)
        override fun setValue(thisRef: Any, property: kotlin.reflect.KProperty<*>, value: String?) = sp.edit().putString(key, value).apply()
    }
}
