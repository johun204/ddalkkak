package com.johun.fst.engine

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.Intent
import com.johun.fst.App
import com.johun.fst.screen.Box
import com.johun.fst.screen.Elements
import com.johun.fst.screen.UiElement
import com.johun.fst.service.AgentService
import com.johun.fst.service.FstAccessibilityService
import kotlinx.coroutines.delay
import java.lang.ref.WeakReference

/**
 * 폴드8 관문 시험: Gemini Nano 상태·모델 이름·토큰 한도,
 * 다른 앱이 앞에 있을 때 세 상태에서 BACKGROUND_USE_BLOCKED 여부, 한국어 요소 번호 고르기 10회 정답률.
 */
object NanoGate {
    /** 시험을 띄운 화면(PiP 로 바꿀 수 있어야 함) */
    var activity: WeakReference<Activity>? = null
    @Volatile var wantPip = false

    suspend fun info(app: App): String {
        val (st, name, limit) = app.nano.info()
        return "checkStatus: ${GeminiNanoEngine.statusName(st)}\ngetBaseModelName: $name\ngetTokenLimit: $limit"
    }

    private suspend fun ping(app: App): String = runCatching {
        app.nano.generate(EngineRequest("짧게 답하세요.", listOf(ChatMsg("user", "1+1은? 숫자만.")), maxOutputTokens = 8, timeoutMs = 15_000))
    }.fold({ "통과(응답 \"${it.take(10)}\")" }, { e -> if (e is EngineException && e.reason == BlockReason.BACKGROUND) "BACKGROUND_USE_BLOCKED" else "오류: ${e.message?.take(60)}" })

    private fun home() = FstAccessibilityService.instance?.global(AccessibilityService.GLOBAL_ACTION_HOME)

    /** 세 상태 시험. 끝나면 시험 화면을 다시 띄운다. */
    suspend fun background(app: App, log: (String) -> Unit): String {
        val svc = FstAccessibilityService.instance ?: return "접근성 서비스를 먼저 켜 주세요"
        val act = activity?.get() ?: return "시험 화면이 없어요"
        val lines = mutableListOf<String>()

        log("① 포그라운드 서비스 + 오버레이만 (다른 앱이 앞)")
        AgentService.start(app, mic = false)
        svc.overlay.showVoiceBanner("Nano 관문 시험 중…")
        home(); delay(2500)
        lines += "① 포그라운드 서비스+오버레이: " + ping(app)
        svc.overlay.hideOperating()

        log("② PiP 창 (다른 앱이 앞)")
        wantPip = true
        act.startActivity(Intent(act, act.javaClass).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NEW_TASK))
        delay(1500) // onResume 에서 PiP 진입
        home(); delay(2500)
        lines += "② PiP 창: " + ping(app)

        log("③ 접근성 서비스만")
        app.stopService(Intent(app, AgentService::class.java))
        act.moveTaskToBack(true)
        home(); delay(2500)
        lines += "③ 접근성 서비스만: " + ping(app)
        AgentService.start(app, mic = false)

        act.startActivity(Intent(act, act.javaClass).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NEW_TASK))
        return lines.joinToString("\n")
    }

    /** 한국어 지시로 요소 번호 고르기 10회. */
    data class Trial(val goal: String, val labels: List<String>, val answer: Int)

    val TRIALS = listOf(
        Trial("와이파이 설정 열기", listOf("블루투스", "Wi‑Fi", "디스플레이", "배터리"), 2),
        Trial("메시지 보내기 버튼 누르기", listOf("사진 첨부", "이모티콘", "메시지 입력", "전송"), 4),
        Trial("검색창 누르기", listOf("메뉴", "검색", "알림", "프로필"), 2),
        Trial("엄마와의 대화방 열기", listOf("아빠", "회사 단톡방", "엄마", "친구"), 3),
        Trial("뒤로 가기", listOf("뒤로", "공유", "더보기", "좋아요"), 1),
        Trial("장바구니로 가기", listOf("홈", "카테고리", "장바구니", "마이페이지"), 3),
        Trial("다크 모드 켜기", listOf("글자 크기", "다크 모드", "화면 해상도", "밝기"), 2),
        Trial("알람 추가하기", listOf("편집", "알람 추가", "스톱워치", "타이머"), 2),
        Trial("최근 사진 보기", listOf("앨범", "스토리", "사진", "공유됨"), 3),
        Trial("음악 다음 곡 재생", listOf("이전 곡", "일시정지", "다음 곡", "반복"), 3),
    )

    suspend fun koreanPick(app: App, log: (String) -> Unit): String {
        var ok = 0; var ms = 0L
        TRIALS.forEachIndexed { i, t ->
            log("한국어 번호 고르기 ${i + 1}/10")
            val els = t.labels.mapIndexed { k, l -> UiElement(k + 1, Box(0, 300 + k * 200, 1080, 480 + k * 200), l, "", "android.widget.Button", true, false, false) }
            val t0 = System.currentTimeMillis()
            val r = runCatching {
                app.nano.generate(EngineRequest("화면 요소 목록에서 지시에 맞는 요소 번호 하나만 숫자로 답하세요.",
                    listOf(ChatMsg("user", "지시: ${t.goal}\n요소:\n" + Elements.compact(els, 1080, 2340))), maxOutputTokens = 8, temperature = 0f))
            }
            ms += System.currentTimeMillis() - t0
            if (Regex("\\d+").find(r.getOrDefault(""))?.value?.toIntOrNull() == t.answer) ok++
        }
        return "한국어 요소 번호 고르기: $ok/10 정답 · 평균 ${ms / TRIALS.size}ms"
    }
}
