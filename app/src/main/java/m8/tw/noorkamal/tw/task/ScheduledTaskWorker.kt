package m8.tw.noorkamal.tw.task

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import m8.tw.noorkamal.tw.agent.AgentLlmEngine
import m8.tw.noorkamal.tw.data.ConversationHistoryStore
import m8.tw.noorkamal.tw.service.AutoAgentService
import kotlinx.coroutines.*

class ScheduledTaskWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    companion object {
        const val KEY_TASK_ID = "task_id"
        private const val TAG = "TWScheduledTask"
    }

    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_TASK_ID) ?: return Result.failure()
        val store = ConversationHistoryStore.getInstance(applicationContext)
        val task = store.getTasks().firstOrNull { it.id == id }
            ?: return Result.failure()

        if (task.status == "CANCELLED") return Result.success()

        if (!AutoAgentService.isRunning()) {
            store.updateTaskStatus(id, "PENDING")
            Log.w(TAG, "Accessibility unavailable; retrying")
            return Result.retry()
        }

        store.updateTaskStatus(id, "RUNNING")

        val finished = CompletableDeferred<Unit>()
        var lastStatus = ""
        val engine = AgentLlmEngine(applicationContext)
        val agentScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        engine.onStatusUpdate = { lastStatus = it }
        engine.onTaskFinished = {
            if (!finished.isCompleted) finished.complete(Unit)
        }

        val command = if (task.platform == "Other") task.details
            else "Use ${task.platform}. ${task.details}"

        try {
            withContext(Dispatchers.Main.immediate) {
                engine.startTask(command, agentScope)
            }

            withTimeout(9 * 60 * 1000L) {
                finished.await()
            }

            val finalStatus = if (lastStatus.startsWith("❌"))
                "FAILED" else "NEEDS_REVIEW"

            store.updateTaskStatus(id, finalStatus)
            Log.i(TAG, "Task $id ended: $finalStatus")
            return Result.success()

        } catch (e: CancellationException) {
            engine.cancelTask()
            store.updateTaskStatus(id, "PENDING")
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Task $id failed", e)
            engine.cancelTask()
            store.updateTaskStatus(id, "NEEDS_REVIEW")
            return Result.success()
        } finally {
            engine.onTaskFinished = null
            agentScope.cancel()
        }
    }
}
