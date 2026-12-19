package com.johun.fst

import com.johun.fst.agent.LiveMatcher
import com.johun.fst.agent.LiveStep
import com.johun.fst.screen.Box
import com.johun.fst.screen.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTest {
    private fun el(mark: Int, label: String, l: Int, t: Int, r: Int, b: Int, edit: Boolean = false) =
        UiElement(mark, Box(l, t, r, b), label, "", "android.widget.Button", true, edit, false, false)

    private val H = 2000
    private val screen = listOf(
        el(1, "검색", 900, 100, 980, 180),
        el(2, "로그인", 100, 300, 500, 380),
        el(3, "회원가입", 520, 300, 900, 380),
        el(4, "고양이 영상 모음", 0, 500, 1000, 700),
        el(5, "강아지 영상 모음", 0, 720, 1000, 920),
        el(6, "새 글 쓰기", 0, 940, 1000, 1100),
        el(7, "설정 보기", 0, 1120, 1000, 1280),
    )

    @Test fun byLabel() {
        assertEquals(2, LiveMatcher.match("로그인 눌러", screen, H)!!.first.mark)
        assertEquals(2, LiveMatcher.match("로그인 버튼 눌러 줘", screen, H)!!.first.mark)
        assertEquals(3, LiveMatcher.match("회원가입 클릭", screen, H)!!.first.mark)
        assertEquals(6, LiveMatcher.match("새 글 쓰기 선택", screen, H)!!.first.mark) // 띄어쓰기 무시
        assertEquals("long_press", LiveMatcher.match("검색 길게 눌러", screen, H)!!.first.type)
        assertEquals(4, LiveMatcher.match("고양이 영상 눌러", screen, H)!!.first.mark) // 앞부분 일치
    }

    @Test fun firstWord() {
        val samsung = listOf(el(1, "연결 Wi-Fi • 블루투스 • SIM 관리", 0, 300, 1000, 400), el(2, "연결된 기기 Quick Share • Android Auto", 0, 420, 1000, 520))
        assertEquals(1, LiveMatcher.match("연결 눌러", samsung, H)!!.first.mark)
        assertEquals(2, LiveMatcher.match("연결된 기기 눌러", samsung, H)!!.first.mark)
    }

    @Test fun ambiguousGoesToModel() {
        assertNull(LiveMatcher.match("영상 모음 눌러", screen, H)) // 둘 다 부분 일치 → 애매
        assertNull(LiveMatcher.match("저장 눌러", screen, H)) // 없음
        assertNull(LiveMatcher.match("오늘 날씨 어때", screen, H)) // 동사 아님
        assertNull(LiveMatcher.match("설정 열어", screen, H)) // '열어'는 정확히 같을 때만 → 앱 열기로
        assertEquals(7, LiveMatcher.match("설정 보기 열어", screen, H)!!.first.mark)
    }

    @Test fun ordinal() {
        assertEquals(4, LiveMatcher.match("첫 번째 거 눌러", screen, H)!!.first.mark) // 목록 줄 중 첫째(위쪽 작은 버튼 제외)
        assertEquals(5, LiveMatcher.match("두 번째 영상 눌러", screen, H)!!.first.mark)
        assertEquals(4, LiveMatcher.match("맨 위 거 눌러", screen, H)!!.first.mark)
        assertEquals(7, LiveMatcher.match("마지막 항목 눌러", screen, H)!!.first.mark)
        assertNull(LiveMatcher.match("열 번째 거 눌러", screen, H))
    }

    @Test fun guideAndEarly() {
        assertEquals(1, LiveMatcher.where("검색 어디 있어?", screen)!!.mark)
        assertEquals(2, LiveMatcher.where("로그인 버튼 찾아 줘", screen)!!.mark)
        assertNull(LiveMatcher.where("영상 모음 어디 있어", screen)) // 둘 다 → 애매
        assertNull(LiveMatcher.where("로그인 눌러", screen))
        // 말이 끝나기 전에 시작: 동사로 끝난 부분 인식만
        assertTrue(LiveMatcher.completeEnough("로그인 눌러"))
        assertTrue(LiveMatcher.completeEnough("뒤로"))
        assertTrue(LiveMatcher.completeEnough("멈춰"))
        assertTrue(!LiveMatcher.completeEnough("로그인"))
        assertTrue(!LiveMatcher.completeEnough("두 번째"))
        assertTrue(!LiveMatcher.completeEnough("네")) // 네이버… 로 이어질 수 있음
        assertTrue(!LiveMatcher.completeEnough("카카오톡 열어")) // 앱 열기·입력은 끝까지
        assertEquals("point", LiveStep.parse("""{"actions":[{"action":"point","mark":2,"text":"여기서 로그인"}],"say":""}""")!!.actions.single().type)
    }

    @Test fun appTipsFile() {
        val f = listOf("src/main/assets/app_tips.json", "app/src/main/assets/app_tips.json").map { java.io.File(it) }.first { it.exists() }
        val j = org.json.JSONObject(f.readText())
        assertTrue(j.getString("com.android.settings").contains("검색"))
        assertTrue(j.length() >= 10)
    }

    @Test fun lines() {
        fun act(l: String) = (com.johun.fst.agent.LiveLines.parse(l) as com.johun.fst.agent.LiveLines.Cmd.Act).action
        assertEquals(3, act("tap 3").mark)
        assertEquals(3, act("- tap [3]").mark)
        assertEquals("long_press", act("hold 5").type)
        act("type 2 고양이 enter").let { assertEquals(2, it.mark); assertEquals("고양이", it.text); assertTrue(it.submit) }
        act("type - 곧 도착해").let { assertNull(it.mark); assertEquals("곧 도착해", it.text); assertTrue(!it.submit) }
        assertEquals("send", act("tap 7 !send").confirm)
        assertEquals("none", act("tap 7").confirm)
        assertEquals("down", act("scroll down").direction)
        assertEquals("카카오톡", act("open 카카오톡").app)
        assertEquals("point", act("point 4 여기서 로그인").type)
        assertEquals("3시예요", (com.johun.fst.agent.LiveLines.parse("say 3시예요") as com.johun.fst.agent.LiveLines.Cmd.Say).text)
        assertEquals("엄마에게 카톡 보내기", (com.johun.fst.agent.LiveLines.parse("task 엄마에게 카톡 보내기") as com.johun.fst.agent.LiveLines.Cmd.Task).goal)
        assertNull(com.johun.fst.agent.LiveLines.parse("네, 알겠습니다"))
        assertNull(com.johun.fst.agent.LiveLines.parse("tap 로그인"))
        // 흘러드는 조각을 줄로
        val got = mutableListOf<String>()
        val sp = com.johun.fst.agent.LiveLines.Splitter { got += it }
        listOf("ta", "p 3\nscr", "oll do", "wn\n", "say 됐어요").forEach(sp::add)
        assertEquals(listOf("tap 3", "scroll down"), got)
        sp.finish(); assertEquals("say 됐어요", got.last())
        // SSE 한 줄
        assertEquals("tap", com.johun.fst.engine.RemoteApiEngine.sseDelta("""data: {"choices":[{"delta":{"content":"tap"}}]}"""))
        assertNull(com.johun.fst.engine.RemoteApiEngine.sseDelta("data: [DONE]"))
        assertNull(com.johun.fst.engine.RemoteApiEngine.sseDelta("""data: {"choices":[{"delta":{"reasoning_content":"생각"}}]}"""))
    }

    @Test fun stepParse() {
        val p = LiveStep.parse("""{"actions":[{"action":"tap","mark":3,"confirm":"none"},{"action":"type","text":"안녕","submit":true,"confirm":"send"}],"say":"","task":null}""")!!
        assertEquals(2, p.actions.size); assertNull(p.task); assertEquals("send", p.actions[1].confirm)
        assertEquals(2, LiveStep.runnable(p.actions).size)
        // 두 번째부터 번호를 쓰면 거기서 멈춤(바뀐 화면의 엉뚱한 요소 방지)
        val q = LiveStep.parse("""{"actions":[{"action":"tap","mark":3},{"action":"tap","mark":5}]}""")!!
        assertEquals(1, LiveStep.runnable(q.actions).size)
        val t = LiveStep.parse("""{"actions":[],"say":"","task":"엄마에게 카톡으로 곧 간다고 보내기"}""")!!
        assertEquals("엄마에게 카톡으로 곧 간다고 보내기", t.task)
        assertNull(LiveStep.parse("""{"actions":[],"task":null}""")!!.task)
        assertTrue(LiveStep.parse("""{"action":"back"}""")!!.actions.single().type == "back") // 동작 하나만 낸 경우
        assertEquals("3시예요", LiveStep.parse("""{"actions":[],"say":"3시예요","task":null}""")!!.say)
    }
}
