package app.vaultstickies.remind

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.vaultstickies.MainActivity
import app.vaultstickies.R
import app.vaultstickies.data.Note
import app.vaultstickies.data.Vault
import app.vaultstickies.note.Remind
import app.vaultstickies.sync.CloudSync
import app.vaultstickies.widget.Widgets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Alerts for the reminders in this device's notes. [check] compares the notes
 * with the alerts on screen and corrects those, so it can run at any time: a
 * reminder that was stopped, snoozed or ticked anywhere (here, in Obsidian, on
 * another device) loses its alert at the first check after the note changed.
 */
object Reminders {
    private const val TAG = "VaultStickiesReminders"
    private const val CHANNEL = "reminders"
    private const val PERIODIC = "reminders-periodic"
    private const val ID = 1
    /** A reminder missed for longer than this no longer alerts, as on the desktop. */
    private const val LATE_DAYS = 7L
    /** Android shows an app's first 50 notifications only. */
    private const val MOST = 20

    const val ACTION_ALARM = "app.vaultstickies.reminder.ALARM"
    const val ACTION_STOP = "app.vaultstickies.reminder.STOP"
    const val ACTION_SNOOZE = "app.vaultstickies.reminder.SNOOZE"
    const val ACTION_DONE = "app.vaultstickies.reminder.DONE"
    const val SNOOZE_MINUTES = 10L

    /** One reminder: on the note [note], or on its item [text]. */
    data class Reminder(val note: String, val title: String, val text: String?, val at: LocalDateTime) {
        /** Names its alert. A snoozed reminder has another time, so it alerts anew. */
        val key get() = listOf(note, text.orEmpty(), Remind.format(at)).joinToString("\n")
    }

    /** Every reminder set in [notes], except on ticked items. */
    fun of(notes: List<Note>): List<Reminder> = notes.flatMap { n ->
        listOfNotNull(n.reminder?.let { Reminder(n.id, n.title, null, it) }) +
            Remind.items(n.body).map { Reminder(n.id, n.title, it.text, it.at) }
    }

    /** Those to alert for now, and when the next one is due. */
    fun split(all: List<Reminder>, now: LocalDateTime): Pair<List<Reminder>, LocalDateTime?> {
        val due = all.filter { it.at <= now && it.at > now.minusDays(LATE_DAYS) }
        return due.sortedByDescending { it.at }.take(MOST) to all.map { it.at }.filter { it > now }.minOrNull()
    }

    fun allowed(c: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    // ------------------------------------------------------------ checking

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private var pending: Job? = null

    /** Called once per process. */
    fun init(c: Context) {
        val app = c.applicationContext
        notifications(app).createNotificationChannel(
            NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Reminders set on notes and checklist items"
            },
        )
        // Catches changes made outside the app, e.g. by Obsidian, and a lost alarm.
        val req = PeriodicWorkRequestBuilder<ReminderWorker>(15, TimeUnit.MINUTES).build()
        WorkManager.getInstance(app).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
        checkSoon(app)
    }

    /** [check] in a moment, once for several changes in a row. */
    @Synchronized
    fun checkSoon(c: Context) {
        val app = c.applicationContext
        pending?.cancel()
        pending = scope.launch {
            delay(500)
            check(app)
        }
    }

    /** Shows the alerts that are due, takes away the others, and sets the alarm for the next one. */
    suspend fun check(c: Context, now: LocalDateTime = LocalDateTime.now()) = mutex.withLock {
        val vault = Vault.get(c)
        if (!vault.hasFolder()) return@withLock
        // Notes that can't be read now keep the alerts and the alarm they have.
        val notes = runCatching { vault.list() }.onFailure { Log.w(TAG, "Couldn't read notes", it) }.getOrNull() ?: return@withLock
        val (due, next) = split(of(notes), now)
        val nm = notifications(c)
        val shown = nm.activeNotifications.filter { it.id == ID && it.notification.channelId == CHANNEL }.mapNotNull { it.tag }.toSet()
        val keys = due.map { it.key }.toSet()
        shown.filter { it !in keys }.forEach { nm.cancel(it, ID) }
        val fresh = due.filter { it.key !in shown }.distinctBy { it.key }
        if (allowed(c)) fresh.forEach { nm.notify(it.key, ID, notification(c, it)) }
        setAlarm(c, next)
        // Another device may have answered it already, or be about to.
        if (fresh.isNotEmpty() && allowed(c)) CloudSync.followUp(c)
    }

