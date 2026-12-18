package com.johun.fst

import com.johun.fst.agent.Action
import com.johun.fst.agent.ActionParser
import com.johun.fst.agent.Eval
import com.johun.fst.agent.QuickCommand
import com.johun.fst.agent.RouteBook
import com.johun.fst.screen.Box
import com.johun.fst.screen.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RoutesTest {
    private fun el(mark: Int, label: String, x: Int, y: Int, edit: Boolean = false, cls: String = "android.widget.Button") =
        UiElement(mark, Box(x - 10, y - 10, x + 10, y + 10), label, "", cls, true, edit, false, false)

    private val W = 1000; private val H = 2000

    @Test fun locateChecksScreen() {
        val step = RouteBook.stepOf(Action("tap", mark = 2), el(2, "휴대전화 정보", 500, 1800), "com.android.settings", W, H)!!
        // 같은 앱, 같은 글자 → 지금 번호로 바꿔 누름(번호·위치가 달라도)
        val now = listOf(el(1, "배터리", 500, 300), el(7, "휴대전화 정보", 500, 1500))
        val (a, e) = RouteBook.locate(step, "com.android.settings", now, W, H)!!
        assertEquals(7, a.mark); assertEquals("휴대전화 정보", e!!.label)
        // 다른 앱이거나 그 글자가 없으면(앱 업데이트로 화면이 바뀜) null → 모델로
        assertNull(RouteBook.locate(step, "com.kakao.talk", now, W, H))
        assertNull(RouteBook.locate(step, "com.android.settings", listOf(el(1, "디바이스 정보", 500, 1800)), W, H))
        // 같은 글자가 여럿이면 저장 때 위치에 가까운 것
        val two = listOf(el(3, "휴대전화 정보", 500, 200), el(4, "휴대전화 정보", 500, 1790))
        assertEquals(4, RouteBook.locate(step, "com.android.settings", two, W, H)!!.first.mark)
    }

    @Test fun stepKinds() {
        // 좌표만 있는 터치·글자 없는 요소는 다시 실행할 수 없음
        assertNull(RouteBook.stepOf(Action("tap", x = 0.5f, y = 0.5f), null, "p", W, H))
        assertNull(RouteBook.stepOf(Action("tap", mark = 1), el(1, " ", 1, 1), "p", W, H))
        assertNull(RouteBook.stepOf(Action("drag", mark = 1), el(1, "a", 1, 1), "p", W, H))
        // 앱 열기·홈은 어느 화면에서나
        val open = RouteBook.stepOf(Action("open_app", app = "설정"), null, "com.sec.android.app.launcher", W, H)!!
        assertEquals("설정", RouteBook.locate(open, "com.johun.fst", emptyList(), W, H)!!.first.app)
        // 입력: 입력칸이 있어야 함, 검색어·엔터 유지
        val type = RouteBook.stepOf(Action("type", mark = 1, text = "고양이", submit = true), el(1, "검색", 1, 1, edit = true), "yt", W, H)!!
        val (ta, _) = RouteBook.locate(type, "yt", listOf(el(9, "YouTube 검색", 5, 5, edit = true)), W, H)!!
        assertEquals(9, ta.mark); assertEquals("고양이", ta.text); assertTrue(ta.submit)
        assertNull(RouteBook.locate(type, "yt", listOf(el(9, "검색", 5, 5)), W, H))
    }

    @Test fun bookUpdatesAndForgets() {
        val f = File.createTempFile("routes", ".json").apply { writeText("[]") }
        val b = RouteBook(f)
        val steps = listOf(RouteBook.Step("p", "tap", "a"))
        b.save("설정에서 배터리 열기", steps)
        assertEquals(steps, RouteBook(f).find("설정에서  배터리 열기!")!!.steps) // 파일에 저장, 띄어쓰기·부호 무시
        assertFalse(b.failed("설정에서 배터리 열기")) // 1번 어긋남: 남김
        b.save("설정에서 배터리 열기", steps) // 모델이 새로 성공 → 덮어쓰고 실패 수 초기화
        assertEquals(0, b.find("설정에서 배터리 열기")!!.fails)
        assertFalse(b.failed("설정에서 배터리 열기"))
        assertTrue(b.failed("설정에서 배터리 열기")) // 연속 2번 → 지움
        assertNull(RouteBook(f).find("설정에서 배터리 열기"))
    }

    @Test fun submitAndDirect() {
        val a = ActionParser.parseAction("""{"action":"type","mark":3,"text":"고양이","submit":true}""")!!
        assertTrue(a.submit); assertEquals("입력 \"고양이\"+엔터 [3]", a.describe())
        assertFalse(ActionParser.parseAction("""{"action":"type","mark":3,"text":"x"}""")!!.submit)
        assertEquals("유튜브", QuickCommand.directScreenApp("유튜브에서 고양이 검색해 줘"))
        assertEquals("멜론", QuickCommand.directScreenApp("멜론 앱에서 아이유 노래 틀어줘"))
        assertEquals("설정", QuickCommand.directScreenApp("설정에서 블루투스 켜"))
        assertNull(QuickCommand.directScreenApp("카톡에서 엄마한테 곧 간다고 보내줘")) // 보내기는 대화 모델로
        assertNull(QuickCommand.directScreenApp("유튜브에서 뭐 볼까?"))
        assertNull(QuickCommand.directScreenApp("오늘 날씨 어때"))
    }

    @Test fun goalApp() {
        val apps = listOf(com.johun.fst.service.AppResolver.AppInfo("com.google.android.youtube", "YouTube"),
            com.johun.fst.service.AppResolver.AppInfo("com.android.vending", "Play 스토어"), com.johun.fst.service.AppResolver.AppInfo("com.android.settings", "설정"),
            com.johun.fst.service.AppResolver.AppInfo("com.sec.android.app.myfiles", "내 파일"), com.johun.fst.service.AppResolver.AppInfo("com.sec.android.app.clockpackage", "시계"))
        fun g(s: String) = com.johun.fst.service.AppResolver.goalApp(apps, s)?.pkg
        assertEquals("com.google.android.youtube", g("유튜브에서 고양이 검색 결과 보기"))
        assertEquals("com.android.vending", g("Play 스토어에서 토스 검색"))
        assertEquals("com.android.settings", g("설정 앱에서 휴대전화 정보 열기"))
        assertEquals("com.sec.android.app.myfiles", g("내 파일 앱에서 다운로드 폴더 열기"))
        assertEquals("com.sec.android.app.clockpackage", g("시계 앱에서 타이머 탭 열기"))
        assertNull(g("알림창 내리기"))
        assertNull(g("엄마에게 전화하기")) // '포함' 일치는 쓰지 않음
    }

    @Test fun unlockKeyDigits() {
        fun d(s: String) = com.johun.fst.service.Unlocker.keyDigit(s)
        assertEquals('2', d("2")); assertEquals('2', d("2 ABC")); assertEquals('0', d(" 0 "))
        assertNull(d("12:30")); assertNull(d("확인")); assertNull(d(""))
    }

    @Test fun evalTasks() {
        val f = listOf("src/main/assets/eval_tasks.json", "app/src/main/assets/eval_tasks.json").map(::File).first { it.exists() }
        val cases = Eval.cases(f.readText())
        assertTrue(cases.size >= 20); assertEquals(cases.size, cases.map { it.id }.toSet().size)
        val c = cases.first { it.id == "calc" }
        assertTrue(Eval.pass(c, "com.sec.android.app.popupcalculator", listOf("12+34", "46")))
        assertFalse(Eval.pass(c, "com.sec.android.app.popupcalculator", listOf("12+34")))
        assertFalse(Eval.pass(c, "com.android.settings", listOf("46")))
    }
}
