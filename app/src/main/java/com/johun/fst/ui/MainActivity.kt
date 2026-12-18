package com.johun.fst.ui

import android.Manifest
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.animation.core.*
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.johun.fst.App
import com.johun.fst.R
import com.johun.fst.SavedCommand
import com.johun.fst.Session
import com.johun.fst.TaskLog
import com.johun.fst.agent.Controller
import com.johun.fst.service.AgentService
import com.johun.fst.service.FstAccessibilityService
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val app get() = App.get(this)
    private var inPip by mutableStateOf(false)

    private val pipActions = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                ACT_STOP -> app.controller.stopNow()
                ACT_OPEN -> startActivity(Intent(this@MainActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val need = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
        // 상주 알림은 작업·음성 중에만(배터리 절약) — 여기서 서비스를 올리지 않는다
        registerReceiver(pipActions, IntentFilter().apply { addAction(ACT_STOP); addAction(ACT_OPEN) }, RECEIVER_NOT_EXPORTED)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { app.controller.pipRequest.collect { if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) enterPip() } }
                launch { app.controller.task.collect { setPictureInPictureParams(pipParams(it != null)) } }
            }
        }
        setContent {
            MaterialTheme(colorScheme = fstColors()) {
                Surface(Modifier.fillMaxSize()) { if (inPip) PipView(app.controller) else Root(app) { enterPip(required = true) } }
            }
        }
    }


    private fun pipParams(auto: Boolean): PictureInPictureParams {
        val flags = PendingIntent.FLAG_IMMUTABLE
        val open = RemoteAction(Icon.createWithResource(this, R.drawable.ic_fst), "열기", "전체 화면",
            PendingIntent.getBroadcast(this, 10, Intent(ACT_OPEN).setPackage(packageName), flags))
        val stop = RemoteAction(Icon.createWithResource(this, R.drawable.ic_stop), "멈춤", "작업 멈춤",
            PendingIntent.getBroadcast(this, 11, Intent(ACT_STOP).setPackage(packageName), flags))
        return PictureInPictureParams.Builder().setAspectRatio(Rational(4, 3)).setActions(listOf(open, stop)).setAutoEnterEnabled(auto && pipAllowed()).build()
    }

    /** PiP 를 써도 되는지: 설정이 켜져 있거나, 폰 기본 Gemini 방식(Nano 는 FST 창이 보여야 동작) */
    private fun pipAllowed() = app.prefs.pipEnabled || app.prefs.aiMode == com.johun.fst.Prefs.MODE_GEMINI

    /** 작업 화면을 비켜 준다. PiP 를 끈 경우엔 작은 창 없이 뒤로 숨는다. required = 사용자가 직접 'PiP로 이어가기'를 누름 */
    fun enterPip(required: Boolean = false) {
        if (!required && !pipAllowed()) { moveTaskToBack(true); return }
        if (!runCatching { enterPictureInPictureMode(pipParams(true)) }.getOrDefault(false)) moveTaskToBack(true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        if (intent?.getBooleanExtra(EXTRA_PIP, false) == true && !isInPictureInPictureMode) {
            intent.removeExtra(EXTRA_PIP)
            enterPip(required = true) // Gemini Nano 를 위해 띄운 창
            return
        }
        // 작업 중 FST 자신의 동작(대상 앱에서 '뒤로' 등) 때문에 이 화면이 앞으로 나왔으면 멈추지 않고 바로 PiP 로 되돌린다
        if (!isInPictureInPictureMode && app.controller.task.value != null && FstAccessibilityService.instance?.overlay?.ownActionRecent() == true) {
            enterPip()
            return
        }
        app.controller.uiForeground = !isInPictureInPictureMode
    }

    override fun onPause() {
        super.onPause()
        app.controller.uiForeground = false
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        app.controller.uiForeground = !isInPictureInPictureMode && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    }

    override fun onDestroy() {
        unregisterReceiver(pipActions)
        super.onDestroy()
    }

    companion object {
        const val ACT_STOP = "com.johun.fst.PIP_STOP"
        const val ACT_OPEN = "com.johun.fst.PIP_OPEN"
        /** 띄우자마자 PiP 로(폰 기본 Gemini 가 동작하도록 FST 창을 보이게 할 때) */
        const val EXTRA_PIP = "pip"
    }
}

