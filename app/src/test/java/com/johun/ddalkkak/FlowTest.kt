package com.johun.ddalkkak

import com.johun.ddalkkak.agent.Action
import com.johun.ddalkkak.agent.Eval
import com.johun.ddalkkak.agent.Executor
import com.johun.ddalkkak.agent.Focus
import com.johun.ddalkkak.agent.Judge
import com.johun.ddalkkak.agent.LiveMatcher
import com.johun.ddalkkak.agent.QuickCommand
import com.johun.ddalkkak.agent.QuickCommand.Cmd
import com.johun.ddalkkak.engine.Engine
import com.johun.ddalkkak.engine.EngineException
import com.johun.ddalkkak.engine.EngineRequest
import com.johun.ddalkkak.engine.call
import com.johun.ddalkkak.screen.Box
import com.johun.ddalkkak.screen.UiElement
import com.johun.ddalkkak.service.AppResolver
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v2.6 한 고리 구조: 홈·뒤로·스와이프, 후보 고르기, 엔진 재시도, 앱이 하는 판단 */
class FlowTest {
    private fun el(mark: Int, label: String, l: Int, t: Int, r: Int, b: Int) =
        UiElement(mark, Box(l, t, r, b), label, "", "android.widget.Button", true, false, false, false)

    private fun act(s: String) = (QuickCommand.parse(s) as? Cmd.Do)?.action

    @Test fun homeAndBackInEverydayWords() {
        // Gemini 가 잘 못 하던 말(사용자 12-19) → 모델 없이 바로
        listOf("홈", "홈으로", "홈 화면으로 나가 줘", "홈화면으로 가줘", "바탕화면으로 가", "홈 버튼 눌러", "메인 화면으로 이동해 줘").forEach { assertEquals(it, "home", act(it)?.type) }
        listOf("뒤로", "뒤로 가 줘", "뒤로가기 해줘", "이전 화면으로", "이전으로 돌아가", "돌아가", "나가 줘").forEach { assertEquals(it, "back", act(it)?.type) }
        assertNull(act("홈쇼핑 열어 줘")?.takeIf { it.type == "home" })
        assertNull(act("뒤로 가서 설정 열어 줘")?.takeIf { it.type == "back" }) // 이어지는 말은 모델로
    }

    @Test fun swipeIsFingerDirection() {
        // "위로 스와이프" = 손가락 위로 = 쇼츠·릴스 다음 영상 = 내용은 아래(예전엔 반대로 움직임, 사용자 12-19)
        listOf("위로 스와이프", "위로 스와이프 해 줘", "쓸어 올려", "다음 영상", "다음 거", "넘겨", "swipe up", "next video").forEach {
            val a = act(it); assertEquals(it, "swipe", a?.type); assertEquals(it, "up", a?.direction)
        }
        listOf("아래로 스와이프", "이전 영상").forEach { assertEquals(it, "down", act(it)?.direction) }
        assertEquals("left", act("왼쪽으로 스와이프")?.direction)
        assertEquals("down", Executor.FINGER_TO_CONTENT["up"]) // 실행기는 손가락 위 → 아래 내용을 본다
        assertEquals("up", Executor.FINGER_TO_CONTENT["down"])
        // 스크롤은 그대로 내용 방향
        assertEquals("scroll", act("위로 스크롤")?.type); assertEquals("up", act("위로 스크롤")?.direction)
    }

    private val grid = listOf(
        el(1, "알람", 0, 0, 300, 200), el(2, "세계 시각", 300, 0, 600, 200), el(3, "타이머", 600, 0, 900, 200),
        el(4, "알람 추가", 0, 400, 300, 600), el(5, "편집", 600, 400, 900, 600),
    )

