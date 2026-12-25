package m8.tw.noorkamal.tw.task

import android.content.Context
import androidx.work.*
import m8.tw.noorkamal.tw.data.ConversationHistoryStore
import java.util.concurrent.TimeUnit

object TaskScheduler {
    private fun uniqueName(id: String) = "tw_task_$id"

    fun schedule(context: Context, id: String, scheduledAt: Long?) {
        val delay = ((scheduledAt ?: System.currentTimeMillis()) -
            System.currentTimeMillis()).coerceAtLeast(0L)

        val request = OneTimeWorkRequestBuilder<ScheduledTaskWorker>()
            .setInputData(workDataOf(ScheduledTaskWorker.KEY_TASK_ID to id))
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag("tw_scheduled_task")
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            uniqueName(id), ExistingWorkPolicy.KEEP, request
        )
    }

    fun reschedulePending(context: Context) {
        ConversationHistoryStore.getInstance(context)
            .getPendingTasks()
            .forEach { schedule(context, it.id, it.scheduledAt) }
    }

    fun cancel(context: Context, id: String) {
        WorkManager.getInstance(context).cancelUniqueWork(uniqueName(id))
        ConversationHistoryStore.getInstance(context)
            .updateTaskStatus(id, "CANCELLED")
    }
}