@Composable
fun fstColors(): ColorScheme {
    val ctx = LocalContext.current
    val dark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    return if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
}

/** PiP 창: 진행 중인 목표·단계·엔진·마지막 동작. 누르면 시스템 컨트롤(열기/멈춤). */
@Composable
fun PipView(c: Controller) {
    // 화면 조작 표시(보라 테두리·배너)와 같은 색. 듣는 중이면 화면 테두리처럼 빛이 돈다
    val t by c.task.collectAsState()
    val hearing by c.listening.collectAsState()
    val voice by c.voiceMode.collectAsState()
    val turn by rememberInfiniteTransition(label = "glow").animateFloat(0f, 360f,
        infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "turn")
    val glow = listOf(Color(0xFF7C4DFF), Color(0xFF448AFF), Color(0xFF18FFFF), Color(0xFFFF4081), Color(0xFF7C4DFF))
    val shape = RoundedCornerShape(14.dp)
    Box(Modifier.fillMaxSize().background(Color(0xFF1A1033)).padding(3.dp)
        .then(if (hearing) Modifier.border(3.dp, rotatingSweep(glow, turn / 360f), shape) else Modifier.border(2.dp, Color(0xFF7C4DFF), shape))
        .clip(shape).background(Color(0xE6311B92)).padding(horizontal = 10.dp, vertical = 8.dp)) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(if (t != null) Color(0xFF18FFFF) else if (hearing) Color(0xFFFF4081) else Color(0xFF9E9E9E)))
                Text("  FST", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                Spacer(Modifier.weight(1f))
                if (t != null) Text("${t!!.step}단계", color = Color(0xFFD1C4E9), fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            when {
                t != null -> {
                    Text(t!!.goal, color = Color.White, fontSize = 12.sp, maxLines = 2, lineHeight = 15.sp)
                    Text(t!!.last.ifBlank { "화면 보는 중…" }, color = Color(0xFFB39DDB), fontSize = 10.sp, maxLines = 1)
                    Text(t!!.engine, color = Color(0xFF9575CD), fontSize = 9.sp, maxLines = 1)
                }
                hearing -> Text("듣고 있어요…", color = Color.White, fontSize = 13.sp)
                voice -> Text("말하는 중…", color = Color.White, fontSize = 13.sp)
                else -> Text("대기 중", color = Color(0xFFB39DDB), fontSize = 12.sp)
            }
        }
    }
}

/** 색 위치를 phase 만큼 돌린 원형 그라데이션(테두리 빛이 도는 효과) */
private fun rotatingSweep(colors: List<Color>, phase: Float): Brush {
    val base = colors.dropLast(1)
    val stops = base.mapIndexed { i, col -> ((i.toFloat() / base.size + phase) % 1f) to col }.sortedBy { it.first }
    val edge = stops.last().second
    return Brush.sweepGradient(*(listOf(0f to edge) + stops + listOf(1f to edge)).toTypedArray())
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Root(app: App, enterPip: () -> Unit) {
    val ctx = LocalContext.current
    BoxWithConstraints {
        val wide = maxWidth >= 600.dp // 폴드8 안쪽 화면: 세션 목록 항상 펼침, 커버 화면: 서랍
        val drawer = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        val sessions = @Composable { SessionList(app) { scope.launch { drawer.close() } } }
        val chat = @Composable {
            ChatPane(app, enterPip, showMenu = !wide, onMenu = { scope.launch { drawer.open() } },
                onSettings = { ctx.startActivity(Intent(ctx, SettingsActivity::class.java)) })
        }
        if (wide) Row { Box(Modifier.width(280.dp).fillMaxHeight()) { sessions() }; VerticalDivider(); chat() }
        else ModalNavigationDrawer(drawerState = drawer, drawerContent = { ModalDrawerSheet(Modifier.width(300.dp)) { sessions() } }) { chat() }
    }
}

@Composable
fun SessionList(app: App, onPicked: () -> Unit) {
    val list by app.store.list.collectAsState()
    val cur by app.store.current.collectAsState()
    val fmt = remember { SimpleDateFormat("M/d HH:mm", Locale.KOREA) }
    Column(Modifier.fillMaxSize().padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("대화", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { app.store.newSession(); onPicked() }) { Icon(Icons.Default.Add, "새 대화") }
        }
        LazyColumn {
            items(list, key = { it.id }) { s ->
                val selected = s.id == cur?.id
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(12.dp)).background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
                    .clickable { app.store.open(s.id); onPicked() }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.title, maxLines = 1, fontSize = 14.sp)
                        Text(fmt.format(Date(s.updated)) + (if (s.tasks.isNotEmpty()) " · 조작 ${s.tasks.size}" else ""), fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                    }
                    IconButton(onClick = { app.store.delete(s.id) }) { Icon(Icons.Default.Delete, "삭제") }
                }
            }
        }
    }
}


