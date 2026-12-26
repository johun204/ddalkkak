package com.johun.ddalkkak

import com.johun.ddalkkak.agent.Action
import com.johun.ddalkkak.agent.Eval
import com.johun.ddalkkak.agent.Executor
import com.johun.ddalkkak.agent.Focus
import com.johun.ddalkkak.agent.Judge
import com.johun.ddalkkak.agent.QuickCommand
import com.johun.ddalkkak.engine.Engine
import com.johun.ddalkkak.engine.EngineException
import com.johun.ddalkkak.engine.EngineRequest
import com.johun.ddalkkak.engine.call
import com.johun.ddalkkak.screen.Box
import com.johun.ddalkkak.screen.UiElement
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 계획 → 실행 → 끝 확인 구조의 앱 쪽 부분: 계획 읽기, 후보 고르기, 엔진 재시도, 끝 판정, 채점 */
class FlowTest {
    private fun el(mark: Int, label: String, l: Int, t: Int, r: Int, b: Int) =
        UiElement(mark, Box(l, t, r, b), label, "", "android.widget.Button", true, false, false, false)

    @Test fun swipeIsFingerDirection() {
        // 손가락 위로 = 쇼츠·릴스 다음 영상 = 내용은 아래(예전엔 반대로 움직임, 사용자 12-19)
        assertEquals("down", Executor.FINGER_TO_CONTENT["up"])
        assertEquals("up", Executor.FINGER_TO_CONTENT["down"])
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
        assertEquals("설정 (맨 위 글자: Wi-Fi)", Judge.whereText("설정", "", listOf("상위 메뉴로 이동", "Wi-Fi")))
        // 목표 낱말 도움은 맞는 요소가 있을 때만(없을 때 '스크롤하세요'로 오도하지 않게)
        val settings = listOf(el(1, "디스플레이", 0, 0, 100, 100), el(2, "배터리", 0, 100, 100, 200))
        assertEquals("목표 낱말과 같은 요소: [2] '배터리'", Judge.goalHint("배터리 얼마나 남았는지 보여줘", "설정", settings))
        assertEquals("", Judge.goalHint("화면 밝기 바꾸는 곳으로 가 줘", "설정", settings))
        assertEquals(Judge.sig(Action("tap", mark = 3), settings[0]), Judge.sig(Action("tap", mark = 9), settings[0])) // 번호가 달라도 같은 버튼이면 같은 동작
    }

    @Test fun evalTasksAndPass() {
        val f = listOf("src/main/assets/eval_tasks.json", "app/src/main/assets/eval_tasks.json").map { File(it) }.first { it.exists() }
        val cases = Eval.cases(f.readText())
        assertTrue(cases.size >= 20); assertEquals(cases.size, cases.map { it.id }.toSet().size)
        val calc = cases.first { it.id == "calc-add" }
        assertTrue(Eval.pass(calc, "완료", "com.sec.android.app.popupcalculator", listOf("12+34", "46")))
        assertFalse(Eval.pass(calc, "막힘", "com.sec.android.app.popupcalculator", listOf("46"))) // 스스로 끝내지 못했으면 실패(예전 부풀림)
        assertFalse(Eval.pass(calc, "완료", "com.android.settings", listOf("46")))
        // 시킨 것보다 더 하면 실패: 앱만 열라는 말에 2단계 이상
        val open = cases.first { it.id == "open-youtube" }
        assertTrue(Eval.pass(open, "완료", "com.google.android.youtube", emptyList(), steps = 1))
        assertFalse(Eval.pass(open, "완료", "com.google.android.youtube", emptyList(), steps = 4))
        assertTrue(cases.all { it.pkg == null || it.pkg.contains('.') })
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
    }

    @Test fun soundAlikeNames() {
        val N = com.johun.ddalkkak.agent.Names
        assertTrue(N.alike("박민우", "박민호")); assertTrue(N.alike("지원", "지은")); assertTrue(N.alike("지원이", "지은")); assertTrue(N.alike("서연", "서현"))
        assertFalse(N.alike("박민우", "박민우")); assertFalse(N.alike("박민우", "김도윤")); assertFalse(N.alike("민지", "민수")); assertFalse(N.alike("지원", "지원이네"))
        assertEquals(listOf("박민우"), N.near("박민호", listOf("친구 12", "박민우 프로필", "박민호", "김민지")))
        assertEquals(listOf("지원"), N.near("지은", listOf("카카오톡에서 지원이한테 메시지")))
        assertTrue(N.seen("박민호", listOf("프로필 명 박민호 abc"))); assertFalse(N.seen("박민호", listOf("박민우")))
    }

