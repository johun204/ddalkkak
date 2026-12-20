package com.johun.ddalkkak

import com.johun.ddalkkak.agent.LiveMatcher
import com.johun.ddalkkak.screen.Box
import com.johun.ddalkkak.screen.UiElement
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

    @Test fun onlyExactUniqueLabelWithoutModel() {
        // 정확히 같은 글자가 하나뿐일 때만 모델 없이 바로
        assertEquals(2, LiveMatcher.match("로그인 눌러", screen)!!.first.mark)
        assertEquals(2, LiveMatcher.match("로그인 버튼 눌러 줘", screen)!!.first.mark)
        assertEquals(3, LiveMatcher.match("회원가입 클릭", screen)!!.first.mark)
        assertEquals(6, LiveMatcher.match("새 글 쓰기 선택", screen)!!.first.mark) // 띄어쓰기 무시
        assertEquals("long_press", LiveMatcher.match("검색 길게 눌러", screen)!!.first.type)
        // 나머지는 모두 모델이 판단: 앞부분·부분 일치, 순서, 같은 글자 둘, 없음, 동사 아님
        assertNull(LiveMatcher.match("고양이 영상 눌러", screen))
        assertNull(LiveMatcher.match("두 번째 영상 눌러", screen))
        assertNull(LiveMatcher.match("로그인 눌러", screen + el(8, "로그인", 0, 1300, 1000, 1400)))
        assertNull(LiveMatcher.match("저장 눌러", screen))
        assertNull(LiveMatcher.match("오늘 날씨 어때", screen))
        assertNull(LiveMatcher.match("설정 보기 열어", screen)) // '열어'는 앱 열기 쪽
    }

    @Test fun early() {
        // 말이 끝나기 전에 시작: 동사로 끝난 부분 인식만
        assertTrue(LiveMatcher.completeEnough("로그인 눌러"))
        assertTrue(LiveMatcher.completeEnough("뒤로"))
        assertTrue(LiveMatcher.completeEnough("멈춰"))
        assertTrue(!LiveMatcher.completeEnough("로그인"))
        assertTrue(!LiveMatcher.completeEnough("두 번째"))
        assertTrue(!LiveMatcher.completeEnough("네")) // 네이버… 로 이어질 수 있음
        assertTrue(!LiveMatcher.completeEnough("카카오톡 열어")) // 앱 열기·입력은 끝까지
    }

    @Test fun appTipsFile() {
        val f = listOf("src/main/assets/app_tips.json", "app/src/main/assets/app_tips.json").map { java.io.File(it) }.first { it.exists() }
        val j = org.json.JSONObject(f.readText())
        assertTrue(j.getString("com.android.settings").contains("검색"))
        assertTrue(j.length() >= 10)
    }

    @Test fun lines() {
        fun act(l: String) = (com.johun.ddalkkak.agent.Lines.parse(l) as com.johun.ddalkkak.agent.Lines.Cmd.Act).action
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
        assertEquals("3시예요", (com.johun.ddalkkak.agent.Lines.parse("say 3시예요") as com.johun.ddalkkak.agent.Lines.Cmd.Say).text)
        assertEquals("엄마에게 보냈어요", (com.johun.ddalkkak.agent.Lines.parse("done 엄마에게 보냈어요") as com.johun.ddalkkak.agent.Lines.Cmd.Done).result)
        assertEquals("누구에게요?", (com.johun.ddalkkak.agent.Lines.parse("ask 누구에게요?") as com.johun.ddalkkak.agent.Lines.Cmd.Ask).question)
        assertEquals(listOf(7), (com.johun.ddalkkak.agent.Lines.parse("find 7") as com.johun.ddalkkak.agent.Lines.Cmd.Find).marks)
        // 손가락 방향 스와이프(쇼츠 다음 영상)와 내용 방향 스크롤은 따로
        assertEquals("swipe", act("swipe up").type); assertEquals("up", act("swipe up").direction)
        assertEquals("scroll", act("scroll down").type)
        assertNull(com.johun.ddalkkak.agent.Lines.parse("네, 알겠습니다"))
        assertNull(com.johun.ddalkkak.agent.Lines.parse("tap 로그인"))
        // 흘러드는 조각을 줄로
        val got = mutableListOf<String>()
        val sp = com.johun.ddalkkak.agent.Lines.Splitter { got += it }
        listOf("ta", "p 3\nscr", "oll do", "wn\n", "say 됐어요").forEach(sp::add)
        assertEquals(listOf("tap 3", "scroll down"), got)
        sp.finish(); assertEquals("say 됐어요", got.last())
        // SSE 한 줄
        assertEquals("tap", com.johun.ddalkkak.engine.RemoteApiEngine.sseDelta("""data: {"choices":[{"delta":{"content":"tap"}}]}"""))
        assertNull(com.johun.ddalkkak.engine.RemoteApiEngine.sseDelta("data: [DONE]"))
        assertNull(com.johun.ddalkkak.engine.RemoteApiEngine.sseDelta("""data: {"choices":[{"delta":{"reasoning_content":"생각"}}]}"""))
    }

}
