package m8.tw.noorkamal.tw.system

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.ContactsContract
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import m8.tw.noorkamal.tw.R
import m8.tw.noorkamal.tw.data.ConversationHistoryStore
import m8.tw.noorkamal.tw.security.SecureKeyStore
import m8.tw.noorkamal.tw.service.TWNotificationListenerService
import m8.tw.noorkamal.tw.task.ScheduledTaskReceiver

/**
 * Handles:
 * 1) Incoming phone call voice announcement + Answer/Cut notification buttons
 * 2) Sending auto-drafted message replies directly from notification action
 * 3) Auto-running PENDING_UNLOCK scheduled tasks the instant user unlocks phone (ACTION_USER_PRESENT)
 */
class IncomingCallReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_ANSWER_CALL = "m8.tw.noorkamal.tw.ACTION_ANSWER_CALL"
        const val ACTION_REJECT_CALL = "m8.tw.noorkamal.tw.ACTION_REJECT_CALL"
        const val ACTION_SEND_DRAFT = "m8.tw.noorkamal.tw.ACTION_SEND_DRAFT"

        private const val CALL_CHANNEL_ID = "tw_incoming_calls"
        private const val CALL_NOTIF_ID = 9201
        const val DRAFT_NOTIF_ID = 9202
        private const val TAG = "TWCallReceiver"

        fun postDraftNotification(context: Context, draft: SmartVoiceHub.DraftReply) {
            try {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    nm.createNotificationChannel(
                        NotificationChannel(CALL_CHANNEL_ID, "TW Calls & Draft Replies", NotificationManager.IMPORTANCE_HIGH)
                    )
                }
                val sendIntent = Intent(context, IncomingCallReceiver::class.java).apply {
                    action = ACTION_SEND_DRAFT
                }
                val sendPi = PendingIntent.getBroadcast(
                    context, 401, sendIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val body = "${draft.appName} • ${draft.sender}: \"${draft.incomingText}\"\nDraft Reply: \"${draft.draftText}\""
                val notif = NotificationCompat.Builder(context, CALL_CHANNEL_ID)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("TW Auto-Draft Reply • ${draft.sender}")
                    .setContentText("Draft: ${draft.draftText}")
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                    .addAction(0, "SEND REPLY", sendPi)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setAutoCancel(true)
                    .build()
                nm.notify(DRAFT_NOTIF_ID, notif)
            } catch (e: Exception) {
                Log.w(TAG, "Draft notif failed: ${e.message}")
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return

        when (action) {
            Intent.ACTION_USER_PRESENT -> {
                if (!SecureKeyStore.isAutoRunOnUnlockEnabled(context)) return
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val store = ConversationHistoryStore.getInstance(context)
                        val waiting = store.getPendingUnlockTasks()
                        for (task in waiting) {
                            ScheduledTaskReceiver.executeTaskById(context.applicationContext, task.id)
                        }
                    } finally {
                        pending.finish()
                    }
                }
            }

            ACTION_ANSWER_CALL -> {
                val res = SmartVoiceHub.answerIncomingCall(context)
                SmartVoiceHub.speak(context, res)
                cancelNotif(context, CALL_NOTIF_ID)
            }

            ACTION_REJECT_CALL -> {
                val res = SmartVoiceHub.rejectIncomingCall(context)
                SmartVoiceHub.speak(context, res)
                cancelNotif(context, CALL_NOTIF_ID)
            }

            ACTION_SEND_DRAFT -> {
                val draft = SmartVoiceHub.latestDraft
                if (draft != null) {
                    val sent = TWNotificationListenerService.replyTo(draft.notifKey, draft.draftText, context)
                    SmartVoiceHub.speak(
                        context,
                        if (sent) "${draft.sender} ko reply bhej diya hai." else "Direct reply fail hua."
                    )
                    if (sent) SmartVoiceHub.latestDraft = null
                }
                cancelNotif(context, DRAFT_NOTIF_ID)
            }

            TelephonyManager.ACTION_PHONE_STATE_CHANGED -> {
                val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
                if (state == TelephonyManager.EXTRA_STATE_RINGING) {
                    SmartVoiceHub.isRinging = true
                    if (!SecureKeyStore.isIncomingCallAnnouncerEnabled(context)) return

                    @Suppress("DEPRECATION")
                    val rawNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty()
                    val callerName = resolveCallerName(context, rawNumber)
                        .ifBlank { if (rawNumber.isNotBlank()) rawNumber else "Unknown caller" }
                    SmartVoiceHub.lastCallerLabel = callerName

                    SmartVoiceHub.speak(context, "$callerName ka call aa raha hai. Uthana hai ya cut karna hai?")
                    postCallNotification(context, callerName)
                } else {
                    SmartVoiceHub.isRinging = false
                    cancelNotif(context, CALL_NOTIF_ID)
                }
            }
        }
    }

    private fun resolveCallerName(context: Context, number: String): String {
        if (number.isBlank()) return ""
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return number
        }
        return try {
            val uri = android.net.Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                android.net.Uri.encode(number)
            )
            context.contentResolver.query(
                uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.trim().orEmpty() else ""
            }.orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun postCallNotification(context: Context, caller: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(CALL_CHANNEL_ID, "TW Calls & Draft Replies", NotificationManager.IMPORTANCE_HIGH)
                )
            }
            val ansPi = PendingIntent.getBroadcast(
                context, 301, Intent(context, IncomingCallReceiver::class.java).setAction(ACTION_ANSWER_CALL),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val rejPi = PendingIntent.getBroadcast(
                context, 302, Intent(context, IncomingCallReceiver::class.java).setAction(ACTION_REJECT_CALL),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val n = NotificationCompat.Builder(context, CALL_CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Incoming Call: $caller")
                .setContentText("Uthana hai ya cut karna hai?")
                .addAction(0, "ANSWER", ansPi)
                .addAction(0, "CUT", rejPi)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setOngoing(true)
                .build()
            nm.notify(CALL_NOTIF_ID, n)
        } catch (e: Exception) {
            Log.w(TAG, "Call notif failed: ${e.message}")
        }
    }

    private fun cancelNotif(context: Context, id: Int) {
        try {
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(id)
        } catch (_: Exception) {}
    }
}
