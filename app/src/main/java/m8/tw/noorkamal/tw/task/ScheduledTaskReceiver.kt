package m8.tw.noorkamal.tw.task

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import m8.tw.noorkamal.tw.R
import m8.tw.noorkamal.tw.agent.ActionExecutor
import m8.tw.noorkamal.tw.agent.AgentLlmEngine
import m8.tw.noorkamal.tw.data.ConversationHistoryStore
import m8.tw.noorkamal.tw.service.AutoAgentService
import m8.tw.noorkamal.tw.system.TelecomBridge

/**
 * Receives exact scheduled alarms AND device boot events.
 * Executes scheduled tasks (WhatsApp/Business msg, SMS, Call, App open, Agent)
 * directly with ZERO extra TW confirmation popup, and posts a result notification.
 */
class ScheduledTaskReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_RUN_TASK = "m8.tw.noorkamal.tw.ACTION_RUN_SCHEDULED_TASK"
        const val EXTRA_TASK_ID = "task_id"
        private const val CHANNEL_ID = "tw_scheduled_tasks"
        private const val TAG = "TWTaskReceiver"

        suspend fun executeTaskById(context: Context, taskId: String): Pair<Boolean, String> {
            val store = ConversationHistoryStore.getInstance(context)
            val task = store.getTasks().firstOrNull { it.id == taskId }
                ?: return false to "Task nahi mila."

            if (task.status == "CANCELLED") return true to "Cancelled"

            store.updateTaskStatus(taskId, "RUNNING")
            val (type, target, message) = NaturalTaskParser.ParsedTask.decodeDetails(task.details, task.platform)

            // Check if screen is locked (note: WhatsApp/UI automation requires unlocked screen on Android OS)
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            val locked = km.isKeyguardLocked

            val resultMsg: String = try {
                when (type) {
                    "sms" -> TelecomBridge.sendSms(context, target, message)
                    "call" -> TelecomBridge.makePhoneCall(context, target)
                    "whatsapp_msg", "wab_msg" -> {
                        val isBiz = type == "wab_msg"
                        val pkg = if (isBiz) "com.whatsapp.w4b" else "com.whatsapp"
                        if (locked) {
                            // 1) Try Direct Reply via NotificationListenerService (works even on lock screen!)
                            val replied = m8.tw.noorkamal.tw.service.TWNotificationListenerService.replyTo(target, message, context)
                            if (replied) {
                                "✅ Lock screen par direct reply se $target ko message bhej diya!"
                            } else if (m8.tw.noorkamal.tw.security.SecureKeyStore.isSmsFallbackWhenLockedEnabled(context)) {
                                // 2) Asleep-proof SMS Auto-Fallback so 6:00 AM message is never missed!
                                val smsRes = TelecomBridge.sendSms(context, target, message)
                                if (smsRes.startsWith("✅")) "✅ Phone locked tha — SMS fallback se $target ko bhej diya!"
                                else smsRes
                            } else if (m8.tw.noorkamal.tw.security.SecureKeyStore.isAutoRunOnUnlockEnabled(context)) {
                                // 3) Wait cleanly and auto-run the instant phone unlocks (ACTION_USER_PRESENT)
                                store.updateTaskStatus(taskId, "PENDING_UNLOCK")
                                postNotification(context, taskId.hashCode(), "TW Task Waiting",
                                    "Phone locked tha — unlock karte hi $target ko message bhej dunga.")
                                return false to "WAITING_UNLOCK"
                            } else {
                                "⚠️ Phone locked tha — unlock karke RUN dabayein ($target: $message)"
                            }
                        } else {
                            TelecomBridge.sendWhatsAppMessage(context, target, message, if (isBiz) "whatsapp_business" else "whatsapp")
                        }
                    }
                    "wa_call" -> {
                        if (locked) "⚠️ Phone locked tha — unlock karke call lagayein ($target)"
                        else TelecomBridge.makeMessagingAppCall(context, "whatsapp", target)
                    }
                    "wab_call" -> {
                        if (locked) "⚠️ Phone locked tha — unlock karke Business call lagayein ($target)"
                        else TelecomBridge.makeMessagingAppCall(context, "whatsapp_business", target)
                    }
                    "imo_call" -> {
                        if (locked) "⚠️ Phone locked tha — unlock karke IMO call lagayein ($target)"
                        else TelecomBridge.makeMessagingAppCall(context, "imo", target)
                    }
                    "open_app" -> {
                        val pm = context.packageManager
                        val q = target.lowercase(java.util.Locale.ROOT).filter { it.isLetterOrDigit() }
                        val intent = android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
                            addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                        }
                        val apps = pm.queryIntentActivities(intent, 0)
                        val match = apps.firstOrNull {
                            val lbl = it.loadLabel(pm).toString().lowercase(java.util.Locale.ROOT).filter { c -> c.isLetterOrDigit() }
                            lbl == q || lbl.contains(q) || it.activityInfo.packageName.lowercase(java.util.Locale.ROOT).contains(q)
                        }
                        val launch = match?.let { pm.getLaunchIntentForPackage(it.activityInfo.packageName) }
                        if (launch != null) {
                            launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(launch)
                            "✅ ${match.loadLabel(pm)} open kar diya."
                        } else {
                            "❌ '$target' app nahi mila."
                        }
                    }
                    else -> {
                        if (!AutoAgentService.isRunning()) {
                            "❌ Accessibility Service off hai — autonomous task nahi chal saka."
                        } else if (locked) {
                            "⚠️ Phone locked tha — unlock karke RUN NOW dabayein."
                        } else {
                            runAgentTask(context, message.ifBlank { task.details })
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Scheduled task error ($taskId)", e)
                "❌ Error: ${e.message}"
            }

            val ok = resultMsg.startsWith("✅")
            val finalStatus = when {
                ok -> "COMPLETED"
                resultMsg.startsWith("⚠️") -> "NEEDS_REVIEW"
                else -> "FAILED"
            }
            store.updateTaskStatus(taskId, finalStatus)
            TwActivityLog.add(
                context,
                task.platform,
                if (ok) "Done: $resultMsg" else "Not completed: $resultMsg"
            )
            postNotification(context, taskId.hashCode(), if (ok) "TW Task Done" else "TW Task Update", resultMsg)
            return ok to resultMsg
        }

        private suspend fun runAgentTask(context: Context, command: String): String {
            val finished = CompletableDeferred<Unit>()
            var lastStatus = ""
            val engine = AgentLlmEngine(context)
            val agentScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            engine.onStatusUpdate = { lastStatus = it }
            engine.onTaskFinished = { if (!finished.isCompleted) finished.complete(Unit) }

            return try {
                withContext(Dispatchers.Main.immediate) {
                    engine.startTask(command, agentScope)
                }
                withTimeout(2 * 60 * 1000L) { finished.await() }
                lastStatus.ifBlank { "✅ Task run complete." }
            } catch (e: Exception) {
                engine.cancelTask()
                "⚠️ Task timeout/interrupted: ${e.message}"
            } finally {
                engine.onTaskFinished = null
                agentScope.cancel()
            }
        }

        fun postNotification(context: Context, notifId: Int, title: String, text: String) {
            try {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val ch = NotificationChannel(CHANNEL_ID, "TW Scheduled Tasks", NotificationManager.IMPORTANCE_HIGH)
                    nm.createNotificationChannel(ch)
                }
                val n = NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setAutoCancel(true)
                    .build()
                nm.notify(notifId, n)
            } catch (e: Exception) {
                Log.w(TAG, "Notification post failed: ${e.message}")
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED) {
            TaskScheduler.reschedulePending(context)
            return
        }
        if (action != ACTION_RUN_TASK) return
        val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return

        val pending = goAsync()
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "TWAssistant:ScheduledTask"
        ).apply {
            setReferenceCounted(false)
            acquire(60_000L)
        }

        CoroutineScope(Dispatchers.IO).launch {
            try {
                executeTaskById(context.applicationContext, taskId)
            } finally {
                try { if (wakeLock.isHeld) wakeLock.release() } catch (_: Exception) {}
                pending.finish()
            }
        }
    }
}
