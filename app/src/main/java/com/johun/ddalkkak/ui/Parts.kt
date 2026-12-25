package com.johun.ddalkkak.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.johun.ddalkkak.R

/** 첫 화면·설정이 같이 쓰는 조각(사용자 12-23 시안): 둥근 묶음 카드, 아이콘 줄, 나눠 고르기, 알림 카드 */

@Composable
fun cardColor(): Color = MaterialTheme.colorScheme.let { if (it.background.luminance() < .5f) it.surfaceContainer else Color.White }

@Composable
fun Ic(id: Int, tint: Color = MaterialTheme.colorScheme.primary, size: Int = 21) = Icon(painterResource(id), null, Modifier.size(size.dp), tint)

/** 묶음: 작은 제목 + 둥근 카드. 줄 사이엔 가는 선(Line) */
@Composable
fun Group(title: String?, content: @Composable ColumnScope.() -> Unit) = Column {
    title?.let { Text(it, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp, bottom = 7.dp)) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(cardColor()), content = content)
}

@Composable
fun Line() = HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = .16f))

/** 한 줄: 아이콘 · 이름(설명) · 지금 값. 누르면 onClick */
@Composable
fun Item(icon: Int?, title: String, sub: String? = null, value: String? = null, arrow: Boolean = false, tint: Color = MaterialTheme.colorScheme.primary, subLines: Int = Int.MAX_VALUE,
         onClick: (() -> Unit)? = null, end: (@Composable () -> Unit)? = null) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 58.dp).padding(horizontal = 17.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Ic(icon, tint); Spacer(Modifier.width(14.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp)
            if (!sub.isNullOrBlank()) Text(com.johun.ddalkkak.agent.Phrase.keep(sub), fontSize = 13.sp, lineHeight = 18.sp, color = cs.onSurfaceVariant, maxLines = subLines, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if (value != null) Text(value, Modifier.padding(start = 10.dp), fontSize = 14.sp, color = cs.onSurfaceVariant, textAlign = TextAlign.End)
        end?.invoke()
        if (arrow) { Spacer(Modifier.width(4.dp)); Ic(R.drawable.ic_s_go, cs.outline, 18) }
    }
}

/** 나눠 고르기: 고른 칸만 채운다 */
@Composable
fun Choice(labels: List<String>, picked: Int, modifier: Modifier = Modifier, onPick: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(cs.surfaceContainerHigh.copy(alpha = .7f)).padding(3.dp)) {
        labels.forEachIndexed { i, l ->
            val on = i == picked
            Box(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (on) cs.primary else Color.Transparent).clickable { onPick(i) }.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                Text(l, fontSize = 14.sp, maxLines = 1, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = if (on) cs.onPrimary else cs.onSurfaceVariant)
            }
        }
    }
}

/** 손볼 것이 있을 때만 나오는 카드 */
@Composable
fun Notice(title: String, body: String, action: String, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(cs.errorContainer).clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 16.dp)) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = cs.onErrorContainer)
        Text(com.johun.ddalkkak.agent.Phrase.keep(body), fontSize = 14.sp, lineHeight = 20.sp, color = cs.onErrorContainer.copy(alpha = .8f), modifier = Modifier.padding(top = 2.dp))
        Text(action, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = cs.error, modifier = Modifier.padding(top = 8.dp))
    }
}

/** 동그란 버튼(말하기·보내기·멈추기) */
@Composable
fun RoundButton(icon: Int, label: String, bg: Color, fg: Color, size: Int = 48, onClick: () -> Unit) =
    Box(Modifier.size(size.dp).clip(CircleShape).background(bg).clickable(onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), label, Modifier.size((size * .46f).dp), fg)
    }
