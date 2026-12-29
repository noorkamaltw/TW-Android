package m8.tw.noorkamal.tw.ui.theme

import android.content.Context
import androidx.compose.ui.graphics.Color

/**
 * 12 unique Arc Reactor Core designs + 12 multi-color HUD themes for TW Assistant.
 */
enum class CoreStyle(val id: String, val label: String, val subtitle: String) {
    MARK_VII("mark_vii", "Mark VII Coils", "Classic 10-segment reactor"),
    NANO_TRI("nano_tri", "Nano Triangle", "Mark LXXXV prism lattice"),
    HEX_MATRIX("hex_matrix", "Hex Vibranium", "6-sided armored honeycomb"),
    TURBINE_16("turbine_16", "Stark Turbine", "16-blade radial vortex"),
    ATOM_ORBIT("atom_orbit", "Quantum Atom", "3 tilted electron orbits"),
    CROSSHAIR("crosshair", "Tactical HUD", "Precision targeting reticle"),
    PULSE_WAVE("pulse_wave", "Sonar Pulse", "Concentric harmonic rings"),
    STAR_NOVA("star_nova", "Nova Star", "8-point supernova core"),
    SPLIT_SHIELD("split_shield", "Dual Shields", "Counter-rotating energy arcs"),
    DIAMOND_CUT("diamond_cut", "Diamond Core", "Faceted plasma crystal"),
    BINARY_DOTS("binary_dots", "Neural Nodes", "18-node AI ring array"),
    INFINITY_RING("infinity_ring", "Infinity Loop", "Dual-wave plasma helix");

    companion object {
        fun fromId(id: String?): CoreStyle =
            entries.firstOrNull { it.id == id } ?: MARK_VII
    }
}

data class ThemeAccent(
    val id: String,
    val name: String,
    val primaryHex: Long,
    val secondaryHex: Long,
    val glowHex: Long,
    val darkBgHex: Long,
    val darkSurfaceHex: Long
) {
    val primary: Color get() = Color(primaryHex)
    val secondary: Color get() = Color(secondaryHex)
    val glow: Color get() = Color(glowHex)
    val darkBg: Color get() = Color(darkBgHex)
    val darkSurface: Color get() = Color(darkSurfaceHex)

    val primaryInt: Int get() = primaryHex.toInt()
    val secondaryInt: Int get() = secondaryHex.toInt()
    val glowInt: Int get() = glowHex.toInt()
}

object TWThemeCatalog {

    val accents: List<ThemeAccent> = listOf(
        ThemeAccent("cyan", "Arc Cyan", 0xFF00F0FF, 0xFFFFB703, 0xFF38E5FF, 0xFF040811, 0xFF08101E),
        ThemeAccent("crimson", "Hot Rod Red", 0xFFFF2A4B, 0xFFFFB703, 0xFFFF6B81, 0xFF100408, 0xFF1B090F),
        ThemeAccent("emerald", "Vibranium Green", 0xFF00E676, 0xFF00F0FF, 0xFF69F0AE, 0xFF030E09, 0xFF081A12),
        ThemeAccent("amethyst", "Royal Amethyst", 0xFFA855F7, 0xFFE879F9, 0xFFC084FC, 0xFF090412, 0xFF140924),
        ThemeAccent("solar", "Solar Gold", 0xFFFFB800, 0xFFFF6D00, 0xFFFFD54F, 0xFF110B02, 0xFF1D1405),
        ThemeAccent("cobalt", "Arctic Cobalt", 0xFF38BDF8, 0xFF818CF8, 0xFF7DD3FC, 0xFF040A14, 0xFF091426),
        ThemeAccent("inferno", "Blaze Inferno", 0xFFFF5722, 0xFFFFC107, 0xFFFF8A65, 0xFF120602, 0xFF200C05),
        ThemeAccent("rose", "Cyber Rose", 0xFFF43F5E, 0xFFFB7185, 0xFFFDA4AF, 0xFF120409, 0xFF1F0812),
        ThemeAccent("teal", "Quantum Teal", 0xFF14B8A6, 0xFF2DD4BF, 0xFF5EEAD4, 0xFF030E0D, 0xFF071A19),
        ThemeAccent("indigo", "Nebula Indigo", 0xFF6366F1, 0xFFA78BFA, 0xFF818CF8, 0xFF050514, 0xFF0C0C24),
        ThemeAccent("lime", "Neon Lime", 0xFFA3E635, 0xFF22D3EE, 0xFFBEF264, 0xFF080E03, 0xFF111C07),
        ThemeAccent("silver", "Stealth Silver", 0xFFCBD5E1, 0xFF38BDF8, 0xFFE2E8F0, 0xFF07090E, 0xFF11151E)
    )

    fun accentById(id: String?): ThemeAccent =
        accents.firstOrNull { it.id == id } ?: accents.first()

    // Live process-wide selection so non-Compose Views (e.g. FloatingBubbleService) stay synced!
    @Volatile var activeCoreStyle: CoreStyle = CoreStyle.MARK_VII
    @Volatile var activeAccent: ThemeAccent = accents.first()

    private const val PREFS = "tw_appearance"
    private const val KEY_CORE = "core_style_id"
    private const val KEY_ACCENT = "accent_color_id"
    private const val KEY_DARK = "dark_theme"

    fun load(context: Context): Triple<Boolean, CoreStyle, ThemeAccent> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val dark = prefs.getBoolean(KEY_DARK, true)
        val core = CoreStyle.fromId(prefs.getString(KEY_CORE, CoreStyle.MARK_VII.id))
        val accent = accentById(prefs.getString(KEY_ACCENT, accents.first().id))
        activeCoreStyle = core
        activeAccent = accent
        return Triple(dark, core, accent)
    }

    fun saveDark(context: Context, dark: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DARK, dark).apply()
    }

    fun saveCore(context: Context, core: CoreStyle) {
        activeCoreStyle = core
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_CORE, core.id).apply()
    }

    fun saveAccent(context: Context, accent: ThemeAccent) {
        activeAccent = accent
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_ACCENT, accent.id).apply()
    }
}
