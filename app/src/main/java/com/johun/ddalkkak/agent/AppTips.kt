package com.johun.ddalkkak.agent

import android.content.Context
import org.json.JSONObject

/**
 * 앱 요령(lusor 의 App Skills 에서 얻은 생각 — 내용은 FST 가 삼성·한국어 화면에 맞춰 새로 씀):
 * 앱마다 어디에 무엇이 있고 무엇을 조심할지 짧게. 지금 화면 앱의 요령만 지시서에 넣어 작은 모델(Gemini Nano)도 헤매지 않게.
 */
object AppTips {
    @Volatile private var tips: Map<String, String>? = null

    fun of(ctx: Context, pkg: String?): String {
        pkg ?: return ""
        val m = tips ?: runCatching {
            val j = JSONObject(ctx.assets.open("app_tips.json").bufferedReader().use { it.readText() })
            j.keys().asSequence().associateWith { j.getString(it) }
        }.getOrDefault(emptyMap()).also { tips = it }
        return m[pkg].orEmpty()
    }
}
