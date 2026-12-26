package com.taigashinohara.migakeru

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * 毎日のリマインダー通知のスケジューリングと発火処理。
 * 未完了かつ休養日でないチャレンジが残っている日だけ静かに通知する。
 */
object ReminderScheduler {

    const val ACTION_REMINDER = "com.taigashinohara.migakeru.ACTION_DAILY_REMINDER"
    const val CHANNEL_ID = "migakeru_daily_reminder"
    const val NOTIFICATION_ID = 7101
    internal const val TARGET_DATE = "reminder_date"
    private const val REQUEST_CODE = 7101

    const val PREF_ENABLED = "reminder_enabled"
    const val PREF_HOUR = "reminder_hour"
    const val PREF_MINUTE = "reminder_minute"

    private val dateFmt = DateTimeFormatter.ISO_LOCAL_DATE

    fun isEnabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(PREF_ENABLED, false)

    fun hour(prefs: SharedPreferences): Int =
        prefs.getInt(PREF_HOUR, MigakeruLogic.DEFAULT_REMINDER_HOUR).coerceIn(0, 23)

    fun minute(prefs: SharedPreferences): Int =
        prefs.getInt(PREF_MINUTE, MigakeruLogic.DEFAULT_REMINDER_MINUTE).coerceIn(0, 59)

    fun formatTime(hour: Int, minute: Int): String =
        "%02d:%02d".format(hour.coerceIn(0, 23), minute.coerceIn(0, 59))

    fun hasNotificationPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "毎日のリマインダー",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "未完了のチャレンジがある日だけお知らせします"
        }
        nm.createNotificationChannel(channel)
    }

    private fun alarmPendingIntent(context: Context, date: String? = null): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).setAction(ACTION_REMINDER)
            .putExtra(TARGET_DATE, date)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, REQUEST_CODE, intent, flags)
    }

    fun schedule(
        context: Context,
        hour: Int,
        minute: Int,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): Long {
        val triggerAt = MigakeruLogic.nextReminderTriggerMillis(now, hour, minute)
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return triggerAt
        val date = java.time.Instant.ofEpochMilli(triggerAt).atZone(now.zone).toLocalDate()
        val pi = alarmPendingIntent(context, date.toString())
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        return triggerAt
    }

    internal fun onAlarm(context: Context, intent: Intent, now: ZonedDateTime) {
        // Inexact alarms can arrive after midnight. Never borrow the next day's tasks.
        if (intent.getStringExtra(TARGET_DATE) == now.toLocalDate().toString()) {
            showReminderIfNeeded(context, now)
        }
        syncFromPrefs(context, now)
    }

    fun dismiss(context: Context) {
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
    }

    fun cancel(context: Context) {
        dismiss(context)
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        alarmManager.cancel(alarmPendingIntent(context))
    }

    fun syncFromPrefs(context: Context, now: ZonedDateTime = ZonedDateTime.now()) {
        val prefs = context.getSharedPreferences("migakeru", Context.MODE_PRIVATE)
        if (isEnabled(prefs)) {
            schedule(context, hour(prefs), minute(prefs), now)
        } else {
            cancel(context)
        }
    }

    /**
     * 未完了のアクティブチャレンジがある日だけ通知を表示する。
     * 実際に通知を出したら true、休養日や全完了・権限不足でスキップしたら false を返す。
     */
    fun showReminderIfNeeded(
        context: Context,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): Boolean {
        val prefs = context.getSharedPreferences("migakeru", Context.MODE_PRIVATE)
        // Never leave a previous day's reminder behind, even if today is a rest day.
        dismiss(context)
        if (!isEnabled(prefs)) return false

        val today = now.toLocalDate()
        val settled = prefs.getString("score_settled_until", null)
        if (settled != null && today.toString() <= settled) return false
        val setIds = (prefs.getStringSet("ch_set", emptySet()) ?: emptySet()).toList()
        val allDone = prefs.getStringSet("done", emptySet()) ?: emptySet()
        val suffix = "@${today.format(dateFmt)}"
        val doneToday = allDone.filter { it.endsWith(suffix) }
            .map { it.substringBeforeLast('@') }.toSet()
        val schedules = (prefs.getStringSet("ch_schedules", emptySet()) ?: emptySet())
            .mapNotNull { entry ->
                val id = entry.substringBefore("=", "")
                val raw = entry.substringAfter("=", "")
                if (id.isEmpty()) null else MigakeruLogic.parseSchedule(raw)?.let { id to it }
            }.toMap()

        val pending = MigakeruLogic.pendingReminderCount(
            setIds, doneToday, today, allDone, schedules, HabitBreaks(prefs).on(today),
        )
        val message = MigakeruLogic.reminderMessage(pending) ?: return false
        if (!hasNotificationPermission(context)) return false

        ensureChannel(context)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            context,
            REQUEST_CODE + 1,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.line))
            .setContentTitle("ミガケル")
            .setContentText(message)
            .setAutoCancel(true)
            .setTimeoutAfter(java.time.Duration.between(now, today.plusDays(1).atStartOfDay(now.zone)).toMillis().coerceAtLeast(1L))
            .setContentIntent(contentPi)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        return try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        when (action) {
            ReminderScheduler.ACTION_REMINDER -> ReminderScheduler.onAlarm(context, intent, ZonedDateTime.now())
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> {
                ReminderScheduler.dismiss(context)
                ReminderScheduler.syncFromPrefs(context)
            }
        }
    }
}