    @Test fun wordsOnScreen() {
        val O = com.johun.ddalkkak.screen.Ocr
        fun w(t: String, l: Int, r: Int, y: Int = 900) = com.johun.ddalkkak.screen.Ocr.Word(t, Box(l, y, r, y + 30))
        // 사이가 넓으면 따로, 붙어 있으면 한 글
        assertEquals(listOf("뉴스", "엔터", "일본 여행 카페"), O.chunks(listOf(w("뉴스", 0, 60), w("엔터", 130, 190), w("일본", 300, 350), w("여행", 360, 410), w("카페", 420, 470))).map { it.text })
        val bar = UiElement(4, Box(0, 100, 1200, 200), "m.naver.com", "", "android.widget.EditText", true, true, false, false)
        val (e, text) = O.add(listOf(bar), listOf(com.johun.ddalkkak.screen.Ocr.Word("m.naver.com", Box(500, 130, 700, 160)), w("뉴스", 600, 660), w("·", 1, 9), w("02:16", 700, 760), w("2", 800, 820)), 2000)
        assertEquals(listOf("02:16"), text) // 시각은 번호 없이 내용으로만
        // 사진 속 글자는 사진 하나로, 넓은 네 줄은 본문, 접힌 두 줄 제목은 하나
        val (p, _) = O.add(emptyList(), listOf(w("세일", 120, 180)), 2000, listOf(com.johun.ddalkkak.screen.Ocr.Word("사진", Box(100, 800, 500, 1100))))
        assertEquals(listOf("사진 세일"), p.map { it.label })
        assertTrue(O.block((0..4).map { listOf(w("본문 줄", 20, 900, 900 + it * 40)) }, 1000).none { it.tap })
        assertEquals(listOf("긴 제목이 두 줄로"), O.block(listOf(listOf(w("긴 제목이", 20, 500, 900)), listOf(w("두 줄로", 20, 200, 940))), 1000).map { it.text })
        assertEquals(listOf(4, 5, 6), e.map { it.mark }); assertEquals(listOf("뉴스", "2"), e.drop(1).map { it.label }) // 주소창 글자·기호는 빼고 다음 번호부터
        val s = com.johun.ddalkkak.agent.Lines.parse("spot 0.50 0.13 검색창") as com.johun.ddalkkak.agent.Lines.Cmd.Spot
        assertEquals("검색창", s.name); assertEquals(0.13f, s.y, 0.001f); assertNull(com.johun.ddalkkak.agent.Lines.parse("spot 검색창"))
        assertEquals("money", (com.johun.ddalkkak.agent.Lines.parse("spot 0.5 0.9 결제하기 !money") as com.johun.ddalkkak.agent.Lines.Cmd.Spot).confirm)
    }

    @Test fun shapesOnScreen() {
        val w = 312; val h = 400; val px = IntArray(w * h) { 0xFFFFFF }
        fun ring(l: Int, t: Int, r: Int, b: Int) { for (x in l..r) { px[t * w + x] = 0x118833; px[b * w + x] = 0x118833 }; for (y in t..b) { px[y * w + l] = 0x118833; px[y * w + r] = 0x118833 } }
        ring(15, 60, 297, 95) // 검색창
        for (y in 70..84) for (x in 220..234) px[y * w + x] = 0x3344CC // 그 안의 아이콘
        for (y in 200..330) for (x in 10..150) px[y * w + x] = if ((x + y) % 2 == 0) 0x202020 else 0xE0E0E0 // 사진
        for (k in 0..2) for (x in 14..26) px[(20 + k * 5) * w + x] = 0x111111 // ☰
        val r = com.johun.ddalkkak.screen.Shapes.find(px, w, h)
        assertEquals(listOf("메뉴(줄 세 개)", "빈 칸", "그림", "사진"), r.map { it.first }); assertTrue(r[2].second.contains(227, 77))
        assertEquals("m.naver.com", com.johun.ddalkkak.agent.Judge.address(listOf(UiElement(4, Box(0, 100, 900, 200), 0x200E.toChar() + "m.naver.com", "", "android.widget.EditText", true, true, false, false)), 2000))
    }

    @Test fun appNotesAndUrl() {
        val A = com.johun.ddalkkak.service.AppResolver
        assertEquals(" (삼성, 기본 웹 브라우저·인터넷)", A.note("com.sec.android.app.sbrowser", "웹 브라우저·인터넷")); assertEquals("", A.note("com.kieron.browser", null))
        assertEquals(com.johun.ddalkkak.agent.Plan.Start.App("브라우저"), com.johun.ddalkkak.agent.Plan.start("앱:브라우저 (삼성, 기본 웹 브라우저·인터넷)"))
        val P = com.johun.ddalkkak.agent.Plan
        assertEquals(com.johun.ddalkkak.agent.Plan.Start.Url("m.naver.com", "브라우저"), P.start("주소:m.naver.com 앱:브라우저 (삼성, 기본 웹 브라우저·인터넷)"))
        assertEquals(com.johun.ddalkkak.agent.Plan.Start.Url("m.search.naver.com/search.naver?query=제주도+맛집", null), P.start("주소:m.search.naver.com/search.naver?query=제주도 맛집"))
        assertEquals(com.johun.ddalkkak.agent.Plan.Start.Here, P.start("주소:네이버")); assertEquals(com.johun.ddalkkak.agent.Plan.Start.Shade, P.start("알림창"))
        fun p(app: String, vararg s: String) = com.johun.ddalkkak.agent.Plan("g", com.johun.ddalkkak.agent.Plan.Start.App(app), s.toList(), "e").fromAddress { it == "브라우저" }
        p("브라우저", "브라우저 실행", "주소창에 naver.com 입력하고 이동", "뉴스 메뉴 누르기").let { assertEquals(com.johun.ddalkkak.agent.Plan.Start.Url("naver.com", "브라우저"), it.start); assertEquals(listOf("뉴스 메뉴 누르기"), it.steps) }
        assertEquals(com.johun.ddalkkak.agent.Plan.Start.Url("ko.m.wikipedia.org/wiki/세종대왕", "브라우저"), p("브라우저", "주소창 누르기", "ko.m.wikipedia.org/wiki/세종대왕 입력하고 엔터").start)
        assertEquals(com.johun.ddalkkak.agent.Plan.Start.App("메모"), p("메모", "naver.com 입력").start); assertEquals(com.johun.ddalkkak.agent.Plan.Start.App("브라우저"), p("브라우저", "새 탭 누르기").start)
        val L = com.johun.ddalkkak.agent.Lines
        assertEquals("m.naver.com", (L.parse("url m.naver.com") as com.johun.ddalkkak.agent.Lines.Cmd.Act).action.text); assertNull(L.parse("url javascript:alert(1)")); assertNull(L.parse("url 네이버"))
    }

