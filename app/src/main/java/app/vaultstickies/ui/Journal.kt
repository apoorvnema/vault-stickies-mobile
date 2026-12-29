package app.vaultstickies.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vaultstickies.data.Folders
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.abs

/** "Today", "Yesterday", or "Mon 29 Dec" (with the year when it isn't this one). */
fun dayLabel(day: LocalDate, today: LocalDate = LocalDate.now(), relative: Boolean = true): String = when {
    relative && day == today -> "Today"
    relative && day == today.minusDays(1) -> "Yesterday"
    relative && day == today.plusDays(1) -> "Tomorrow"
    else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "EEE d MMM" else "EEE d MMM yyyy"))
}

/** "Journal · Today" for a journal or one of its pages; null for other notes. */
fun journalLabel(note: app.vaultstickies.data.Note, relative: Boolean = true): String? {
    val day = Folders.pageOf(note.id)?.second ?: note.pages?.firstOrNull()?.let { Folders.pageOf(it.id)?.second }
    if (day == null && note.pages == null) return null
    return Folders.JOURNAL + if (day == null) "" else " · " + dayLabel(day, relative = relative)
}

/**
 * A journal's days: the one shown, its neighbors, Today, and a calendar where
 * days with a page have a dot. [days] is read again when the calendar opens.
 */
@Composable
internal fun JournalBar(day: LocalDate, days: Set<LocalDate>, p: Paper, onCalendar: () -> Unit, onDay: (LocalDate) -> Unit) {
    var month by remember(day) { mutableStateOf<YearMonth?>(null) }
    val today = LocalDate.now()
    Column(Modifier.fillMaxWidth().background(p.bar).turnPages(day, onDay)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Arrow(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous day", p) { onDay(day.minusDays(1)) }
            Text(
                dayLabel(day, today), color = p.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable(onClickLabel = "Choose a day") { month = if (month == null) YearMonth.from(day) else null; onCalendar() }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
            Arrow(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next day", p) { onDay(day.plusDays(1)) }
            Spacer(Modifier.weight(1f))
            if (day != today) Text(
                "Today", color = p.ink, fontSize = 14.sp,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onDay(today) }.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        month?.let { m -> Calendar(m, day, today, days, p, onMonth = { month = it }, onDay = { month = null; if (it != day) onDay(it) }) }
    }
}

@Composable
private fun Arrow(icon: ImageVector, desc: String, p: Paper, onClick: () -> Unit) {
    Box(Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, desc, tint = p.ink, modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun Calendar(m: YearMonth, shown: LocalDate, today: LocalDate, days: Set<LocalDate>, p: Paper, onMonth: (YearMonth) -> Unit, onDay: (LocalDate) -> Unit) {
    val first: DayOfWeek = WeekFields.of(Locale.getDefault()).firstDayOfWeek
    Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Arrow(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous month", p) { onMonth(m.minusMonths(1)) }
            Text(m.format(DateTimeFormatter.ofPattern("LLLL yyyy")), color = p.ink, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f))
            Arrow(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next month", p) { onMonth(m.plusMonths(1)) }
        }
        Row {
            for (i in 0..6L) Text(
                first.plus(i).getDisplayName(TextStyle.NARROW, Locale.getDefault()), color = p.faint, fontSize = 11.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f),
            )
        }
        val before = (m.atDay(1).dayOfWeek.value - first.value + 7) % 7
        for (week in 0 until (before + m.lengthOfMonth() + 6) / 7) Row {
            for (i in 0..6) {
                val n = week * 7 + i - before + 1
                if (n !in 1..m.lengthOfMonth()) { Spacer(Modifier.weight(1f)); continue }
                val d = m.atDay(n)
                val has = d in days
                Column(
                    Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(8.dp))
                        .background(if (d == shown) p.ink.copy(alpha = 0.14f) else Color.Transparent)
                        .then(if (d == today) Modifier.border(1.dp, p.faint, RoundedCornerShape(8.dp)) else Modifier)
                        .clickable { onDay(d) }
                        .semantics { contentDescription = dayLabel(d, today) + if (has) ", has a page" else "" },
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("$n", color = p.ink, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = if (has) FontWeight.Bold else FontWeight.Normal)
                    Box(Modifier.size(5.dp).clip(CircleShape).background(if (has) p.ink else Color.Transparent))
                }
            }
        }
    }
}

/** Swiping left goes to the next day and right to the previous one, like turning pages. */
internal fun Modifier.turnPages(day: LocalDate, onDay: (LocalDate) -> Unit): Modifier = this.then(
    Modifier.pointerInput(day) {
        var total = 0f
        detectHorizontalDragGestures(
            onDragStart = { total = 0f },
            onDragEnd = { if (abs(total) > 72.dp.toPx()) onDay(if (total < 0) day.plusDays(1) else day.minusDays(1)) },
        ) { change, amount -> change.consume(); total += amount }
    },
)
