package com.johun.ddalkkak.agent

import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
import com.johun.ddalkkak.screen.Box
import com.johun.ddalkkak.screen.Elements
import com.johun.ddalkkak.screen.Scroll
import com.johun.ddalkkak.screen.ScreenState
import com.johun.ddalkkak.screen.UiElement
import com.johun.ddalkkak.service.FstAccessibilityService
import kotlinx.coroutines.delay

/** 행동 실행. PiP 창 자리는 누르지 않고, 가려진 대상은 노드 클릭 → 스크롤로 피해 간다. */
class Executor(private val svc: FstAccessibilityService) {

    /** 실패하면 이유, 성공하면 null. password 는 모델을 거치지 않은 값(AI 입력). */
    suspend fun exec(a: Action, s: ScreenState, el: UiElement?, password: String? = null): String? {
        val node = el?.let { s.nodes[it.mark] }
        return when (a.type) {
            "tap", "long_press", "double_tap" -> {
                val long = a.type == "long_press"
                val double = a.type == "double_tap"
                if (el != null && el.covered) {
                    if (node != null && svc.clickNode(node, long) && (!double || svc.clickNode(node))) null else uncover(s, el)
                } else {
                    // 읽은 뒤 화면이 바뀌었으면 누르지 않는다(lusor 의 StaleRefError 생각): 그 요소가 사라졌거나 자리를 옮겼으면 거부
                    // 자리만 옮겼으면(검색 결과가 늦게 떠 목록이 밀림) 같은 이름·종류가 하나뿐일 때 새 자리를 누르고, 아니면 거부
                    val now = if (node != null && el != null && moved(node, el)) (relocate(el) ?: return STALE) else el
                    val p = now?.let { Elements.visiblePoint(it.box, s.pip) } ?: return "누를 대상이 없어요"
                    if (s.pip?.contains(p.first, p.second) == true) return "작은 창에 가려진 자리라 누르지 않았어요"
                    clearCover(p.first, p.second, s.pkg)?.let { return it }
                    val ok = when { long -> svc.longPress(p.first, p.second); double -> svc.doubleTap(p.first, p.second); else -> svc.tap(p.first, p.second) }
                    if (ok) null else "제스처가 취소됐어요"
                }
            }
            "type" -> {
                val text = password ?: a.text ?: return "입력할 글이 없어요"
                // 사람이 하듯이: 칸을 눌러 커서를 놓고, 커서가 있는 곳에 키보드처럼 넣는다(사용자 12-24).
                // 칸에 직접 넣기는 웹페이지 종류에 따라 안 되거나, 겹친 칸·주소창에 잘못 들어갔다
                val here = node?.takeIf { it.isEditable }?.let { it.refresh() && it.isFocused } == true
                if (el != null && !(here && svc.imeReady())) {
                    exec(Action("tap", mark = el.mark), s, el)?.let { if (it == STALE) return it }
                    delay(300)
                }
                for (i in 0 until 12) { if (svc.imeReady()) break; delay(100) }
                if (svc.imeReady()) {
                    val r = svc.imeType(text, a.submit, secret = password != null) ?: return null
                    if (r != FstAccessibilityService.NOT_TYPED) return r
                }
                // 키보드가 붙지 않는 칸: 예전처럼 칸에 직접. 웹페이지에서 고른 자리면 주소창에 대신 쓰지 않는다
                if (el != null && node == null) return "그 자리에 커서가 놓이지 않았어요. 입력칸을 다시 찾으세요"
                var target = node?.takeIf { it.isEditable } ?: svc.focusedInput()
                    ?: s.elements.firstOrNull { it.editable && !it.covered }?.let { s.nodes[it.mark] }
                    ?: return "입력칸을 찾지 못했어요"
                svc.cursorTo(target); svc.overlay.cursorClick()
                // 고른 칸이 글을 받지 않으면(지메일: 접힌 검색줄과 진짜 검색칸이 겹쳐 있음, 12-24) 커서가 있는 칸에
                fun put(): Boolean = svc.setText(target, text) || svc.focusedInput()?.takeIf { it != target }?.let { f -> svc.setText(f, text).also { if (it) target = f } } == true
                val typed = put() || run { svc.clickNode(target); delay(500); put() }
                when {
                    !typed -> "입력하지 못했어요"
                    a.submit && !svc.imeEnter(target) -> "입력은 했지만 엔터를 보내지 못했어요. 검색 버튼을 누르세요"
                    else -> null
                }
            }
            "scroll" -> {
                val dir = a.direction ?: "down"
                val forward = dir == "down" || dir == "right"
                val scrollEl = el?.takeIf { it.scrollable } ?: scrollArea(s, dir)
                if (a.amount == "end") return scrollToEnd(s, dir, scrollEl?.box)
                if (a.amount == "small") return swipeDir(s, dir, scrollEl?.box, SMALL)
                // 실제 스와이프가 먼저: 삼성 설정 목록 등은 접근성 스크롤 동작에 true 를 주고도 움직이지 않는다(실기기 확인)
                if (swipeDir(s, dir, scrollEl?.box) == null) null
                else scrollEl?.let { s.nodes[it.mark] }?.takeIf { svc.scrollNode(it, forward) }?.let { null } ?: "스크롤하지 못했어요"
            }
            // 손가락 방향 → 내용 방향으로 바꿔 민다(손가락 위로 = 아래 내용 = 쇼츠 다음 영상)
            "swipe" -> swipeDir(s, FINGER_TO_CONTENT[a.direction ?: "up"] ?: "down", null)
            "back" -> if (svc.back()) null else "뒤로 실패"
            "home" -> if (svc.home()) null else "홈 실패"
            "recents" -> if (svc.global(GLOBAL_ACTION_RECENTS)) null else "최근 앱 실패"
            "notifications" -> if (svc.global(GLOBAL_ACTION_NOTIFICATIONS)) null else "알림창 실패"
            "open_url" -> if (svc.openUrl(a.text.orEmpty(), a.app?.let { svc.resolveApp(it)?.first } ?: s.pkg)) null else "주소를 열지 못했어요"
            "open_setting" -> if (svc.openSetting(a.app.orEmpty())) null else "설정 화면을 열지 못했어요"
            "open_app" -> {
                val (pkg, _) = svc.resolveApp(a.app.orEmpty()) ?: return "'${a.app}' 앱을 찾지 못했어요"
                if (svc.launch(pkg, fresh = a.amount == "fresh")) null else "앱을 열지 못했어요"
            }
            "media" -> { svc.media(a.direction.orEmpty()); delay(700); null }
            "move_pip" -> s.pip?.let { b -> if (svc.stashPip(b, s.w)) { delay(700); null } else "작은 창을 옮기지 못했어요" } ?: "작은 창이 없어요"
            // 말한 만큼 기다리기("3초 기다렸다가"). 초가 없으면 2초, 길어도 1분
            "wait" -> { delay(((a.amount?.toDoubleOrNull() ?: 2.0).coerceIn(0.3, 60.0) * 1000).toLong()); null }
            else -> "모르는 동작 ${a.type}"
        }
    }

