package app.vaultstickies.remind

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.Dialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import android.widget.Toast
import app.vaultstickies.note.Remind
import app.vaultstickies.ui.AppTheme
import java.time.LocalDate
import java.time.LocalDateTime

private fun Context.inActivity(): Boolean = this is Activity || (this is ContextWrapper && baseContext?.inActivity() == true)

/**
 * Asks when to remind: Keep's quick choices, or a date and a time. [onPick]
 * gets null to remove the reminder. Android's own dialogs, because they also
 * work over a floating sticky, which has no activity.
 */
fun pickReminder(c: Context, title: String, current: LocalDateTime?, onPick: (LocalDateTime?) -> Unit) {
    val overlay = !c.inActivity()
    val theme = if (AppTheme.current.isDark(AppTheme.systemIsDark(c))) android.R.style.Theme_DeviceDefault_Dialog_Alert
    else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert

    fun Dialog.open() {
        if (overlay) window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        show()
    }
    fun set(at: LocalDateTime) {
        if (at <= LocalDateTime.now()) return Toast.makeText(c, "Pick a time that is still to come.", Toast.LENGTH_LONG).show()
        if (overlay && !Reminders.allowed(c)) Toast.makeText(c, "Open Vault Stickies and allow notifications to be reminded on this phone.", Toast.LENGTH_LONG).show()
        onPick(at)
    }

    val quick = Remind.choices(LocalDateTime.now())
    val start = current?.takeIf { it > LocalDateTime.now() } ?: quick.first().second
    fun askTime(day: LocalDate) = TimePickerDialog(
        c, theme, { _, h, m -> set(day.atTime(h, m)) }, start.hour, start.minute, android.text.format.DateFormat.is24HourFormat(c),
    ).open()
    fun askDay() = DatePickerDialog(
        c, theme, { _, y, m, d -> askTime(LocalDate.of(y, m + 1, d)) }, start.year, start.monthValue - 1, start.dayOfMonth,
    ).apply { datePicker.minDate = System.currentTimeMillis() - 1000 }.open()

    val rows = quick.map { (name, at) -> "$name  (${Remind.label(at)})" to { set(at) } } +
        listOf("Pick a date and time…" to { askDay() }) +
        if (current != null) listOf("Remove reminder" to { onPick(null) }) else emptyList()
    AlertDialog.Builder(c, theme).setTitle(title)
        .setItems(rows.map { it.first }.toTypedArray()) { _, i -> rows[i].second() }
        .setNegativeButton("Cancel", null)
        .create().open()
}