    @Test fun focusMovesByDirection() {
        assertEquals("up", Focus.direction("위")); assertEquals("down", Focus.direction("그 아래 거"))
        assertEquals("left", Focus.direction("왼쪽")); assertEquals("right", Focus.direction("오른쪽에 있는 거"))
        assertNull(Focus.direction("맞아"))
        assertEquals(2, Focus.neighbor(grid[0], grid, "right")!!.mark) // 알람 → 바로 오른쪽 세계 시각(더 먼 타이머 아님)
        assertEquals(4, Focus.neighbor(grid[0], grid, "down")!!.mark)
        assertEquals(5, Focus.neighbor(grid[2], grid, "down")!!.mark) // 같은 칸 아래 우선
        assertNull(Focus.neighbor(grid[0], grid, "up")) // 위엔 없음
    }

    @Test fun candidatesWhenNotSure() {
        // 확실한 하나가 없으면(알람·알람 추가 둘 다 '알람'으로 시작) 그럴듯한 순서로 후보를 내 묻는다
        assertNull(LiveMatcher.match("알람 눌러", grid.drop(3) + el(6, "알람 설정", 0, 700, 300, 800), 2000))
        val (type, list) = LiveMatcher.candidates("알람 눌러", grid)!!
        assertEquals("tap", type); assertEquals(listOf(1, 4), list.map { it.mark })
        assertNull(LiveMatcher.candidates("저장 눌러", grid)) // 후보 없음 → 모델로
    }

    private class FakeEngine(val fails: Int, val deltaFirst: Boolean = false) : Engine {
        var calls = 0
        override val label = "가짜"
        override val vision = false
        override suspend fun stream(req: EngineRequest, onDelta: (String) -> Unit): String {
            calls++
            if (calls <= fails) { if (deltaFirst) onDelta("tap 1\n"); throw EngineException("잠깐 끊김") }
            onDelta("done"); return "done"
        }
    }

    @Test fun engineRetriesOnce() = runTest {
        val e = FakeEngine(fails = 1)
        assertEquals("done", e.call(EngineRequest("s", "u")))
        assertEquals(2, e.calls)
        val twice = FakeEngine(fails = 2)
        assertTrue(runCatching { twice.call(EngineRequest("s", "u")) }.isFailure); assertEquals(2, twice.calls)
        // 이미 줄을 넘긴 뒤 실패하면 다시 하지 않는다(같은 줄이 두 번 실행되지 않게)
        val half = FakeEngine(fails = 1, deltaFirst = true)
        assertTrue(runCatching { half.call(EngineRequest("s", "u")) }.isFailure); assertEquals(1, half.calls)
    }

    @Test fun judge() {
        assertEquals("화면 바뀜 (설정: 연결)", Judge.changeText("설정: 설정", "설정: 연결", emptyList(), emptyList()))
        assertEquals("화면 바뀜 (새로 보임: 블루투스)", Judge.changeText("설정", "설정", listOf("Wi-Fi"), listOf("Wi-Fi", "블루투스")))
        assertEquals("설정: 연결", Judge.whereText("설정", "연결", emptyList()))
        assertEquals("설정: Wi-Fi", Judge.whereText("설정", "", listOf("상위 메뉴로 이동", "Wi-Fi")))
        // 목표 낱말 도움은 맞는 요소가 있을 때만(없을 때 '스크롤하세요'로 오도하지 않게)
        val settings = listOf(el(1, "디스플레이", 0, 0, 100, 100), el(2, "배터리", 0, 100, 100, 200))
        assertEquals("목표 낱말과 같은 요소: [2] '배터리'", Judge.goalHint("배터리 얼마나 남았는지 보여줘", "설정", settings))
        assertEquals("", Judge.goalHint("화면 밝기 바꾸는 곳으로 가 줘", "설정", settings))
        assertEquals(Judge.sig(Action("tap", mark = 3), settings[0]), Judge.sig(Action("tap", mark = 9), settings[0])) // 번호가 달라도 같은 버튼이면 같은 동작
    }