    @Test fun echoWhileReading() {
        val E = com.johun.ddalkkak.voice.Echo
        val q = "비슷한 게 2개 있어요. 어느 걸 누를까요? 하나, 알람. 둘, 스톱워치."
        // 읽기 소리만: 그대로·덜 들림·조금 틀림
        for (x in listOf("비슷한게 두 개", "비슷한게 두 개 있어요 어느 걸", "비슷한 게 2개 있어요", "어느 걸 누를까요 하나 알람", "비슷한 게 2개 있어", "비슷한 개 2개 있어요 어느 걸 누를까요", "알람", "둘")) assertEquals(x, "", E.mine(x, q))
        // 사용자 말, 읽기 소리에 이어진 사용자 말
        assertEquals("1번", E.mine("1번", q)); assertEquals("두 번째", E.mine("어느 걸 누를까요 두 번째", q)); assertEquals("알람 눌러 줘", E.mine("알람 눌러 줘", q)); assertEquals("스톱워치 눌러", E.mine("스톱워치 눌러", q)); assertEquals("멈춰", E.mine("비슷한 게 2개 있어요 멈춰", q))
        assertEquals("", E.mine("로그인을 누르면 계정이 연결되어 누를까요", "로그인을 누르면 계정이 연결돼요. 누를까요?")); assertEquals("누르지 마", E.mine("로그인을 누르면 계정이 누르지 마", "로그인을 누르면 계정이 연결돼요. 누를까요?"))
        val s = "민지에게 이렇게 보낼까요? 응 이따 봐"
        assertEquals("", E.mine("민지에게 이렇게 보낼까요", s)); assertEquals("", E.mine("응", s)); assertEquals("보내지 마", E.mine("보내지 마", s)); assertEquals("보내 줘", E.mine("보내 줘", s))
    }

    @Test fun lookingNeverSwitches() {
        fun e(l: String, c: Boolean? = null) = UiElement(1, Box(0, 0, 9, 9), l, "", "android.view.View", true, false, false, checked = c)
        for (l in listOf("안방스위치. . 스위치. 켜짐", "전원", "거실 조명 꺼짐")) assertTrue(l, Judge.changes(e(l)))
        assertTrue(Judge.changes(e("조용히", false))); for (l in listOf("거실", "일별", "소프트웨어 정보")) assertFalse(l, Judge.changes(e(l)))
    }

    @Test fun rowsOfPage() {
        fun w(t: String, l: Int, y: Int) = t to Box(l, y, l + 60, y + 30)
        assertEquals(listOf("주간예보", "오늘 | 0% | -6° | -1°", "내일 | 0% | -6° | 3°"), com.johun.ddalkkak.screen.ScreenReader.rows(listOf(w("주간예보", 0, 0), w("오늘", 0, 60), w("0%", 100, 62), w("-6°", 200, 60), w("-1°", 300, 60), w("내일", 0, 120), w("0%", 100, 121), w("-6°", 200, 120), w("3°", 300, 120))))
    }

    @Test fun answers() {
        val A = com.johun.ddalkkak.agent.Reply
        assertEquals(com.johun.ddalkkak.agent.Reply.Next.Down, A.parse("아래")); assertEquals(com.johun.ddalkkak.agent.Reply.Next.Go("첫 번째 메일 본문 열기"), A.parse("이동 첫 번째 메일 본문 열기"))
        val nl = System.lineSeparator()
        assertEquals("알림이 두 개 왔어요." + nl + "• 메일: 회의 안내" + nl + "• 날씨: 비", (A.parse("**알림이 두 개** 왔어요." + nl + "- 메일: 회의 안내" + nl + "* 날씨: 비") as com.johun.ddalkkak.agent.Reply.Next.Say).text)
        assertEquals("아래 층 공사 안내가 왔어요.", (A.parse("아래 층 공사 안내가 왔어요.") as com.johun.ddalkkak.agent.Reply.Next.Say).text); assertNull(A.parse(" "))
        assertTrue(A.gaveUp("오늘 날씨만 보여서 내일 예보는 확인하지 못했어요. 일별 탭을 눌러 보셔야 해요")); assertFalse(A.gaveUp("내일 부산은 맑고 최고 3도예요")); assertTrue(A.gaveUp("최고 기온은 따로 표시되어 있지 않아요")); assertTrue(A.gaveUp("내일 날씨를 확인하려면 아래로 내려야 해요"))
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Seoul"))
        assertEquals("2026년 12월 26일 토요일 오전 10시 30분 (내일 12월 27일 일요일, 모레 12월 28일 월요일)", A.now(1798248600000L))
        // 읽은 글에 없는 숫자 잡아내기
        assertEquals(listOf("1397년"), A.odd("1397년 5월 15일에 태어났어요", "세종대왕 나신 날 · 5.15. 법정기념일"))
        assertEquals(emptyList<String>(), A.odd("내일은 -6°에서 3°이고 오후 2시부터 비, 12,000원이에요. 알림은 5개예요", "최저 -6° 최고 3° 14:00 비 12000원"))
        assertEquals(emptyList<String>(), A.odd("256.1GB, 51% 남았어요", "전체 512 GB 사용 255.9 GB 49%")); assertEquals(listOf("300.5GB"), A.odd("300.5GB 남았어요", "전체 512 GB 사용 255.9 GB 49%"))
        assertEquals(listOf("sorry", "加载"), A.foreign("sorry, 아직 加载 중이고 NAVER 예요", "NAVER 날씨")); assertEquals(com.johun.ddalkkak.agent.Reply.Next.Wait, A.parse("기다림")); assertEquals(com.johun.ddalkkak.agent.Reply.Next.Wait, A.parse("날씨 정보가 아직 안 떠 있어요." + nl + nl + "기다림"))
        fun plan(vararg l: String) = com.johun.ddalkkak.agent.Plan.parse(l.joinToString(nl), "x")!!
        assertEquals("온 알림을 앱별로", plan("목표 알림 요약", "시작 지금", "단계 알림창 내리기", "정리 온 알림을 앱별로", "이름 없음").want)
        assertEquals("", plan("목표 알람 화면", "시작 앱:시계", "단계 보기", "정리 없음").want)
        fun asked(said: String, line: String) = com.johun.ddalkkak.agent.Plan.parse(listOf("목표 보기", "시작 지금", "단계 보기", line).joinToString(nl), said)!!.want
        assertEquals("박물관 영업시간 알려 줘", asked("박물관 영업시간 알려 줘", "위험 없음")); assertEquals("알림 요약해 줘", asked("알림 요약해 줘", "정리 없음")); assertEquals("", asked("유튜브 열어 줘", "위험 없음"))
        assertFalse(com.johun.ddalkkak.ui.LogText.failed("알림이 세 개 왔어요. 민수님이 오늘은 못 온다고 했고, 택배가 도착했고, 내일 오전에 회의가 있다고 해요. 답장은 아직 안 했어요."))
    }

