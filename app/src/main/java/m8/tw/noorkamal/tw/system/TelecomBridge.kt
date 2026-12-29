package m8.tw.noorkamal.tw.system

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.telephony.SmsManager
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import m8.tw.noorkamal.tw.agent.UiTreeExtractor
import m8.tw.noorkamal.tw.service.AutoAgentService
import java.util.Locale

/**
 * TelecomBridge — Telecom, Contacts, WhatsApp, WhatsApp Business & IMO Subsystem.
 *
 * Improvements:
 * - Supports both WhatsApp (com.whatsapp) and WhatsApp Business (com.whatsapp.w4b)
 * - Fast UI polling instead of fixed 1.8s+ delays
 * - Multi-window & parent-walk/gesture fallback for Voice Call & Send buttons
 * - Android 12+ SmsManager API & safe removal of broken hardcoded `service call isms 7`
 * - Direct execution without extra internal confirmation deadlocks
 */
object TelecomBridge {

    private const val TAG = "TelecomBridge"
    private const val PKG_WHATSAPP = "com.whatsapp"
    private const val PKG_WHATSAPP_BUSINESS = "com.whatsapp.w4b"

    data class ContactRecord(
        val name: String,
        val phoneNumber: String
    )

    private fun normalizeContactText(value: String): String =
        value.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

    private fun normalizePhoneNumber(value: String): String =
        value.filter { it.isDigit() }

    /** Resolve target WhatsApp package: supports regular WhatsApp & WhatsApp Business seamlessly. */
    fun resolveWhatsAppPackage(context: Context, requestedApp: String): String? {
        val pm = context.packageManager
        val hasWa = pm.getLaunchIntentForPackage(PKG_WHATSAPP) != null
        val hasBiz = pm.getLaunchIntentForPackage(PKG_WHATSAPP_BUSINESS) != null
        val req = requestedApp.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
        return when {
            req.contains("business") || req.contains("w4b") || req == "wb" ->
                if (hasBiz) PKG_WHATSAPP_BUSINESS else if (hasWa) PKG_WHATSAPP else null
            req == "whatsapp" ->
                if (hasWa) PKG_WHATSAPP else if (hasBiz) PKG_WHATSAPP_BUSINESS else null
            else ->
                if (hasWa) PKG_WHATSAPP else if (hasBiz) PKG_WHATSAPP_BUSINESS else null
        }
    }

    private fun formatWaNumber(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        // If 10-digit Indian mobile number without country code, prepend 91 for wa.me deep links
        return if (digits.length == 10 && digits.first() in '6'..'9') "91$digits" else digits
    }