    @Test fun goalApp() {
        val apps = listOf(AppResolver.AppInfo("com.google.android.youtube", "YouTube"), AppResolver.AppInfo("com.android.vending", "Play 스토어"),
            AppResolver.AppInfo("com.android.settings", "설정"), AppResolver.AppInfo("com.sec.android.app.myfiles", "내 파일"))
        fun g(s: String) = AppResolver.goalApp(apps, s)?.pkg
        assertEquals("com.google.android.youtube", g("유튜브에서 고양이 검색 결과 보기"))
        assertEquals("com.android.vending", g("Play 스토어에서 토스 검색"))
        assertEquals("com.android.settings", g("설정 앱에서 휴대전화 정보 열기"))
        assertEquals("com.sec.android.app.myfiles", g("내 파일 앱에서 다운로드 폴더 열기"))
        assertNull(g("알림창 내리기")); assertNull(g("엄마에게 전화하기"))
    }

    @Test fun evalTasksAndPass() {
        val f = listOf("src/main/assets/eval_tasks.json", "app/src/main/assets/eval_tasks.json").map { File(it) }.first { it.exists() }
        val cases = Eval.cases(f.readText())
        assertTrue(cases.size >= 20); assertEquals(cases.size, cases.map { it.id }.toSet().size)
        val calc = cases.first { it.id == "calc" }
        assertTrue(Eval.pass(calc, "완료", "com.sec.android.app.popupcalculator", listOf("12+34", "46")))
        assertFalse(Eval.pass(calc, "막힘", "com.sec.android.app.popupcalculator", listOf("46"))) // 스스로 끝내지 못했으면 실패(예전 부풀림)
        assertFalse(Eval.pass(calc, "완료", "com.android.settings", listOf("46")))
    }

    @Test fun unlockKeyDigits() {
        fun d(s: String) = com.johun.ddalkkak.service.Unlocker.keyDigit(s)
        assertEquals('2', d("2")); assertEquals('2', d("2 ABC")); assertNull(d("12:30")); assertNull(d("확인"))
    }

    @Test fun unlockPattern() {
        val P = com.johun.ddalkkak.service.Pattern
        assertEquals(listOf(1, 5, 9, 6), P.parse(P.encode(listOf(1, 5, 9, 6))))
        assertNull(P.parse("1234")); assertNull(P.parse("P:1-2")) // PIN 이거나 너무 짧음
        // 건너뛴 가운데 점은 Android 처럼 저절로: 1→3 은 2, 1→9 는 5, 이미 쓴 점은 건너뜀
        assertEquals(listOf(1, 2, 3), P.add(listOf(1), 3))
        assertEquals(listOf(1, 5, 9), P.add(listOf(1), 9))
        assertEquals(listOf(5, 1, 9), P.add(listOf(5, 1), 9))
        assertEquals(listOf(1, 6), P.add(listOf(1), 6)) // 나이트 이동은 가운데 점 없음
        // 300×300 칸: 점 중심 50·150·250
        assertEquals(listOf(50 to 50, 150 to 150, 250 to 250), P.points(listOf(1, 5, 9), 0, 0, 300, 300))
    }

    @Test fun numberedPick() {
        val L = com.johun.ddalkkak.agent.Lines
        assertEquals(com.johun.ddalkkak.agent.Lines.Cmd.Find(listOf(3, 7, 12)), L.parse("find 3 7 12"))
        assertEquals(com.johun.ddalkkak.agent.Lines.Cmd.Find(listOf(3, 7)), L.parse("find [3], [7] 3"))
        assertEquals(com.johun.ddalkkak.agent.Lines.Cmd.Find(listOf(5)), L.parse("find 5"))
        val P = com.johun.ddalkkak.agent.Pick
        listOf("2", "2번", "2 번", "두 번째", "두번째거", "둘째", "이번", "2번 눌러").forEach { assertEquals(it, 1, P.number(it, 3)) }
        listOf("첫 번째", "1번", "일번", "하나").forEach { assertEquals(it, 0, P.number(it, 3)) }
        assertEquals(3, P.number("네 번째", 4))
        assertNull(P.number("4번", 3)); assertNull(P.number("네", 3)); assertNull(P.number("맞아", 3)); assertNull(P.number("12시", 3))
        // "X 눌러" 인데 다른 글자를 누르려 하면 짐작 → 묻기
        assertTrue(Judge.unsureTap("로그인 눌러", "회원가입"))
        assertFalse(Judge.unsureTap("로그인 눌러", "로그인"))
        assertFalse(Judge.unsureTap("로그인 버튼 눌러 줘", "로그인하기"))
        assertFalse(Judge.unsureTap("설정에서 블루투스 눌러", "연결")) // 여러 낱말 목표는 중간 단계가 정상
        assertFalse(Judge.unsureTap("유튜브 열어", "검색"))
    }