    @Test fun pickByWords() {
        val o = listOf("카카오톡에서 박민우 검색해줘", "카카오톡에서 박민호 검색해 줘")
        assertEquals(0, com.johun.ddalkkak.agent.Pick.byWords("아니 박민우", o)); assertEquals(1, com.johun.ddalkkak.agent.Pick.byWords("박민호", o))
        assertNull(com.johun.ddalkkak.agent.Pick.byWords("카카오톡", o)); assertNull(com.johun.ddalkkak.agent.Pick.byWords("아니", o)); assertNull(com.johun.ddalkkak.agent.Pick.byWords("다른 거", o))
    }

    @Test fun nameFlow() {
        fun plan(vararg l: String) = com.johun.ddalkkak.agent.Plan.parse(l.joinToString(System.lineSeparator()), "x")!!
        assertEquals("박민우", plan("목표 카카오톡에서 박민우 검색", "시작 앱:카카오톡", "단계 검색 누르기 > 박민우 입력", "끝 박민우가 보임", "이름 박민우", "마침 찾았어요").name)
        assertEquals("", plan("목표 와이파이 화면", "시작 설정:wifi", "단계 보기", "이름 없음").name)
        assertEquals(com.johun.ddalkkak.agent.Lines.Cmd.NoName("박민호"), com.johun.ddalkkak.agent.Lines.parse("noname 박민호"))
        assertEquals("‘박민호’가 안 보여요. 이름이 맞아요?", com.johun.ddalkkak.agent.Phrase.noName("박민호", false))
        com.johun.ddalkkak.agent.Ear.let { e -> assertTrue(e.STOP.contains("지시, 멈춤, 아님") && e.STOP.contains("멈춤 — ") && e.STOP.contains("보태는 말")); assertFalse(e.SYSTEM.contains("멈춤")) }
        assertEquals(com.johun.ddalkkak.agent.Ear.Kind.Order, com.johun.ddalkkak.agent.Ear.parse("지시")); assertEquals(com.johun.ddalkkak.agent.Ear.Kind.Not, com.johun.ddalkkak.agent.Ear.parse(" 아님.")); assertEquals(com.johun.ddalkkak.agent.Ear.Kind.Stop, com.johun.ddalkkak.agent.Ear.parse("멈춤")); assertNull(com.johun.ddalkkak.agent.Ear.parse("?"))
    }

    @Test fun switchNeedsItsName() {
        val wifi = UiElement(1, Box(0, 0, 100, 100), "Wi-Fi", "", "android.widget.Switch", true, false, false, false, checked = true)
        assertTrue(Judge.unsureSwitch("여기서 빼도 돼", wifi)) // 주변 말 → 묻기
        assertFalse(Judge.unsureSwitch("와이파이 말고 wi-fi 꺼 줘", wifi))
        assertFalse(Judge.unsureSwitch("Wi-Fi 꺼", wifi))
        assertFalse(Judge.unsureSwitch("여기서 빼도 돼", el(2, "Wi-Fi", 0, 0, 1, 1))) // 스위치가 아니면 해당 없음
    }

