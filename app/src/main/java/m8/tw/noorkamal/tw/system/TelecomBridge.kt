package m8.tw.noorkamal.tw.system

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * TelecomBridge — Iron Man Telecom & Contacts Subsystem.
 *
 * Capabilities:
 * - Search contacts by name or partial string
 * - Initiate direct phone calls or open dialer
 * - Direct SMS dispatch
 * - High-authority fallback via Shizuku shell if permissions are pending
 */
object TelecomBridge {

    private const val TAG = "TelecomBridge"

    data class ContactRecord(
        val name: String,
        val phoneNumber: String
    )

    /**
     * Searches device contacts matching the query.
     */
    private fun normalizeContactText(value: String): String =
        value.trim().lowercase().replace(Regex("\\s+"), " ")

    private fun normalizePhoneNumber(value: String): String =
        value.filter { it.isDigit() }

    fun searchContacts(context: Context, query: String): List<ContactRecord> {
        if (query.isBlank()) return emptyList()

        try {
            if (ContextCompat.checkSelfPermission(
                    context, android.Manifest.permission.READ_CONTACTS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                if (ShizukuBridge.hasShizukuPermission()) {
                    return queryContactsViaShizuku(query)
                }
                return emptyList()
            }

            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            val selection =
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
            val selectionArgs = arrayOf("%${query.trim()}%")
            val matches = mutableListOf<ContactRecord>()

            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} COLLATE NOCASE ASC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
                )
                val numberIdx = cursor.getColumnIndex(
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                )

                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIdx)?.trim().orEmpty()
                    val number = cursor.getString(numberIdx)?.trim().orEmpty()
                    if (name.isNotBlank() && number.isNotBlank()) {
                        matches.add(ContactRecord(name, number))
                    }
                }
            }

            // Remove duplicate rows/numbers before deciding whether the match is ambiguous.
            val unique = matches.distinctBy { normalizePhoneNumber(it.phoneNumber) }
            val exactName = normalizeContactText(query)
            val exactMatches = unique.filter {
                normalizeContactText(it.name) == exactName
            }

            return (if (exactMatches.isNotEmpty()) exactMatches else unique).take(20)
        } catch (e: Exception) {
            Log.e(TAG, "Error searching contacts for '$query'", e)
            return emptyList()
        }
    }

    private fun describeContactChoices(contacts: List<ContactRecord>): String {
        return contacts.take(10).joinToString("; ") {
            "${it.name} (${it.phoneNumber})"
        }
    }

    private fun queryContactsViaShizuku(query: String): List<ContactRecord> {
        // Fallback using Shizuku content query
        return emptyList()
    }

    /**
     * Places a phone call to the specified number or contact name.
     */
    suspend fun makePhoneCall(context: Context, target: String): String {
        // 1. Check if target is already a numeric phone number
        val cleaned = target.replace("[^+0-9*#]".toRegex(), "")
        val phoneNumber = if (cleaned.length >= 3) {
            cleaned
        } else {
            // Search contact by name
            val contacts = searchContacts(context, target)
            if (contacts.isEmpty()) {
                return "Contact '$target' was not found in your phonebook, Sir."
            }
            if (contacts.size > 1) {
                return "Multiple contacts match '$target': ${describeContactChoices(contacts)}. Please specify the exact contact before calling."
            }
            contacts.single().phoneNumber
        }

        // 2. Attempt direct call via Shizuku ADB shell (Instant, no UI dialog)
        if (ShizukuBridge.hasShizukuPermission()) {
            val res = ShizukuBridge.executeShell("am start -a android.intent.action.CALL -d tel:$phoneNumber")
            if (res.isSuccess) {
                return "Calling $target now, Sir."
            }
        }

        // 3. Fallback to Android Intent
        return try {
            val callIntent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$phoneNumber")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
                context.startActivity(callIntent)
                "Calling $target now, Sir."
            } else {
                val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phoneNumber")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(dialIntent)
                "Dialer opened for $target. CALL_PHONE permission is required for direct calling, Sir."
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initiate call to $phoneNumber", e)
            "Could not initiate call: ${e.message}"
        }
    }

    /**
     * Sends an SMS message to the specified recipient.
     */
    suspend fun sendSms(context: Context, target: String, message: String): String {
        val cleaned = target.replace("[^+0-9*#]".toRegex(), "")
        val phoneNumber = if (cleaned.length >= 3) {
            cleaned
        } else {
            val contacts = searchContacts(context, target)
            if (contacts.isEmpty()) {
                return "Contact '$target' was not found, Sir."
            }
            if (contacts.size > 1) {
                return "Multiple contacts match '$target': ${describeContactChoices(contacts)}. Please specify the exact contact before sending this SMS."
            }
            contacts.single().phoneNumber
        }

        // 1. Try via Shizuku shell
        if (ShizukuBridge.hasShizukuPermission()) {
            val res = ShizukuBridge.executeShell("service call isms 7 i32 0 s16 \"com.android.mms.service\" s16 \"null\" s16 \"$phoneNumber\" s16 \"null\" s16 \"$message\" s16 \"null\" s16 \"null\" i32 0 i64 0")
            if (res.isSuccess) {
                return "SMS transmitted to $phoneNumber: \"$message\""
            }
        }

        // 2. Direct SmsManager
        return try {
            if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
                @Suppress("DEPRECATION")
                val smsManager = SmsManager.getDefault()
                smsManager.sendTextMessage(phoneNumber, null, message, null, null)
                "SMS successfully sent to $phoneNumber, Sir."
            } else {
                val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$phoneNumber")).apply {
                    putExtra("sms_body", message)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                "SMS app opened for $phoneNumber. Grant SEND_SMS permission for automatic dispatch, Sir."
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send SMS to $phoneNumber", e)
            "Could not send SMS: ${e.message}"
        }
    }

    /**
     * Best-effort third-party voice call using the app's visible UI.
     * Does not send messages or silently claim a call was connected.
     */
    suspend fun makeMessagingAppCall(
        context: Context,
        app: String,
        target: String
    ): String {
        val cleaned = target.replace("[^+0-9]".toRegex(), "")
        val contact = if (cleaned.length >= 3) {
            ContactRecord(target, cleaned)
        } else {
            val matches = searchContacts(context, target)
            if (matches.isEmpty()) return "Contact '$target' was not found."
            if (matches.size > 1) {
                return "Multiple contacts match '$target': ${describeContactChoices(matches)}. Specify the exact contact."
            }
            matches.single()
        }

        val packageName: String
        val launchIntent: Intent

        return try {
            if (app.equals("whatsapp", true)) {
                packageName = "com.whatsapp"
                if (context.packageManager.getLaunchIntentForPackage(packageName) == null) {
                    return "WhatsApp is not installed."
                }
                launchIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://wa.me/${contact.phoneNumber.replace("[^0-9]".toRegex(), "")}")
                ).setPackage(packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            } else {
                val pm = context.packageManager
                val imoApp = pm.getInstalledApplications(0).firstOrNull {
                    pm.getApplicationLabel(it).toString().contains("imo", true)
                } ?: return "IMO app was not found."
                packageName = imoApp.packageName
                launchIntent = pm.getLaunchIntentForPackage(packageName)
                    ?: return "Could not open IMO."
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            context.startActivity(launchIntent)
            kotlinx.coroutines.delay(1800)

            val service = m8.tw.noorkamal.tw.service.AutoAgentService.instance
                ?: return "$app opened, but Accessibility Service is unavailable."

            fun collect(
                node: android.view.accessibility.AccessibilityNodeInfo?,
                out: MutableList<android.view.accessibility.AccessibilityNodeInfo>,
                depth: Int = 0
            ) {
                if (node == null || depth > 18 || out.size > 250) return
                out.add(node)
                for (i in 0 until node.childCount) {
                    collect(node.getChild(i), out, depth + 1)
                }
            }

            fun visibleNodes(): List<android.view.accessibility.AccessibilityNodeInfo> {
                val result = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
                collect(service.getRootNode(), result)
                return result
            }

            fun label(n: android.view.accessibility.AccessibilityNodeInfo): String =
                listOf(n.text, n.contentDescription)
                    .filterNotNull().joinToString(" ").lowercase()

            if (app.equals("imo", true)) {
                val search = visibleNodes().firstOrNull {
                    it.isEditable || label(it).contains("search")
                }
                if (search != null) {
                    if (search.isEditable) {
                        val args = android.os.Bundle().apply {
                            putCharSequence(
                                android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                contact.name
                            )
                        }
                        search.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    } else {
                        service.clickNode(search)
                    }
                    kotlinx.coroutines.delay(900)
                }

                val person = visibleNodes().firstOrNull {
                    label(it).contains(contact.name.lowercase()) && it.isClickable
                }
                if (person == null) {
                    return "IMO opened, but contact '${contact.name}' was not identifiable on screen."
                }
                service.clickNode(person)
                kotlinx.coroutines.delay(1200)
            }

            // Only click an explicitly labelled, directly clickable voice-call control.
            // Never climb to a clickable parent: that can activate WhatsApp's overflow menu.
            val nodesNow = visibleNodes()
            nodesNow.forEach { node ->
                val nodeLabel = label(node).trim()
                if (nodeLabel.isNotBlank()) {
                    val bounds = android.graphics.Rect()
                    node.getBoundsInScreen(bounds)
                    Log.d(
                        TAG,
                        "CALL_UI_NODE app=$app label=$nodeLabel clickable=${node.isClickable} class=${node.className} bounds=$bounds"
                    )
                }
            }

            val callButton = nodesNow.firstOrNull { node ->
                val text = label(node).trim().lowercase(java.util.Locale.ROOT)
                val isExactVoiceCall = text == "voice call" ||
                    text == "audio call" || text == "start voice call"
                isExactVoiceCall && node.isClickable
            }

            if (callButton == null) {
                return "$app opened for ${contact.name}, but no exact voice-call button was found. No option was clicked and no call was started."
            }

            val clicked = callButton.performAction(
                android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK
            )
            if (clicked) {
                "Voice-call button selected in $app for ${contact.name}. Check the app to confirm the call started."
            } else {
                "The exact voice-call button was found, but Android did not activate it for ${contact.name}."
            }
        } catch (e: Exception) {
            Log.e(TAG, "$app call launch failed", e)
            "Could not start $app call: ${e.message}"
        }
    }

}
