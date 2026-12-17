package com.johun.fst.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.johun.fst.App
import com.johun.fst.agent.ActionParser
import com.johun.fst.agent.ScreenAgent
import com.johun.fst.screen.Box
import com.johun.fst.screen.Elements
import com.johun.fst.screen.SetOfMark
import com.johun.fst.screen.UiElement
import kotlinx.coroutines.withTimeout

/** 엔진 시험용 화면. answers = 정답 번호들, answerBox = 좌표로 답해도 되는 영역. */
data class BenchScreen(
    val name: String, val app: String, val goal: String,
    val elements: List<UiElement>, val answers: Set<Int>, val answerBox: Box?,
    /** 요소 목록엔 없고 그림에만 있는 것(접근성 트리 빈약 화면) */
    val drawnOnly: List<Pair<Box, String>> = emptyList(),
)

object Bench {
    const val W = 1080
    const val H = 2340

    private class B {
        val els = mutableListOf<UiElement>()
        fun el(text: String, l: Int, t: Int, r: Int, b: Int, cls: String = "android.widget.Button", edit: Boolean = false, scroll: Boolean = false, desc: String = "", checked: Boolean? = null) {
            els += UiElement(els.size + 1, Box(l, t, r, b), text, desc, cls, !scroll || edit, edit, scroll, checked = checked)
        }
    }

    private fun screen(name: String, app: String, goal: String, answers: Set<Int>, box: Box? = null, drawn: List<Pair<Box, String>> = emptyList(), f: B.() -> Unit) =
        BenchScreen(name, app, goal, B().apply(f).els, answers, box, drawn)

    /** 설정, 카카오톡 대화, 웹 검색 결과, 목록 스크롤, 접근성 트리 빈약 화면 */
    val SCREENS = listOf(
        screen("설정", "com.android.settings", "블루투스 설정 화면으로 들어가기", setOf(3)) {
            el("", 40, 180, 1040, 300, "android.widget.EditText", edit = true, desc = "설정 검색")
            el("연결 Wi‑Fi, 블루투스, 비행기 탑승 모드", 0, 340, 1080, 520, "android.widget.LinearLayout")
            el("블루투스", 0, 520, 900, 680, "android.widget.LinearLayout")
            el("", 900, 560, 1040, 640, "android.widget.Switch", checked = true, desc = "블루투스")
            el("디스플레이 밝기, 다크 모드", 0, 700, 1080, 880, "android.widget.LinearLayout")
            el("배터리", 0, 900, 1080, 1080, "android.widget.LinearLayout")
        },
        screen("카카오톡 대화", "com.kakao.talk", "입력칸에 '곧 도착해'를 입력하기", setOf(5)) {
            el("", 0, 120, 120, 240, "android.widget.ImageButton", desc = "뒤로")
            el("엄마", 140, 120, 700, 240, "android.widget.TextView")
            el("", 940, 120, 1060, 240, "android.widget.ImageButton", desc = "메뉴")
            el("", 0, 300, 1080, 2080, "androidx.recyclerview.widget.RecyclerView", scroll = true)
            el("", 120, 2120, 880, 2260, "android.widget.EditText", edit = true, desc = "메시지 입력")
            el("", 900, 2120, 1060, 2260, "android.widget.ImageButton", desc = "전송")
        },
        screen("웹 검색 결과", "com.android.chrome", "검색 결과 중 '서울 날씨 - 기상청'을 열기", setOf(4)) {
            el("서울 날씨", 40, 140, 900, 260, "android.widget.EditText", edit = true)
            el("", 920, 140, 1060, 260, "android.widget.ImageButton", desc = "탭 전환")
            el("서울 날씨 - 네이버 날씨", 40, 420, 1040, 640, "android.view.View")
            el("서울 날씨 - 기상청", 40, 680, 1040, 900, "android.view.View")
            el("서울 주간 날씨 - 아큐웨더", 40, 940, 1040, 1160, "android.view.View")
            el("이미지", 40, 300, 260, 380, "android.view.View")
        },
        screen("목록 스크롤", "com.android.contacts", "연락처 목록을 아래로 더 보기(스크롤)", setOf(2)) {
            el("", 40, 160, 1040, 280, "android.widget.EditText", edit = true, desc = "연락처 검색")
            el("", 0, 300, 1080, 2200, "android.widget.ListView", scroll = true)
            el("가나다", 0, 320, 1080, 460, "android.widget.LinearLayout")
            el("김철수", 0, 460, 1080, 600, "android.widget.LinearLayout")
            el("나영희", 0, 600, 1080, 740, "android.widget.LinearLayout")
            el("", 900, 2080, 1040, 2220, "android.widget.ImageButton", desc = "연락처 추가")
        },
        screen("접근성 트리 빈약 화면", "com.example.game", "화면의 '시작' 버튼 누르기", emptySet(), Box(340, 1500, 740, 1700),
            drawn = listOf(Box(340, 1500, 740, 1700) to "시작", Box(340, 1760, 740, 1960) to "설정", Box(240, 500, 840, 800) to "드래곤 퀘스트")) {
            el("", 0, 0, 1080, 2340, "android.view.SurfaceView", scroll = true)
        },
    )