@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatPane(app: App, enterPip: () -> Unit, showMenu: Boolean, onMenu: () -> Unit, onSettings: () -> Unit) {
    val c = app.controller
    val cur by app.store.current.collectAsState()
    app.store.version.collectAsState().value // 메시지 갱신 신호
    val task by c.task.collectAsState()
    val prompt by c.prompt.collectAsState()
    val busy by c.busy.collectAsState()
    val voice by c.voiceMode.collectAsState()
    val a11y by FstAccessibilityService.connected.collectAsState()
    var input by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(app.prefs.savedCommands) }
    var logOf by remember { mutableStateOf<TaskLog?>(null) }
    val ctx = LocalContext.current
    val listState = rememberLazyListState()
    val msgs = cur?.messages.orEmpty().toList()
    LaunchedEffect(msgs.size) { if (msgs.isNotEmpty()) listState.animateScrollToItem(msgs.lastIndex) }

    Scaffold(topBar = {
        TopAppBar(title = { Text(cur?.title ?: "FST", maxLines = 1) },
            navigationIcon = { if (showMenu) IconButton(onClick = onMenu) { Icon(Icons.Default.Menu, "대화 목록") } },
            actions = { IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "설정") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
            if (!a11y) Card(Modifier.fillMaxWidth().padding(8.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.errorContainer)) {
                Column(Modifier.padding(12.dp)) {
                    Text(if (app.prefs.a11yWasOn) "접근성 서비스가 꺼졌어요 (앱 업데이트·삼성 절전으로 꺼질 수 있어요)" else "화면 조작에는 FST 접근성 서비스가 필요해요")
                    TextButton(onClick = { ctx.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("접근성 설정 열기") }
                }
            }
            task?.let { t ->
                Card(Modifier.fillMaxWidth().padding(8.dp)) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("진행 중: ${t.goal}", fontWeight = FontWeight.Bold, maxLines = 2)
                            Text("${t.step}단계 · ${t.engine} · ${t.last}", fontSize = 12.sp, maxLines = 2)
                            Text("FST 화면이 열려 있는 동안은 잠시 멈춰요", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                        }
                        Column {
                            TextButton(onClick = enterPip) { Text("PiP로 이어가기") }
                            TextButton(onClick = { c.stopNow() }) { Text("멈춤") }
                        }
                    }
                }
            }
            LazyColumn(Modifier.weight(1f).padding(horizontal = 8.dp), state = listState) {
                items(msgs) { m ->
                    val mine = m.role == "user"
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                        Column(Modifier.widthIn(max = 520.dp).background(
                            if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp)).padding(10.dp)) {
                            Text((if (m.voice) "🎙 " else "") + m.text)
                            m.taskId?.let { id -> cur?.tasks?.firstOrNull { it.id == id } }?.let { t ->
                                TextButton(onClick = { logOf = t }) { Icon(Icons.AutoMirrored.Filled.List, null); Text(" 조작 기록 (${t.status})") }
                            }
                        }
                    }
                }
                if (busy) item { Text("생각하는 중…", color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(8.dp)) }
            }
            prompt?.let { p ->
                Card(Modifier.fillMaxWidth().padding(8.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.tertiaryContainer)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(p.title, fontWeight = FontWeight.Bold)
                        p.image?.let { Image(it.asImageBitmap(), "누를 대상", Modifier.heightIn(max = 140.dp).padding(vertical = 4.dp)) }
                        if (p.body.isNotBlank()) Text(p.body, fontSize = 13.sp)
                        if (p.password) Text("비밀번호는 화면 아래에 뜬 가려진 칸에 입력해 주세요", fontSize = 12.sp)
                        else FlowRow { p.buttons.forEachIndexed { i, b -> TextButton(onClick = { c.answerPrompt(i, if (p.input) input.also { input = "" } else null) }) { Text(b) } } }
                    }
                }
            }
            LazyRow(Modifier.padding(horizontal = 8.dp)) {
                items(saved) { s ->
                    AssistChip(onClick = { c.submit(s.text) }, label = { Text(s.label) }, modifier = Modifier.padding(end = 6.dp),
                        trailingIcon = { Icon(Icons.Default.Delete, "지우기", Modifier.size(16.dp).clickable { saved = saved - s; app.prefs.savedCommands = saved }) })
                }
                item {
                    AssistChip(onClick = {
                        if (input.isNotBlank()) { saved = saved + SavedCommand(input.take(12), input); app.prefs.savedCommands = saved }
                    }, label = { Text("+ 지금 글 저장") })
                }
            }
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(input, { input = it }, Modifier.weight(1f), placeholder = { Text(if (voice) "음성 모드" else "무엇을 할까요?") }, maxLines = 4)
                TextButton(onClick = { AgentService.start(ctx, mic = true); c.startVoice() }) { Text("음성") }
                IconButton(onClick = { if (prompt?.input == true) { c.answerPrompt(0, input) } else c.submit(input); input = "" }) {
                    Icon(Icons.AutoMirrored.Filled.Send, "보내기")
                }
            }
        }
    }
    logOf?.let { t -> cur?.let { s -> TaskLogDialog(app, s, t) { logOf = null } } }
}

