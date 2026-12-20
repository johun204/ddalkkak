package com.johun.ddalkkak.agent

/**
 * LLM 없이 바로 실행하는 즉시 명령. 애매하면 null → 메인 에이전트로.
 * 실행은 화면 에이전트와 같은 실행기·가드레일을 거친다.
 */
object QuickCommand {
    sealed interface Cmd {
        data object Stop : Cmd
        data object Continue : Cmd
        data object Yes : Cmd
        data object No : Cmd
        data object NothingMore : Cmd
        /** "번호 보여줘": 화면 요소 번호를 20초 동안 띄움 */
        data object ShowMarks : Cmd
        /** "번호 숨겨": 띄운 번호를 바로 닫음 */
        data object HideMarks : Cmd
        /** "2번 눌러": 띄운 번호를 모델 없이 바로 누름 */
        data class TapMark(val mark: Int, val long: Boolean) : Cmd
        data class Do(val action: Action) : Cmd
    }

    /** 직전 즉시 스크롤(방향, 시각 ms). "조금 더"는 이로부터 15초 안에만 받는다. */
    data class LastScroll(val direction: String, val atMs: Long)
    const val MORE_WINDOW_MS = 15_000L

    private val STOP = Regex("^(멈춰|멈춤|그만|그만해|중지|중단|스톱|stop|취소해)[!.요 ]*$", RegexOption.IGNORE_CASE)
    private val CONTINUE = Regex("^(계속|계속해|이어서|이어가|계속 해)[!.요줘 ]*$")
    private val YES = Regex("^(보내|보내줘|응|네|예|좋아|진행|진행해|그래|해|해줘|ㅇㅇ|확인)[!.요 ]*$")
    private val NO = Regex("^(아니|아니야|아니요|아뇨|하지마|보내지마|ㄴㄴ|안돼)[!.요 ]*$")
    private val SHOW_MARKS = Regex("^(?:(번호|숫자) ?(보여|보여줘|보여 줘|띄워|띄워줘|표시|표시해|표시해줘)|show (numbers|marks))[!.요 ]*$", RegexOption.IGNORE_CASE)
    private val HIDE_MARKS = Regex("^(?:(번호|숫자) ?(숨겨|숨겨줘|꺼|꺼줘|지워|지워줘|없애|없애줘|닫아|닫아줘)|hide (numbers|marks))[!.요 ]*$", RegexOption.IGNORE_CASE)
    private val TAP_MARK = Regex("^([0-9]{1,3}) ?번(?: ?을| ?를)?(?: ?(길게))?(?: ?(?:눌러|눌러줘|누르기|클릭|탭|선택))?[!.요 ]*$")
    private val TAP_MARK_EN = Regex("^(long press|long tap|click|tap|press|select) (?:number |#)?([0-9]{1,3})$", RegexOption.IGNORE_CASE)
    private val NOTHING = Regex("^(없어|없어요|없습니다|됐어|됐어요|괜찮아|끝|그게 다야|아니 없어)[!.요 ]*$")
    private val MORE = Regex("^(조금 더|조금만 더|좀 더|살짝 더|더 내려|a little more|a bit more|little more|bit more)(?: ?(내려|올려|스크롤))?[!.요줘 ]*$", RegexOption.IGNORE_CASE)

    fun parse(raw: String, lastScroll: LastScroll? = null, nowMs: Long = 0): Cmd? {
        val s = raw.trim().trimEnd('.', '!', '?')
        if (s.isEmpty()) return null
        if (STOP.matches(s)) return Cmd.Stop
        if (CONTINUE.matches(s)) return Cmd.Continue
        if (YES.matches(s)) return Cmd.Yes
        if (NO.matches(s)) return Cmd.No
        if (NOTHING.matches(s)) return Cmd.NothingMore
        if (SHOW_MARKS.matches(s)) return Cmd.ShowMarks
        if (HIDE_MARKS.matches(s)) return Cmd.HideMarks
        TAP_MARK.matchEntire(s)?.let { m -> return Cmd.TapMark(m.groupValues[1].toInt(), m.groupValues[2].isNotEmpty()) }
        TAP_MARK_EN.matchEntire(s)?.let { m -> return Cmd.TapMark(m.groupValues[2].toInt(), m.groupValues[1].startsWith("long", true)) }
        if (MORE.matches(s)) {
            val l = lastScroll ?: return null
            return if (nowMs - l.atMs in 0..MORE_WINDOW_MS) Cmd.Do(Action("scroll", direction = l.direction, amount = "small")) else null
        }
        return (homeBackSwipe(s) ?: english(s) ?: action(s))?.let { Cmd.Do(it) }
    }