    /** 시험용 가짜 스크린샷: 요소 상자와 글자를 그린다. */
    fun render(s: BenchScreen): Bitmap {
        val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.WHITE)
        val box = Paint().apply { color = Color.rgb(235, 238, 245) }
        val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 44f }
        (s.elements.filter { !it.scrollable }.map { it.box to it.label } + s.drawnOnly).forEach { (r, t) ->
            c.drawRect(r.l + 6f, r.t + 6f, r.r - 6f, r.b - 6f, box)
            c.drawText(t, r.l + 24f, r.cy + 16f, txt)
        }
        return b
    }

    fun correct(s: BenchScreen, text: String): Boolean {
        val a = ActionParser.parseAction(text) ?: return false
        if (a.mark != null && a.mark in s.answers) return true
        if (a.type == "scroll" && s.answers.any { m -> s.elements.firstOrNull { it.mark == m }?.scrollable == true }) return true
        val box = s.answerBox ?: return false
        val (x, y) = Elements.toPixel(a.x ?: return false, a.y ?: return false, W, H)
        return box.contains(x, y)
    }

    fun request(s: BenchScreen, caps: EngineCaps): EngineRequest {
        val list = if (caps.maxContextTokens < 8000) Elements.compact(s.elements, W, H) else Elements.format(s.elements, W, H)
        val user = "[지시서]\n목표: ${s.goal}\n[지난 단계]\n(없음)\n[현재 화면] 단계 1/25 · 앱 ${s.app}\n요소:\n$list"
        val img = if (caps.image && (!caps.onDevice || !Elements.isRich(s.elements))) listOf(SetOfMark.draw(render(s), s.elements, null)) else emptyList()
        return EngineRequest(ScreenAgent.SYSTEM, listOf(ChatMsg("user", user)), img, maxOutputTokens = 200, timeoutMs = 15_000)
    }

    data class Row(val engine: String, val correct: Int, val total: Int, val avgMs: Long, val note: String)

    /** 엔진마다 화면 5장 정답률·평균 시간. */
    suspend fun run(app: App, onProgress: (String) -> Unit): List<Row> {
        val out = mutableListOf<Row>()
        for (id in listOf(EngineId.REMOTE_API, EngineId.GEMINI_NANO, EngineId.LOCAL_VLM)) {
            val e = app.engine(id, Role.SCREEN_STEP) ?: continue
            val st = runCatching { e.status() }.getOrElse { EngineStatus.Unsupported(it.message ?: "") }
            if (st !is EngineStatus.Ready) { out += Row(id.label, 0, 0, 0, EngineRouter.statusText(st)); continue }
            var ok = 0; var ms = 0L; var err = ""
            val per = mutableListOf<String>()
            for (s in SCREENS) {
                onProgress("${id.label} · ${s.name}")
                val t0 = System.currentTimeMillis()
                val r = runCatching { withTimeout(if (e.caps.onDevice) 90_000 else 30_000) { e.generate(request(s, e.caps)) } }
                val one = System.currentTimeMillis() - t0
                ms += one
                val good = r.getOrNull()?.let { correct(s, it) } == true
                if (good) ok++
                r.onFailure { err = it.message ?: "오류" }
                per += "${if (good) "○" else "×"}${s.name} ${one / 100 / 10.0}초"
            }
            out += Row(id.label, ok, SCREENS.size, ms / SCREENS.size, (listOfNotNull(err.takeIf { it.isNotBlank() }) + per.joinToString(" ")).joinToString(" · "))
        }
        return out
    }
}
