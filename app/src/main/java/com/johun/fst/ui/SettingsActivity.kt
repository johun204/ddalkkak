package com.johun.fst.ui

import android.Manifest
import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.work.WorkInfo
import com.johun.fst.App
import com.johun.fst.Header
import com.johun.fst.Prefs
import com.johun.fst.Profile
import com.johun.fst.engine.EngineStatus
import com.johun.fst.engine.Bench
import com.johun.fst.engine.EngineChoice
import com.johun.fst.engine.EngineRouter
import com.johun.fst.engine.ModelCatalog
import com.johun.fst.engine.ModelEntry
import com.johun.fst.engine.NanoGate
import com.johun.fst.engine.RemoteApiEngine
import com.johun.fst.engine.Role
import com.johun.fst.service.AppResolver
import com.johun.fst.service.FstAccessibilityService
import com.johun.fst.service.NotifListener
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NanoGate.activity = WeakReference(this)
        setContent { MaterialTheme(colorScheme = fstColors()) { Surface(Modifier.fillMaxSize()) { SettingsRoot(App.get(this)) { finish() } } } }
    }

    override fun onResume() {
        super.onResume()
        if (NanoGate.wantPip) {
            NanoGate.wantPip = false
            runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(4, 3)).build()) }
        }
    }
}

private enum class Page(val title: String) {
    HOME("설정"), AI("AI 연결"), PROFILES("내 AI 서버"), ENGINES("엔진 세부 설정"), BENCH("엔진 시험"), GATE("Gemini Nano 점검"),
    APPS("앱 고르기"), KEYWORDS("확인받을 버튼 낱말"), GENERAL("동작·기록"), MEMORY("기억"), PERMS("권한")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsRoot(app: App, close: () -> Unit) {
    var page by remember { mutableStateOf(Page.HOME) }
    var appsTab by remember { mutableIntStateOf(0) }
    BackHandler(page != Page.HOME) { page = if (page == Page.PROFILES) Page.AI else Page.HOME }
    Scaffold(topBar = {
        TopAppBar(title = { Text(page.title) }, navigationIcon = {
            IconButton(onClick = { if (page == Page.HOME) close() else page = if (page == Page.PROFILES) Page.AI else Page.HOME }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "뒤로") }
        })
    }) { pad ->
        Box(Modifier.padding(pad).fillMaxSize().padding(horizontal = 16.dp)) {
            when (page) {
                Page.HOME -> Home(app, open = { page = it }, openApps = { appsTab = it; page = Page.APPS })
                Page.AI -> AiPage(app) { page = Page.PROFILES }
                Page.PROFILES -> Profiles(app)
                Page.ENGINES -> Engines(app)
                Page.BENCH -> BenchPage(app)
                Page.GATE -> Gate(app)
                Page.APPS -> Apps(app, appsTab)
                Page.KEYWORDS -> Keywords(app)
                Page.GENERAL -> General(app)
                Page.MEMORY -> MemoryPage(app)
                Page.PERMS -> Perms(app)
            }
        }
    }
}

