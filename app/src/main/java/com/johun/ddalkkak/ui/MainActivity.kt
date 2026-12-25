package com.johun.ddalkkak.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.johun.ddalkkak.App
import com.johun.ddalkkak.Entry
import com.johun.ddalkkak.R
import com.johun.ddalkkak.service.AgentService
import com.johun.ddalkkak.service.FstAccessibilityService
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 첫 화면. 작업이 시작되면 조작할 화면이 보이게 뒤로 비켜 준다. */
class MainActivity : ComponentActivity() {
    private val app get() = App.get(this)
    /** 설정에서 돌아올 때마다 다시 읽는 서버 */
    private var server by mutableStateOf<com.johun.ddalkkak.Profile?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge() // 밝은 화면에선 상태 표시줄 글자를 어둡게
        val need = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) { app.controller.stepAside.collect { moveTaskToBack(true) } }
        }
        setContent {
            MaterialTheme(colorScheme = fstColors()) { Surface(Modifier.fillMaxSize()) { Home(app, server) } }
        }
    }

    override fun onResume() {
        super.onResume()
        server = app.prefs.server()
        // 작업 중 딸깍 자신의 동작('뒤로' 등) 때문에 이 화면이 앞으로 나왔으면 바로 비켜 준다
        if ((app.controller.task.value != null || app.controller.liveOn.value) && FstAccessibilityService.instance?.overlay?.ownActionRecent() == true) {
            moveTaskToBack(true)
            return
        }
        app.controller.uiForeground = true
    }

    override fun onPause() {
        super.onPause()
        app.controller.uiForeground = false
    }
}

@Composable
fun fstColors(): ColorScheme {
    val ctx = LocalContext.current
    val dark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    // 배경화면 색(보라 등)을 따르지 않는 고정 색: 하늘·파랑 + 잉크
    return if (dark) darkColorScheme(primary = Azure, onPrimary = Ink, primaryContainer = Color(0xFF0C3A55), onPrimaryContainer = Color(0xFFBAE6FD),
        secondary = Sky, onSecondary = Ink, tertiary = Color(0xFFFBBF24),
        error = Color(0xFFFCA5A5), onError = Ink, errorContainer = Color(0xFF3A1A1C), onErrorContainer = Color(0xFFFBE4E4),
        onBackground = Color(0xFFE8EEF4), background = Ink, surface = Ink, onSurface = Color(0xFFE8EEF4), onSurfaceVariant = Color(0xFF9AA8B6), outline = Color(0xFF6B7886),
        surfaceVariant = Color(0xFF18212B), surfaceContainerLowest = Color(0xFF060A0F), surfaceContainerLow = Color(0xFF10171F),
        surfaceContainer = Color(0xFF141C25), surfaceContainerHigh = Color(0xFF1A232D), surfaceContainerHighest = Color(0xFF212B36))
    else lightColorScheme(primary = Color(0xFF0284C7), onPrimary = Color.White, primaryContainer = Color(0xFFE0F2FE), onPrimaryContainer = Color(0xFF0C4A6E),
        secondary = Color(0xFF2563EB), tertiary = Color(0xFFB45309),
        error = Color(0xFFB42318), errorContainer = Color(0xFFFDECEA), onErrorContainer = Color(0xFF4A1410),
        onBackground = Color(0xFF0F1720), background = Color(0xFFF6F9FB), surface = Color(0xFFF6F9FB), onSurface = Color(0xFF0F1720), onSurfaceVariant = Color(0xFF52606E), outline = Color(0xFF8893A0),
        surfaceVariant = Color(0xFFEAF0F5), surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF0F4F8),
        surfaceContainer = Color(0xFFE8EEF4), surfaceContainerHigh = Color(0xFFE4EBF2), surfaceContainerHighest = Color(0xFFDDE5EE))
}

private val Azure = Color(0xFF38BDF8)
private val Sky = Color(0xFF7DD3FC)
private val Ink = Color(0xFF0A1018)

