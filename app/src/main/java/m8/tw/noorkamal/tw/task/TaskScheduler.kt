package m8.tw.noorkamal.tw.task

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import m8.tw.noorkamal.tw.data.ConversationHistoryStore
import java.util.concurrent.TimeUnit

/**
 * Exact Task Scheduler for TW Assistant.
 * Uses AlarmManager.setExactAndAllowWhileIdle() for exact wake-up times (e.g. 06:00 AM),
 * with safe fallback to WorkManager when immediate or exact alarm permission is unavailable.
 */
object TaskScheduler {
    private const val TAG = "TWTaskScheduler"
    private fun uniqueName(id: String) = "tw_task_$id"

    private fun buildAlarmIntent(context: Context, id: String): PendingIntent {
        val intent = Intent(context, ScheduledTaskReceiver::class.java).apply {
            action = ScheduledTaskReceiver.ACTION_RUN_TASK
            putExtra(ScheduledTaskReceiver.EXTRA_TASK_ID, id)
        }
        return PendingIntent.getBroadcast(
            context,
            id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun schedule(context: Context, id: String, scheduledAt: Long?) {
        val now = System.currentTimeMillis()
        if (scheduledAt == null || scheduledAt <= now + 3_000L) {
            runNow(context, id)
            return
        }

        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = buildAlarmIntent(context, id)

        try {
            val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.canScheduleExactAlarms()
            } else true

            if (canExact) {
                // setAlarmClock() wakes device reliably on the exact minute even in deep Doze / OEM battery savers!
                val showIntent = PendingIntent.getActivity(
                    context,
                    id.hashCode(),
                    Intent(context, m8.tw.noorkamal.tw.MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                try {
                    val info = AlarmManager.AlarmClockInfo(scheduledAt, showIntent)
                    am.setAlarmClock(info, pi)
                    Log.i(TAG, "AlarmClock scheduled for task $id at $scheduledAt")
                } catch (_: Exception) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, scheduledAt, pi)
                    Log.i(TAG, "Exact alarm scheduled for task $id at $scheduledAt")
                }
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, scheduledAt, pi)
                Log.w(TAG, "Exact alarm unavailable; used setAndAllowWhileIdle for $id")
            }
        } catch (se: SecurityException) {
            Log.w(TAG, "Exact alarm SecurityException; falling back to WorkManager: ${se.message}")
            enqueueWork(context, id, (scheduledAt - now).coerceAtLeast(0L))
        }
    }

    fun runNow(context: Context, id: String) {
        enqueueWork(context, id, 0L)
    }

    private fun enqueueWork(context: Context, id: String, delayMs: Long) {
        val request = OneTimeWorkRequestBuilder<ScheduledTaskWorker>()
            .setInputData(workDataOf(ScheduledTaskWorker.KEY_TASK_ID to id))
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 20, TimeUnit.SECONDS)
            .addTag("tw_scheduled_task")
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            uniqueName(id), ExistingWorkPolicy.REPLACE, request
        )
    }

    fun reschedulePending(context: Context) {
        ConversationHistoryStore.getInstance(context)
            .getPendingTasks()
            .forEach { task ->
                val target = task.scheduledAt
                if (target != null && target > System.currentTimeMillis()) {
                    schedule(context, task.id, target)
                }
            }
    }

    fun cancel(context: Context, id: String) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(buildAlarmIntent(context, id))
        WorkManager.getInstance(context).cancelUniqueWork(uniqueName(id))
        ConversationHistoryStore.getInstance(context).updateTaskStatus(id, "CANCELLED")
    }

    fun delete(context: Context, id: String) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(buildAlarmIntent(context, id))
        WorkManager.getInstance(context).cancelUniqueWork(uniqueName(id))
        ConversationHistoryStore.getInstance(context).deleteTask(id)
    }

    fun clearAll(context: Context) {
        val store = ConversationHistoryStore.getInstance(context)
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        store.getTasks().forEach { t ->
            am.cancel(buildAlarmIntent(context, t.id))
            WorkManager.getInstance(context).cancelUniqueWork(uniqueName(t.id))
        }
        store.clearAllTasks()
    }
}