    @Test fun finishedVerdict() {
        // 끝 판정은 모델의 예/아니오 답으로(글자 규칙 대신)
        val L = com.johun.ddalkkak.agent.Lines
        listOf("예", "네.", "Yes", "**예**", "끝났어요").forEach { assertEquals(it, com.johun.ddalkkak.agent.Lines.Verdict.Done, L.verdict(it)) }
        listOf("아니오", "아니요, 더 해야 함", "No").forEach { assertEquals(it, com.johun.ddalkkak.agent.Lines.Verdict.NotYet, L.verdict(it)) }
        assertEquals(com.johun.ddalkkak.agent.Lines.Verdict.Off("Chrome 이 아니라 Google Home 이 열림"), L.verdict("다시 Chrome 이 아니라 Google Home 이 열림"))
        assertEquals(com.johun.ddalkkak.agent.Lines.Verdict.Off("계획에서 어긋남"), L.verdict("다시"))
        assertEquals(com.johun.ddalkkak.agent.Lines.Verdict.Off("github.com 이 열림"), L.verdict("다시 이유 — github.com 이 열림"))
        assertNull(L.verdict("tap 3")); assertNull(L.verdict(""))
        // 실행 모델이 계획대로 안 된다고 알리면 다시 설계
        assertEquals(com.johun.ddalkkak.agent.Lines.Cmd.Replan("Chrome 이 없음"), L.parse("replan Chrome 이 없음"))
        // 다시 설계할 때 이전 계획·일어난 일·문제를 함께 준다
        val P = com.johun.ddalkkak.agent.Plan
        val fb = P.feedback(P.fallback("크롬으로 naver.com 들어가 줘"), listOf("1. 앱 열기 Chrome → 'Chrome' 앱이 설치돼 있지 않거나 꺼져 있어요"), "시작 실패")
        assertTrue(fb.contains("[이전 계획]") && fb.contains("[일어난 일]") && fb.contains("[문제] 시작 실패"))
        val u = L.verifyUser("인스타 켜 봐", "끝: Instagram 홈 화면이 보임", listOf("1. 앱 열기 Instagram → 앱 열림"), "Instagram: 홈", "[1] 버튼 \"홈\"")
        assertTrue(u.contains("[말] 인스타 켜 봐") && u.contains("[지금 화면] Instagram: 홈") && u.contains("앱 열림") && u.contains("[계획]") && u.contains("끝: Instagram 홈 화면이 보임") && u.contains("[1] 버튼") && u.trimEnd().endsWith("답하세요."))
    }

    @Test fun updateVersions() {
        val U = com.johun.ddalkkak.Updater
        assertTrue(U.newer("3.4.1", "3.4.0")); assertTrue(U.newer("3.10.0", "3.9.9")); assertTrue(U.newer("4.0", "3.9.9"))
        assertFalse(U.newer("3.4.0", "3.4.0")); assertFalse(U.newer("3.3.9", "3.4.0"))
        val r = U.parse("""{"tag_name":"v3.5.0","assets":[{"name":"notes.txt","browser_download_url":"x"},{"name":"ddalkkak-v3.5.0.apk","browser_download_url":"https://e/a.apk"}]}""")
        assertEquals(com.johun.ddalkkak.Updater.Release("3.5.0", "https://e/a.apk"), r)
        assertNull(U.parse("""{"tag_name":"v1","assets":[]}"""))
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
        listOf("http://192.168.0.5:8080/v1", "http://10.0.0.2/v1", "http://172.20.1.1/v1", "http://100.100.1.2:1234/v1", "http://localhost:11434/v1",
            "http://macmini.local/v1", "http://my-mac.tail1234.ts.net/v1", "https://api.example.com/v1", "http://[::1]:8000/v1").forEach { assertFalse(it, R.insecureHttp(it)) }
        listOf("http://api.example.com/v1", "http://8.8.8.8/v1", "http://172.32.0.1/v1", "http://100.128.0.1/v1").forEach { assertTrue(it, R.insecureHttp(it)) }
    }

    @Test fun planParse() {
        val P = com.johun.ddalkkak.agent.Plan
        val wifi = P.parse("목표 Wi-Fi 끄기\n시작 설정:wifi\n단계 Wi-Fi 스위치 끄기\n끝 Wi-Fi 스위치가 꺼져 있음\n위험 없음", "와이파이 꺼 줘")!!
        assertEquals("Wi-Fi 끄기", wifi.goal); assertEquals(com.johun.ddalkkak.agent.Plan.Start.Setting("wifi"), wifi.start)
        assertEquals(listOf("Wi-Fi 스위치 끄기"), wifi.steps); assertEquals("Wi-Fi 스위치가 꺼져 있음", wifi.end)
        // 단계 여러 개, 앱 시작, 마크다운·콜론이 섞여도
        val yt = P.parse("**목표:** 고양이 영상 검색\n시작: 앱:유튜브\n단계 검색 누르기 > 고양이 입력 > 엔터\n끝 검색 결과", "유튜브에서 고양이 찾아 줘")!!
        assertEquals(com.johun.ddalkkak.agent.Plan.Start.App("유튜브"), yt.start); assertEquals(3, yt.steps.size)
        // 화면 조작이 필요 없는 말은 답만
        assertEquals("오후 3시예요", P.parse("답 오후 3시예요", "몇 시야")!!.answer)
        // 틀을 못 지키면 null → 말 그대로 지금 화면에서
        assertNull(P.parse("tap 3", "와이파이 꺼 줘")); assertNull(P.parse("목표 Wi-Fi 끄기", "x"))
        assertEquals(com.johun.ddalkkak.agent.Plan.Start.Here, P.fallback("x").start)
        // 모르는 설정 키는 설정 앱으로, 시작 낱말들
        assertEquals(com.johun.ddalkkak.agent.Plan.Start.App("설정"), P.start("설정:없는키")); assertEquals(com.johun.ddalkkak.agent.Plan.Start.Home, P.start("홈")); assertEquals(com.johun.ddalkkak.agent.Plan.Start.Here, P.start("지금"))
        // 설정 바로가기는 계획 안내문에 모두 실려 모델이 고를 수 있다
        assertTrue(P.SETTINGS.keys.all { P.SYSTEM.contains("$it=") })
    }