    // 띄어쓰기를 뺀 말로 본다("홈 화면으로 나가 줘" = "홈화면으로나가줘"). 꼬리: 가/나가/돌아가/이동 + 줘/주세요/해…
    private const val TAIL = "(가|가기|나가|나가기|돌아가|돌아가기|이동|이동해|가봐|가자)?(줘|주세요|줄래|해|해줘|봐|요)?"
    private val HOME = Regex("^(홈|홈화면|바탕화면|메인화면|첫화면|홈버튼)(으로|에|을|를)?(눌러|눌러줘)?$TAIL$")
    private val BACK = Regex("^(뒤로|뒤로가기|이전화면|이전화면으로|이전으로|전화면으로|앞화면으로|뒤로가기버튼)(을|를)?(눌러|눌러줘)?$TAIL$|^(돌아가|나가)(줘|주세요|기)?$")
    // 손가락 방향: "위로 스와이프/쓸어 올려/밀어 올려/넘겨" = 손가락이 위로 = 쇼츠·릴스 다음 영상
    private val SWIPE = Regex("^(위|아래|왼쪽|오른쪽)(으로|로)?(스와이프|쓸어|밀어)(올려|내려|넘겨)?$TAIL$")
    private val NEXT = Regex("^(다음|다음영상|다음거|다음꺼|다음쇼츠|다음릴스|넘겨|넘기기|다음으로넘겨)(영상|거|꺼)?(으로|로)?(넘겨)?$TAIL$")
    private val PREV = Regex("^(이전영상|이전거|이전꺼|전영상|아까영상)(으로|로)?$TAIL$")

    /**
     * 홈·뒤로·스와이프는 모델 없이(Gemini 가 "홈 화면으로 나가 줘"·"뒤로 가 줘"를 잘 못 하던 것, 사용자 12-19).
     * 스와이프는 손가락 방향 그대로 둔다(실행기가 내용 방향으로 바꿈).
     */
    fun homeBackSwipe(s: String): Action? {
        val c = s.replace(Regex("\\s+"), "").trimEnd('.', '!', '?').lowercase()
        if (HOME.matches(c)) return Action("home")
        if (BACK.matches(c)) return Action("back")
        SWIPE.matchEntire(c)?.let { m ->
            val dir = when (m.groupValues[1]) { "위" -> "up"; "아래" -> "down"; "왼쪽" -> "left"; else -> "right" }
            return Action("swipe", direction = dir)
        }
        if (Regex("^(쓸어|밀어)올려$TAIL$").matches(c)) return Action("swipe", direction = "up")
        if (Regex("^(쓸어|밀어)내려$TAIL$").matches(c)) return Action("swipe", direction = "down")
        if (NEXT.matches(c)) return Action("swipe", direction = "up")
        if (PREV.matches(c)) return Action("swipe", direction = "down")
        return null
    }

