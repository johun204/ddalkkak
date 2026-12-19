package com.johun.fst

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Msg(val role: String, val text: String, val time: Long = System.currentTimeMillis(), val voice: Boolean = false, val taskId: String? = null)

data class StepLog(
    val n: Int, val action: String, val engine: String,
    val modelMs: Long, val readMs: Long, val pointMs: Long, val actMs: Long,
    val note: String, val thumb: String?,
    /** 이 단계 요청의 입력 토큰(서버 usage, 모르면 -1) */
    val tokens: Int = -1,
    /** 모델이 밝힌 이 동작의 이유 */
    val reason: String = "",
)

data class TaskLog(
    val id: String, val goal: String, val start: Long,
    var sttMs: Long? = null, var firstActionMs: Long? = null,
    val steps: MutableList<StepLog> = mutableListOf(),
    var status: String = "진행 중", var result: String = "",
    /** 모델 호출 수(끝내기·질문 판단 포함, 저장된 경로·앱 판단 제외) — 자동 채점용, 파일에는 안 남김 */
    var modelCalls: Int = 0,
)

data class Session(
    val id: String, var title: String, val created: Long, var updated: Long,
    val messages: MutableList<Msg> = mutableListOf(), val tasks: MutableList<TaskLog> = mutableListOf(),
)

/** 세션(대화 + 조작 기록)을 앱 내부 파일로 저장한다. 말한 것·한 일 모두 기록. */
class Store(private val ctx: Context) {
    private val dir = File(ctx.filesDir, "sessions").apply { mkdirs() }
    private val _list = MutableStateFlow<List<Session>>(emptyList())
    val list: StateFlow<List<Session>> = _list
    private val _current = MutableStateFlow<Session?>(null)
    val current: StateFlow<Session?> = _current
    /** UI 갱신 신호(세션 내용이 바뀔 때마다 증가) */
    val version = MutableStateFlow(0)

    init { reload() }

    @Synchronized
    fun reload() {
        _list.value = dir.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { runCatching { read(it) }.getOrNull() }.sortedByDescending { it.updated }
    }

    @Synchronized
    fun newSession(): Session {
        val s = Session(UUID.randomUUID().toString(), "새 대화", System.currentTimeMillis(), System.currentTimeMillis())
        _current.value = s
        return s
    }

    fun open(id: String) { _current.value = _list.value.firstOrNull { it.id == id } }

    fun currentOrNew() = _current.value ?: newSession()

    @Synchronized
    fun add(m: Msg) {
        val s = currentOrNew()
        s.messages += m
        if (s.title == "새 대화" && m.role == "user") s.title = m.text.take(30)
        save(s)
    }

    @Synchronized
    fun startTask(goal: String): TaskLog {
        val s = currentOrNew()
        val t = TaskLog(UUID.randomUUID().toString(), goal, System.currentTimeMillis())
        s.tasks += t
        save(s)
        return t
    }

    @Synchronized
    fun addStep(t: TaskLog, step: StepLog) { t.steps += step; currentOrNew().let(::save) }

    @Synchronized
    fun finishTask(t: TaskLog, status: String, result: String) { t.status = status; t.result = result; currentOrNew().let(::save) }

    fun thumbFile(sessionId: String, name: String) = File(File(dir, sessionId).apply { mkdirs() }, name)

    /** 조작 기록용 작은 스크린샷(긴 변 270px). */
    fun saveThumb(t: TaskLog, n: Int, b: Bitmap): String {
        val s = currentOrNew()
        val scale = 270f / maxOf(b.width, b.height)
        val small = Bitmap.createScaledBitmap(b, (b.width * scale).toInt().coerceAtLeast(1), (b.height * scale).toInt().coerceAtLeast(1), true)
        val name = "${t.id.take(8)}_$n.jpg"
        thumbFile(s.id, name).outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 70, it) }
        return name
    }

    @Synchronized
    fun delete(id: String) {
        File(dir, "$id.json").delete()
        File(dir, id).deleteRecursively()
        if (_current.value?.id == id) _current.value = null
        reload()
    }

    /** 자동 삭제(기본 30일). 조작 기록과 스크린샷도 함께. */
    fun purge(days: Int) {
        val cut = System.currentTimeMillis() - days * 86_400_000L
        _list.value.filter { it.updated < cut }.forEach { delete(it.id) }
    }

    private fun save(s: Session) {
        s.updated = System.currentTimeMillis()
        File(dir, "${s.id}.json").writeText(toJson(s).toString())
        if (_list.value.none { it.id == s.id }) _list.value = listOf(s) + _list.value
        else _list.value = listOf(s) + _list.value.filter { it.id != s.id }
        version.value++
    }

    private fun toJson(s: Session) = JSONObject().put("id", s.id).put("title", s.title).put("created", s.created).put("updated", s.updated)
        .put("messages", JSONArray(s.messages.map { JSONObject().put("role", it.role).put("text", it.text).put("time", it.time).put("voice", it.voice).put("taskId", it.taskId) }))
        .put("tasks", JSONArray(s.tasks.map { t ->
            JSONObject().put("id", t.id).put("goal", t.goal).put("start", t.start).put("sttMs", t.sttMs).put("firstActionMs", t.firstActionMs)
                .put("status", t.status).put("result", t.result)
                .put("steps", JSONArray(t.steps.map {
                    JSONObject().put("n", it.n).put("action", it.action).put("engine", it.engine).put("modelMs", it.modelMs).put("readMs", it.readMs)
                        .put("pointMs", it.pointMs).put("actMs", it.actMs).put("note", it.note).put("thumb", it.thumb).put("tokens", it.tokens).put("reason", it.reason)
                }))
        }))

    private fun read(f: File): Session {
        val j = JSONObject(f.readText())
        val s = Session(j.getString("id"), j.optString("title"), j.optLong("created"), j.optLong("updated"))
        j.optJSONArray("messages")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { s.messages += Msg(it.getString("role"), it.getString("text"), it.optLong("time"), it.optBoolean("voice"), it.optString("taskId").ifEmpty { null }.takeIf { v -> v != "null" }) } }
        j.optJSONArray("tasks")?.let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let { o ->
                val t = TaskLog(o.getString("id"), o.getString("goal"), o.optLong("start"),
                    o.optLong("sttMs", -1).takeIf { it >= 0 }, o.optLong("firstActionMs", -1).takeIf { it >= 0 },
                    status = o.optString("status"), result = o.optString("result"))
                o.optJSONArray("steps")?.let { st ->
                    for (k in 0 until st.length()) st.getJSONObject(k).let {
                        t.steps += StepLog(it.getInt("n"), it.optString("action"), it.optString("engine"), it.optLong("modelMs"), it.optLong("readMs"),
                            it.optLong("pointMs"), it.optLong("actMs"), it.optString("note"), it.optString("thumb").ifEmpty { null }.takeIf { v -> v != "null" }, it.optInt("tokens", -1), it.optString("reason"))
                    }
                }
                s.tasks += t
            }
        }
        return s
    }
}
