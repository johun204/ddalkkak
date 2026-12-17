package com.johun.fst

import com.johun.fst.agent.Guardrails
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 장기 기억("기억해"라고 할 때만)과 경로 기억(성공한 조작 경로, 앱이 자동 기록).
 * 합쳐서 약 2천 토큰(한글 1자 ≈ 1토큰으로 어림)을 넘지 않게 오래된 경로부터 지운다. 비밀번호류는 저장 거부.
 */
class Memory(private val file: File, private val budget: Int = 2000) {
    data class Item(val id: Int, val kind: String, val text: String, val app: String = "", val time: Long = System.currentTimeMillis())

    private val items = mutableListOf<Item>()

    init {
        runCatching {
            val a = JSONArray(file.readText())
            for (i in 0 until a.length()) a.getJSONObject(i).let { items += Item(it.getInt("id"), it.getString("kind"), it.getString("text"), it.optString("app"), it.optLong("time")) }
        }
    }

    @Synchronized fun all(): List<Item> = items.toList()
    fun facts() = all().filter { it.kind == FACT }
    fun routes() = all().filter { it.kind == ROUTE }

    /** 실패하면 이유를 돌려준다. */
    @Synchronized
    fun remember(text: String): String? {
        if (Guardrails.looksSecret(text)) return "비밀번호·인증번호 같은 정보는 기억하지 않아요"
        add(Item(nextId(), FACT, text.trim()))
        return null
    }

    @Synchronized
    fun addRoute(app: String, goal: String, steps: List<String>) {
        if (steps.isEmpty()) return
        val text = "$goal: " + steps.joinToString(" → ").take(300)
        if (Guardrails.looksSecret(text)) return
        items.removeAll { it.kind == ROUTE && it.app == app && it.text.substringBefore(':') == goal }
        add(Item(nextId(), ROUTE, text, app))
    }

    @Synchronized
    fun forget(idOrText: String): Boolean {
        val id = idOrText.trim().toIntOrNull()
        val removed = items.removeAll { if (id != null) it.id == id else it.text.contains(idOrText.trim()) }
        if (removed) save()
        return removed
    }

    @Synchronized fun clear() { items.clear(); save() }

    /** 지시서에 넣을 관련 경로. 앱 이름이나 목표 낱말이 겹치는 것. */
    fun relevantRoutes(goal: String, limit: Int = 3): List<Item> {
        val words = goal.split(' ').filter { it.length >= 2 }
        return routes().map { r -> r to words.count { r.text.contains(it) || r.app.contains(it) } }
            .filter { it.second > 0 }.sortedByDescending { it.second }.take(limit).map { it.first }
    }

    fun promptBlock(): String = facts().takeIf { it.isNotEmpty() }?.joinToString("\n", "사용자에 대해 기억한 것:\n") { "#${it.id} ${it.text}" } ?: ""

    private fun add(i: Item) {
        items += i
        // 예산 초과 시 오래된 경로 → 오래된 기억 순으로 지운다
        while (items.sumOf { it.text.length + 4 } > budget && items.isNotEmpty()) {
            val victim = items.filter { it.kind == ROUTE }.minByOrNull { it.time } ?: items.minBy { it.time }
            items.remove(victim)
        }
        save()
    }

    private fun nextId() = (items.maxOfOrNull { it.id } ?: 0) + 1

    private fun save() {
        file.writeText(JSONArray(items.map { JSONObject().put("id", it.id).put("kind", it.kind).put("text", it.text).put("app", it.app).put("time", it.time) }).toString())
    }

    companion object {
        const val FACT = "fact"
        const val ROUTE = "route"
    }
}
