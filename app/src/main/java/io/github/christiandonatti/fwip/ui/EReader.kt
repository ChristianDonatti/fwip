package io.github.christiandonatti.fwip.ui

import android.content.Context
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.christiandonatti.fwip.R
import io.github.christiandonatti.fwip.str
import org.json.JSONObject

/**
 * E-reader mode: Fwip on an e-ink screen (Bigme, Boox, Meebook and the like). Nothing moves,
 * colours are made stronger for colour e-ink, black and white pages are sent as pure grey so the
 * screen can show them at full sharpness, and the screen is cleaned every few pages.
 *
 * It turns itself on when Fwip finds itself on an e-ink device ([Mode.Auto]), and can be forced
 * on or off in Settings. [active] is plain state, so screens follow it as it changes.
 */
object EReader {
    enum class Mode(@StringRes private val labelRes: Int) {
        Auto(R.string.ereader_auto), On(R.string.ereader_on), Off(R.string.ereader_off);

        val label: String get() = str(labelRes)
    }

    /** How comic pages are prepared for the screen. */
    enum class Pages(@StringRes private val labelRes: Int, @StringRes private val descRes: Int) {
        Auto(R.string.ereader_pages_auto, R.string.ereader_pages_auto_desc),
        Color(R.string.ereader_pages_color, R.string.ereader_pages_color_desc),
        Grey(R.string.ereader_pages_grey, R.string.ereader_pages_grey_desc),
        Off(R.string.ereader_pages_off, R.string.ereader_pages_off_desc);

        val label: String get() = str(labelRes)
        val description: String get() = str(descRes)
    }

    /** How much colour pages are strengthened for the pale colour of colour e-ink. */
    enum class Boost(@StringRes private val labelRes: Int, val saturation: Float, val contrast: Float, val lift: Float) {
        Soft(R.string.ereader_boost_soft, 1.35f, 1.04f, 0.94f),
        Normal(R.string.ereader_boost_normal, 1.7f, 1.08f, 0.9f),
        Strong(R.string.ereader_boost_strong, 2.1f, 1.12f, 0.86f);

        val label: String get() = str(labelRes)
    }

    private var prefs: android.content.SharedPreferences? = null

    /** The e-ink device Fwip is running on, as "Bigme B6 Color", or null on an ordinary screen. */
    val device: String? by lazy { detect(Build.MANUFACTURER, Build.BRAND, Build.MODEL, Build.DEVICE, Build.PRODUCT) }

    var mode by mutableStateOf(Mode.Auto)
        private set
    var pages by mutableStateOf(Pages.Auto)
        private set
    /** Clean the screen (a black then white blink) every this many pages; 0 never. */
    var flashEvery by mutableIntStateOf(6)
        private set

    /** Comics open panel by panel: on a 6-inch screen a whole page is small. */
    var startPanels by mutableStateOf(false)
        private set

    /** How strong colour pages come out. */
    var boost by mutableStateOf(Boost.Normal)
        private set

    /** Grey pages are laid out in the screen's own 16 greys, dotted, so shading has no bands. */
    var smoothGreys by mutableStateOf(true)
        private set

    /** The screen is also cleaned when a menu or panel closes, which leaves its shadow behind. */
    var flashOnClose by mutableStateOf(true)
        private set

