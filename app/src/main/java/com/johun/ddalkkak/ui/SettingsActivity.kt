package com.johun.ddalkkak.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import com.johun.ddalkkak.service.Pattern
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.johun.ddalkkak.App
import com.johun.ddalkkak.Header
import com.johun.ddalkkak.Prefs
import com.johun.ddalkkak.Profile
import com.johun.ddalkkak.R
import com.johun.ddalkkak.Updater
import com.johun.ddalkkak.engine.RemoteApiEngine
import com.johun.ddalkkak.service.AppResolver
import com.johun.ddalkkak.service.FstAccessibilityService
import kotlinx.coroutines.launch

class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge() // 밝은 화면에선 상태 표시줄 글자를 어둡게
        setContent { MaterialTheme(colorScheme = fstColors()) { Surface(Modifier.fillMaxSize()) { SettingsRoot(App.get(this)) { finish() } } } }
    }
}

private enum class Page(val title: String) { HOME("설정"), SERVER("AI 서버"), BLOCKED("손대지 않을 앱"), CONFIRM("늘 확인받을 앱"), KEYWORDS("늘 확인받을 낱말") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsRoot(app: App, close: () -> Unit) {
    var page by remember { mutableStateOf(Page.HOME) }
    BackHandler(page != Page.HOME) { page = Page.HOME }
    Scaffold(topBar = {
        TopAppBar(title = { Text(page.title, fontSize = 19.sp, fontWeight = FontWeight.Bold) }, navigationIcon = {
            IconButton(onClick = { if (page == Page.HOME) close() else page = Page.HOME }) { Icon(androidx.compose.ui.res.painterResource(com.johun.ddalkkak.R.drawable.ic_s_back), "뒤로") }
        }, colors = TopAppBarDefaults.topAppBarColors(MaterialTheme.colorScheme.background, MaterialTheme.colorScheme.background))
    }) { pad ->
        Box(Modifier.padding(pad).fillMaxSize().padding(horizontal = 16.dp)) {
            when (page) {
                Page.HOME -> Home(app) { page = it }
                Page.SERVER -> Server(app) { page = Page.HOME }
                Page.BLOCKED -> Apps(app, blocked = true)
                Page.CONFIRM -> Apps(app, blocked = false)
                Page.KEYWORDS -> Keywords(app)
            }
        }
    }
}

/** 한 화면(사용자 12-23 시안 1 '묶음별로 한눈에'): 손볼 것 → 움직임 → 말하기와 듣기 → 누르기 전에 확인 → AI와 앱. 지금 값이 바로 보이고 바로 바꾼다. */
@Composable
private fun Home(app: App, open: (Page) -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1500); tick++ } }
    val a11y by FstAccessibilityService.connected.collectAsState()
    val mic = remember(tick) { ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    val battery = remember(tick) { ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) }
    val server = remember(tick / 4) { app.prefs.server() }
    val me = Uri.parse("package:${ctx.packageName}")
    val detail = { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, me)) }
    var speed by remember { mutableIntStateOf(app.prefs.actionSpeed) }
    var unlock by remember { mutableStateOf(app.prefs.unlockEnabled) }
    var codeOpen by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 4.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (a11y && mic && battery && server != null) Group(null) {
            Item(R.drawable.ic_s_check, "모두 준비됐어요", if (ready) null else "화면 조작, 마이크, 절전 예외, AI 서버", arrow = !ready, onClick = { ready = !ready })
            if (ready) listOf("화면 조작 권한" to { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }, "마이크" to detail, "꺼지지 않게(절전 예외)" to detail).forEach { (t, f) -> Line(); Item(null, t, value = "켜짐", arrow = true, onClick = f) }
        } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!a11y) {
                Notice("화면 조작 권한이 꺼져 있어요", "켜야 대신 눌러 드릴 수 있어요. 설치된 앱에서 딸깍을 고르면 돼요.", "권한 켜러 가기") { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                Text("스위치가 회색이면 여기를 눌러 앱 정보로 간 뒤, 오른쪽 위 점 세 개에서 '제한된 설정 허용'을 고르고 다시 켜 주세요.", fontSize = 13.sp, lineHeight = 19.sp, color = cs.onSurfaceVariant, modifier = Modifier.clickable { detail() }.padding(horizontal = 6.dp))
            }
            if (server == null) Notice("AI 서버를 넣어 주세요", "주소와 모델만 넣으면 돼요.", "서버 넣기") { open(Page.SERVER) }
            if (!mic) Notice("마이크를 쓸 수 없어요", "허용하면 말로 시킬 수 있어요.", "허용하러 가기") { detail() }
            if (!battery) Notice("폰이 딸깍을 끌 수 있어요", "절전에서 빼 두면 꺼지지 않아요.", "절전에서 빼기") { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, me)) }
        }

        Group("움직임") {
            Item(R.drawable.ic_s_speed, "누르는 속도", listOf("누를 곳을 0.6초 보여 주고 눌러요", "누를 곳을 0.3초 보여 주고 눌러요", "누를 곳을 바로 눌러요")[speed])
            Choice(listOf("신중", "보통", "빠름"), speed, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) { speed = it; app.prefs.actionSpeed = it }
            Line()
            val code = remember(tick, codeOpen) { app.prefs.unlockCode }
            Item(R.drawable.ic_s_lock, "잠겨 있어도 하기", if (!unlock) "잠금을 풀어 주시면 해요" else if (code.isEmpty()) "여기를 눌러 잠금 코드를 넣어 주세요" else if (code.startsWith("P:")) "패턴으로 풀어요" else "PIN·비밀번호로 풀어요",
                onClick = { if (unlock) codeOpen = !codeOpen }) { Switch(unlock, { unlock = it; app.prefs.unlockEnabled = it; codeOpen = it && code.isEmpty() }) }
            if (unlock && codeOpen) Column(Modifier.padding(start = 17.dp, end = 17.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { UnlockCode(app) }
        }

        Group("말하기와 듣기") {
            var speak by remember { mutableStateOf(app.prefs.speakResults) }
            Item(R.drawable.ic_s_talk, "결과와 질문 읽어 주기", if (speak) "읽는 중에 말하면 멈추고 들어요" else "글로만 보여 줘요") { Switch(speak, { speak = it; app.prefs.speakResults = it }) }
            Line()
            var net by remember { mutableStateOf(app.prefs.sttOnline) }
            Item(R.drawable.ic_s_mic, "알아듣기", if (net) "시끄러운 곳에서 더 잘 들어요. 목소리가 구글로 가요" else "인터넷 없이 폰 안에서만 들어요")
            Choice(listOf("정확하게", "폰 안에서만"), if (net) 0 else 1, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) { net = it == 0; app.prefs.sttOnline = net }
            Line()
            val secs = listOf(0, 3, 5, 10, 20)
            var after by remember { mutableIntStateOf(app.prefs.afterDoneSec) }
            Item(R.drawable.ic_s_ear, "끝난 뒤 더 듣기", if (after == 0) "끝나면 바로 꺼져요" else "이어서 말할 수 있어요")
            Choice(secs.map { if (it == 0) "안 함" else "${it}초" }, secs.indexOf(after), Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) { after = secs[it]; app.prefs.afterDoneSec = after }
            Line()
            Item(R.drawable.ic_s_side, "측면 버튼으로 부르기", "디지털 어시스턴트를 딸깍으로 고르면, 길게 눌러 바로 들어요", arrow = true, onClick = { runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) } })
        }

        Group("누르기 전에 확인") {
            Item(R.drawable.ic_s_ban, "손대지 않을 앱", "열거나 누르지 않아요", "${app.prefs.blockedApps.size}개", true, onClick = { open(Page.BLOCKED) })
            Line()
            Item(R.drawable.ic_s_ask, "늘 확인받을 앱", "누를 때마다 물어봐요", "${app.prefs.confirmApps.size}개", true, onClick = { open(Page.CONFIRM) })
            Line()
            Item(R.drawable.ic_s_word, "늘 확인받을 낱말", "이 글자가 있는 버튼은 물어봐요", "${app.prefs.keywords.size}개", true, onClick = { open(Page.KEYWORDS) })
        }
        Text(com.johun.ddalkkak.agent.Phrase.keep("보내기, 결제, 로그인, 초기화처럼 되돌리기 어려운 건 따로 적지 않아도 늘 물어봐요."), fontSize = 13.sp, lineHeight = 19.sp, color = cs.onSurfaceVariant, modifier = Modifier.padding(horizontal = 6.dp).offset(y = (-8).dp))

        Group("AI와 앱") {
            Item(R.drawable.ic_s_ai, "AI 서버", server?.model?.ifBlank { "모델을 골라 주세요" } ?: "아직 없어요", arrow = true, onClick = { open(Page.SERVER) })
            Line()
            var sure by remember { mutableStateOf(false) }
            LaunchedEffect(sure) { if (sure) { kotlinx.coroutines.delay(4000); sure = false } }
            Item(R.drawable.ic_s_trash, if (sure) "한 번 더 누르면 지워요" else "기록 모두 지우기", tint = if (sure) cs.error else cs.primary, onClick = { if (sure) { app.store.clear(); sure = false } else sure = true })
            Line()
            VersionRow()
        }
    }
}

