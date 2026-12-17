package com.johun.fst

import com.johun.fst.agent.Action
import com.johun.fst.agent.Guardrails
import com.johun.fst.agent.QuickCommand
import com.johun.fst.agent.QuickCommand.Cmd
import com.johun.fst.agent.StuckDetector
import com.johun.fst.engine.LocalVlmEngine
import com.johun.fst.engine.ChatMsg
import com.johun.fst.screen.Box
import com.johun.fst.screen.UiElement
import com.johun.fst.service.AppResolver
import com.johun.fst.service.NotifListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RulesTest {
    private fun btn(text: String, password: Boolean = false, edit: Boolean = false) =
        UiElement(1, Box(0, 0, 10, 10), text, "", "android.widget.Button", true, edit, false, password)
    private val rules = Guardrails.Rules(confirmApps = setOf("com.bank.confirm"), blockedApps = setOf("com.bank"))

    @Test fun guardrails() {
        assertTrue(Guardrails.check(Action("tap"), btn("보내기"), "com.kakao.talk", null, rules) is Guardrails.Verdict.Confirm)
        assertEquals(Guardrails.Kind.SEND, (Guardrails.check(Action("tap"), btn("전송"), "x", null, rules) as Guardrails.Verdict.Confirm).kind)
        assertTrue(Guardrails.check(Action("tap"), btn("결제하기"), "x", null, rules) is Guardrails.Verdict.Confirm)
        assertEquals(Guardrails.Verdict.Ok, Guardrails.check(Action("tap"), btn("다음"), "x", null, rules))
        assertEquals(Guardrails.Verdict.Password, Guardrails.check(Action("type"), btn("", password = true, edit = true), "x", null, rules))
        assertTrue(Guardrails.check(Action("tap"), btn("확인"), "com.android.permissioncontroller", null, rules) is Guardrails.Verdict.Confirm)
        assertTrue(Guardrails.check(Action("open_app"), null, "x", "com.bank", rules) is Guardrails.Verdict.Blocked)
        assertTrue(Guardrails.check(Action("tap"), btn("다음"), "com.bank", null, rules) is Guardrails.Verdict.Blocked)
        assertEquals(Guardrails.Verdict.Ok, Guardrails.check(Action("back"), null, "com.bank", null, rules))
        assertTrue(Guardrails.check(Action("tap"), btn("다음"), "com.bank.confirm", null, rules) is Guardrails.Verdict.Confirm)
        assertTrue(Guardrails.check(Action("scroll", risky = true), null, "x", null, rules) is Guardrails.Verdict.Confirm)
        // 입력칸 글자에 민감 낱말이 있어도 '입력'은 확인 대상 아님(보내기 버튼에서 확인)
        assertEquals(Guardrails.Verdict.Ok, Guardrails.check(Action("type", text = "안녕"), btn("메시지 보내기", edit = true), "x", null, rules))
    }

    @Test fun secrets() {
        assertTrue(Guardrails.looksSecret("내 비밀번호는 abcd"))
        assertTrue(Guardrails.looksSecret("카드 1234-5678-9012"))
        assertFalse(Guardrails.looksSecret("커피는 라떼를 좋아해"))
    }

    @Test fun quickCommands() {
        assertEquals(Cmd.Stop, QuickCommand.parse("멈춰"))
        assertEquals(Cmd.Stop, QuickCommand.parse("그만!"))
        assertEquals(Cmd.Continue, QuickCommand.parse("계속해"))
        assertEquals(Cmd.Yes, QuickCommand.parse("보내"))
        assertEquals(Cmd.No, QuickCommand.parse("아니"))
        assertEquals(Cmd.NothingMore, QuickCommand.parse("없어"))
        assertEquals("back", (QuickCommand.parse("뒤로 가줘") as Cmd.Do).action.type)
        assertEquals("home", (QuickCommand.parse("홈") as Cmd.Do).action.type)
        assertEquals("down", (QuickCommand.parse("스크롤") as Cmd.Do).action.direction)
        assertEquals("up", (QuickCommand.parse("위로 스크롤해줘") as Cmd.Do).action.direction)
        val open = (QuickCommand.parse("카카오톡 열어줘") as Cmd.Do).action
        assertEquals("open_app", open.type); assertEquals("카카오톡", open.app)
        assertEquals("유튜브", (QuickCommand.parse("유튜브 앱 실행해") as Cmd.Do).action.app)
        val type = (QuickCommand.parse("'곧 도착해'라고 입력해") as Cmd.Do).action
        assertEquals("type", type.type); assertEquals("곧 도착해", type.text)
        // 애매하면 메인으로
        assertNull(QuickCommand.parse("엄마한테 곧 도착한다고 카톡 보내줘"))
        assertNull(QuickCommand.parse("오늘 날씨 어때?"))
        assertNull(QuickCommand.parse("검색창에 날씨 입력"))
    }

    @Test fun stuckDetection() {
        val d = StuckDetector()
        assertNull(d.record(1, "tap:3", changed = false))
        assertEquals("같은 동작을 두 번 했는데 화면이 그대로예요", d.record(1, "tap:3", changed = false))
        // 화면 서명이 흔들려도(5→6) 같은 행동 두 번 연속 '그대로'면 막힘
        val j = StuckDetector()
        assertNull(j.record(5, "tap:1", changed = false))
        assertEquals("같은 동작을 두 번 했는데 화면이 그대로예요", j.record(6, "tap:1", changed = false))
        // 사이에 다른 행동이 끼면 연속이 아님
        val k = StuckDetector()
        assertNull(k.record(5, "tap:1", changed = false)); assertNull(k.record(6, "scroll", changed = false)); assertNull(k.record(7, "tap:1", changed = false))
        val o = StuckDetector()
        listOf(1, 2, 1, 2).forEach { assertNull(o.record(it, "a$it", true)) }
        assertTrue(o.record(1, "x", true)!!.contains("오가고"))
        // 화면 서명이 매번 달라도(바뀜) 같은 동작이 6번 안에 3번이면 맴돌기
        val loop = StuckDetector()
        assertNull(loop.record(1, "tap:17", true)); assertNull(loop.record(2, "tap:9", true))
        assertNull(loop.record(3, "tap:17", true)); assertNull(loop.record(4, "tap:9", true))
        assertEquals("같은 동작을 되풀이하고 있어요", loop.record(5, "tap:17", true))
        // 3단계 주기(앱열기 → 검색 → 뒤로) 순환도 잡는다
        val cyc = StuckDetector()
        listOf("tap:1", "tap:8", "back", "tap:1", "tap:8", "back", "tap:1").forEachIndexed { i, a ->
            val r = cyc.record(i, a, true)
            if (i < 6) assertNull(r) else assertEquals("같은 동작을 되풀이하고 있어요", r)
        }
        // 주입된 터치는 사용자 터치가 아니다(폴드8 실측 값)
        assertTrue(com.johun.fst.service.Overlay.isInjected(-1, 2048))
        assertFalse(com.johun.fst.service.Overlay.isInjected(9, 0))
        val p = StuckDetector()
        assertFalse(p.parseFailed()); assertFalse(p.parseFailed()); assertTrue(p.parseFailed())
        p.parsed(); assertFalse(p.parseFailed())
    }

    @Test fun chatMl() {
        val s = LocalVlmEngine.chatMl("sys", listOf(ChatMsg("user", "a"), ChatMsg("assistant", "b"), ChatMsg("user", "c")), "<__media__>")
        assertEquals("<|im_start|>system\nsys<|im_end|>\n<|im_start|>user\na<|im_end|>\n<|im_start|>assistant\nb<|im_end|>\n" +
            "<|im_start|>user\n<__media__>\nc<|im_end|>\n<|im_start|>assistant\n", s)
    }

    @Test fun appResolve() {
        val apps = listOf(AppResolver.AppInfo("com.kakao.talk", "카카오톡"), AppResolver.AppInfo("com.google.android.youtube", "YouTube"),
            AppResolver.AppInfo("com.android.settings", "설정"))
        assertEquals("com.kakao.talk", AppResolver.pick(apps, "카톡")!!.pkg)
        assertEquals("com.google.android.youtube", AppResolver.pick(apps, "유튜브")!!.pkg)
        assertEquals("com.android.settings", AppResolver.pick(apps, "설정 앱")!!.pkg)
        assertNull(AppResolver.pick(apps, "배민"))
    }

    @Test fun otpFilter() {
        assertTrue(NotifListener.isOtp("[Web발신]", "인증번호 [482913]를 입력해 주세요"))
        assertFalse(NotifListener.isOtp("엄마", "저녁 7시에 와"))
    }

    @Test fun memoryBudgetAndSecrets() {
        val f = File.createTempFile("mem", ".json").apply { writeText("[]") }
        val m = com.johun.fst.Memory(f, budget = 200)
        assertEquals(null, m.remember("커피는 라떼"))
        assertTrue(m.remember("비밀번호 1234") != null)
        repeat(10) { m.addRoute("배민", "주문 내역 $it", listOf("하단 탭 3번째", "주문내역")) }
        assertTrue(m.all().sumOf { it.text.length + 4 } <= 200)
        assertTrue(m.facts().any { it.text == "커피는 라떼" }) // 경로부터 지운다
        assertEquals(1, com.johun.fst.Memory(f, 200).facts().size) // 파일에 저장됨
        assertTrue(m.forget("라떼")); assertTrue(m.facts().isEmpty())
    }

    @Test fun touchPolicy() {
        val tp = com.johun.fst.agent.TouchPolicy
        assertTrue(tp.resumeWithoutAsking("com.android.settings", "배터리", "com.android.settings", "배터리 "))
        assertFalse(tp.resumeWithoutAsking("com.android.settings", "배터리", "com.android.settings", "디스플레이"))
        assertFalse(tp.resumeWithoutAsking("com.android.settings", "배터리", "com.kakao.talk", "배터리"))
        assertFalse(tp.resumeWithoutAsking(null, "", null, ""))
    }
}