    val active: Boolean get() = mode == Mode.On || (mode == Mode.Auto && device != null)

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("fwip_ereader", Context.MODE_PRIVATE)
        prefs = p
        mode = runCatching { Mode.valueOf(p.getString("mode", null) ?: "") }.getOrDefault(Mode.Auto)
        pages = runCatching { Pages.valueOf(p.getString("pages", null) ?: "") }.getOrDefault(Pages.Auto)
        flashEvery = p.getInt("flashEvery", 6)
        startPanels = p.getBoolean("startPanels", false)
        boost = runCatching { Boost.valueOf(p.getString("boost", null) ?: "") }.getOrDefault(Boost.Normal)
        smoothGreys = p.getBoolean("smoothGreys", true)
        flashOnClose = p.getBoolean("flashOnClose", true)
        if (active) applyDefaultsOnce(context)
    }

    fun updateMode(context: Context, value: Mode) {
        mode = value
        prefs?.edit()?.putString("mode", value.name)?.apply()
        if (active) applyDefaultsOnce(context)
    }

    fun updatePages(value: Pages) { pages = value; prefs?.edit()?.putString("pages", value.name)?.apply() }
    fun updateStartPanels(value: Boolean) { startPanels = value; prefs?.edit()?.putBoolean("startPanels", value)?.apply() }
    fun updateFlashEvery(value: Int) { flashEvery = value; prefs?.edit()?.putInt("flashEvery", value)?.apply() }
    fun updateBoost(value: Boost) { boost = value; prefs?.edit()?.putString("boost", value.name)?.apply() }
    fun updateSmoothGreys(value: Boolean) { smoothGreys = value; prefs?.edit()?.putBoolean("smoothGreys", value)?.apply() }
    fun updateFlashOnClose(value: Boolean) { flashOnClose = value; prefs?.edit()?.putBoolean("flashOnClose", value)?.apply() }

    /**
     * The first time Fwip runs as an e-reader, its look is set for e-ink: the e-ink theme, a
     * plain background, no cover animation, page turns with the volume keys. All of it can be
     * changed again afterwards; this happens once.
     */
    private fun applyDefaultsOnce(context: Context) {
        val p = prefs ?: return
        if (p.getBoolean("defaultsApplied", false)) return
        p.edit().putBoolean("defaultsApplied", true).apply()
        val ui = UiSettings.get(context)
        if (ui.preset != io.github.christiandonatti.fwip.ui.theme.ThemePreset.InkNight) ui.updatePreset(io.github.christiandonatti.fwip.ui.theme.ThemePreset.Ink)
        ui.updateBackdrop(Backdrop.Solid)
        ui.updateCoverAnimation(false)
        ui.updateCoverShadow(false)
        io.github.christiandonatti.fwip.reader.ReaderSettings.get(context).updateVolume(true)
        // Pure white paper gives e-ink its best contrast; the cream page looks grey there.
        val book = io.github.christiandonatti.fwip.book.BookSettings.get(context)
        if (book.theme == io.github.christiandonatti.fwip.book.BookTheme.Paper) book.updateTheme(io.github.christiandonatti.fwip.book.BookTheme.White)
    }

    fun toJson(): JSONObject = JSONObject().put("mode", mode.name).put("pages", pages.name).put("flashEvery", flashEvery).put("startPanels", startPanels)
        .put("boost", boost.name).put("smoothGreys", smoothGreys).put("flashOnClose", flashOnClose)

    fun fromJson(context: Context, o: JSONObject) {
        runCatching { updateMode(context, Mode.valueOf(o.getString("mode"))) }
        runCatching { updatePages(Pages.valueOf(o.getString("pages"))) }
        if (o.has("flashEvery")) updateFlashEvery(o.getInt("flashEvery"))
        if (o.has("startPanels")) updateStartPanels(o.getBoolean("startPanels"))
        runCatching { updateBoost(Boost.valueOf(o.getString("boost"))) }
        if (o.has("smoothGreys")) updateSmoothGreys(o.getBoolean("smoothGreys"))
        if (o.has("flashOnClose")) updateFlashOnClose(o.getBoolean("flashOnClose"))
    }

    /** Makers of Android e-ink readers, as they name themselves in the system. */
    private val makers = listOf(
        "bigme", "onyx", "boox", "meebook", "pocketbook", "likebook", "moaan", "inkpalm",
        "hanvon", "dasung", "mobiscribe", "ratta", "supernote", "hibreak", "inkbook", "xteink",
    )

    /** "Bigme B6 Color" when the names the system gives belong to an e-ink reader, else null. */
    internal fun detect(maker: String?, brand: String?, model: String?, device: String?, product: String?): String? {
        val all = listOf(maker, brand, model, device, product).filterNotNull().joinToString(" ").lowercase()
        if (makers.none { it in all }) return null
        val m = maker.orEmpty().trim().replaceFirstChar { it.uppercase() }
        val name = model.orEmpty().trim()
        return if (m.isEmpty() || name.lowercase().startsWith(m.lowercase())) name.ifEmpty { m } else "$m $name"
    }
}