    @Test fun voiceBias() {
        val b = com.johun.ddalkkak.voice.Voice.biasList(listOf("로그인", " 로그인 ", "", "아주 긴 글자가 스무 자를 넘는 설명 문장입니다", "  회원\n가입 "), listOf("맞아"), listOf("유튜브", "로그인"), max = 4)
        assertEquals(listOf("로그인", "회원 가입", "맞아", "유튜브"), b) // 화면 먼저, 공백 정리, 긴 글·빈 글·중복 빼고, 최대 개수
    }

    @Test fun switchNeedsItsName() {
        val wifi = UiElement(1, Box(0, 0, 100, 100), "Wi-Fi", "", "android.widget.Switch", true, false, false, false, checked = true)
        assertTrue(Judge.unsureSwitch("여기서 빼도 돼", wifi)) // 주변 말 → 묻기
        assertFalse(Judge.unsureSwitch("와이파이 말고 wi-fi 꺼 줘", wifi))
        assertFalse(Judge.unsureSwitch("Wi-Fi 꺼", wifi))
        assertFalse(Judge.unsureSwitch("여기서 빼도 돼", el(2, "Wi-Fi", 0, 0, 1, 1))) // 스위치가 아니면 해당 없음
    }

    @Test fun tapGoalEndsWhenTapped() {
        val tap = Action("tap", mark = 1)
        assertEquals("'보안 및 개인정보 보호' 을(를) 눌렀어요", Judge.autoDone("개인정보 관련된 거 눌러 줘", tap, true, "설정", "설정", "보안 및 개인정보 보호"))
        assertNull(Judge.autoDone("개인정보 관련된 거 눌러 줘", tap, true, "설정", "설정", "연결"))
        assertNull(Judge.autoDone("설정에서 블루투스 눌러", tap, true, "설정", "설정", "연결")) // 중간 단계
        assertNotNull(Judge.autoDone("설정에서 블루투스 눌러", tap, true, "연결", "설정", "블루투스"))
        assertNull(Judge.autoDone("유튜브 열어", tap, true, "YouTube", "YouTube", "유튜브 뮤직")) // 누르기 말이 아니면 해당 없음
        // 여러 낱말 대상은 모두 들어 있어야 끝: 중간 단계 '알림'만 누르면 계속
        assertNull(Judge.autoDone("알림 삭제 눌러 줘", tap, true, "설정", "설정", "알림"))
        assertNotNull(Judge.autoDone("알림 삭제 눌러 줘", tap, true, "알림", "설정", "알림 삭제"))
        assertNull(Judge.autoDone("카톡에서 친구 추가 눌러", tap, true, "친구", "카카오톡", "친구"))
    }

    @Test fun updateVersions() {
        val U = com.johun.ddalkkak.Updater
        assertTrue(U.newer("3.4.1", "3.4.0")); assertTrue(U.newer("3.10.0", "3.9.9")); assertTrue(U.newer("4.0", "3.9.9"))
        assertFalse(U.newer("3.4.0", "3.4.0")); assertFalse(U.newer("3.3.9", "3.4.0"))
        val r = U.parse("""{"tag_name":"v3.5.0","assets":[{"name":"notes.txt","browser_download_url":"x"},{"name":"ddalkkak-v3.5.0.apk","browser_download_url":"https://e/a.apk"}]}""")
        assertEquals(com.johun.ddalkkak.Updater.Release("3.5.0", "https://e/a.apk"), r)
        assertNull(U.parse("""{"tag_name":"v1","assets":[]}"""))
    }