/** 서버: ① 주소 ② 키 ③ 모델(불러오기) · 연결 확인. 헤더·이미지는 고급에. */
@Composable
private fun Server(app: App, done: () -> Unit) {
    val scope = rememberCoroutineScope()
    var p by remember { mutableStateOf(app.prefs.server() ?: Profile()) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var note by remember { mutableStateOf("") }
    var test by remember { mutableStateOf("") }
    var pick by remember { mutableStateOf(false) }
    var adv by remember { mutableStateOf(p.headers.isNotEmpty()) }
    val fetch = {
        note = "모델 목록 받는 중…"
        scope.launch {
            runCatching { RemoteApiEngine.listModels(p) }
                .onSuccess { models = it; note = if (it.isEmpty()) "모델이 없어요" else "${it.size}개"; if (p.model.isBlank() && it.isNotEmpty()) p = p.copy(model = it.first()) }
                .onFailure { models = emptyList(); note = "받지 못함: ${it.message?.take(80)}" }
        }
    }
    LaunchedEffect(Unit) { if (p.baseUrl.isNotBlank()) fetch() }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("① 서버 주소", fontWeight = FontWeight.Bold)
        OutlinedTextField(p.baseUrl, { p = p.copy(baseUrl = it.trim()) }, Modifier.fillMaxWidth(), placeholder = { Text("https://내서버/v1") }, singleLine = true)
        if (RemoteApiEngine.insecureHttp(p.baseUrl)) Text("⚠ 공개 주소에 암호화 없는 http 예요. 키가 있으면 보내지 않으니 https 로 바꿔 주세요(집·사설·Tailscale 주소는 http 그대로 돼요).",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
        Text("② API 키 (없으면 비워 두세요)", fontWeight = FontWeight.Bold)
        OutlinedTextField(p.apiKey, { p = p.copy(apiKey = it.trim()) }, Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation())
        Text("③ 모델", fontWeight = FontWeight.Bold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                OutlinedButton(onClick = { pick = true }, enabled = models.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                    Text(p.model.ifBlank { if (models.isEmpty()) "주소를 넣고 '불러오기'" else "모델 고르기" }, maxLines = 1)
                }
                DropdownMenu(pick, { pick = false }) { models.forEach { m -> DropdownMenuItem(text = { Text(m) }, onClick = { p = p.copy(model = m); pick = false }) } }
            }
            TextButton(onClick = { fetch() }, enabled = p.baseUrl.isNotBlank()) { Text("불러오기") }
        }
        if (note.isNotBlank()) Text(note, fontSize = 12.sp)
        TextButton(onClick = { adv = !adv }) { Text(if (adv) "고급 접기 ▴" else "고급(헤더·이미지) ▾") }
        if (adv) {
            p.headers.forEachIndexed { i, h ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(h.name, { v -> p = p.copy(headers = p.headers.toMutableList().also { it[i] = h.copy(name = v) }) }, Modifier.weight(1f), label = { Text("헤더 이름") }, singleLine = true)
                    OutlinedTextField(h.value, { v -> p = p.copy(headers = p.headers.toMutableList().also { it[i] = h.copy(value = v) }) }, Modifier.weight(1f).padding(start = 4.dp),
                        label = { Text("값") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                    IconButton(onClick = { p = p.copy(headers = p.headers.filterIndexed { k, _ -> k != i }) }) { Icon(Icons.Default.Delete, "헤더 삭제") }
                }
            }
            TextButton(onClick = { p = p.copy(headers = p.headers + Header("", "")) }) { Text("+ 헤더 추가") }
            Row(verticalAlignment = Alignment.CenterVertically) { Switch(p.vision, { p = p.copy(vision = it) }); Text(" 글자가 적은 화면은 이미지도 보내기", fontSize = 13.sp) }
        }
        Row {
            FilledTonalButton(onClick = { test = "연결 확인 중…"; scope.launch { test = RemoteApiEngine.test(p) } }, enabled = p.baseUrl.isNotBlank()) { Text("연결 확인") }
            Spacer(Modifier.width(8.dp))
            Button(onClick = { app.prefs.setServer(p); done() }, enabled = p.baseUrl.isNotBlank() && p.model.isNotBlank()) { Text("저장") }
        }
        if (test.isNotBlank()) Text(test, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    }
}

@Composable
private fun Apps(app: App, blocked: Boolean) {
    val ctx = LocalContext.current
    val all = remember { AppResolver.installed(ctx) }
    var q by remember { mutableStateOf("") }
    var set by remember { mutableStateOf(if (blocked) app.prefs.blockedApps else app.prefs.confirmApps) }
    Column {
        Text(if (blocked) "AI 가 열거나 조작하지 못하게 막아요(은행 앱 등)." else "이 앱에서 누르기·입력할 때마다 확인을 받아요.", fontSize = 12.sp)
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), placeholder = { Text("앱 검색") })
        LazyColumn {
            items(all.filter { q.isBlank() || it.label.contains(q, true) }, key = { it.pkg }) { a ->
                Row(Modifier.fillMaxWidth().clickable {
                    set = if (a.pkg in set) set - a.pkg else set + a.pkg
                    if (blocked) app.prefs.blockedApps = set else app.prefs.confirmApps = set
                }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(a.pkg in set, null)
                    Text(a.label)
                }
            }
        }
    }
}

