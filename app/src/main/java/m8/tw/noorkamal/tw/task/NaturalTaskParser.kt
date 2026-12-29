package m8.tw.noorkamal.tw.task

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.regex.Pattern

/**
 * Natural-language Hinglish/English task parser for TW Smart Scheduler.
 *
 * Examples:
 * - "suba 6 baje brother ko msg hi lekar send kar dena"
 * - "tomorrow 7:30 am Rahul ko whatsapp business par good morning bhejo"
 * - "aaj shaam 8 baje Mummy ko call lagao"
 * - "10 min baad SMS Papa: pahunch gaya"
 * - "open youtube"
 */
object NaturalTaskParser {

    data class ParsedTask(
        val actionType: String,   // whatsapp_msg | wab_msg | sms | call | wa_call | wab_call | imo_call | open_app | agent
        val platform: String,     // WhatsApp | WhatsApp Business | SMS | Phone | IMO | App | Agent
        val target: String,
        val message: String,
        val scheduledAt: Long?,   // null = run immediately
        val dateLabel: String,    // "yyyy-MM-dd" or ""
        val timeLabel: String,    // "HH:mm" or ""
        val humanTime: String,    // "Tomorrow, 06:00 AM" or "Run Now"
        val summary: String       // Clean human description
    ) {
        /** Encoded payload stored in SQLite `task.details`. */
        fun encodeDetails(): String = listOf(actionType, target, message).joinToString("||")

        companion object {
            fun decodeDetails(raw: String, fallbackPlatform: String): Triple<String, String, String> {
                if (raw.contains("||")) {
                    val parts = raw.split("||", limit = 3)
                    val type = parts.getOrNull(0)?.trim().orEmpty()
                    val target = parts.getOrNull(1)?.trim().orEmpty()
                    val msg = parts.getOrNull(2)?.trim().orEmpty()
                    if (type.isNotEmpty()) return Triple(type, target, msg)
                }
                val fallbackType = when {
                    fallbackPlatform.equals("WhatsApp Business", true) -> "agent"
                    fallbackPlatform.equals("WhatsApp", true) -> "agent"
                    else -> "agent"
                }
                return Triple(fallbackType, "", raw)
            }
        }
    }

    private val RELATIVE_MIN = Pattern.compile("(\\d+)\\s*(?:min|mins|minute|minutes|मिनट)\\s*(?:baad|bad|later|me|mein|after)?", Pattern.CASE_INSENSITIVE)
    private val RELATIVE_HR = Pattern.compile("(\\d+)\\s*(?:hr|hrs|hour|hours|ghante|ghanta)\\s*(?:baad|bad|later|me|mein|after)?", Pattern.CASE_INSENSITIVE)
    private val CLOCK_TIME = Pattern.compile("(\\d{1,2})(?:[:.](\\d{2}))?\\s*(am|pm|baje|बजे)?", Pattern.CASE_INSENSITIVE)