    @Test fun appPickIsStrict() {
        val R = com.johun.ddalkkak.service.AppResolver
        // Chrome 이 꺼진 폰: 패키지 이름에 'chrome' 이 든 Google Home 을 고르면 안 된다(다시 설계로 넘어가야 함)
        val noChrome = listOf(com.johun.ddalkkak.service.AppResolver.AppInfo("com.google.android.apps.chromecast.app", "Google Home"), com.johun.ddalkkak.service.AppResolver.AppInfo("com.sec.android.app.sbrowser", "인터넷"))
        assertNull(R.pick(noChrome, "chrome")); assertNull(R.pick(noChrome, "크롬"))
        assertEquals("com.sec.android.app.sbrowser", R.pick(noChrome, "인터넷")?.pkg)
        // 이름 안에 든 글자는 하나뿐일 때만
        val two = listOf(com.johun.ddalkkak.service.AppResolver.AppInfo("a.b", "삼성 노트"), com.johun.ddalkkak.service.AppResolver.AppInfo("c.d", "노트 정리"))
        assertNull(R.pick(two, "트"))
    }

    @Test fun waitAndDoubleTap() {
        val L = com.johun.ddalkkak.agent.Lines
        val w = (L.parse("wait 3초") as com.johun.ddalkkak.agent.Lines.Cmd.Act).action
        assertEquals("wait", w.type); assertEquals("3", w.amount)
        assertNull((L.parse("wait") as com.johun.ddalkkak.agent.Lines.Cmd.Act).action.amount)
        val d = (L.parse("double 5") as com.johun.ddalkkak.agent.Lines.Cmd.Act).action
        assertEquals("double_tap", d.type); assertEquals(5, d.mark)
    }

    @Test fun sameElementOnlyWhenUnique() {
        val E = com.johun.ddalkkak.agent.Executor
        fun el(m: Int, t: String, y: Int) = UiElement(m, Box(0, y, 100, y + 50), t, "", "View", true, false, false)
        val old = el(3, "홍길동", 100)
        assertEquals(300, E.same(old, listOf(el(1, "홍길동", 300), el(2, "홍길둥", 400)))!!.box.t) // 밀려난 자리에서 다시 찾음
        assertNull(E.same(old, listOf(el(1, "홍길동", 300), el(2, "홍길동", 400)))) // 같은 이름 둘이면 누르지 않음
        assertNull(E.same(old, listOf(el(1, "M.G. LEE", 100))))
    }

    @Test fun verdictMarkdownAndNewTexts() {
        val L = com.johun.ddalkkak.agent.Lines
        assertEquals("다른 화면", (L.verdict("**다시** — 다른 화면") as com.johun.ddalkkak.agent.Lines.Verdict.Off).why)
        assertEquals(com.johun.ddalkkak.agent.Lines.Verdict.Done, L.verdict("**예**"))
        assertEquals("화면 바뀜 (새로 보임: 둘째 영상)", Judge.changeText("Y", "Y", listOf("좋아요", "첫 영상"), listOf("좋아요", "둘째 영상")))
    }

    @Test fun phrases() {
        val P = com.johun.ddalkkak.agent.Phrase
        assertEquals("‘검색’ 누르는 중", P.doing(Action("tap", mark = 3), "검색"))
        assertEquals("버튼 누르는 중", P.doing(Action("tap", mark = 3), ""))
        assertEquals("‘고양이’ 쓰는 중", P.doing(Action("type", text = "고양이"), "검색창"))
        assertEquals("3초 기다리는 중", P.doing(Action("wait", amount = "3"), null))
        assertEquals("‘블루투스’ 설정 여는 중", P.doing(Action("open_setting", app = "bluetooth"), null))
        assertEquals("끝까지 못 했어요. 앱이 없어요", P.end(com.johun.ddalkkak.agent.Result("막힘", "앱이 없어요")))
        val nl = System.lineSeparator()
        val raw = listOf("목표 블루투스 켜기", "시작 설정:bluetooth", "단계 스위치 켜기", "끝 켜짐", "위험 없음", "마침 블루투스를 켰어요").joinToString(nl)
        assertEquals("블루투스를 켰어요", com.johun.ddalkkak.agent.Plan.parse(raw, "켜 줘")!!.done)
        assertEquals("다 했어요", com.johun.ddalkkak.agent.Plan.parse(raw.substringBeforeLast(nl), "켜 줘")!!.done)
    }

    @Test fun keepGoingOnlyOnSameScreen() {
        fun el(m: Int, t: String, y: Int, edit: Boolean = false) = UiElement(m, Box(0, y, 100, y + 50), t, "", "Button", true, edit, false)
        val keys = (1..9).map { el(it, "$it", it * 60) }
        assertTrue(Judge.sameFlow("c", "", keys + el(10, "입력란", 0, true), "c", "", keys + el(10, "입력란 12", 0, true))) // 값만 바뀜
        assertFalse(Judge.sameFlow("c", "", keys, "c", "", listOf(el(1, "닫기", 0), el(2, "1", 60)))) // 다른 화면
        assertFalse(Judge.sameFlow("c", "", keys, "d", "", keys)) // 다른 앱
        assertEquals(7, Judge.again(keys[2], keys.map { it.copy(mark = it.mark + 4) })!!.mark) // 번호가 밀려도 같은 버튼
        assertNull(Judge.again(el(1, "보내기", 10), keys))
    }