    /**
     * 누를 곳을 알림(헤드업 등)이 덮고 있으면: 4초까지 저절로 사라지길 기다리고, 그래도 있으면 위로 밀어 치운다.
     * 그래도 덮여 있으면 누르지 않고 이유를 돌려준다(엉뚱하게 알림을 눌러 다른 앱이 열리지 않게).
     */
    private suspend fun clearCover(x: Int, y: Int, pkg: String?): String? {
        if (svc.coverAt(x, y, pkg) == null) return null
        repeat(20) { delay(200); if (svc.coverAt(x, y, pkg) == null) return null }
        svc.coverAt(x, y, pkg)?.let { r -> svc.swipe(r.centerX(), r.centerY(), r.centerX(), (r.top - r.height()).coerceAtLeast(0), 200); delay(500) }
        return if (svc.coverAt(x, y, pkg) == null) null else "알림이 누를 곳을 가려 누르지 않았어요. 잠시 뒤 다시 보세요"
    }

    /**
     * 대상이 없을 때 굴릴 영역: 위아래면 화면 높이의 1/4 이상, 좌우면 너비의 1/2 이상인 스크롤 영역 중 가장 큰 것.
     * 없으면 null → 화면 가운데를 스와이프(삼성 설정에서 작은 칩 줄이 '가장 큰 스크롤 영역'으로 잡히던 문제, 실기기 확인).
     */
    private fun scrollArea(s: ScreenState, dir: String) = Scroll.pick(s.elements, dir, s.w, s.h)