    fun parse(rawInput: String, forcedPlatform: String? = null, forcedTime: Long? = null): ParsedTask {
        val raw = rawInput.trim()
        val low = raw.lowercase(Locale.ROOT)

        // 1. Parse schedule time (unless caller forced a quick time chip)
        val scheduledAt = forcedTime ?: parseScheduleTime(low)
        val (dateLabel, timeLabel, humanTime) = formatSchedule(scheduledAt)

        // 2. Detect platform
        val platform = when {
            !forcedPlatform.isNullOrBlank() && forcedPlatform != "Auto" -> forcedPlatform
            low.contains("whatsapp business") || low.contains("wa business") || low.contains("business whatsapp") || low.contains("w4b") -> "WhatsApp Business"
            low.contains("whatsapp") || low.contains("watsapp") || Regex("\\bwa\\b").containsMatchIn(low) -> "WhatsApp"
            low.contains("imo") -> "IMO"
            low.contains("sms") || low.contains("text message") -> "SMS"
            low.contains("call") || low.contains("phone") || low.contains("dial") -> "Phone"
            else -> if (isMessageIntent(low)) "WhatsApp" else "Agent"
        }

        // 3. Remove time phrases so target/message extraction stays clean
        val cleaned = stripTimePhrases(raw)

        // 4. Parse intent
        val isKnownMsgPlatform = platform in listOf("WhatsApp", "WhatsApp Business", "SMS", "IMO")
        if (!forcedPlatform.isNullOrBlank() && forcedPlatform != "Auto" &&
            forcedPlatform !in listOf("WhatsApp", "WhatsApp Business", "SMS", "Phone", "IMO") &&
            !isCallIntent(low) && !isMessageIntent(low)
        ) {
            return ParsedTask("open_app", forcedPlatform, forcedPlatform, "", scheduledAt, dateLabel, timeLabel, humanTime, "Open App → $forcedPlatform")
        }

        if (isCallIntent(low)) {
            val target = extractCallTarget(cleaned)
            val actionType = when (platform) {
                "WhatsApp Business" -> "wab_call"
                "WhatsApp" -> "wa_call"
                "IMO" -> "imo_call"
                else -> "call"
            }
            val label = if (target.isNotBlank()) "$platform Call → $target" else cleaned
            return ParsedTask(actionType, platform, target, "", scheduledAt, dateLabel, timeLabel, humanTime, label)
        }

        if (isMessageIntent(low)) {
            val (target, msg) = extractTargetAndMessage(cleaned)
            val actionType = when (platform) {
                "WhatsApp Business" -> "wab_msg"
                "SMS" -> "sms"
                else -> if (isKnownMsgPlatform) "whatsapp_msg" else "agent"
            }
            val msgPreview = msg.ifBlank { "Hi" }
            val tgtPreview = target.ifBlank { "contact" }
            val label = "$platform → $tgtPreview: \"$msgPreview\""
            return ParsedTask(actionType, platform, tgtPreview, msgPreview, scheduledAt, dateLabel, timeLabel, humanTime, label)
        }

        // Open app intent
        val openM = Pattern.compile("(?:open|launch|start)\\s+([a-zA-Z0-9 ._]+)", Pattern.CASE_INSENSITIVE).matcher(cleaned)
        val openHi = Pattern.compile("(.+?)\\s+(?:open|khol|chalu|start)(?:\\s*(?:karo|kar\\s*do|kar\\s*de|kholo))?$", Pattern.CASE_INSENSITIVE).matcher(cleaned)
        if (openM.find() || openHi.matches()) {
            val app = (if (openM.find(0)) openM.group(1) else openHi.group(1))
                ?.replace(Regex("(?i)\\b(app|ko|please|mera)\\b"), "")?.trim().orEmpty()
            if (app.isNotBlank()) {
                return ParsedTask("open_app", "App", app, "", scheduledAt, dateLabel, timeLabel, humanTime, "Open App → $app")
            }
        }

        // Fallback: run via autonomous agent directly
        return ParsedTask("agent", "Agent", "", cleaned.ifBlank { raw }, scheduledAt, dateLabel, timeLabel, humanTime, raw)
    }

    private fun isCallIntent(low: String): Boolean =
        low.contains("call") || low.contains("phone laga") || low.contains("dial") || low.contains("कॉल")

    private fun isMessageIntent(low: String): Boolean =
        low.contains("msg") || low.contains("message") || low.contains("sms") ||
            low.contains("bhej") || low.contains("send") || low.contains("likh") ||
            low.contains("lekar") || low.contains("lekh") || low.contains("reply") ||
            low.contains("मैसेज") || low.contains("भेज")

    private fun extractCallTarget(text: String): String {
        val m1 = Pattern.compile("(.+?)\\s+ko\\s+.*(?:call|phone|dial)", Pattern.CASE_INSENSITIVE).matcher(text)
        if (m1.find()) return cleanTarget(m1.group(1).orEmpty())
        val m2 = Pattern.compile("(?:call|dial)\\s+(?:to\\s+)?(.+)", Pattern.CASE_INSENSITIVE).matcher(text)
        if (m2.find()) return cleanTarget(m2.group(1).orEmpty())
        return cleanTarget(text)
    }

