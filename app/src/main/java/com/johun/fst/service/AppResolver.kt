package com.johun.fst.service

import android.content.Context
import android.content.Intent

/** 앱 이름(말한 그대로) → 패키지. */
object AppResolver {
    private val ALIAS = mapOf(
        "카톡" to "카카오톡", "유튭" to "youtube", "유튜브" to "youtube", "크롬" to "chrome", "지도" to "지도",
        "문자" to "메시지", "메세지" to "메시지", "전화" to "전화", "사진" to "갤러리", "설정" to "설정", "배민" to "배달의민족",
        "인스타" to "instagram", "인스타그램" to "instagram", "플레이스토어" to "play 스토어", "플스" to "play 스토어",
    )

    data class AppInfo(val pkg: String, val label: String)

    fun installed(ctx: Context): List<AppInfo> {
        val pm = ctx.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { AppInfo(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
            .distinctBy { it.pkg }.sortedBy { it.label }
    }

    fun norm(s: String) = s.lowercase().replace(" ", "").replace("앱", "")

    fun resolve(ctx: Context, name: String): Pair<String, String>? = pick(installed(ctx), name)?.let { it.pkg to it.label }

    fun pick(apps: List<AppInfo>, name: String): AppInfo? {
        val q = norm(ALIAS[name.trim()] ?: name)
        if (q.isEmpty()) return null
        return apps.firstOrNull { norm(it.label) == q }
            ?: apps.firstOrNull { norm(it.label).startsWith(q) }
            ?: apps.firstOrNull { norm(it.label).contains(q) }
            ?: apps.firstOrNull { it.pkg.lowercase().contains(q) }
    }
}