    private fun normalizeCompact(value: String): String =
        value.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + cost)
                prev = tmp
            }
        }
        return dp[b.length]
    }

    private fun contactSimilarity(query: String, name: String): Double {
        val qCompact = normalizeCompact(query)
        val nCompact = normalizeCompact(name)
        if (qCompact.isEmpty() || nCompact.isEmpty()) return 0.0
        if (qCompact == nCompact) return 1.0
        if (nCompact.contains(qCompact) || qCompact.contains(nCompact)) {
            val ratio = minOf(qCompact.length, nCompact.length).toDouble() / maxOf(qCompact.length, nCompact.length)
            return 0.78 + 0.20 * ratio
        }
        val dist = levenshtein(qCompact, nCompact)
        val maxLen = maxOf(qCompact.length, nCompact.length).toDouble()
        val charSim = (1.0 - dist / maxLen).coerceAtLeast(0.0)

        // Token-level match (helps "sayedulamin" vs "Sayedul Amin" and partial names)
        val qTokens = normalizeContactText(query).split(" ").filter { it.length >= 2 }
        val nTokens = normalizeContactText(name).split(" ").filter { it.length >= 2 }
        var tokenHits = 0.0
        if (qTokens.isNotEmpty() && nTokens.isNotEmpty()) {
            for (qt in qTokens) {
                val best = nTokens.maxOfOrNull { nt ->
                    val d = levenshtein(qt, nt)
                    1.0 - d / maxOf(qt.length, nt.length).toDouble()
                } ?: 0.0
                if (best >= 0.65) tokenHits += best
            }
            tokenHits /= qTokens.size
        }
        return maxOf(charSim, tokenHits * 0.95)
    }

    fun searchContacts(context: Context, query: String): List<ContactRecord> {
        if (query.isBlank()) return emptyList()

        try {
            if (ContextCompat.checkSelfPermission(
                    context, android.Manifest.permission.READ_CONTACTS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return emptyList()
            }

            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )

            // Load phonebook so fuzzy / pronunciation / no-space matches ("sayedulamin" -> "Sayedul Amin") ALWAYS work!
            val all = mutableListOf<ContactRecord>()
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} COLLATE NOCASE ASC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numberIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIdx)?.trim().orEmpty()
                    val number = cursor.getString(numberIdx)?.trim().orEmpty()
                    if (name.isNotBlank() && number.isNotBlank()) {
                        all.add(ContactRecord(name, number))
                    }
                }
            }

            val unique = all.distinctBy { "${normalizeCompact(it.name)}|${normalizePhoneNumber(it.phoneNumber)}" }
            val qCompact = normalizeCompact(query)

            // 1) Exact or space-stripped exact match ("sayedulamin" == "Sayedul Amin")
            val exact = unique.filter { normalizeCompact(it.name) == qCompact }
            if (exact.isNotEmpty()) return exact.distinctBy { normalizePhoneNumber(it.phoneNumber) }.take(10)

            // 2) Scored fuzzy + pronunciation + substring matches
            val scored = unique
                .map { it to contactSimilarity(query, it.name) }
                .filter { it.second >= 0.48 }
                .sortedByDescending { it.second }
                .map { it.first }
                .distinctBy { normalizePhoneNumber(it.phoneNumber) }

            return scored.take(12)
        } catch (e: Exception) {
            Log.e(TAG, "Error searching contacts for '$query'", e)
            return emptyList()
        }
    }

    private fun describeContactChoices(contacts: List<ContactRecord>): String =
        contacts.take(10).joinToString("; ") { "${it.name} (${it.phoneNumber})" }

    private fun resolveTargetContact(context: Context, target: String): Pair<ContactRecord?, String?> {
        val cleaned = target.replace("[^+0-9*#]".toRegex(), "")
        if (cleaned.length >= 3) {
            return ContactRecord(target, cleaned) to null
        }
        val contacts = searchContacts(context, target)
        if (contacts.isEmpty()) {
            val noPerm = ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.READ_CONTACTS
            ) != PackageManager.PERMISSION_GRANTED
            return null to if (noPerm) {
                "Contacts permission allow karein (Android OS requirement) ya phone number bol kar call/message karein."
            } else {
                "Contact '$target' phonebook me nahi mila. Koi related contact bhi match nahi hua."
            }
        }
        val qCompact = normalizeCompact(target)
        val exact = contacts.filter { normalizeCompact(it.name) == qCompact }
        if (exact.size == 1) return exact.single() to null
        if (contacts.size == 1 && contactSimilarity(target, contacts.single().name) >= 0.72) {
            return contacts.single() to null
        }
        if (contacts.size == 1) {
            val only = contacts.single()
            return null to "Exact match '$target' nahi mila, lekin related contact mila: ${only.name} (${only.phoneNumber}). Kya ise call/message karun?"
        }
        return null to "Related contacts mile '$target' ke liye: ${describeContactChoices(contacts)}. Kisko call/message karna hai?"
    }

    /** Places a phone call immediately (uses CALL_PHONE or Shizuku, else opens dialer). */
    suspend fun makePhoneCall(context: Context, target: String): String {
        val (contact, err) = resolveTargetContact(context, target)
        if (contact == null) return err ?: "Contact nahi mila."
        val phoneNumber = contact.phoneNumber

        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
            return try {
                val callIntent = Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(phoneNumber)}")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(callIntent)
                "✅ ${contact.name} ko call laga raha hoon."
            } catch (e: Exception) {
                Log.e(TAG, "ACTION_CALL failed for $phoneNumber", e)
                "❌ Call fail hui: ${e.message}"
            }
        }

        if (ShizukuBridge.hasShizukuPermission()) {
            val res = ShizukuBridge.executeShell("am start -a android.intent.action.CALL -d tel:${Uri.encode(phoneNumber)}")
            if (res.isSuccess) return "✅ ${contact.name} ko Shizuku se call laga raha hoon."
        }

        return try {
            val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(phoneNumber)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(dialIntent)
            "Dialer open kar diya hai (${contact.name}). Direct call ke liye phone App Info me Phone permission allow karein."
        } catch (e: Exception) {
            "❌ Call start nahi hui: ${e.message}"
        }
    }

    /** Sends an SMS immediately using Android 12+ SmsManager (no broken hardcoded isms call). */
    suspend fun sendSms(context: Context, target: String, message: String): String {
        if (message.isBlank()) return "❌ Message khaali hai."
        val (contact, err) = resolveTargetContact(context, target)
        if (contact == null) return err ?: "Contact nahi mila."
        val phoneNumber = contact.phoneNumber

        return try {
            if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
                val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(SmsManager::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    SmsManager.getDefault()
                }
                if (smsManager != null) {
                    val parts = smsManager.divideMessage(message)
                    if (parts.size > 1) {
                        smsManager.sendMultipartTextMessage(phoneNumber, null, parts, null, null)
                    } else {
                        smsManager.sendTextMessage(phoneNumber, null, message, null, null)
                    }
                    return "✅ SMS bhej diya gaya (${contact.name})."
                }
            }

            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(phoneNumber)}")).apply {
                putExtra("sms_body", message)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "SMS app khol diya hai (${contact.name}). Direct auto-send ke liye SMS permission allow karein."
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send SMS to $phoneNumber", e)
            "❌ SMS error: ${e.message}"
        }
    }

    /**
     * Send a direct WhatsApp or WhatsApp Business message via wa.me deep link + Accessibility Send click.
     */
    suspend fun sendWhatsAppMessage(
        context: Context,
        target: String,
        message: String,
        requestedApp: String = "whatsapp"
    ): String {
        if (message.isBlank()) return "❌ Message khaali hai."
        val packageName = resolveWhatsAppPackage(context, requestedApp)
            ?: return "❌ WhatsApp / WhatsApp Business installed nahi hai."
        val appLabel = if (packageName == PKG_WHATSAPP_BUSINESS) "WhatsApp Business" else "WhatsApp"

        val (contact, err) = resolveTargetContact(context, target)
        if (contact == null) return err ?: "Contact nahi mila."
        val waNum = formatWaNumber(contact.phoneNumber)

        return try {
            val uri = Uri.parse("https://api.whatsapp.com/send?phone=$waNum&text=${Uri.encode(message)}")
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage(packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)

            val service = AutoAgentService.instance
                ?: return "$appLabel chat khol diya (${contact.name}) — message type ready hai. Auto-send ke liye Accessibility ON rakhein."

            // Fast multi-strategy polling: click Send button as soon as chat renders (up to 4.5s)
            val deadline = System.currentTimeMillis() + 4500L
            while (System.currentTimeMillis() < deadline) {
                kotlinx.coroutines.delay(180)
                val nodes = UiTreeExtractor.extractFromRoots(service.getAllWindowRoots())
                val sendBtn = findWhatsAppSendButton(nodes, service.getScreenWidth())
                if (sendBtn != null && service.clickNode(sendBtn.nodeInfo)) {
                    return "✅ $appLabel par ${contact.name} ko message bhej diya."
                }
            }
            "⚠️ $appLabel chat khol diya (${contact.name}) with drafted message, par Send button auto-click nahi mila."
        } catch (e: Exception) {
            Log.e(TAG, "$appLabel send failed", e)
            "❌ $appLabel message error: ${e.message}"
        }
    }

    private fun findWhatsAppSendButton(
        nodes: List<UiTreeExtractor.UiNode>,
        screenWidth: Int
    ): UiTreeExtractor.UiNode? {
        // Strategy 1: Exact label / content description (English, Hindi, Bangla)
        nodes.firstOrNull { n ->
            val lbl = n.text.ifEmpty { n.contentDescription }.trim().lowercase(Locale.ROOT)
            (lbl == "send" || lbl == "send message" || lbl.startsWith("send ") || lbl == "भेजें" || lbl == "পাঠান") &&
                (n.clickable || n.className.contains("ImageButton") || n.className.contains("Button"))
        }?.let { return it }

        // Strategy 2: View resource ID ending with ":id/send" (official WhatsApp / Business ID)
        nodes.firstOrNull { n ->
            val resId = runCatching { n.nodeInfo.viewIdResourceName.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
            resId.endsWith(":id/send") && n.nodeInfo.isEnabled
        }?.let { return it }

        // Strategy 3: Clickable ImageButton directly to the RIGHT of the chat input EditText
        val inputBox = nodes.lastOrNull { it.editable }
        if (inputBox != null) {
            val iy = inputBox.bounds.centerY()
            val candidate = nodes
                .filter {
                    (it.clickable || it.className.contains("ImageButton")) &&
                        it.bounds.centerX() > (screenWidth * 0.72f).toInt() &&
                        kotlin.math.abs(it.bounds.centerY() - iy) < 160
                }
                .maxByOrNull { it.bounds.centerX() }
            if (candidate != null) return candidate
        }
        return null
    }

    /**
     * Fast voice call for WhatsApp, WhatsApp Business, and IMO.
     * Polls UI dynamically and uses multi-window + parent-walk + gesture tap fallback.
     */
    suspend fun makeMessagingAppCall(
        context: Context,
        app: String,
        target: String
    ): String {
        val (contact, err) = resolveTargetContact(context, target)
        if (contact == null) return err ?: "Contact nahi mila."

        val isWa = app.lowercase(Locale.ROOT).contains("whatsapp") || app.lowercase(Locale.ROOT).contains("w4b")
        val packageName: String
        val appLabel: String
        val launchIntent: Intent

        return try {
            if (isWa) {
                packageName = resolveWhatsAppPackage(context, app)
                    ?: return "❌ WhatsApp / WhatsApp Business installed nahi hai."
                appLabel = if (packageName == PKG_WHATSAPP_BUSINESS) "WhatsApp Business" else "WhatsApp"
                val waNum = formatWaNumber(contact.phoneNumber)
                launchIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://api.whatsapp.com/send?phone=$waNum")
                ).setPackage(packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            } else {
                val pm = context.packageManager
                val imoApp = pm.getInstalledApplications(0).firstOrNull {
                    pm.getApplicationLabel(it).toString().contains("imo", true) ||
                        it.packageName.contains("imo", true)
                } ?: return "❌ IMO app installed nahi hai."
                packageName = imoApp.packageName
                appLabel = "IMO"
                launchIntent = pm.getLaunchIntentForPackage(packageName)
                    ?: return "❌ IMO open nahi ho paya."
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            context.startActivity(launchIntent)

            val service = AutoAgentService.instance
                ?: return "$appLabel open ho gaya, par Accessibility Service off hai."

            // If IMO, search & open contact quickly
            if (!isWa) {
                kotlinx.coroutines.delay(900)
                val nodes = UiTreeExtractor.extractFromRoots(service.getAllWindowRoots())
                val search = nodes.firstOrNull {
                    it.editable || it.text.contains("search", true) || it.contentDescription.contains("search", true)
                }
                if (search != null) {
                    if (search.editable) {
                        service.setTextOnNode(search.nodeInfo, contact.name)
                    } else {
                        service.clickNode(search.nodeInfo)
                    }
                    kotlinx.coroutines.delay(700)
                }
                val after = UiTreeExtractor.extractFromRoots(service.getAllWindowRoots())
                val person = UiTreeExtractor.findNodeByText(after, contact.name)
                    ?: return "IMO open hua, par '${contact.name}' screen par nahi mila."
                service.clickNode(person.nodeInfo)
                kotlinx.coroutines.delay(700)
            }

            // Fast polling for Voice Call / Audio Call button (multi-window, supports ImageButton & parent click)
            val deadline = System.currentTimeMillis() + 3400L
            while (System.currentTimeMillis() < deadline) {
                kotlinx.coroutines.delay(220)
                val nodes = UiTreeExtractor.extractFromRoots(service.getAllWindowRoots())
                val callButton = findVoiceCallButton(nodes)
                if (callButton != null) {
                    if (service.clickNode(callButton.nodeInfo)) {
                        // Brief check for optional WhatsApp "Call?" confirmation popup dialog
                        kotlinx.coroutines.delay(450)
                        val popupNodes = UiTreeExtractor.extractFromRoots(service.getAllWindowRoots())
                        val confirmBtn = popupNodes.firstOrNull { n ->
                            val l = n.text.ifEmpty { n.contentDescription }.trim().lowercase(Locale.ROOT)
                            (l == "call" || l == "start call" || l == "कॉल करें") &&
                                (n.clickable || n.className.contains("Button"))
                        }
                        if (confirmBtn != null) service.clickNode(confirmBtn.nodeInfo)
                        return "✅ $appLabel par ${contact.name} ko call laga raha hoon."
                    }
                }
            }
            "⚠️ $appLabel me ${contact.name} ki chat open ho gayi, par Voice Call button nahi mila."
        } catch (e: Exception) {
            Log.e(TAG, "$app call launch failed", e)
            "❌ $app call error: ${e.message}"
        }
    }

    private fun findVoiceCallButton(nodes: List<UiTreeExtractor.UiNode>): UiTreeExtractor.UiNode? {
        val exactLabels = setOf("voice call", "audio call", "start voice call", "वॉइस कॉल", "ऑडियो कॉल")
        nodes.firstOrNull { n ->
            val l = n.text.ifEmpty { n.contentDescription }.trim().lowercase(Locale.ROOT)
            exactLabels.contains(l)
        }?.let { return it }

        // Fallback: toolbar button containing "call" (excluding "video")
        return nodes.firstOrNull { n ->
            val l = n.text.ifEmpty { n.contentDescription }.trim().lowercase(Locale.ROOT)
            l.contains("call") && !l.contains("video") && !l.contains("end") &&
                (n.clickable || n.className.contains("ImageButton") || n.className.contains("Button")) &&
                n.bounds.centerY() < 420
        }
    }
}
