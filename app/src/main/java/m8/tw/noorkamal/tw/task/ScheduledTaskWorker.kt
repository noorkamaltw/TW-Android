package m8.tw.noorkamal.tw.task

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/**
 * Delegates immediate & fallback scheduled task execution to ScheduledTaskReceiver.executeTaskById()
 * so WhatsApp/Business messages, SMS, calls, and agent tasks run directly with zero extra popup.
 */
class ScheduledTaskWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    companion object {
        const val KEY_TASK_ID = "task_id"
    }

    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_TASK_ID) ?: return Result.failure()
        ScheduledTaskReceiver.executeTaskById(applicationContext, id)
        return Result.success()
    }
}