/** 설정 첫 화면: 맨 위 '시작하기' 점검표, 그 아래 묶음별 항목(지금 값이 바로 보이게). 고급은 접어 둔다. */
@Composable
private fun Home(app: App, open: (Page) -> Unit, openApps: (Int) -> Unit) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1500); tick++ } }
    val a11y by FstAccessibilityService.connected.collectAsState()
    val mic = remember(tick) { ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    var aiReady by remember { mutableStateOf<Boolean?>(null) }
    var aiText by remember { mutableStateOf("") }
    LaunchedEffect(tick / 4) {
        if (app.prefs.aiMode == Prefs.MODE_GEMINI) {
            val st = app.nano.status()
            aiReady = st is EngineStatus.Ready || st is EngineStatus.Blocked
            aiText = "폰 기본 Gemini · " + if (aiReady == true) "준비됨" else EngineRouter.statusText(st)
        } else {
            val p = app.prefs.mainProfile()
            aiReady = p != null && p.model.isNotBlank()
            aiText = p?.let { "내 AI 서버 · ${it.name} · ${it.model.ifBlank { "모델 고르기 필요" }}" } ?: "내 AI 서버 · 서버를 추가해 주세요"
        }
    }
    var advanced by remember { mutableStateOf(false) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item {
            val done = listOf(a11y, aiReady == true).count { it }
            Card(Modifier.fillMaxWidth().padding(vertical = 8.dp), colors = CardDefaults.cardColors(
                if (done == 2) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.primaryContainer)) {
                Column(Modifier.padding(16.dp)) {
                    Text(if (done == 2) "준비 완료 ✓" else "시작하기 · ${done}/2", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(if (done == 2) "측면 버튼·타일·앱의 '말하기'로 부르고 화면을 보며 말하세요." else "아래 두 가지만 하면 바로 쓸 수 있어요.", fontSize = 13.sp)
                    SetupRow("1. 화면 조작 허용", "FST 가 화면을 읽고 누를 수 있게 접근성을 켜요", a11y, "켜기") {
                        ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                    if (!a11y) {
                        // 설치 파일로 받은 앱은 Android 13+ 에서 접근성 스위치가 회색으로 막혀 있다 → 앱 정보에서 먼저 풀어야 함
                        Text("스위치가 회색으로 막혀 있나요? 앱 정보 화면 오른쪽 위 ⋮ → '제한된 설정 허용'을 누른 뒤 다시 '켜기'를 누르세요.",
                            fontSize = 12.sp, modifier = Modifier.padding(start = 28.dp, top = 4.dp))
                        TextButton(onClick = { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))) },
                            modifier = Modifier.padding(start = 20.dp)) { Text("앱 정보 열기") }
                    }
                    SetupRow("2. AI 연결", aiText, aiReady == true, "고르기") { open(Page.AI) }
                    SetupRow("음성 명령(선택)", "말로 시키려면 마이크를 허용해요", mic, "허용") {
                        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
                    }
                }
            }
        }
        item { SectionTitle("AI") }
        item { NavRow("AI 연결", aiText) { open(Page.AI) } }
        item { SectionTitle("안전") }
        item { NavRow("손대지 않을 앱", "AI 가 열거나 누르지 못해요 · ${app.prefs.blockedApps.size}개") { openApps(0) } }
        item { NavRow("확인받을 앱", "이 앱에서는 누를 때마다 물어봐요 · ${app.prefs.confirmApps.size}개") { openApps(1) } }
        item { NavRow("항상 확인할 낱말", "보낼지·결제할지 같은 승인은 AI 가 판단해요. 여기 적은 낱말은 늘 물어봐요 · ${app.prefs.keywords.size}개") { open(Page.KEYWORDS) } }
        item { SectionTitle("사용 편의") }
        item { NavRow("빠르게 다시 실행", if (app.prefs.replayRoutes) "성공했던 작업은 AI 없이 · ${app.routes.all().size}개 저장됨" else "끔") { open(Page.GENERAL) } }
        item { NavRow("동작 속도", listOf("신중", "보통", "빠름")[app.prefs.actionSpeed] + " · 누르기 전 표시 ${app.prefs.pointDelayMs / 1000.0}초") { open(Page.GENERAL) } }
        item { NavRow("대화 기록 보관", if (app.prefs.autoDelete) "${app.prefs.autoDeleteDays}일 뒤 자동 삭제" else "지우지 않음") { open(Page.GENERAL) } }
        item { NavRow("기억", "'기억해'라고 한 것과 자주 가는 경로 · ${app.memory.all().size}개") { open(Page.MEMORY) } }
        item { NavRow("권한 점검", "접근성·알림·마이크·배터리") { open(Page.PERMS) } }
        item {
            TextButton(onClick = { advanced = !advanced }, Modifier.padding(top = 8.dp)) { Text(if (advanced) "고급 설정 접기 ▴" else "고급 설정 ▾") }
        }
        if (advanced) {
            item { NavRow("엔진 세부 설정", "역할별 엔진 · 허깅페이스 폰 안 모델(고급 사용자)") { open(Page.ENGINES) } }
            item { NavRow("엔진 시험", "화면 5장으로 엔진별 정답률·시간") { open(Page.BENCH) } }
            item { NavRow("Gemini Nano 점검", "상태·백그라운드 제한·한국어 시험") { open(Page.GATE) } }
            item { NavRow("알림 읽기에서 뺄 앱", "${app.prefs.notifExcludedApps.size}개") { openApps(2) } }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun SectionTitle(t: String) = Text(t, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 13.sp,
    modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))

@Composable
private fun NavRow(title: String, sub: String, onClick: () -> Unit) {
    ListItem(headlineContent = { Text(title) }, supportingContent = { Text(sub, fontSize = 12.sp, maxLines = 2) },
        trailingContent = { Text("›", fontSize = 20.sp) }, modifier = Modifier.clickable(onClick = onClick))
}

@Composable
private fun SetupRow(title: String, sub: String, ok: Boolean, action: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (ok) "✅" else "⬜", fontSize = 18.sp)
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) { Text(title, fontWeight = FontWeight.Bold); Text(sub, fontSize = 12.sp, maxLines = 2) }
        if (!ok) FilledTonalButton(onClick = onClick) { Text(action) }
    }
}

