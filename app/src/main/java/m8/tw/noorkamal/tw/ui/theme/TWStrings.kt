package m8.tw.noorkamal.tw.ui.theme

/**
 * Lightweight live localization for TW Assistant.
 * Supported App Languages:
 * - "en"       : English (default)
 * - "hi_roman" : Hindi (Roman)
 * - "bn_roman" : Bangla (Roman)
 */
object TWStrings {

    fun appLangLabel(code: String): String = when (code) {
        "hi_roman" -> "Hindi (Roman)"
        "bn_roman" -> "Bangla (Roman)"
        else -> "English"
    }

    fun spokenLangLabel(code: String): String = when (code) {
        "hi" -> "Hindi"
        "bn" -> "Bangla"
        "ms" -> "Malay (Malaysian)"
        else -> "English"
    }

    fun messageLangLabel(code: String): String = when (code) {
        "hi_roman" -> "Hindi (Roman)"
        "bn_roman" -> "Bangla (Roman)"
        else -> "English"
    }

    fun s(lang: String, key: String): String = when (lang) {
        "hi_roman" -> hi[key] ?: en[key] ?: key
        "bn_roman" -> bn[key] ?: en[key] ?: key
        else -> en[key] ?: key
    }

    private val en = mapOf(
        "settings_title" to "SETTINGS",
        "search_settings" to "Search settings...",
        "folder_authority" to "System Authority",
        "folder_authority_sub" to "Permissions, device access and phone control",
        "folder_ai" to "AI Engine & API",
        "folder_ai_sub" to "Gemini, Groq, API keys and model settings",
        "folder_butler" to "Assistant Controls",
        "folder_butler_sub" to "Wake word, sound effects and call/message automation",
        "folder_theme" to "Appearances",
        "folder_theme_sub" to "Cores, 3-color combos & assistant voice",
        "folder_languages" to "Languages",
        "folder_languages_sub" to "App, spoken & message/reply languages",
        "folder_announce" to "Announce",
        "folder_announce_sub" to "Call announce & message announce toggles",
        "folder_customize" to "Customize TW",
        "folder_customize_sub" to "Personality, mode & memory from other platforms",
        "tab_chat" to "CHAT",
        "tab_task" to "TASK",
        "tab_coding" to "CODING",
        "tap_init" to "TAP TO INITIALIZE",
        "awaiting_cmd" to "Awaiting voice command or \"Hey TW\"",
        "tap_activate" to "Tap reactor to activate assistant",
        "smart_task" to "SMART AUTO TASK",
        "smart_task_sub" to "Write in English, Hindi or Bangla — TW detects time and action automatically.",
        "clear_all" to "CLEAR ALL",
        "auto_plan" to "AUTO-DETECTED PLAN",
        "auto_schedule" to "AUTO SCHEDULE",
        "save_run" to "SAVE & RUN",
        "run_now" to "RUN NOW",
        "coding_title" to "TW BUILDER",
        "coding_sub" to "Describe what you want to build — TW plans, writes all files, and runs live preview.",
        "generate_code" to "GENERATE CODE",
        "generating" to "GENERATING...",
        "save_file" to "SAVE FILE",
        "copy" to "COPY",
        "files" to "FILES",
        "app_language" to "App Language",
        "spoken_language" to "Spoken Language (Voice)",
        "message_language" to "Message & Reply Language",
        "assistant_voice" to "Assistant Voice",
        "select_voice" to "Select Assistant Voice",
        "no_results" to "No matching settings found."
    )

