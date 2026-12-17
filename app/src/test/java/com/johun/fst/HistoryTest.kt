package com.johun.fst

import com.johun.fst.agent.ScreenAgent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 화면 에이전트 행동 이력: 이전 스크린샷 대신 '행동 → 결과'만 넘긴다 */
class HistoryTest {
    @Test fun olderLinesKeepOutcomeDropReason() {
        val h = (1..10).map { "$it. 스크롤 down '목록' (아래에 휴대전화 정보가 있을 것 같음) → 화면 그대로" }
        val c = ScreenAgent.compactHistory(h)
        assertEquals(8, c.size)                         // 최근 8개만
        assertEquals("3. 스크롤 down '목록' → 화면 그대로", c.first()) // 오래된 줄: 이유는 빼고 결과는 남김
        assertTrue(c.last().contains("(아래에 휴대전화 정보가 있을 것 같음)")) // 최근 3개는 이유까지
        assertTrue(c.all { it.endsWith("→ 화면 그대로") })
    }

    @Test fun linesWithoutOutcomeOrReason() {
        val c = ScreenAgent.compactHistory(listOf("1. (응답을 해석하지 못함) → JSON 한 개로만 답할 것", "2. 누르기 [3] '설정' → 화면 바뀜 (설정: 연결)", "3. a", "4. b", "5. c"))
        assertEquals("1. (응답을 해석하지 못함) → JSON 한 개로만 답할 것", c[0])
        assertEquals("2. 누르기 [3] '설정' → 화면 바뀜 (설정: 연결)", c[1])
    }

    @Test fun whereUsesTitleOrSkipsNavButtons() {
        assertEquals("설정: 폰 정보", ScreenAgent.whereText("설정", "폰 정보", listOf("상위 메뉴로 이동")))
        assertEquals("설정: 연결", ScreenAgent.whereText("설정", "", listOf("상위 메뉴로 이동", "검색", "연결")))
        assertEquals("설정", ScreenAgent.whereText("설정", "설정", listOf("상위 메뉴로 이동")))
    }

    @Test fun changeTextShowsNewItemsOnSameScreen() {
        assertEquals("화면 바뀜 (설정: 폰 정보)", ScreenAgent.changeText("설정", "설정: 폰 정보", listOf("a"), listOf("b")))
        assertEquals("화면 바뀜 (새로 보임: 일반, 접근성, 폰 정보)",
            ScreenAgent.changeText("설정", "설정", listOf("연결", "디스플레이"), listOf("디스플레이", "일반", "접근성", "폰 정보", "개발자 옵션")))
        assertEquals("화면 바뀜 (설정, 새 항목 없음)", ScreenAgent.changeText("설정", "설정", listOf("a"), listOf("a")))
    }
}