/** 세션별 조작 기록: 단계, 작은 스크린샷, 단계별 시간(STT·모델·화면 읽기·가리키기·터치), 첫 동작까지 걸린 시간. */
@Composable
fun TaskLogDialog(app: App, s: Session, t: TaskLog, onClose: () -> Unit) {
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().padding(12.dp), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text(t.goal, style = MaterialTheme.typography.titleMedium)
                Text("${t.status} · ${t.result}", fontSize = 13.sp)
                Text(buildString {
                    t.sttMs?.let { append("음성 인식 ${it}ms · ") }
                    t.firstActionMs?.let { append("첫 동작까지 ${it}ms · ") }
                    append("단계 ${t.steps.size}")
                    if (t.steps.isNotEmpty()) append(" · 평균 모델 ${t.steps.map { it.modelMs }.average().toLong()}ms")
                }, fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                LazyColumn(Modifier.weight(1f)) {
                    items(t.steps) { st ->
                        Row(Modifier.padding(vertical = 6.dp)) {
                            val bmp = remember(st.thumb) { st.thumb?.let { BitmapFactory.decodeFile(app.store.thumbFile(s.id, it).path)?.asImageBitmap() } }
                            if (bmp != null) Image(bmp, null, Modifier.width(72.dp))
                            Column(Modifier.padding(start = 10.dp)) {
                                Text("${st.n}. ${st.action}", fontSize = 14.sp)
                                Text("→ ${st.note} · ${st.engine}", fontSize = 12.sp)
                                if (st.reason.isNotBlank()) Text("이유: ${st.reason}", fontSize = 11.sp)
                                Text("읽기 ${st.readMs}ms · 모델 ${st.modelMs}ms · 가리키기 ${st.pointMs}ms · 터치 ${st.actMs}ms" + (if (st.tokens >= 0) " · 입력 ${st.tokens}토큰" else ""), fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                            }
                        }
                    }
                }
                TextButton(onClick = onClose, Modifier.align(Alignment.End)) { Text("닫기") }
            }
        }
    }
}
