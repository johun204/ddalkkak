package com.johun.ddalkkak.agent

/**
 * 제어 말만 모델 없이 알아듣는다: 멈춤·계속·예·아니요·"없어(끝)". 화면을 움직이는 말은 모두 계획(행동 설계)을 거친다.
 */
object QuickCommand {
    enum class Cmd { Stop, Continue, Yes, No, NothingMore }

    /** 앞뒤에 흔히 붙는 말까지("이제 그만", "그만해 줘", "중지해"). 멈출 대상이 있으면("영상 멈춰 줘") 지시라 여기 걸리지 않는다. 띄어쓰기는 떼고 본다 */
    private val STOP = Regex("^(이제|자|야|아|좀|그럼|됐어|됐고)*(멈춰|멈춤|그만|중지|중단|스톱|stop|취소해)(해|하자|할게|할래|하세요|둬|들어)?(줘|주세요)?[!.요]*$", RegexOption.IGNORE_CASE)
    private val CONTINUE = Regex("^(계속|계속해|이어서|이어가|계속 해)[!.요줘 ]*$")
    private val YES = Regex("^(보내|보내줘|응|네|예|좋아|진행|진행해|그래|해|해줘|ㅇㅇ|확인|눌러|눌러줘|눌러 줘|누르기)[!.요 ]*$")
    private val NO = Regex("^(아니|아니야|아니요|아뇨|하지마|보내지마|ㄴㄴ|안돼)[!.요 ]*$")
    private val NOTHING = Regex("^(없어|없어요|없습니다|됐어|됐어요|괜찮아|끝|그게 다야|아니 없어)[!.요 ]*$")

    private val REFUSE = Regex("지 ?(마|말|않)|안 ?(보|눌|누|할|하|돼|되|해)|취소|그만|멈|아니|싫|됐어|노노")
    /** 하지 말라는 뜻이 들어 있는지: "보내지 말아 줘"의 '보내'만 듣고 보내지 않게(12-23) */
    fun refuses(t: String) = REFUSE.containsMatchIn(t)

    fun parse(raw: String): Cmd? {
        val s = raw.trim().trimEnd('.', '!', '?')
        return when {
            s.isEmpty() -> null
            STOP.matches(s.replace(" ", "")) -> Cmd.Stop
            CONTINUE.matches(s) -> Cmd.Continue
            YES.matches(s) -> Cmd.Yes
            NO.matches(s) -> Cmd.No
            NOTHING.matches(s) -> Cmd.NothingMore
            else -> null
        }
    }
}