    private val hi = mapOf(
        "settings_title" to "SETTINGS",
        "search_settings" to "Setting dhoondo...",
        "folder_authority" to "System Authority",
        "folder_authority_sub" to "Permissions, device access aur phone control",
        "folder_ai" to "AI Engine & API",
        "folder_ai_sub" to "Gemini, Groq, API keys aur model settings",
        "folder_butler" to "Assistant Controls",
        "folder_butler_sub" to "Wake word, sound effects aur call/message automation",
        "folder_theme" to "Appearances",
        "folder_theme_sub" to "Cores, 3-color combos aur assistant voice",
        "folder_languages" to "Languages",
        "folder_languages_sub" to "App, bolne ki aur message/reply bhasha",
        "folder_announce" to "Announce",
        "folder_announce_sub" to "Call announce aur message announce toggles",
        "folder_customize" to "Customize TW",
        "folder_customize_sub" to "Personality, mode aur dusre platform ki memory",
        "tab_chat" to "CHAT",
        "tab_task" to "TASK",
        "tab_coding" to "CODING",
        "tap_init" to "CHALU KARNE KE LIYE TAP KAREIN",
        "awaiting_cmd" to "Voice command ya \"Hey TW\" ka intezaar hai",
        "tap_activate" to "Assistant chalu karne ke liye reactor tap karein",
        "smart_task" to "SMART AUTO TASK",
        "smart_task_sub" to "Seedha likho — TW khud time aur action samajh lega.",
        "clear_all" to "SAB CLEAR",
        "auto_plan" to "AUTO-DETECTED PLAN",
        "auto_schedule" to "AUTO SCHEDULE",
        "save_run" to "SAVE & RUN",
        "run_now" to "ABHI CHALAO",
        "coding_title" to "CODING WORKSPACE",
        "coding_sub" to "Idea likho — TW code banayega, save karega aur localhost par chalayega.",
        "generate_code" to "CODE BANAO",
        "generating" to "BAN RAHA HAI...",
        "save_file" to "FILE SAVE",
        "copy" to "COPY",
        "files" to "FILES",
        "app_language" to "App ki Bhasha",
        "spoken_language" to "Bolne ki Bhasha (Voice)",
        "message_language" to "Message & Reply Bhasha",
        "assistant_voice" to "Assistant Voice",
        "select_voice" to "Assistant Voice Chunein",
        "no_results" to "Koi matching setting nahi mili."
    )

    private val bn = mapOf(
        "settings_title" to "SETTINGS",
        "search_settings" to "Setting khujun...",
        "folder_authority" to "System Authority",
        "folder_authority_sub" to "Permissions, device access ebong phone control",
        "folder_ai" to "AI Engine & API",
        "folder_ai_sub" to "Gemini, Groq, API keys ebong model settings",
        "folder_butler" to "Assistant Controls",
        "folder_butler_sub" to "Wake word, sound effects ebong call/message automation",
        "folder_theme" to "Appearances",
        "folder_theme_sub" to "Cores, 3-color combos ebong assistant voice",
        "folder_languages" to "Languages",
        "folder_languages_sub" to "App, kotha bolar ebong message/reply bhasha",
        "folder_announce" to "Announce",
        "folder_announce_sub" to "Call announce ebong message announce toggles",
        "folder_customize" to "Customize TW",
        "folder_customize_sub" to "Personality, mode ebong onno platform-er memory",
        "tab_chat" to "CHAT",
        "tab_task" to "TASK",
        "tab_coding" to "CODING",
        "tap_init" to "SHURU KORTE TAP KORUN",
        "awaiting_cmd" to "Voice command ba \"Hey TW\" er opekkhay",
        "tap_activate" to "Assistant chalu korte reactor tap korun",
        "smart_task" to "SMART AUTO TASK",
        "smart_task_sub" to "Sorashori likhun — TW nijei somoy ar kaj bujhe nebe.",
        "clear_all" to "SOB CLEAR",
        "auto_plan" to "AUTO-DETECTED PLAN",
        "auto_schedule" to "AUTO SCHEDULE",
        "save_run" to "SAVE & RUN",
        "run_now" to "EKHON CHALAO",
        "coding_title" to "CODING WORKSPACE",
        "coding_sub" to "Idea likhun — TW code banabe, save korbe ebong localhost e host korbe.",
        "generate_code" to "CODE BANAO",
        "generating" to "TOIRI HOCCHE...",
        "save_file" to "FILE SAVE",
        "copy" to "COPY",
        "files" to "FILES",
        "app_language" to "App-er Bhasha",
        "spoken_language" to "Kotha Bolar Bhasha (Voice)",
        "message_language" to "Message o Reply Bhasha",
        "assistant_voice" to "Assistant Voice",
        "select_voice" to "Assistant Voice Bachhai Korun",
        "no_results" to "Kono matching setting paoa jayni."
    )
}