    @Test fun openAppEndsWhenOpened() {
        listOf("인스타 켜 봐", "인스타 켜봐", "유튜브 열어 줘", "카톡 실행해 봐", "설정 켜", "카카오톡 앱 열어").forEach {
            val a = act(it); assertEquals(it, "open_app", a?.type)
        }
        assertEquals("인스타", act("인스타 켜 봐")?.app)
        val open = Action("open_app", app = "Instagram")
        assertNotNull(Judge.autoDone("인스타 켜 봐", open, true, "", "Instagram"))
        assertNull(Judge.autoDone("인스타에서 팔로잉 목록 보여 줘", open, true, "", "Instagram")) // 앱 연 뒤 할 일이 있으면 계속
        assertTrue(Judge.openAppOnly("유튜브 열어 줘")); assertFalse(Judge.openAppOnly("유튜브에서 고양이 검색해"))
    }

    @Test fun linesStopWhenCancelledOrFailed() = runTest {
        // 정상: 줄마다 실행
        val ran = mutableListOf<String>()
        assertEquals("tap 1\ntap 2", com.johun.ddalkkak.agent.streamLines({ d -> d("tap 1\n"); d("tap 2"); "tap 1\ntap 2" }) { ran += it })
        assertEquals(listOf("tap 1", "tap 2"), ran)
        // 모델 오류: 받은 줄까지는 실행하고 오류를 다시 던짐
        val ran2 = mutableListOf<String>()
        assertTrue(runCatching { com.johun.ddalkkak.agent.streamLines({ d -> d("tap 1\n"); throw EngineException("끊김") }) { ran2 += it } }.exceptionOrNull() is EngineException)
        assertEquals(listOf("tap 1"), ran2)
        // 멈춤(취소): 실행 중인 줄 다음 줄은 실행하지 않음 — 예전엔 전역 scope 라 남은 줄이 계속 실행될 수 있었다
        val ran3 = mutableListOf<String>()
        val job = launch {
            com.johun.ddalkkak.agent.streamLines({ d -> d("a\nb\nc\n"); kotlinx.coroutines.awaitCancellation() }) { l ->
                ran3 += l; kotlinx.coroutines.delay(1000)
            }
        }
        kotlinx.coroutines.delay(500); job.cancel(); job.join()
        assertEquals(listOf("a"), ran3)
    }

    @Test fun updateDigestAndStatus() {
        val U = com.johun.ddalkkak.Updater
        val r = U.parse("""{"tag_name":"v3.6.0","assets":[{"name":"d.apk","browser_download_url":"u","digest":"sha256:ABCDEF"}]}""")
        assertEquals("abcdef", r!!.sha256)
        assertNull(U.parse("""{"tag_name":"v3.6.0","assets":[{"name":"d.apk","browser_download_url":"u"}]}""")!!.sha256)
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", U.hex(java.security.MessageDigest.getInstance("SHA-256").digest(ByteArray(0))))
        assertEquals("저장 공간이 부족해요", U.statusText(android.content.pm.PackageInstaller.STATUS_FAILURE_STORAGE, null))
    }

    @Test fun noThinkOnlyWhenRetryWorks() {
        val R = com.johun.ddalkkak.engine.RemoteApiEngine
        assertTrue(R.refusesNoThink(400, 200))
        assertFalse(R.refusesNoThink(400, 400)) // 이미지·모델명 같은 다른 400 → 생각 끄기는 그대로
        assertFalse(R.refusesNoThink(500, 200))
    }

    @Test fun httpOnlyForPrivateHosts() {
        val R = com.johun.ddalkkak.engine.RemoteApiEngine
        listOf("http://192.168.0.5:8080/v1", "http://10.0.0.2/v1", "http://172.20.1.1/v1", "http://100.73.70.72:1234/v1", "http://localhost:11434/v1",
            "http://macmini.local/v1", "http://my-mac.tail1234.ts.net/v1", "https://api.example.com/v1", "http://[::1]:8000/v1").forEach { assertFalse(it, R.insecureHttp(it)) }
        listOf("http://api.example.com/v1", "http://8.8.8.8/v1", "http://172.32.0.1/v1", "http://100.128.0.1/v1").forEach { assertTrue(it, R.insecureHttp(it)) }
    }
}