/** AI 연결 방식 고르기: 폰 기본 Gemini(설정 없음) / 내 AI 서버. 고른 쪽만 필요한 것을 보여 준다. */
@Composable
private fun AiPage(app: App, openServers: () -> Unit) {
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(app.prefs.aiMode) }
    var nano by remember { mutableStateOf<EngineStatus?>(null) }
    var progress by remember { mutableStateOf("") }
    LaunchedEffect(mode) { nano = app.nano.status() }
    val profile = remember(mode) { app.prefs.mainProfile() }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("FST 가 생각할 때 쓸 AI 를 골라 주세요.", fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
        ModeCard(mode == Prefs.MODE_GEMINI, "폰 기본 Gemini", "설정할 것 없음 · 무료 · 인터넷 서버 불필요",
            "폰에 들어 있는 Gemini Nano 로 동작해요. 간단한 조작에 알맞고, 복잡한 일은 서툴 수 있어요. 작업 중에는 FST 창이 작게(PiP) 떠 있어야 해요.") {
            mode = Prefs.MODE_GEMINI; app.prefs.aiMode = mode
        }
        if (mode == Prefs.MODE_GEMINI) {
            when (val st = nano) {
                null -> Text("확인 중…")
                is EngineStatus.Ready, is EngineStatus.Blocked -> Text("✅ 이 폰에서 쓸 수 있어요", fontWeight = FontWeight.Bold)
                is EngineStatus.NeedsDownload, is EngineStatus.Downloading -> Column {
                    Text("처음 한 번 모델을 내려받아야 해요(와이파이 권장).")
                    Button(onClick = { scope.launch {
                        progress = "내려받는 중…"
                        progress = runCatching { app.nano.prepare { progress = "내려받는 중 ${(it * 100).toInt()}%" }; "준비됨" }.getOrElse { "실패: ${it.message}" }
                        nano = app.nano.status()
                    } }) { Text("Gemini 모델 내려받기") }
                    if (progress.isNotBlank()) Text(progress, fontSize = 13.sp)
                }
                is EngineStatus.Unsupported -> Text("⚠ 이 폰은 Gemini Nano 를 지원하지 않아요. '내 AI 서버'를 골라 주세요.", color = MaterialTheme.colorScheme.error)
            }
        }
        ModeCard(mode == Prefs.MODE_SERVER, "내 AI 서버", "더 똑똑하고 빠름 · 서버 주소 필요",
            "맥미니 같은 OpenAI 호환 서버를 연결해요. 주소와 키를 넣으면 모델 목록을 자동으로 불러와요.") {
            mode = Prefs.MODE_SERVER; app.prefs.aiMode = mode
        }
        if (mode == Prefs.MODE_SERVER) {
            Text(profile?.let { "연결됨: ${it.name} · ${it.model.ifBlank { "모델을 골라 주세요" }}" } ?: "아직 연결된 서버가 없어요.", fontSize = 14.sp)
            Button(onClick = openServers) { Text(if (profile == null) "서버 추가하기" else "서버 관리·연결 테스트") }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ModeCard(selected: Boolean, title: String, tagline: String, desc: String, onClick: () -> Unit) {
    OutlinedCard(onClick = onClick, Modifier.fillMaxWidth(),
        border = androidx.compose.foundation.BorderStroke(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            RadioButton(selected, onClick)
            Column(Modifier.padding(start = 8.dp)) {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text(tagline, color = MaterialTheme.colorScheme.primary, fontSize = 13.sp)
                Text(desc, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
private fun Profiles(app: App) {
    var list by remember { mutableStateOf(app.prefs.profiles) }
    var mainId by remember { mutableStateOf(app.prefs.mainProfile()?.id) }
    var screenId by remember { mutableStateOf(app.prefs.screenProfile()?.id) }
    var edit by remember { mutableStateOf<Profile?>(null) }
    var test by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var split by remember { mutableStateOf(mainId != screenId) }
    LaunchedEffect(Unit) { if (list.isEmpty()) edit = Profile(name = "", baseUrl = "", model = "") } // 처음이면 바로 추가 창
    LazyColumn {
        item { Text("쓸 서버를 고르세요. 처음이면 '서버 추가'를 눌러 주소와 키만 넣으면 돼요.", fontSize = 13.sp) }
        items(list, key = { it.id }) { p ->
            Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text("${p.name} · ${p.model.ifBlank { "모델 미선택" }}", fontWeight = FontWeight.Bold)
                    Text(p.baseUrl, fontSize = 12.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!split) {
                            RadioButton(mainId == p.id, { mainId = p.id; screenId = p.id; app.prefs.mainProfileId = p.id; app.prefs.screenProfileId = p.id }); Text("사용", fontSize = 13.sp)
                        } else {
                            RadioButton(mainId == p.id, { mainId = p.id; app.prefs.mainProfileId = p.id }); Text("대화", fontSize = 13.sp)
                            RadioButton(screenId == p.id, { screenId = p.id; app.prefs.screenProfileId = p.id }); Text("화면", fontSize = 13.sp)
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { edit = p }) { Text("편집") }
                        TextButton(onClick = { test = "${p.name} 테스트 중…"; scope.launch { test = "${p.name}\n" + RemoteApiEngine.test(p) } }) { Text("연결 테스트") }
                        IconButton(onClick = { list = list - p; app.prefs.profiles = list }) { Icon(Icons.Default.Delete, "삭제") }
                    }
                }
            }
        }
        item {
            Button(onClick = { edit = Profile(name = "", baseUrl = "", model = "") }) { Text("서버 추가") }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                Switch(split, { split = it; if (!it) { screenId = mainId; app.prefs.screenProfileId = mainId } })
                Text(" 대화용·화면 조작용 서버를 따로 고르기(고급)", fontSize = 13.sp)
            }
            if (test.isNotBlank()) Text(test, Modifier.padding(top = 12.dp), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
        }
    }
    edit?.let { p0 ->
        var p by remember(p0.id) { mutableStateOf(p0) }
        var models by remember(p0.id) { mutableStateOf<List<String>>(emptyList()) }
        var modelNote by remember(p0.id) { mutableStateOf("") }
        var pick by remember { mutableStateOf(false) }
        var dialogTest by remember(p0.id) { mutableStateOf("") }
        val fetch = {
            modelNote = "모델 목록 받는 중…"
            scope.launch {
                runCatching { RemoteApiEngine.listModels(p) }
                    .onSuccess { models = it; modelNote = if (it.isEmpty()) "모델이 없어요" else "${it.size}개"; if (p.model.isBlank() && it.isNotEmpty()) p = p.copy(model = it.first()) }
                    .onFailure { models = emptyList(); modelNote = "받지 못함: ${it.message?.take(80)}" }
            }
        }
        LaunchedEffect(p0.id) { if (p.baseUrl.isNotBlank()) fetch() }
        AlertDialog(onDismissRequest = { edit = null }, confirmButton = {
            TextButton(enabled = p.baseUrl.isNotBlank() && p.model.isNotBlank(), onClick = {
                val saved = p.copy(name = p.name.ifBlank { runCatching { Uri.parse(p.baseUrl).host }.getOrNull() ?: "내 서버" })
                list = list.filter { it.id != saved.id } + saved; app.prefs.profiles = list
                if (mainId == null) { mainId = saved.id; screenId = saved.id; app.prefs.mainProfileId = saved.id; app.prefs.screenProfileId = saved.id }
                app.prefs.aiMode = Prefs.MODE_SERVER
                edit = null
            }) { Text("저장") }
        }, dismissButton = { TextButton(onClick = { edit = null }) { Text("취소") } }, title = { Text(if (p0.baseUrl.isBlank()) "서버 추가" else "서버 편집") }, text = {
            var adv by remember(p0.id) { mutableStateOf(p0.headers.isNotEmpty()) }
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("① 서버 주소", fontWeight = FontWeight.Bold)
                OutlinedTextField(p.baseUrl, { p = p.copy(baseUrl = it.trim()) }, placeholder = { Text("https://내서버/v1") }, singleLine = true)
                Text("② API 키 (없으면 비워 두세요)", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                OutlinedTextField(p.apiKey, { p = p.copy(apiKey = it.trim()) }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                Text("③ 모델", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        OutlinedButton(onClick = { pick = true }, enabled = models.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                            Text(p.model.ifBlank { if (models.isEmpty()) "주소를 넣고 '불러오기'" else "모델 고르기" }, maxLines = 1)
                        }
                        DropdownMenu(pick, { pick = false }) {
                            models.forEach { m -> DropdownMenuItem(text = { Text(m) }, onClick = { p = p.copy(model = m); pick = false }) }
                        }
                    }
                    TextButton(onClick = { fetch() }, enabled = p.baseUrl.isNotBlank()) { Text("불러오기") }
                }
                if (modelNote.isNotBlank()) Text(modelNote, fontSize = 12.sp)
                FilledTonalButton(onClick = { dialogTest = "연결 확인 중…"; scope.launch { dialogTest = RemoteApiEngine.test(p) } },
                    enabled = p.baseUrl.isNotBlank(), modifier = Modifier.padding(top = 8.dp)) { Text("연결 확인") }
                if (dialogTest.isNotBlank()) Text(dialogTest, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                TextButton(onClick = { adv = !adv }, Modifier.padding(top = 4.dp)) { Text(if (adv) "고급 접기 ▴" else "고급(이름·헤더·이미지) ▾") }
                if (adv) {
                    OutlinedTextField(p.name, { p = p.copy(name = it) }, label = { Text("이름") }, singleLine = true)
                    Text("커스텀 헤더(서버가 요구할 때만)", fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                    p.headers.forEachIndexed { i, h ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(h.name, { v -> p = p.copy(headers = p.headers.toMutableList().also { it[i] = h.copy(name = v) }) }, Modifier.weight(1f), label = { Text("이름") }, singleLine = true)
                            OutlinedTextField(h.value, { v -> p = p.copy(headers = p.headers.toMutableList().also { it[i] = h.copy(value = v) }) }, Modifier.weight(1f).padding(start = 4.dp),
                                label = { Text("값") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                            IconButton(onClick = { p = p.copy(headers = p.headers.filterIndexed { k, _ -> k != i }) }) { Icon(Icons.Default.Delete, "헤더 삭제") }
                        }
                    }
                    TextButton(onClick = { p = p.copy(headers = p.headers + Header("", "")) }) { Text("+ 헤더 추가") }
                    Row(verticalAlignment = Alignment.CenterVertically) { Switch(p.vision, { p = p.copy(vision = it) }); Text(" 화면 이미지도 보내기(모델이 이미지를 볼 수 있을 때)", fontSize = 13.sp) }
                }
                if (dialogTest.isNotBlank()) Text(dialogTest, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }
        })
    }
}

@Composable
private fun Engines(app: App) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var nano by remember { mutableStateOf("확인 중…") }
    var nanoImage by remember { mutableStateOf(ctx.getSharedPreferences("fst", 0).getBoolean("nanoImage", false)) }
    var wifi by remember { mutableStateOf(app.prefs.wifiOnlyDownloads) }
    LaunchedEffect(Unit) { nano = EngineRouter.statusText(app.nano.status()) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Text("역할별 엔진", fontWeight = FontWeight.Bold)
        Role.entries.forEach { role ->
            var choice by remember { mutableStateOf(app.prefs.engineChoice(role)) }
            var open by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(role.label, Modifier.weight(1f))
                Box {
                    OutlinedButton(onClick = { open = true }) { Text(choice.label) }
                    DropdownMenu(open, { open = false }) {
                        EngineChoice.entries.filter { it != EngineChoice.NANO_ONLY }.forEach { c -> DropdownMenuItem(text = { Text(c.label) }, onClick = { choice = c; app.prefs.setEngineChoice(role, c); open = false }) }
                    }
                }
            }
        }
        Text("자동: 원격 → 요소 목록이 충분하면 Gemini Nano(글, FST 창이 보일 때만). 폰 안 모델은 느려서(폴드8 실측 단계당 15~22초) 자동에서 빠지고 직접 고를 때만 써요. 발열이 심하면 폰 안 엔진을 끄고, 배터리 15% 미만이면 폰 안 모델을 건너뛰어요. 한 단계 15초 제한, 실패한 엔진은 30초 쉬어요.", fontSize = 12.sp)
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Text("Gemini Nano (AICore 관리)", fontWeight = FontWeight.Bold)
        Text(nano)
        Row {
            TextButton(onClick = { scope.launch { nano = runCatching { app.nano.prepare { nano = "내려받는 중 ${(it * 100).toInt()}%" }; "준비됨" }.getOrElse { "실패: ${it.message}" } } }) { Text("내려받기·준비") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(nanoImage, { nanoImage = it; ctx.getSharedPreferences("fst", 0).edit().putBoolean("nanoImage", it).apply() })
            Text(" Nano 이미지 입력(실험)")
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Text("폰 안 모델 · 고급 사용자 기능", fontWeight = FontWeight.Bold)
        Text("허깅페이스 GGUF 모델을 폰에 내려받아 인터넷 없이 쓰는 실험 기능이에요. 느리고(단계당 15초 이상) 용량이 커서(1~2GB) " +
            "보통은 필요 없어요. FST 의 기본은 'AI 연결'에서 고르는 폰 기본 Gemini 나 내 AI 서버예요.", fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) { Switch(wifi, { wifi = it; app.prefs.wifiOnlyDownloads = it }); Text(" 와이파이에서만 내려받기") }
        val ctx = LocalContext.current
        var models by remember { mutableStateOf(ModelCatalog.all(ctx)) }
        var active by remember { mutableStateOf(ModelCatalog.activeId(ctx)) }
        models.forEach { m ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(active == m.id, { active = m.id; ModelCatalog.setActive(ctx, m.id); app.localVlm.release() })
                Text("이 모델 사용", fontSize = 13.sp)
                if (m !in ModelCatalog.builtIn) TextButton(onClick = { ModelCatalog.removeCustom(ctx, m); models = ModelCatalog.all(ctx); active = ModelCatalog.activeId(ctx) }) { Text("목록에서 빼기") }
            }
            ModelRow(app, m, wifi)
        }
        CustomModelAdder { models = ModelCatalog.all(ctx) }
    }
}

/** 허깅페이스 저장소를 직접 입력해 모델 추가(앱에 넣어 둔 모델이 나중에 내려받기 안 될 때를 대비). */
@Composable
private fun CustomModelAdder(onAdded: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var repo by remember { mutableStateOf("") }
    var files by remember { mutableStateOf<List<ModelCatalog.HfFile>>(emptyList()) }
    var license by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var model by remember { mutableStateOf<ModelCatalog.HfFile?>(null) }
    var mmproj by remember { mutableStateOf<ModelCatalog.HfFile?>(null) }
    if (!open) { TextButton(onClick = { open = true }) { Text("+ 허깅페이스 모델 직접 추가") }; return }
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text("허깅페이스 모델 직접 추가", fontWeight = FontWeight.Bold)
            Text("저장소 이름을 넣고 파일을 불러와 '모델 파일'과 '이미지 처리 파일(mmproj)'을 고르세요. 크기와 SHA-256 은 자동으로 확인해요.", fontSize = 12.sp)
            OutlinedTextField(repo, { repo = it }, placeholder = { Text("예: Qwen/Qwen3-VL-2B-Instruct-GGUF") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            TextButton(enabled = repo.isNotBlank(), onClick = { note = "불러오는 중…"; scope.launch {
                runCatching { ModelCatalog.listRepo(repo) }.onSuccess { (f, lic) ->
                    files = f; license = lic
                    model = f.filterNot { it.path.contains("mmproj", true) }.minByOrNull { it.bytes }
                    mmproj = f.filter { it.path.contains("mmproj", true) }.minByOrNull { it.bytes }
                    note = if (f.isEmpty()) "GGUF 파일이 없어요" else "파일 ${f.size}개 · 라이선스 ${lic.ifBlank { "표시 없음" }}"
                }.onFailure { note = "실패: ${it.message}" }
            } }) { Text("파일 불러오기") }
            if (note.isNotBlank()) Text(note, fontSize = 12.sp)
            if (files.isNotEmpty()) {
                FilePick("모델 파일", files.filterNot { it.path.contains("mmproj", true) }, model) { model = it }
                FilePick("이미지 처리 파일(mmproj)", files.filter { it.path.contains("mmproj", true) }, mmproj) { mmproj = it }
                Row {
                    Button(enabled = model != null && mmproj != null, onClick = {
                        ModelCatalog.addCustom(ctx, ModelCatalog.customEntry(repo, model!!, mmproj!!, license))
                        onAdded(); open = false; files = emptyList(); repo = ""; note = ""
                    }) { Text("목록에 추가") }
                    TextButton(onClick = { open = false }) { Text("닫기") }
                }
            }
        }
    }
}

@Composable
private fun FilePick(label: String, options: List<ModelCatalog.HfFile>, sel: ModelCatalog.HfFile?, onPick: (ModelCatalog.HfFile) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Text(label, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
    Box {
        OutlinedButton(onClick = { open = true }, enabled = options.isNotEmpty()) {
            Text(sel?.let { "${it.path.substringAfterLast('/')} · ${"%.2f".format(it.bytes / 1e9)}GB" } ?: if (options.isEmpty()) "없음" else "고르기", maxLines = 1)
        }
        DropdownMenu(open, { open = false }) {
            options.forEach { f -> DropdownMenuItem(text = { Text("${f.path.substringAfterLast('/')} · ${"%.2f".format(f.bytes / 1e9)}GB") }, onClick = { onPick(f); open = false }) }
        }
    }
}

@Composable
private fun ModelRow(app: App, m: ModelEntry, wifi: Boolean) {
    val ctx = LocalContext.current
    val infos by ModelCatalog.workInfo(ctx, m).collectAsState(initial = emptyList())
    val w = infos.firstOrNull()
    var tick by remember { mutableIntStateOf(0) }
    val installed = remember(tick, w?.state) { ModelCatalog.installed(ctx, m) }
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(m.name, fontWeight = FontWeight.Bold)
            Text("용도: ${m.use}", fontSize = 12.sp)
            Text("라이선스: ${m.license}${if (m.nonCommercial) " (비상업 전용)" else ""} · 용량 ${"%.2f".format(m.totalBytes / 1e9)}GB · SHA-256 확인", fontSize = 12.sp)
            Text("좌표 형식: 0~${m.coordScale} 상대 좌표(모델 카드 cookbook 기준)", fontSize = 12.sp)
            val state = when {
                installed -> "설치됨"
                w?.state == WorkInfo.State.RUNNING -> "내려받는 중 ${((w.progress.getFloat("p", 0f)) * 100).toInt()}%" + if (w.progress.getBoolean("verify", false)) " · 확인 중" else ""
                w?.state == WorkInfo.State.ENQUEUED -> "대기 중(${if (wifi) "와이파이 연결" else "네트워크"} 기다림, 30초마다 다시 시도)"
                w?.state == WorkInfo.State.FAILED -> "실패: ${w.outputData.getString("error") ?: ""}"
                ModelCatalog.partialBytes(ctx, m) > 0 -> "일부 받음 ${"%.0f".format(ModelCatalog.partialBytes(ctx, m) / 1e6)}MB (이어받기 가능)"
                else -> "설치 안 됨"
            }
            Text(state, fontSize = 13.sp)
            Row {
                if (!installed && w?.state != WorkInfo.State.RUNNING && w?.state != WorkInfo.State.ENQUEUED)
                    TextButton(onClick = { ModelCatalog.download(ctx, m, wifi) }) { Text("내려받기") }
                if (w?.state == WorkInfo.State.RUNNING || w?.state == WorkInfo.State.ENQUEUED) TextButton(onClick = { ModelCatalog.cancel(ctx, m) }) { Text("멈추기") }
                TextButton(onClick = { app.localVlm.release(); ModelCatalog.cancel(ctx, m); ModelCatalog.delete(ctx, m); tick++ }) { Text("삭제") }
            }
        }
    }
}

@Composable
private fun BenchPage(app: App) {
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf("") }
    var result by remember { mutableStateOf(app.prefs.benchResult) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Text("앱에 넣은 화면 5장(설정, 카카오톡 대화, 웹 검색 결과, 목록 스크롤, 접근성 트리 빈약 화면)으로 엔진마다 정답률과 걸린 시간을 잽니다. 이 결과를 보고 '자동' 대신 역할별 엔진을 정하세요.", fontSize = 13.sp)
        Bench.SCREENS.forEach { Text("· ${it.name}: ${it.goal}", fontSize = 12.sp) }
        Button(onClick = {
            scope.launch {
                val rows = Bench.run(app) { progress = it }
                result = rows.joinToString("\n") { r -> if (r.total == 0) "${r.engine}: ${r.note}" else "${r.engine}: ${r.correct}/${r.total} 정답 · 평균 ${r.avgMs}ms${if (r.note.isNotBlank()) " · ${r.note}" else ""}" }
                app.prefs.benchResult = result
                progress = ""
            }
        }, Modifier.padding(vertical = 8.dp)) { Text("엔진 시험 시작") }
        if (progress.isNotBlank()) Text("진행: $progress")
        Text(result, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
    }
}

@Composable
private fun Gate(app: App) {
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf("") }
    var log by remember { mutableStateOf("") }
    var result by remember { mutableStateOf(app.prefs.nanoGate) }
    LaunchedEffect(Unit) { info = NanoGate.info(app) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Text(info, fontFamily = FontFamily.Monospace)
        Text("다른 앱이 앞에 있을 때 세 상태(① 포그라운드 서비스+오버레이만 ② PiP 창 ③ 접근성 서비스만)에서 Nano 를 불러 BACKGROUND_USE_BLOCKED 가 나는지 기록합니다. 시험 중 화면이 홈으로 바뀌었다가 돌아와요.", fontSize = 13.sp)
        Row {
            Button(onClick = { scope.launch {
                val r = NanoGate.background(app) { log = it }
                result = (result.lines().filterNot { it.startsWith("①") || it.startsWith("②") || it.startsWith("③") } + r.lines()).filter { it.isNotBlank() }.joinToString("\n")
                app.prefs.nanoGate = result; log = ""
            } }) { Text("백그라운드 시험") }
            Spacer(Modifier.width(8.dp))
            Button(onClick = { scope.launch {
                val r = NanoGate.koreanPick(app) { log = it }
                result = (result.lines().filterNot { it.startsWith("한국어") } + r).filter { it.isNotBlank() }.joinToString("\n")
                app.prefs.nanoGate = result; log = ""
            } }) { Text("한국어 10회") }
        }
        if (log.isNotBlank()) Text("진행: $log")
        Text(result, fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun Apps(app: App, initialTab: Int = 0) {
    val ctx = LocalContext.current
    val all = remember { AppResolver.installed(ctx) }
    var tab by remember { mutableIntStateOf(initialTab) }
    var q by remember { mutableStateOf("") }
    var blocked by remember { mutableStateOf(app.prefs.blockedApps) }
    var confirm by remember { mutableStateOf(app.prefs.confirmApps) }
    var notif by remember { mutableStateOf(app.prefs.notifExcludedApps) }
    val titles = listOf("손대지 않을 앱", "확인할 앱", "알림 제외 앱")
    Column {
        TabRow(tab) { titles.forEachIndexed { i, t -> Tab(tab == i, { tab = i }, text = { Text(t, fontSize = 13.sp) }) } }
        Text(listOf("AI 가 열거나 조작하지 못하게 막아요(은행 앱 등).", "이 앱에서 누르기·입력할 때마다 확인을 받아요.", "알림 읽기에서 빼요.")[tab], fontSize = 12.sp)
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), placeholder = { Text("앱 검색") })
        LazyColumn {
            items(all.filter { q.isBlank() || it.label.contains(q, true) }, key = { it.pkg }) { a ->
                val set = listOf(blocked, confirm, notif)[tab]
                Row(Modifier.fillMaxWidth().clickable {
                    val n = if (a.pkg in set) set - a.pkg else set + a.pkg
                    when (tab) { 0 -> { blocked = n; app.prefs.blockedApps = n }; 1 -> { confirm = n; app.prefs.confirmApps = n }; else -> { notif = n; app.prefs.notifExcludedApps = n } }
                }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(a.pkg in set, null)
                    Column { Text(a.label); Text(a.pkg, fontSize = 11.sp) }
                }
            }
        }
    }
}

@Composable
private fun Keywords(app: App) {
    var text by remember { mutableStateOf(app.prefs.keywords.joinToString("\n")) }
    Column {
        Text("보내기·결제·삭제처럼 승인받을 동작인지는 AI 가 매 단계 판단해요. 그와 상관없이 늘 물어볼 버튼 낱말이 있으면 한 줄에 하나씩 적으세요(비워 둬도 돼요). 폰 안 작은 모델을 쓸 때와 즉시 명령에는 기본 낱말 규칙(보내기·결제·삭제 등)이 쓰여요.", fontSize = 13.sp)
        OutlinedTextField(text, { text = it; app.prefs.keywords = it.lines() }, Modifier.fillMaxWidth().height(400.dp))
        TextButton(onClick = { app.prefs.keywords = com.johun.fst.agent.Guardrails.DEFAULT_KEYWORDS; text = app.prefs.keywords.joinToString("\n") }) { Text("기본 낱말 모두 넣기") }
    }
}

@Composable
private fun General(app: App) {
    var speed by remember { mutableStateOf(app.prefs.actionSpeed) }
    var auto by remember { mutableStateOf(app.prefs.autoDelete) }
    var days by remember { mutableStateOf(app.prefs.autoDeleteDays.toString()) }
    var replay by remember { mutableStateOf(app.prefs.replayRoutes) }
    var pip by remember { mutableStateOf(app.prefs.pipEnabled) }
    var lean by remember { mutableStateOf(app.prefs.leanImages) }
    var unlock by remember { mutableStateOf(app.prefs.unlockEnabled) }
    var code by remember { mutableStateOf("") }
    val hadCode = remember { app.prefs.unlockCode.isNotEmpty() }
    var routeCount by remember { mutableStateOf(app.routes.all().size) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) { Switch(pip, { pip = it; app.prefs.pipEnabled = it }); Text(" 작업 중 작은 창(PiP)", fontWeight = FontWeight.Bold) }
        Text("작업하는 동안 FST 대화 화면을 작은 창으로 띄워 진행 상황을 보여 줘요. 꺼도 화면 테두리와 배너로 진행이 보여요. 다만 'AI 연결'이 폰 기본 Gemini 면 Gemini 가 FST 창이 보일 때만 동작해서 작은 창이 켜지고, 대화 화면의 'PiP로 이어가기'를 직접 누를 때도 켜져요.", fontSize = 12.sp)
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Text("측면 버튼으로 바로 부르기", fontWeight = FontWeight.Bold)
        Text("'디지털 어시스턴트 앱'을 FST 로 고르면, 측면 버튼 길게(설정 → 유용한 기능 → 측면 버튼에서 '디지털 어시스턴트 깨우기') 등으로 부를 때 앱 화면 없이 바로 듣기 시작해요.", fontSize = 12.sp)
        TextButton(onClick = { runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) } }) { Text("기본 앱 설정 열기") }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) { Switch(replay, { replay = it; app.prefs.replayRoutes = it }); Text(" 성공했던 작업은 빠르게 다시 실행", fontWeight = FontWeight.Bold) }
        Text("같은 일을 다시 시키면 전에 성공한 순서를 AI 없이 바로 실행해요. 단계마다 화면이 그때와 같은지 확인하고, 앱이 바뀌어 다르면 그 자리에서 AI 가 이어받아요. 지금 ${routeCount}개 저장됨.", fontSize = 12.sp)
        if (routeCount > 0) TextButton(onClick = { app.routes.clear(); routeCount = 0 }) { Text("저장된 순서 모두 지우기") }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) { Switch(unlock, { unlock = it; app.prefs.unlockEnabled = it }); Text(" 잠겨 있어도 작업(잠금 풀기)", fontWeight = FontWeight.Bold) }
        Text("작업 중 화면이 꺼지거나 잠기면 화면을 켜고 아래 PIN·비밀번호로 풀고 이어가요. 이 폰 안에만 암호화해 두고 AI·서버·기록에는 절대 보내지 않아요. 패턴 잠금은 지원하지 않아요. 폰을 남이 만질 수 있는 곳에서는 켜지 마세요.", fontSize = 12.sp)
        if (unlock) OutlinedTextField(code, { code = it; if (it.isNotEmpty()) app.prefs.unlockCode = it }, label = { Text(if (hadCode && code.isEmpty()) "저장돼 있음 · 바꾸려면 새로 입력" else "잠금 PIN 또는 비밀번호") },
            singleLine = true, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) { Switch(lean, { lean = it; app.prefs.leanImages = it }); Text(" 이미지 아끼기", fontWeight = FontWeight.Bold) }
        Text("화면 글자 정보가 충분하면 스크린샷을 보내지 않아요(빠르고 데이터·토큰 절약). 아이콘뿐인 화면이나 막혔을 때는 보내요.", fontSize = 12.sp)
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Text("동작 속도", fontWeight = FontWeight.Bold)
        Text("AI 모델 속도와 따로, 누르고 넘기는 빠르기예요. 신중: 누를 곳을 0.6초 보여 준 뒤 누르고 화면이 충분히 자리 잡길 기다려요. 빠름: 바로 누르고 바로 다음으로. 누르기 전 표시 중에 화면을 만지거나 '멈춰'라고 하면 멈춰요.", fontSize = 12.sp)
        Row { listOf("신중", "보통", "빠름").forEachIndexed { i, label ->
            FilterChip(speed == i, { speed = i; app.prefs.actionSpeed = i }, { Text(label) }, Modifier.padding(end = 8.dp))
        } }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) { Switch(auto, { auto = it; app.prefs.autoDelete = it }); Text(" 세션 자동 삭제(조작 기록·스크린샷 포함)") }
        OutlinedTextField(days, { days = it.filter(Char::isDigit); days.toIntOrNull()?.let { d -> app.prefs.autoDeleteDays = d.coerceAtLeast(1) } }, label = { Text("보관 일수") }, enabled = auto)
    }
}

