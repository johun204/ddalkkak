package com.johun.ddalkkak

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 한 번 말한 것과 그 결과. ms = 말이 끝나고 첫 동작까지(모르면 -1). */
data class Entry(
    val said: String,
    val result: String,
    val steps: List<String> = emptyList(),
    val ms: Long = -1,
    val time: Long = System.currentTimeMillis(),
)

/** 최근 기록(말한 것 → 한 일) 최대 100개를 파일 하나에. 화면 사진은 남기지 않는다. */
class Store(ctx: Context) {
    private val file = File(ctx.filesDir, "log.json")
    private val _log = MutableStateFlow(load())
    val log: StateFlow<List<Entry>> = _log

    @Synchronized
    fun add(e: Entry) {
        _log.value = (listOf(e) + _log.value).take(MAX)
        save()
    }

    @Synchronized
    fun clear() { _log.value = emptyList(); save() }

    private fun save() = runCatching {
        file.writeText(JSONArray(_log.value.map { e ->
            JSONObject().put("said", e.said).put("result", e.result).put("steps", JSONArray(e.steps)).put("ms", e.ms).put("time", e.time)
        }).toString())
    }

    private fun load(): List<Entry> = runCatching {
        val a = JSONArray(file.readText())
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            Entry(o.getString("said"), o.optString("result"), o.optJSONArray("steps")?.let { s -> (0 until s.length()).map(s::getString) }.orEmpty(), o.optLong("ms", -1), o.optLong("time"))
        }
    }.getOrDefault(emptyList())

    companion object { const val MAX = 100 }
}
