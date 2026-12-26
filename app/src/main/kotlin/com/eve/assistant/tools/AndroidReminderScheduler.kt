package com.eve.assistant.tools

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class ScheduledReminder(val id: String, val text: String, val atMillis: Long)

interface ReminderSchedulerPort {
    fun schedule(text: String, atMillis: Long): Pair<ScheduledReminder?, String>
    fun cancelNext(): Boolean
    fun rescheduleNext(newMillis: Long): Boolean
}

class ReminderTool(private val scheduler: ReminderSchedulerPort) {
    fun schedule(text: String, atMillis: Long): ToolResult {
        val (_, status) = scheduler.schedule(text, atMillis)
        return ToolResult(true, "schedule_reminder", status)
    }
    fun cancelNext(): ToolResult = ToolResult(true, "cancel_reminder", if (scheduler.cancelNext()) "Your next scheduled reminder was cancelled." else "There is no pending reminder to cancel.")
    fun rescheduleNext(atMillis: Long): ToolResult = ToolResult(true, "reschedule_reminder", if (scheduler.rescheduleNext(atMillis)) "Your next reminder was rescheduled. Android may defer delivery while the device is idle." else "There is no pending reminder to reschedule, or the requested time is invalid.")
}

/** Uses AlarmManager's inexact idle-capable API, never claims exact minute delivery. */
class AndroidReminderScheduler(context: Context) : ReminderSchedulerPort {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("eve_scheduled_reminders", Context.MODE_PRIVATE)
    fun all(): List<ScheduledReminder> = runCatching {
        val a = JSONArray(prefs.getString("items", "[]")); (0 until a.length()).map { i ->
            val o = a.getJSONObject(i); ScheduledReminder(o.getString("id"), o.getString("text"), o.getLong("at"))
        }
    }.getOrDefault(emptyList())
    override fun schedule(text: String, atMillis: Long): Pair<ScheduledReminder?, String> {
        if (text.isBlank() || atMillis <= System.currentTimeMillis()) return null to "Choose a reminder time in the future."
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(app, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            return null to "Notification permission is required before EVE can schedule a deliverable reminder."
        val item = ScheduledReminder(UUID.randomUUID().toString(), text.trim(), atMillis)
        save(listOf(item) + all()); enqueue(item)
        return item to "Reminder scheduled. Android may defer delivery while the device is idle."
    }
    fun cancel(id: String): Boolean { val old=all(); val existed=old.any { it.id==id }; save(old.filterNot { it.id==id }); cancelAlarm(id); return existed }
    override fun cancelNext(): Boolean = all().filter { it.atMillis > System.currentTimeMillis() }.minByOrNull { it.atMillis }?.let { cancel(it.id) } ?: false
    fun reschedule(id: String, atMillis: Long): Boolean {
        val item=all().firstOrNull { it.id==id } ?: return false
        if(atMillis<=System.currentTimeMillis()) return false
        val changed=item.copy(atMillis=atMillis); save(all().map { if(it.id==id) changed else it }); enqueue(changed); return true
    }
    override fun rescheduleNext(atMillis: Long): Boolean = all().filter { it.atMillis > System.currentTimeMillis() }.minByOrNull { it.atMillis }?.let { reschedule(it.id, atMillis) } ?: false
    fun clearAll() {
        all().forEach { cancelAlarm(it.id) }
        prefs.edit { clear() }
    }
    fun restoreAfterReboot() { all().filter { it.atMillis>System.currentTimeMillis() }.forEach(::enqueue) }
    private fun save(list: List<ScheduledReminder>) { val a=JSONArray(); list.forEach { a.put(JSONObject().put("id",it.id).put("text",it.text).put("at",it.atMillis)) }; prefs.edit { putString("items",a.toString()) } }
    private fun pending(item: ScheduledReminder): PendingIntent = PendingIntent.getBroadcast(app, item.id.hashCode(), Intent(app, ReminderAlarmReceiver::class.java).setAction(ACTION).putExtra("id",item.id).putExtra("text",item.text), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    private fun enqueue(item: ScheduledReminder) { (app.getSystemService(Context.ALARM_SERVICE) as AlarmManager).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,item.atMillis,pending(item)) }
    private fun cancelAlarm(id: String) { val pi=PendingIntent.getBroadcast(app,id.hashCode(),Intent(app,ReminderAlarmReceiver::class.java).setAction(ACTION),PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE); if(pi!=null){(app.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pi);pi.cancel()} }
    companion object { const val ACTION="com.eve.assistant.REMINDER" }
}

class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val text=intent.getStringExtra("text") ?: return
        val id=intent.getStringExtra("id") ?: return
        val channel="eve_reminders"; val nm=context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        if(Build.VERSION.SDK_INT>=26) nm.createNotificationChannel(android.app.NotificationChannel(channel,"EVE reminders",android.app.NotificationManager.IMPORTANCE_DEFAULT))
        val notification=NotificationCompat.Builder(context,channel).setSmallIcon(com.eve.assistant.R.drawable.ic_launcher_foreground).setContentTitle("EVE reminder").setContentText(text).setAutoCancel(true).build()
        if(Build.VERSION.SDK_INT<33 || ContextCompat.checkSelfPermission(context,android.Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED) NotificationManagerCompat.from(context).notify(id.hashCode(),notification)
        AndroidReminderScheduler(context).cancel(id)
    }
}
