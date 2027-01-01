package com.example.neatly.reminders

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.neatly.MainActivity
import com.example.neatly.R
import com.example.neatly.data.ImageStore
import com.example.neatly.data.NeatlyDatabase
import com.example.neatly.data.Note
import com.example.neatly.data.NoteLocks
import com.example.neatly.data.NotesRepository
import com.example.neatly.data.RichText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/** Neatly's teal, for the small icon. */
const val NOTIFICATION_COLOR = 0xFF006B5F.toInt()

class ReminderScheduler(private val context: Context) {
    private val alarms = context.getSystemService(AlarmManager::class.java)

    /**
     * When each reminder is due to go off, kept until it has. Android forgets alarms when the phone
     * restarts or the app is force-stopped, so this is how a reminder that was missed is noticed.
     */
    private val waiting = context.getSharedPreferences("reminders_waiting", Context.MODE_PRIVATE)

    /** Exact alarms need a special permission from Android 14; without it alarms may run late. */
    fun canScheduleExact(): Boolean = alarms.canScheduleExactAlarms()

    /** If [at] has passed already, it goes off straight away. */
    fun schedule(noteId: Long, at: Long) {
        waiting.edit().putLong("$noteId", at).apply()
        set(at, pendingIntent(noteId))
    }

    /** Shows a repeating reminder again later, without moving when it repeats. */
    fun snooze(noteId: Long, at: Long) {
        waiting.edit().putLong("$noteId again", at).apply()
        set(at, pendingIntent(noteId, again = true))
    }