    private fun setAlarm(c: Context, at: LocalDateTime?) {
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(c, 0, Intent(c, ReminderReceiver::class.java).setAction(ACTION_ALARM), FLAGS)
        if (at == null) return am.cancel(pi)
        val ms = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
    }

    // ------------------------------------------------------------ the alert

    private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    private fun notifications(c: Context) = c.getSystemService(NotificationManager::class.java)

    private fun Intent.put(r: Reminder) = setData(Uri.parse("vaultstickies://reminder/" + Uri.encode(r.key))) // its own intent per reminder
        .putExtra("note", r.note).putExtra("title", r.title).putExtra("text", r.text).putExtra("at", Remind.format(r.at))

    /** The reminder an alert's button or tap is about. */
    fun from(i: Intent): Reminder? {
        return Reminder(i.getStringExtra("note") ?: return null, i.getStringExtra("title").orEmpty(), i.getStringExtra("text"), Remind.parse(i.getStringExtra("at")) ?: return null)
    }

    private fun notification(c: Context, r: Reminder): Notification {
        fun action(a: String) = PendingIntent.getBroadcast(c, 0, Intent(c, ReminderReceiver::class.java).setAction(a).put(r), FLAGS)
        val open = Intent(c, MainActivity::class.java).setAction(Intent.ACTION_VIEW).put(r)
            .putExtra(MainActivity.EXTRA_NOTE_ID, r.note).putExtra(MainActivity.EXTRA_REMINDED, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val inNote = r.title.takeIf { r.text != null && it != r.text }
        return NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(r.text?.ifBlank { null } ?: r.title)
            .setContentText(listOfNotNull(Remind.label(r.at, relative = false), inNote).joinToString(" · "))
            .setWhen(r.at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()).setShowWhen(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH).setDefaults(NotificationCompat.DEFAULT_ALL) // before Android 8's channels
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(c, 0, open, FLAGS))
            .setDeleteIntent(action(ACTION_STOP))
            .apply { if (r.text != null) addAction(0, "Done", action(ACTION_DONE)) }
            .addAction(0, "Snooze $SNOOZE_MINUTES min", action(ACTION_SNOOZE))
            .addAction(0, "Stop", action(ACTION_STOP))
            .build()
    }

    /** Stops [r], or moves it to [to]; [done] ticks its item too. The change is in the note, so it syncs. */
    suspend fun answer(c: Context, r: Reminder, to: LocalDateTime? = null, done: Boolean = false) {
        runCatching { Vault.get(c).answerReminder(r.note, r.text, r.at, to, done) }.onFailure { Log.w(TAG, "Couldn't change a reminder", it) }
        notifications(c).cancel(r.key, ID)
        check(c)
        Widgets.refreshAll(c)
    }

    /** Runs [block] while a broadcast receiver is kept alive. */
    internal fun background(done: () -> Unit, block: suspend () -> Unit) = scope.launch {
        try { block() } catch (e: Exception) { Log.w(TAG, "Reminder failed", e) } finally { done() }
    }
}

/** The alarm, an alert's buttons, and the moments Android drops alarms or changes the clock. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = c.applicationContext
        val r = Reminders.from(i)
        val pending = goAsync()
        Reminders.background({ pending?.finish() }) {
            when (i.action) {
                Reminders.ACTION_STOP -> r?.let { Reminders.answer(app, it) }
                Reminders.ACTION_DONE -> r?.let { Reminders.answer(app, it, done = true) }
                Reminders.ACTION_SNOOZE -> r?.let { Reminders.answer(app, it, to = LocalDateTime.now().plusMinutes(Reminders.SNOOZE_MINUTES)) }
                else -> Reminders.check(app)
            }
        }
    }
}

class ReminderWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        Reminders.check(applicationContext)
        return Result.success()
    }
}