@Composable
private fun MemoryPage(app: App) {
    var items by remember { mutableStateOf(app.memory.all()) }
    LazyColumn {
        item { Text("장기 기억은 '기억해'라고 할 때만, 경로 기억은 성공한 조작에서 앱이 자동으로 저장해요. 합쳐서 약 2천 토큰까지. 비밀번호는 저장하지 않아요.", fontSize = 13.sp) }
        items(items, key = { it.id }) { m ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (m.kind == "fact") "기억 #${m.id}" else "경로 #${m.id} · ${m.app}", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text(m.text, fontSize = 14.sp)
                }
                IconButton(onClick = { app.memory.forget(m.id.toString()); items = app.memory.all() }) { Icon(Icons.Default.Delete, "삭제") }
            }
        }
        item { TextButton(onClick = { app.memory.clear(); items = emptyList() }) { Text("모두 지우기") } }
    }
}

@Composable
private fun Perms(app: App) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val a11y by FstAccessibilityService.connected.collectAsState()
    val notifOk = remember(tick) {
        Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")?.contains(ComponentName(ctx, NotifListener::class.java).flattenToString()) == true
    }
    val mic = remember(tick) { ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    val battery = remember(tick) { ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1500); tick++ } }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        PermRow("접근성 서비스", a11y, "화면 읽기·제스처·스크린샷·오버레이") { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        if (!a11y && app.prefs.a11yWasOn) Text("⚠ 전에 켜져 있던 접근성이 꺼졌어요. 삼성은 앱 업데이트 뒤 접근성을 끄는 경우가 있어요.", color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
        PermRow("알림 접근", notifOk, "알림 읽기·답장") { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        PermRow("마이크", mic, "음성 명령") { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))) }
        PermRow("배터리 최적화 예외", battery, "백그라운드에서 꺼지지 않게") {
            ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
        }
        PermRow("삼성 백그라운드 종료 방지", battery, "배터리 > 백그라운드 사용 제한 > '절전 예외 앱'에 FST 추가, '사용하지 않는 앱 절전' 끄기") {
            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
        }
        Text("빠른 설정 타일: 알림창을 내려 연필(편집) 버튼에서 'FST' 타일을 추가하세요.", fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
    }
}

@Composable
private fun PermRow(title: String, ok: Boolean, desc: String, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (ok) "✅" else "⬜", fontSize = 20.sp)
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) { Text(title, fontWeight = FontWeight.Bold); Text(desc, fontSize = 12.sp) }
        if (!ok) TextButton(onClick = open) { Text("열기") }
    }
}