    private fun extractTargetAndMessage(text: String): Pair<String, String> {
        // Pattern A: "brother ko msg hi lekar send kar dena"
        val pA = Pattern.compile(
            "(.+?)\\s+ko\\s+(?:whatsapp\\s+business\\s+par\\s+|whatsapp\\s+par\\s+|sms\\s+|msg\\s+|message\\s+)*(?:par\\s+|pe\\s+|me\\s+)?(.+?)(?:\\s+(?:likh\\s*kar|lekar|likhkar|lekh\\s*kar|bol\\s*kar))?(?:\\s+(?:send|bhej|kar|bhejo|karo|dena|de|do|dijiye))*$",
            Pattern.CASE_INSENSITIVE
        )
        val mA = pA.matcher(text.trim())
        if (mA.find()) {
            val tgt = cleanTarget(mA.group(1).orEmpty())
            val msg = cleanMessage(mA.group(2).orEmpty())
            if (tgt.isNotBlank() && msg.isNotBlank()) return tgt to msg
        }

        // Pattern B: "SMS Papa: pahunch gaya" or "message Rahul: hello"
        val pB = Pattern.compile("(?:whatsapp\\s+business|whatsapp|sms|msg|message|send)\\s+(?:to\\s+)?([^:,-]+?)\\s*[:\\-]\\s*(.+)", Pattern.CASE_INSENSITIVE)
        val mB = pB.matcher(text.trim())
        if (mB.find()) {
            return cleanTarget(mB.group(1).orEmpty()) to cleanMessage(mB.group(2).orEmpty())
        }

        // Pattern C: "send hi to brother"
        val pC = Pattern.compile("(?:send|bhej)\\s+(.+?)\\s+to\\s+(.+)", Pattern.CASE_INSENSITIVE)
        val mC = pC.matcher(text.trim())
        if (mC.find()) {
            return cleanTarget(mC.group(2).orEmpty()) to cleanMessage(mC.group(1).orEmpty())
        }

        return "" to cleanMessage(text)
    }