    /** 가려진 대상: 담고 있는 스크롤 영역을 PiP 반대쪽으로 굴린다. 다음 단계에서 다시 읽는다. */
    private suspend fun uncover(s: ScreenState, el: UiElement): String? {
        val pip = s.pip ?: return "가려진 대상을 누르지 못했어요"
        val container = s.elements.filter { it.scrollable && it.box.covers(el.box) }.minByOrNull { it.box.area }
        val forward = pip.cy > s.h / 2 // PiP 가 아래면 내용을 위로 올린다
        val n = container?.let { s.nodes[it.mark] }
        if (n != null && svc.scrollNode(n, forward)) return "대상이 딸깍 창에 가려져 스크롤했어요. 다시 확인하세요"
        swipeDir(s, if (forward) "down" else "up", container?.box)
        return "대상이 딸깍 창에 가려져 화면을 옮겼어요. 다시 확인하세요"
    }

    /**
     * 끝까지 스크롤: 빠르게 연달아 밀고, 화면(요소 서명)이 그대로면 끝으로 본다. 최대 [END_SWIPES]번.
     */
    private suspend fun scrollToEnd(s: ScreenState, dir: String, area: Box?): String? {
        var sig = s.sig
        repeat(END_SWIPES) {
            swipeDir(s, dir, area, ms = 150)?.let { return it }
            delay(450) // 관성 스크롤이 멈출 때까지
            val now = svc.readScreen(withShot = false).sig
            if (now == sig) return null
            sig = now
        }
        return null
    }

    /** 방향 스와이프(내용 기준: down = 아래 내용 보기). PiP 를 피해 x 를 고른다. frac = 영역 대비 미는 거리. */
    private suspend fun swipeDir(s: ScreenState, dir: String, area: Box?, frac: Float = 0.5f, ms: Long = 350): String? {
        val b = area ?: Box(0, s.h / 6, s.w, s.h * 5 / 6)
        var x = b.cx
        val pip = s.pip
        if (pip != null && x in pip.l..pip.r) x = if (pip.l - b.l > b.r - pip.r) (b.l + pip.l) / 2 else (pip.r + b.r) / 2
        val dy = (b.h * frac / 2).toInt(); val dx = (b.w * frac / 2).toInt()
        val y1 = b.cy + dy; val y2 = b.cy - dy
        val ok = when (dir) {
            "down" -> svc.swipe(x, y1, x, y2, ms)
            "up" -> svc.swipe(x, y2, x, y1, ms)
            "left" -> svc.swipe(b.cx - dx, b.cy, b.cx + dx, b.cy, ms) // 왼쪽 내용 보기
            else -> svc.swipe(b.cx + dx, b.cy, b.cx - dx, b.cy, ms)
        }
        return if (ok) null else "스와이프 실패"
    }

    /** 자리를 옮긴 요소 다시 찾기: 이름·종류가 같은 것이 하나뿐일 때만(둘 이상이면 엉뚱한 사람을 누를 수 있다) */
    private suspend fun relocate(el: UiElement): UiElement? = same(el, svc.readScreen(withShot = false).elements)

    /** 노드를 다시 읽어 사라졌거나(갱신 실패·안 보임) 24px 넘게 옮겼으면 true */
    private fun moved(n: android.view.accessibility.AccessibilityNodeInfo, el: UiElement): Boolean {
        if (!n.refresh() || !n.isVisibleToUser) return true
        val r = android.graphics.Rect().also(n::getBoundsInScreen)
        return kotlin.math.abs(r.centerX() - el.box.cx) > 24 || kotlin.math.abs(r.centerY() - el.box.cy) > 24
    }

    companion object {
        val FINGER_TO_CONTENT = mapOf("up" to "down", "down" to "up", "left" to "right", "right" to "left")
        fun same(el: UiElement, els: List<UiElement>) =
            if (el.label.isBlank()) null else els.filter { it.label == el.label && it.kind == el.kind && !it.covered }.singleOrNull()
        const val STALE = "화면이 바뀌어 누르지 않았어요. 다시 보세요"
        /** "조금 더": 보통 스크롤(영역의 1/2)보다 짧게 */
        const val SMALL = 0.28f
        const val END_SWIPES = 6
    }

    /** 광고·업데이트 팝업 닫기(권한 창은 건드리지 않음). 닫았으면 true. */
    suspend fun closePopup(s: ScreenState): Boolean {
        if (s.pkg in Guardrails.PERMISSION_PKGS) return false
        val words = listOf("닫기", "나중에", "다음에", "건너뛰기", "취소", "오늘 하루 보지 않기", "오늘 그만 보기", "close", "skip", "not now", "later", "✕", "×", "x")
        val el = s.elements.firstOrNull { e -> e.clickable && !e.covered && words.any { w -> e.label.trim().equals(w, true) || e.label.contains(w) && w.length >= 2 } }
            ?: return false
        return exec(Action("tap", mark = el.mark), s, el) == null
    }
}