    private fun english(s: String): Action? {
        val t = s.lowercase().replace(Regex("\\s+"), " ")
        when (t) {
            "back", "go back" -> return Action("back")
            "home", "go home" -> return Action("home")
            "recent apps", "recents", "show recent apps" -> return Action("recents")
            "notifications", "open notifications", "show notifications" -> return Action("notifications")
            "swipe up", "next video" -> return Action("swipe", direction = "up")
            "swipe down", "previous video" -> return Action("swipe", direction = "down")
            "swipe left" -> return Action("swipe", direction = "left")
            "swipe right" -> return Action("swipe", direction = "right")
            "scroll", "scroll down" -> return Action("scroll", direction = "down")
            "scroll up" -> return Action("scroll", direction = "up")
            "scroll left" -> return Action("scroll", direction = "left")
            "scroll right" -> return Action("scroll", direction = "right")
            "scroll to top", "go to top", "top" -> return Action("scroll", direction = "up", amount = "end")
            "scroll to bottom", "go to bottom", "bottom" -> return Action("scroll", direction = "down", amount = "end")
        }
        Regex("^(?:open|launch|start|run) (?:the )?(.+?)(?: app)?$").matchEntire(t)?.let { m ->
            val name = m.groupValues[1].trim()
            if (name.isNotEmpty() && name.length <= 20 && name.split(' ').size <= 2) return Action("open_app", app = name)
        }
        return null
    }

    private fun action(s: String): Action? {
        val t = s.replace(Regex("\\s+"), " ").removeSuffix("줘").removeSuffix("해").removeSuffix(" ").trim()
        when {
            Regex("^(뒤로|뒤로 가기|뒤로가기|뒤로 가|back)$").matches(t) -> return Action("back")
            Regex("^(홈|홈으로|홈 화면|홈화면|홈으로 가|home)$").matches(t) -> return Action("home")
            Regex("^(최근 앱|최근앱|최근 앱 보기|멀티태스킹)$").matches(t) -> return Action("recents")
            Regex("^(알림창|알림 창|알림창 열어|알림 내려|알림창 내려)$").matches(t) -> return Action("notifications")
            Regex("^(맨 ?위|맨 ?위로|맨 ?위로 가|맨 ?위로 올려|최상단|최상단으로|끝까지 올려|끝까지 위로)$").matches(t) ->
                return Action("scroll", direction = "up", amount = "end")
            Regex("^(맨 ?아래|맨 ?아래로|맨 ?아래로 가|맨 ?아래로 내려|맨 ?밑|맨 ?밑으로|최하단|최하단으로|끝까지 내려|끝까지 아래로)$").matches(t) ->
                return Action("scroll", direction = "down", amount = "end")
        }
        Regex("^(?:(위|아래|위로|아래로|왼쪽|오른쪽|왼쪽으로|오른쪽으로) ?)?(스크롤|내려|올려)(?: ?(위로|아래로))?$").matchEntire(t)?.let { m ->
            val word = (m.groupValues[1] + m.groupValues[3]).ifEmpty { m.groupValues[2] }
            val dir = when {
                word.startsWith("위") || word == "올려" -> "up"
                word.startsWith("왼") -> "left"
                word.startsWith("오른") -> "right"
                else -> "down"
            }
            return Action("scroll", direction = dir)
        }
        // "카카오톡 열어", "유튜브 앱 실행", "설정 켜"
        // "켜 봐", "열어 볼래", "실행해 봐" 처럼 끝말이 붙어도(예전엔 '봐'가 붙으면 모델로 가서 앱을 연 뒤 이것저것 눌렀다, 12-20)
        Regex("^(.+?)(?: 앱)?(?:을|를)? ?(열어|실행|실행해|켜|띄워|열기|들어가)(?: ?(봐|볼래|줘|주세요|줄래))?$").matchEntire(t)?.let { m ->
            val name = m.groupValues[1].trim().trim('"', '\'')
            if (name.isNotEmpty() && name.length <= 20 && name.split(' ').size <= 2) return Action("open_app", app = name)
        }
        // "안녕 입력", "'안녕하세요'라고 입력해", "검색창에 날씨 입력" 은 대상이 애매하므로 메인으로
        Regex("^[\"'“]?(.+?)[\"'”]?(?:이?라고)? ?(?:입력|쳐|타이핑)$").matchEntire(t)?.let { m ->
            val text = m.groupValues[1].trim()
            if (text.isNotEmpty() && !text.contains("에 ")) return Action("type", text = text)
        }
        return null
    }
}