/**
 * 첫 화면 '바로 말하기'(사용자 12-23 시안 1): 말 걸기 쉽게 비워 두고, 최근 한 일은 둘만. 아래 칸에 말하거나 쓴다.
 * 서버 주소·응답 시간은 보여 주지 않고, 손볼 것이 있을 때만 알린다.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Home(app: App, server: com.johun.ddalkkak.Profile?) {
    val c = app.controller
    val ctx = LocalContext.current
    val log by app.store.log.collectAsState()
    val liveOn by c.liveOn.collectAsState()
    val a11y by FstAccessibilityService.connected.collectAsState()
    var open by remember { mutableStateOf<Long?>(null) }
    var all by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    BackHandler(all) { all = false }
    val settings = { ctx.startActivity(Intent(ctx, SettingsActivity::class.java)) }
    val allow = { ctx.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    // 준비가 안 됐으면 시키는 대신 그 화면으로
    val run = { text: String -> if (server == null) settings() else if (!a11y) allow() else c.hear(text) }
    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 10.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (all) { IconButton(onClick = { all = false }) { Ic(R.drawable.ic_s_back, cs.onSurface, 24) }; Text("지금까지 한 일", Modifier.weight(1f), fontSize = 19.sp, fontWeight = FontWeight.Bold) }
            else Text("딸깍", Modifier.weight(1f), fontSize = 19.sp, fontWeight = FontWeight.Bold)
            IconButton(onClick = settings) { Icon(Icons.Default.Settings, "설정", Modifier.size(24.dp), cs.onSurfaceVariant) }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!all) {
                if (server == null) item { Notice("AI 서버를 넣어 주세요", "주소와 모델만 넣으면 돼요.", "설정 열기", settings) }
                if (!a11y) item { Notice(if (app.prefs.a11yWasOn) "화면 조작 권한이 꺼졌어요" else "화면 조작 권한을 켜 주세요", "켜야 대신 눌러 드릴 수 있어요. 설치된 앱에서 딸깍을 고르면 돼요.", "권한 켜러 가기", allow) }
                item {
                    Text("무엇을 대신" + System.lineSeparator() + "눌러 드릴까요?", fontSize = 31.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.6).sp,
                        modifier = Modifier.padding(start = 4.dp, top = if (server == null || !a11y) 14.dp else 56.dp, bottom = 6.dp))
                }
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        (if (log.isEmpty()) listOf("유튜브에서 노래 찾아 줘", "알람 목록 보여 줘", "저장공간 얼마나 남았어?") else listOf("유튜브 쇼츠 틀어 줘", "카톡 열어 줘", "내일 날씨 찾아 줘")).forEach { t ->
                            Text(t, fontSize = 15.sp, modifier = Modifier.clip(CircleShape).background(cardColor()).border(1.dp, cs.outline.copy(alpha = .22f), CircleShape).clickable { run(t) }.padding(horizontal = 16.dp, vertical = 10.dp))
                        }
                    }
                }
                if (log.isNotEmpty()) item {
                    Spacer(Modifier.height(18.dp))
                    Group("방금 한 일") {
                        log.take(2).forEachIndexed { i, e -> if (i > 0) Line(); LogRow(e, open == e.time) { open = if (open == e.time) null else e.time } }
                        if (log.size > 2) { Line(); Item(null, "모두 보기", arrow = true, onClick = { all = true }) }
                    }
                }
            } else items(log, key = { it.time }) { e -> Group(null) { LogRow(e, open == e.time) { open = if (open == e.time) null else e.time } } }
        }
        if (!all) TalkBar(liveOn, run) { if (server == null) settings() else if (!a11y) allow() else { AgentService.start(ctx, mic = true); c.startLive() } }
    }
}

/** 아래 말하기 칸: 쓰면 보내기, 비어 있으면 마이크, 듣는 중이면 멈추기 */
@Composable
private fun TalkBar(liveOn: Boolean, send: (String) -> Unit, talk: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    var text by remember { mutableStateOf("") }
    val go = { val t = text.trim(); if (t.isNotEmpty()) { text = ""; keyboard?.hide(); send(t) } }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp).shadow(10.dp, CircleShape, ambientColor = Ink.copy(alpha = .25f), spotColor = Ink.copy(alpha = .25f)).clip(CircleShape).background(cardColor())
        .border(1.dp, cs.outline.copy(alpha = .2f), CircleShape).heightIn(min = 64.dp).padding(start = 22.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(text, { text = it }, Modifier.weight(1f).padding(end = 10.dp), singleLine = true, textStyle = TextStyle(color = cs.onSurface, fontSize = 16.sp), cursorBrush = SolidColor(cs.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { go() }),
            decorationBox = { f -> if (text.isEmpty()) Text(if (liveOn) "듣고 있어요" else "말하거나 써 주세요", fontSize = 16.sp, color = cs.onSurfaceVariant); f() })
        when {
            text.isNotBlank() -> RoundButton(R.drawable.ic_s_up, "보내기", cs.primary, cs.onPrimary) { go() }
            liveOn -> RoundButton(R.drawable.ic_ov_stop, "듣기 멈추기", cs.error, cs.onError) { talk() }
            else -> RoundButton(R.drawable.ic_s_mic, "말하기", cs.primary, cs.onPrimary) { talk() }
        }
    }
}

/** 기록 한 줄. 누르면 무엇을 눌렀는지 펼친다 */
@Composable
private fun LogRow(e: Entry, expanded: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val failed = LogText.failed(e.result)
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Item(if (failed) R.drawable.ic_s_info else R.drawable.ic_s_check, e.said, LogText.result(e.result), LogText.ago(e.time), tint = if (failed) cs.error else cs.primary, subLines = if (expanded) Int.MAX_VALUE else 2)
        val did = e.steps.filterNot { s -> listOf("계획", "새 말", "고름").any { s.startsWith(it) } }
        if (expanded && did.isNotEmpty()) Column(Modifier.padding(start = 52.dp, end = 17.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            did.forEachIndexed { i, s -> Text("${i + 1}. $s", fontSize = 13.sp, lineHeight = 18.sp, color = cs.onSurfaceVariant) }
        }
    }
}

/** 기록에 보이는 글(테스트하기 쉽게 따로) */
object LogText {
    fun failed(r: String) = listOf("막힘", "부분 완료", "확인 필요").any { r.startsWith("$it: ") } || r.length < 60 && (r.contains("실패") || r.contains("못")) // 긴 것은 정리한 답이라 낱말로 가리지 않는다
    fun result(r: String) = if (r.startsWith("막힘: ")) "끝까지 못 했어요. " + r.removePrefix("막힘: ").take(60) else r.removePrefix("부분 완료: ").removePrefix("확인 필요: ")
    fun ago(t: Long, now: Long = System.currentTimeMillis()): String {
        val m = (now - t) / 60_000
        return when { m < 2 -> "조금 전"; m < 60 -> "${m}분 전"; m < 60 * 24 -> "${m / 60}시간 전"; m < 60 * 24 * 7 -> "${m / 1440}일 전"; else -> SimpleDateFormat("M월 d일", Locale.KOREA).format(Date(t)) }
    }
}