    private fun set(at: Long, pi: PendingIntent) {
        if (alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun cancel(noteId: Long) {
        waiting.edit().remove("$noteId").apply()
        alarms.cancel(pendingIntent(noteId))
    }

    fun cancelSnooze(noteId: Long) {
        if (snoozedUntil(noteId) == null) return
        waiting.edit().remove("$noteId again").apply()
        alarms.cancel(pendingIntent(noteId, again = true))
    }

    /** The time this note's reminder hasn't gone off for yet, even if that has passed. */
    fun waitingFor(noteId: Long): Long? = waiting.getLong("$noteId", 0).takeIf { it > 0 }

    fun snoozedUntil(noteId: Long): Long? = waiting.getLong("$noteId again", 0).takeIf { it > 0 }

    fun wentOff(noteId: Long, again: Boolean) = waiting.edit().remove(if (again) "$noteId again" else "$noteId").apply()

    private fun pendingIntent(noteId: Long, again: Boolean = false): PendingIntent = PendingIntent.getBroadcast(
        context,
        noteId.toInt(),
        Intent(context, ReminderReceiver::class.java)
            .setAction(if (again) ACTION_REMIND_AGAIN else ACTION_REMIND)
            .setData(Uri.parse("neatly://note/$noteId"))
            .putExtra(EXTRA_NOTE_ID, noteId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val ACTION_REMIND = "com.example.neatly.REMIND"
        const val ACTION_REMIND_AGAIN = "com.example.neatly.REMIND_AGAIN"
        const val ACTION_DONE = "com.example.neatly.REMINDER_DONE"
        const val ACTION_SNOOZE = "com.example.neatly.REMINDER_SNOOZE"
        const val EXTRA_NOTE_ID = "note_id"
        const val EXTRA_SNOOZE_MINUTES = "snooze_minutes"
        const val CHANNEL_ID = "reminders"

        fun ensureChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Reminders", NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = "Note reminders you've set in Neatly" }
            )
        }

        fun exactAlarmSettingsIntent(context: Context) =
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val noteId = intent.getLongExtra(ReminderScheduler.EXTRA_NOTE_ID, -1)
        if (noteId == -1L) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                handle(context.applicationContext, intent.action, noteId, intent)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun handle(context: Context, action: String?, noteId: Long, intent: Intent) {
        val repo = NotesRepository(context)
        val dao = NeatlyDatabase.get(context).noteDao()
        val nm = NotificationManagerCompat.from(context)
        val scheduler = ReminderScheduler(context)
        when (action) {
            ReminderScheduler.ACTION_REMIND -> scheduler.wentOff(noteId, again = false)
            ReminderScheduler.ACTION_REMIND_AGAIN -> scheduler.wentOff(noteId, again = true)
        }
        val note = dao.get(noteId) ?: return

        when (action) {
            ReminderScheduler.ACTION_DONE -> {
                nm.cancel(noteId.toInt())
                // Repeating reminders already point at their next time; one-offs get cleared.
                if (note.repeat == com.example.neatly.data.ReminderRepeat.None) NoteLocks.edit(repo, listOf(noteId)) { it.copy(reminderAt = null) }
            }
            ReminderScheduler.ACTION_SNOOZE -> {
                nm.cancel(noteId.toInt())
                val minutes = intent.getIntExtra(ReminderScheduler.EXTRA_SNOOZE_MINUTES, 10)
                val at = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(minutes.toLong())
                // A repeating reminder keeps its own times, so "every day at 9" stays at 9.
                if (note.repeat != com.example.neatly.data.ReminderRepeat.None) scheduler.snooze(noteId, at)
                else NoteLocks.edit(repo, listOf(noteId)) { it.copy(reminderAt = at) }
            }
            ReminderScheduler.ACTION_REMIND_AGAIN -> if (!note.isTrashed && note.reminderAt != null) notify(context, note, System.currentTimeMillis())
            else -> {
                if (note.isTrashed || note.reminderAt == null) return
                // Something else may have moved it on already, such as the time being changed.
                notify(context, note, minOf(note.reminderAt, System.currentTimeMillis()))
                // Move repeating reminders on to their next occurrence, unless it's been changed just now.
                val next = note.repeat.next(note.reminderAt) ?: return
                NoteLocks.edit(repo, listOf(noteId)) { if (it.reminderAt == note.reminderAt) it.copy(reminderAt = next) else it }
            }
        }
    }

    /** [due] is when it was meant to go off, which the notification shows if the phone was off then. */
    private fun notify(context: Context, note: Note, due: Long) {
        ReminderScheduler.ensureChannel(context)
        val id = note.id.toInt()
        fun broadcast(action: String, code: Int, minutes: Int = 0) = PendingIntent.getBroadcast(
            context, id * 10 + code,
            Intent(context, ReminderReceiver::class.java)
                .setAction(action)
                .setData(Uri.parse("neatly://note/${note.id}/$code"))
                .putExtra(ReminderScheduler.EXTRA_NOTE_ID, note.id)
                .putExtra(ReminderScheduler.EXTRA_SNOOZE_MINUTES, minutes),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            context, id,
            Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_NOTE, note.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val locked = note.isLocked
        val body = if (locked) "Open Neatly and unlock to see this note" else if (note.isChecklist) {
            note.items.filter { !it.checked && it.text.isNotBlank() }.joinToString("\n") { "○ " + it.text }
                .ifBlank { "Everything's checked off" }
        } else RichText.strip(note.content).trim()

        val builder = NotificationCompat.Builder(context, ReminderScheduler.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (locked) "Reminder for a locked note" else note.title.ifBlank { "Reminder" })
            // On the lock screen, only show that there's a reminder, not what it says.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(context, ReminderScheduler.CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle("Neatly reminder")
                    .setColor(NOTIFICATION_COLOR)
                    .build()
            )
            .setContentText(body.lineSequence().firstOrNull().orEmpty())
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setWhen(due)
            .setShowWhen(true)
            .setColor(NOTIFICATION_COLOR)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(0, "Snooze 10 min", broadcast(ReminderScheduler.ACTION_SNOOZE, 1, 10))
            .addAction(0, "1 hour", broadcast(ReminderScheduler.ACTION_SNOOZE, 2, 60))
            .addAction(0, "Done", broadcast(ReminderScheduler.ACTION_DONE, 3))

        note.images.firstOrNull()?.takeIf { !locked }?.let { name ->
            runCatching {
                val bytes = ImageStore.read(context, name)
                val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            }.getOrNull()?.let { bmp ->
                builder.setLargeIcon(bmp)
                builder.setStyle(NotificationCompat.BigPictureStyle().bigPicture(bmp).bigLargeIcon(null as android.graphics.Bitmap?).setSummaryText(body.take(120)))
            }
        }
        val nm = NotificationManagerCompat.from(context)
        if (nm.areNotificationsEnabled()) runCatching { nm.notify(id, builder.build()) }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                NotesRepository(context.applicationContext).rescheduleAllReminders()
            } finally {
                pending.finish()
            }
        }
    }
}