@Composable
private fun Keywords(app: App) {
    var text by remember { mutableStateOf(app.prefs.keywords.joinToString("\n")) }
    Column {
        Text("승인받을 동작인지는 AI 가 판단해요. 그와 상관없이 늘 물어볼 버튼 글자를 한 줄에 하나씩 적으세요.", fontSize = 13.sp)
        OutlinedTextField(text, { text = it; app.prefs.keywords = it.lines() }, Modifier.fillMaxWidth().height(320.dp))
    }
}

/** 잠금 풀기 코드: PIN·비밀번호 또는 패턴(두 번 그려 맞으면 저장). 이 폰 안에만 암호화해 둔다. */
@Composable
private fun UnlockCode(app: App) {
    val saved = remember { app.prefs.unlockCode }
    var pattern by remember { mutableStateOf(saved.startsWith("P:")) }
    var code by remember { mutableStateOf("") }
    var first by remember { mutableStateOf<List<Int>?>(null) }
    var msg by remember { mutableStateOf(if (saved.isEmpty()) "" else if (saved.startsWith("P:")) "패턴 저장돼 있음" else "PIN·비밀번호 저장돼 있음") }
    Text("화면이 잠기면 켜고 이걸로 풀어요. 이 폰 안에만 암호화해 두고 AI·서버·기록에는 보내지 않아요.", fontSize = 12.sp)
    // Android 14+: 화면을 켜려면 '화면 켜기' 특별 접근을 사용자가 허용해야 한다(안 하면 꺼진 잠금 화면을 깨우지 못함, 폴드8 실측)
    val ctx = LocalContext.current
    val screenOn = remember { runCatching {
        ctx.getSystemService(android.app.AppOpsManager::class.java).unsafeCheckOpNoThrow("android:turn_screen_on", android.os.Process.myUid(), ctx.packageName) == android.app.AppOpsManager.MODE_ALLOWED
    }.getOrDefault(true) }
    if (!screenOn) {
        Text("⚠ '화면 켜기'를 허용해야 꺼진 잠금 화면을 켜서 풀 수 있어요", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
        TextButton(onClick = {
            runCatching { ctx.startActivity(Intent("android.settings.TURN_SCREEN_ON_SETTINGS", Uri.parse("package:${ctx.packageName}"))) }
                .recoverCatching { ctx.startActivity(Intent("android.settings.TURN_SCREEN_ON_SETTINGS")) }
        }, contentPadding = PaddingValues(0.dp)) { Text("화면 켜기 허용하기 ›") }
    }
    Row { listOf("PIN·비밀번호", "패턴").forEachIndexed { i, l -> FilterChip(pattern == (i == 1), { pattern = i == 1; first = null }, { Text(l) }, Modifier.padding(end = 8.dp)) } }
    if (msg.isNotEmpty()) Text(msg, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
    if (!pattern) OutlinedTextField(code, { code = it; if (it.isNotEmpty()) { app.prefs.unlockCode = it; msg = "PIN·비밀번호 저장됨" } },
        label = { Text("잠금 PIN 또는 비밀번호") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
    else {
        Text(if (first == null) "잠금 패턴을 그려 주세요(점 4개 이상)" else "확인을 위해 한 번 더 그려 주세요", fontSize = 13.sp, fontWeight = FontWeight.Bold)
        PatternPad { cells ->
            when {
                cells.size < 4 -> msg = "점을 4개 이상 이어 주세요"
                first == null -> { first = cells; msg = "" }
                first == cells -> { app.prefs.unlockCode = Pattern.encode(cells); first = null; msg = "패턴 저장됨" }
                else -> { first = null; msg = "두 패턴이 달라요. 처음부터 다시 그려 주세요" }
            }
        }
    }
}

/** 3×3 패턴 칸. 그리는 동안 선을 보여 주고, 손을 떼면 점 순서를 넘긴다(그린 모양은 바로 지운다). */
@Composable
private fun PatternPad(onDone: (List<Int>) -> Unit) {
    var cells by remember { mutableStateOf(listOf<Int>()) }
    var finger by remember { mutableStateOf<Offset?>(null) }
    val color = MaterialTheme.colorScheme.primary
    val dot = MaterialTheme.colorScheme.outline
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(240.dp).pointerInput(Unit) {
            fun cellAt(o: Offset): Int? {
                val step = size.width / 3f
                val c = (o.x / step).toInt(); val r = (o.y / step).toInt()
                if (c !in 0..2 || r !in 0..2) return null
                val cx = step * (c + .5f); val cy = step * (r + .5f)
                return if ((o - Offset(cx, cy)).getDistance() < step * .38f) r * 3 + c + 1 else null
            }
            detectDragGestures(
                onDragStart = { o -> finger = o; cells = cellAt(o)?.let { listOf(it) } ?: emptyList() },
                onDrag = { ch, _ -> finger = ch.position; cellAt(ch.position)?.let { cells = Pattern.add(cells, it) } },
                onDragEnd = { onDone(cells); cells = emptyList(); finger = null },
                onDragCancel = { cells = emptyList(); finger = null })
        }) {
            val step = size.width / 3f
            fun center(c: Int) = Offset(step * ((c - 1) % 3 + .5f), step * ((c - 1) / 3 + .5f))
            cells.zipWithNext().forEach { (a, b) -> drawLine(color, center(a), center(b), strokeWidth = 10f, cap = StrokeCap.Round) }
            if (cells.isNotEmpty()) finger?.let { drawLine(color.copy(alpha = .5f), center(cells.last()), it, strokeWidth = 10f, cap = StrokeCap.Round) }
            for (c in 1..9) drawCircle(if (c in cells) color else dot, radius = if (c in cells) 22f else 12f, center = center(c))
        }
    }
}

/** 버전과 업데이트: 최신 릴리스가 더 새 버전이면 '업데이트'로 받아 바로 설치 */
@Composable
private fun VersionRow() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val mine = remember { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName.orEmpty() }
    var latest by remember { mutableStateOf<Updater.Release?>(null) }
    var state by remember { mutableStateOf("최신 버전 확인 중…") }
    LaunchedEffect(Unit) {
        latest = Updater.latest()
        state = when {
            latest == null -> "최신 버전을 확인하지 못했어요"
            Updater.newer(latest!!.version, mine) -> "새 버전 ${latest!!.version} 이 있어요"
            else -> "최신 버전이에요"
        }
    }
    val installed by Updater.installState.collectAsState()
    Item(R.drawable.ic_s_info, "버전 $mine", installed ?: state)
    val l = latest
    if (l != null && Updater.newer(l.version, mine)) Button(onClick = {
        // 이 앱이 설치를 할 수 있게 허용돼 있어야 한다(처음 한 번)
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")))
            state = "'이 출처 허용'을 켜고 돌아와 다시 눌러 주세요"; return@Button
        }
        scope.launch {
            state = "내려받는 중…"
            Updater.installState.value = null
            runCatching { Updater.download(ctx, l) { p -> state = "내려받는 중 $p%" } }
                .onSuccess { state = "설치 창을 띄워요"; runCatching { Updater.install(ctx, it) }.onFailure { e -> state = "설치하지 못했어요: ${e.message}" } }
                .onFailure { state = "내려받지 못했어요: ${it.message}" }
        }
    }, modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) { Text("${l.version}으로 업데이트") }
}