    private fun cleanTarget(raw: String): String =
        raw.replace(Regex("(?i)\\b(whatsapp\\s+business|whatsapp|business|sms|msg|message|par|pe|on|to|please|tw|hey|bhai|ko|ko\\s+bhi|aaj|kal|suba|subah|subha|morning|shaam|evening|raat|night)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim(' ', ',', '.', ':', ';', '-')

    private fun cleanMessage(raw: String): String {
        var s = raw.trim()
        // Strip leading wrapper keywords repeatedly (handles "SMS: good morning", "msg: hi", etc.)
        var prev: String
        do {
            prev = s
            s = s.replace(Regex("(?i)^(msg|message|sms|whatsapp\\s+business|whatsapp|par|pe|ko|ki|that|saying|text)\\s*[:\\-]?\\s+"), "").trim()
        } while (s != prev)
        // Strip trailing Hindi/English send phrasing repeatedly ("hi lekar send kar dena" -> "hi")
        do {
            prev = s
            s = s.replace(
                Regex("(?i)\\s+(likh\\s*kar|likhkar|lekar|lekh\\s*kar|bol\\s*kar|send\\s*kar\\s*dena|send\\s*kar\\s*do|send\\s*karo|bhej\\s*dena|bhej\\s*do|bhejo|kar\\s*dena|kar\\s*do|karo|send|dena|msg|message|sms|please)$"),
                ""
            ).trim()
        } while (s != prev)
        return s.replace(Regex("^[\"'“”]|[\"'“”]$"), "").trim(' ', ',', '.', ':', ';', '-')
    }

    private fun parseScheduleTime(low: String): Long? {
        if (low.contains("abhi") || low.contains("right now") || low.contains("immediately") || low.contains("turant")) {
            return null
        }

        val now = Calendar.getInstance()

        // Relative minutes / hours
        val relM = RELATIVE_MIN.matcher(low)
        if (relM.find() && !low.contains("baje")) {
            val mins = relM.group(1)?.toIntOrNull() ?: 0
            if (mins > 0) {
                now.add(Calendar.MINUTE, mins)
                now.set(Calendar.SECOND, 0)
                now.set(Calendar.MILLISECOND, 0)
                return now.timeInMillis
            }
        }
        val relH = RELATIVE_HR.matcher(low)
        if (relH.find() && !low.contains("baje")) {
            val hrs = relH.group(1)?.toIntOrNull() ?: 0
            if (hrs > 0) {
                now.add(Calendar.HOUR_OF_DAY, hrs)
                now.set(Calendar.SECOND, 0)
                now.set(Calendar.MILLISECOND, 0)
                return now.timeInMillis
            }
        }

        // Clock time (e.g. "suba 6 baje", "7:30 am", "shaam 8 baje", "raat 10 baje")
        val cm = CLOCK_TIME.matcher(low)
        while (cm.find()) {
            val rawHour = cm.group(1)?.toIntOrNull() ?: continue
            val min = cm.group(2)?.toIntOrNull() ?: 0
            val suffix = cm.group(3)?.lowercase(Locale.ROOT).orEmpty()
            val hasColon = cm.group(2) != null
            if (rawHour !in 0..23 || min !in 0..59) continue
            // Require a real time indicator so phone numbers don't trigger scheduling!
            if (suffix.isEmpty() && !hasColon) continue

            var hour = rawHour
            val isMorning = low.contains("suba") || low.contains("subah") || low.contains("subha") || low.contains("morning")
            val isEvening = low.contains("shaam") || low.contains("sham") || low.contains("evening") ||
                low.contains("raat") || low.contains("night") || low.contains("dopahar") || low.contains("afternoon")

            when {
                suffix == "pm" && hour in 1..11 -> hour += 12
                suffix == "am" && hour == 12 -> hour = 0
                suffix.contains("baje") || suffix.contains("बजे") || suffix.isEmpty() -> {
                    if (isEvening && hour in 1..11) hour += 12
                    else if (isMorning && hour == 12) hour = 0
                }
            }

            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, min)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }

            if (low.contains("kal") || low.contains("tomorrow")) {
                cal.add(Calendar.DAY_OF_YEAR, 1)
            } else if (cal.timeInMillis <= System.currentTimeMillis()) {
                // Past time today (e.g. setting "suba 6 baje" at 6 PM) -> automatically tomorrow 6 AM!
                cal.add(Calendar.DAY_OF_YEAR, 1)
            }
            return cal.timeInMillis
        }
        return null
    }

    private fun stripTimePhrases(raw: String): String =
        raw.replace(Regex("(?i)\\b(kal|tomorrow|aaj|today|abhi|immediately|turant|right\\s+now)\\b"), " ")
            .replace(Regex("(?i)\\b(suba|subah|subha|shaam|sham|dopahar)\\b"), " ")
            .replace(Regex("(?i)(?<!good\\s)\\b(morning|evening|night|afternoon)\\b"), " ")
            .replace(Regex("(?i)\\d{1,2}(?:[:.]\\d{2})?\\s*(am|pm|baje|बजे)\\b"), " ")
            .replace(Regex("(?i)\\d+\\s*(min|mins|minute|minutes|hr|hrs|hour|hours|ghante|ghanta)\\s*(baad|bad|later|me|mein|after)?"), " ")
            .replace(Regex("(?i)\\b(at|on|baje|ko\\s+baje)\\s*$"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    fun formatSchedule(scheduledAt: Long?): Triple<String, String, String> {
        if (scheduledAt == null) return Triple("", "", "Run Now")
        val d = Date(scheduledAt)
        val dateLabel = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(d)
        val timeLabel = SimpleDateFormat("HH:mm", Locale.US).format(d)

        val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val tmrw = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1) }.time
        val tmrwStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(tmrw)
        val prettyTime = SimpleDateFormat("hh:mm a", Locale.US).format(d)
        val dayPrefix = when (dateLabel) {
            todayStr -> "Today"
            tmrwStr -> "Tomorrow"
            else -> SimpleDateFormat("d MMM", Locale.US).format(d)
        }
        return Triple(dateLabel, timeLabel, "$dayPrefix, $prettyTime")
    }
}
