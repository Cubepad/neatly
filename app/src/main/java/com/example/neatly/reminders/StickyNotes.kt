package com.example.neatly.reminders

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.neatly.MainActivity
import com.example.neatly.R
import com.example.neatly.data.Note
import com.example.neatly.data.RichText

/**
 * "Show in notifications": keeps a note (a shopping list, directions, a phone number…) in the
 * notification shade until you remove it. Locked notes can never be shown here.
 */
object StickyNotes {
    private const val CHANNEL = "pinned_notes"
    const val ACTION_REMOVE = "com.example.neatly.STICKY_REMOVE"
    private const val ID_OFFSET = 500_000

    private fun prefs(context: Context) = context.getSharedPreferences("neatly_sticky", Context.MODE_PRIVATE)

    fun isShown(context: Context, id: Long) = prefs(context).getStringSet("ids", emptySet()).orEmpty().contains(id.toString())

    private fun setShown(context: Context, id: Long, shown: Boolean) {
        val current = prefs(context).getStringSet("ids", emptySet()).orEmpty().toMutableSet()
        if (shown) current += id.toString() else current -= id.toString()
        prefs(context).edit().putStringSet("ids", current).apply()
    }

    fun show(context: Context, note: Note): Boolean {
        if (note.isLocked || note.id == 0L) return false
        val nm = NotificationManagerCompat.from(context)
        if (!nm.areNotificationsEnabled()) return false
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Notes in notifications", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Notes you've chosen to keep in your notifications" }
        )
        val id = note.id.toInt() + ID_OFFSET
        val body = if (note.isChecklist) {
            note.items.filter { it.text.isNotBlank() }.joinToString("\n") { (if (it.checked) "✓ " else "○ ") + it.text }
        } else RichText.strip(note.content).trim()
        val open = PendingIntent.getActivity(
            context, id,
            Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_NOTE, note.id)
                .setData(Uri.parse("neatly://sticky/${note.id}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val remove = PendingIntent.getBroadcast(
            context, id,
            Intent(context, StickyReceiver::class.java)
                .setAction(ACTION_REMOVE)
                .setData(Uri.parse("neatly://sticky/${note.id}"))
                .putExtra(ReminderScheduler.EXTRA_NOTE_ID, note.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(note.title.ifBlank { if (note.isChecklist) "Checklist" else "Note" })
            .setContentText(body.lineSequence().firstOrNull().orEmpty())
            .setStyle(NotificationCompat.BigTextStyle().bigText(body.take(4000)))
            .setColor(0xFF5E35B1.toInt())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open)
            .addAction(0, "Remove", remove)
            .build()
        runCatching { nm.notify(id, n) }.onFailure { return false }
        setShown(context, note.id, true)
        return true
    }

    fun hide(context: Context, noteId: Long) {
        NotificationManagerCompat.from(context).cancel(noteId.toInt() + ID_OFFSET)
        setShown(context, noteId, false)
    }

    /** Keeps a shown note's notification in step with edits (or removes it when it no longer fits). */
    fun refresh(context: Context, note: Note) {
        if (!isShown(context, note.id)) return
        if (note.isLocked || note.isTrashed) hide(context, note.id) else show(context, note)
    }
}

class StickyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != StickyNotes.ACTION_REMOVE) return
        val id = intent.getLongExtra(ReminderScheduler.EXTRA_NOTE_ID, -1)
        if (id > 0) StickyNotes.hide(context, id)
    }
}