    @Test fun keysByLabel() {
        fun el(m: Int, t: String) = UiElement(m, Box(m * 50, 0, m * 50 + 40, 40), t, "", "Button", true, false, false)
        val pad = listOf("1", "2", "3", "+", "×", "=", "00").mapIndexed { i, x -> el(i + 5, x) }
        assertEquals(listOf("1", "2", "+", "3", "="), (com.johun.ddalkkak.agent.Lines.parse("keys 1 2 + 3 =") as com.johun.ddalkkak.agent.Lines.Cmd.Keys).labels)
        assertEquals(listOf("1", "2", "+", "3", "00"), Judge.splitKeys(listOf("12", "+", "3", "00"), pad))
        assertEquals(9, Judge.byLabel("*", pad)!!.mark)
        assertNull(Judge.byLabel("7", pad)); assertNull(Judge.byLabel("1", pad + el(30, "1")))
    }

    @Test fun flickDirection() {
        val up = Action("scroll", direction = "up")
        assertEquals("swipe", Judge.flick("쇼츠 열어서 위로 두 번 넘겨 줘", up).type)
        assertEquals("scroll", Judge.flick("설정 맨 위로 올라가 줘", up).type)
        assertEquals("scroll", Judge.flick("아래로 세 번 내려 줘", Action("scroll", direction = "down")).type)
    }

    @Test fun mediaTopHome() {
        fun act(l: String) = (com.johun.ddalkkak.agent.Lines.parse(l) as com.johun.ddalkkak.agent.Lines.Cmd.Act).action
        assertEquals("pause", act("media pause").direction); assertNull(com.johun.ddalkkak.agent.Lines.parse("media x"))
        assertEquals("up" to "end", act("scroll top").let { it.direction to it.amount }); assertNull(act("scroll down").amount)
        assertEquals("home", act("open 홈").type); assertEquals("open_app", act("open 홈픽").type)
        assertEquals(com.johun.ddalkkak.agent.Plan.Start.Home, com.johun.ddalkkak.agent.Plan.start("앱:홈"))
    }

    @Test fun turnsAndMustAsk() {
        fun el(t: String, cls: String = "View", ck: Boolean? = null) = UiElement(1, Box(0, 0, 50, 50), t, "", cls, true, false, false, checked = ck)
        val tap = Action("tap", mark = 1)
        assertEquals(0, Judge.turns(tap, el("7"))); assertEquals(0, Judge.turns(tap, el("Wi-Fi", ck = true)))
        assertEquals(1, Judge.turns(tap, el("시작", "android.widget.Button"))); assertEquals(2, Judge.turns(tap, el("디스플레이")))
        assertEquals(2, Judge.turns(Action("type", text = "a", submit = true), null)); assertEquals(0, Judge.turns(Action("swipe", direction = "up"), null))
        val G = com.johun.ddalkkak.agent.Guardrails
        for (x in listOf("동훈님의 계정 사용", "로그인", "결제하기", "공장 데이터 초기화", "Google 계정으로 계속", "다른 아이디로", "Sign in")) assertNotNull(x, G.mustAsk(x, "a.b", emptyList()))
        for (x in listOf("계정 및 백업", "저장공간", "검색", "Paypal 뉴스", "디스플레이")) assertNull(x, G.mustAsk(x, "a.b", emptyList()))
        assertNull(G.mustAsk("초기화", "com.sec.android.app.clockpackage", emptyList()))
        assertNull(G.mustAsk("계속", "com.sec.android.app.clockpackage", listOf("초기화")))
        assertNotNull(G.mustAsk("계속", "a.b", listOf("TV에서 로그인할까요?", "취소"))); assertNull(G.mustAsk("계속", "a.b", listOf("스톱워치")))
        // AI 가 확인이 필요 없다고 해도 확인받는다
        assertTrue(G.check(tap.copy(confirm = "none"), el("로그인"), "a.b", null, com.johun.ddalkkak.agent.Guardrails.Rules()) is com.johun.ddalkkak.agent.Guardrails.Verdict.Confirm)
    }

    @Test fun lookOnly() {
        for (x in listOf("설정에서 다크 모드 있는 화면 찾아 줘", "와이파이 설정 화면 보여 줘", "블루투스 설정으로 가 줘", "글자 크기 설정 열어")) assertTrue(x, Judge.lookOnly(x))
        for (x in listOf("다크 모드 켜 줘", "블루투스 꺼 줘", "와이파이 화면 열어서 켜 줘", "벨소리를 바꿔 줘", "다크 눌러 줘")) assertFalse(x, Judge.lookOnly(x))
    }

    @Test fun pickable() {
        fun el(m: Int, t: String, click: Boolean = true) = UiElement(m, Box(0, m * 50, 50, m * 50 + 40), t, "", "View", click, false, !click)
        assertNull(Judge.pickable(listOf(el(1, "설정", false), el(2, "")))) // 목록 전체와 이름 없는 것
        assertNull(Judge.pickable(listOf(el(1, "검색"), el(2, "")))); assertNull(Judge.pickable(emptyList()))
        assertEquals(2, Judge.pickable(listOf(el(1, "가"), el(2, "나"), el(3, "")))!!.size)
        assertEquals(1, Judge.pickable(listOf(el(1, "가")))!!.size)
    }

    @Test fun cardPhrases() {
        val P = com.johun.ddalkkak.agent.Phrase
        assertEquals("‘배터리 설정도 보여 줘’ 이어서 할게요", P.more("배터리 설정도 보여 줘")); assertEquals("‘${"가".repeat(20)}…’ 이어서 할게요", P.more("가".repeat(30)))
        assertEquals("민지에게 이렇게 보낼까요?", P.sendAsk("민지")); assertEquals("이대로 보낼까요?", P.sendAsk(null))
        assertEquals("‘로그인’을 누르면 계정이 연결돼요. 누를까요?", P.riskAsk("로그인"))
        assertEquals("‘결제하기’를 누르면 돈이 나갈 수 있어요. 누를까요?", P.riskAsk("결제하기"))
        assertEquals("‘초기화’를 누르면 되돌릴 수 없어요. 누를까요?", P.riskAsk("초기화"))
        assertEquals("‘계속’을 누르면 계정이 연결돼요. 누를까요?", P.riskAsk("계속", "'TV에서 로그인할까요?' 창의 버튼"))
        assertEquals("‘뉴스’로 들렸는데, 혹시 ‘릴스’예요?", P.heardAsk(listOf("뉴스", "릴스")))
        assertEquals("‘알람’으로 들렸는데, 혹시 ‘사람’이에요?", P.heardAsk(listOf("알람", "사람")))
    }

    @Test fun refusals() {
        for (x in listOf("보내지 마", "보내지 말아 줘", "안 보낼래요", "누르지 마", "누르지 않을래", "취소해 줘", "그만두기", "아니 됐어")) assertTrue(x, QuickCommand.refuses(x))
        for (x in listOf("보내 줘", "보내기", "눌러 줘", "계속해", "응 보내")) assertFalse(x, QuickCommand.refuses(x))
    }

    @Test fun logText() {
        val L = com.johun.ddalkkak.ui.LogText
        assertEquals("끝까지 못 했어요. 앱이 없어요", L.result("막힘: 앱이 없어요")); assertEquals("멈췄어요", L.result("부분 완료: 멈췄어요")); assertEquals("시계를 열었어요", L.result("시계를 열었어요"))
        assertTrue(L.failed("부분 완료: 멈췄어요")); assertFalse(L.failed("46을 계산했어요"))
        assertEquals("조금 전", L.ago(0, 60_000)); assertEquals("12분 전", L.ago(0, 12 * 60_000)); assertEquals("3시간 전", L.ago(0, 200 * 60_000)); assertEquals("2일 전", L.ago(0, 50 * 3_600_000L))
    }

    @Test fun planContext() {
        val P = com.johun.ddalkkak.agent.Plan
        val c = P.context(listOf("릴스 눌러"), "[1] 탭 \"홈\"\n[2] 탭 \"릴스\"", listOf("'인스타 켜 줘' → 완료: 끝났어요 (Instagram)"))
        assertTrue(c.contains("[인식 후보] 릴스 눌러") && c.contains("[이전 대화]") && c.contains("[지금 화면 항목]") && c.contains("릴스"))
        assertEquals("", P.context(emptyList(), "", emptyList()))
        assertTrue(P.SYSTEM.contains("음성 인식은 틀릴 수 있다"))
    }

    @Test fun askWhenHeardIsAmbiguous() {
        val P = com.johun.ddalkkak.agent.Plan
        val q = P.parse("되묻기 카메라 켜 줘 | 캘린더 켜 줘", "카메라 켜 줘")!!
        assertEquals(listOf("카메라 켜 줘", "캘린더 켜 줘"), q.choices); assertTrue(q.steps.isEmpty())
        assertNull(P.parse("되묻기 카메라 켜 줘", "x")) // 후보 하나뿐이면 되묻기 아님(틀 못 지킴)
        assertTrue(P.SYSTEM.contains("되묻기"))
        // 인식 점수가 비슷하고 뜻이 다르면 되묻기, 차이가 크거나 같은 말이면 아님, 점수 없으면 모델에 맡김
        assertEquals(listOf("카메라 켜 줘", "캘린더 켜 줘"), Judge.ambiguous(listOf("카메라 켜 줘", "캘린더 켜 줘"), listOf(0.51f, 0.49f)))
        assertNull(Judge.ambiguous(listOf("카메라 켜 줘", "캘린더 켜 줘"), listOf(0.9f, 0.3f)))
        assertNull(Judge.ambiguous(listOf("카메라 켜 줘", "카메라 켜줘"), listOf(0.5f, 0.49f)))
        assertNull(Judge.ambiguous(listOf("카메라 켜 줘", "캘린더 켜 줘"), emptyList()))
        assertNull(Judge.ambiguous(listOf("박민호 찾아줘", "박민호 찾아 줘 정"), listOf(0.5f, 0.45f))); assertNull(Judge.ambiguous(listOf("메시지 보내줘", "메시지 보내죠"), listOf(0.5f, 0.45f)))
        assertEquals(2, Judge.ambiguous(listOf("블루투스 켜 줘", "블루투스 꺼 줘"), listOf(0.5f, 0.45f))!!.size)
        assertEquals(listOf("릴스 눌러 (0.58)", "뉴스"), Judge.altsText(listOf("릴스 눌러", "뉴스"), listOf(0.58f)))
        // 실사용 로그(12-22): 이 폰의 인식 점수는 모두 0.00 → 점수로 되묻지 않고 붙이지도 않는다
        assertNull(Judge.ambiguous(listOf("릴스 눌러", "그냥 눌러"), listOf(0f, 0f)))
        assertEquals(listOf("릴스 눌러", "그냥 눌러"), Judge.altsText(listOf("릴스 눌러", "그냥 눌러"), listOf(0f, 0f)))
        // 모델이 예시를 베껴 들린 적 없는 후보로 되묻으면 버린다
        assertEquals(emptyList<String>(), Judge.realChoices(listOf("카메라 켜 줘", "캘린더 켜 줘"), listOf("켜 줘")).filter { it.contains("캘린더") })
        assertEquals(listOf("릴스 눌러", "뉴스 눌러"), Judge.realChoices(listOf("릴스 눌러", "뉴스 눌러", "카메라 켜 줘"), listOf("뉴스 눌러", "릴스 눌러")))
    }
}
