package io.github.christiandonatti.fwip.reader

import io.github.christiandonatti.fwip.R
import io.github.christiandonatti.fwip.str
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableSharedFlow

enum class TurnStyle(@androidx.annotation.StringRes private val labelRes: Int) {
    Curl(R.string.turn_curl), Slide(R.string.turn_slide),
    /** No animation at all, like an e-ink reader. */
    Instant(R.string.turn_instant),
    /** Vertical scrolling for webtoons and long strips. */
    Scroll(R.string.turn_scroll);

    val label: String get() = str(labelRes)
}

enum class SpreadMode(@androidx.annotation.StringRes private val labelRes: Int) {
    Auto(R.string.spread_auto), Single(R.string.spread_single), Double(R.string.spread_double);

    val label: String get() = str(labelRes)
}

/** How a page sits on the screen: all of it, or as wide as the screen and read downwards. */
enum class PageFit(@androidx.annotation.StringRes private val labelRes: Int) {
    Whole(R.string.fit_whole), Width(R.string.fit_width);

    val label: String get() = str(labelRes)
}

/** How the pages of a comic are laid out and turned. One for every comic, and maybe another for a series. */
data class PageSetup(
    val turn: TurnStyle = TurnStyle.Curl,
    val spread: SpreadMode = SpreadMode.Auto,
    val fit: PageFit = PageFit.Whole,
    val manga: Boolean = false,
    val crop: Boolean = true,
    val book3d: Boolean = false,
) {
    fun toJson(): org.json.JSONObject = org.json.JSONObject().put("turn", turn.name).put("spread", spread.name)
        .put("fit", fit.name).put("manga", manga).put("crop", crop).put("book3d", book3d)

    companion object {
        /** What is missing or unknown in [o] comes from [base]. */
        fun fromJson(o: org.json.JSONObject, base: PageSetup = PageSetup()) = PageSetup(
            turn = TurnStyle.entries.firstOrNull { it.name == o.optString("turn") } ?: base.turn,
            spread = SpreadMode.entries.firstOrNull { it.name == o.optString("spread") } ?: base.spread,
            fit = PageFit.entries.firstOrNull { it.name == o.optString("fit") } ?: base.fit,
            manga = o.optBoolean("manga", base.manga),
            crop = o.optBoolean("crop", base.crop),
            book3d = o.optBoolean("book3d", base.book3d),
        )
    }
}

enum class ScreenRotation(@androidx.annotation.StringRes private val labelRes: Int) {
    Auto(R.string.rotation_auto), Portrait(R.string.rotation_portrait), Landscape(R.string.rotation_landscape);

    val label: String get() = str(labelRes)
}

/** What is behind the pages. */
enum class ReaderGround(@androidx.annotation.StringRes private val labelRes: Int, val argb: Long) {
    Black(R.string.ground_black, 0xFF121318), Gray(R.string.ground_gray, 0xFF3A3B42), Paper(R.string.ground_paper, 0xFFE7DECB);

    val label: String get() = str(labelRes)
}

/** The rustle of a page turning, made for this app: a comic's thin glossy sheet, or a book's paper. */
enum class TurnSoundKind(@androidx.annotation.RawRes val raw: Int) { Paper(R.raw.page_turn), Comic(R.raw.page_comic) }

/** What a gesture on the page does. [Zoom] only makes sense for a double tap. */
enum class GestureAction(@androidx.annotation.StringRes private val labelRes: Int) {
    None(R.string.gesture_none), Zoom(R.string.gesture_zoom), Controls(R.string.gesture_controls),
    Pages(R.string.gesture_pages), Bookmark(R.string.gesture_bookmark), Guided(R.string.gesture_guided),
    Settings(R.string.gesture_settings), Close(R.string.gesture_close);

    val label: String get() = str(labelRes)
}

/** What a tap on the left or right side of the page does (the middle always shows the controls). */
enum class TapZones(@androidx.annotation.StringRes private val labelRes: Int) {
    Sides(R.string.tap_sides), Reversed(R.string.tap_reversed), Forward(R.string.tap_forward), Off(R.string.tap_off);

    val label: String get() = str(labelRes)

    /** Pages to move for a tap on the left (-1) or right (+1) third, in reading direction. 0 = show controls. */
    fun move(side: Int, rtl: Boolean): Int {
        if (side == 0) return 0
        // Physical side to "back"/"forward": in manga the left side is forward.
        val forward = if (rtl) side < 0 else side > 0
        return when (this) {
            Sides -> if (forward) 1 else -1
            Reversed -> if (forward) -1 else 1
            Forward -> 1
            Off -> 0
        }
    }
}

/**
 * Comic reader preferences, kept as Compose state so the screen updates the moment one changes.
 * One shared instance, so the reader and the settings screen always agree. Light and comfort
 * (brightness, warmth, rotation...) are in [LightSettings], shared with books.
 */
class ReaderSettings private constructor(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("fwip_reader", Context.MODE_PRIVATE)

    var mangaMode by mutableStateOf(prefs.getBoolean("manga", false))
        private set
    // Stored under a new key so everyone starts with the paper curl once it exists.
    var turnStyle by mutableStateOf(runCatching { TurnStyle.valueOf(prefs.getString("turn2", null) ?: "") }.getOrDefault(TurnStyle.Curl))
        private set
    var spreadMode by mutableStateOf(runCatching { SpreadMode.valueOf(prefs.getString("spread", null) ?: "") }.getOrDefault(SpreadMode.Auto))
        private set
    var volumeKeys by mutableStateOf(prefs.getBoolean("volume", true))
        private set
    var cropMargins by mutableStateOf(prefs.getBoolean("crop", true))
        private set

    var pageFit by mutableStateOf(runCatching { PageFit.valueOf(prefs.getString("fit", null) ?: "") }.getOrDefault(PageFit.Whole))
        private set

    // ---------- A series read its own way ----------

    private val seriesPrefs = app.getSharedPreferences("fwip_series", Context.MODE_PRIVATE)

    /** Series that do not follow the general setup, by series key. */
    var seriesSetups by mutableStateOf(
        seriesPrefs.all.mapNotNull { (k, v) -> runCatching { k to PageSetup.fromJson(org.json.JSONObject(v as String)) }.getOrNull() }.toMap(),
    )
        private set

    /** The general setup, for every comic without its own. */
    val setup: PageSetup get() = PageSetup(turnStyle, spreadMode, pageFit, mangaMode, cropMargins, comic3d)

    fun setupFor(series: String?): PageSetup = series?.let { seriesSetups[it] } ?: setup

    fun hasOwnSetup(series: String?): Boolean = series != null && series in seriesSetups

    /** Gives [series] a setup of its own (starting as the general one), or takes it away. */
    fun setOwnSetup(series: String, on: Boolean) {
        if (on) changeSetup(series, setupFor(series), own = true)
        else {
            seriesSetups = seriesSetups - series
            seriesPrefs.edit().remove(series).apply()
        }
    }

    /** Changes the setup of a series that has its own, or else the general one. */
    fun changeSetup(series: String?, value: PageSetup, own: Boolean = hasOwnSetup(series)) {
        if (own && series != null) {
            seriesSetups = seriesSetups + (series to value)
            seriesPrefs.edit().putString(series, value.toJson().toString()).apply()
            return
        }
        if (value.turn != turnStyle) updateTurn(value.turn)
        if (value.spread != spreadMode) updateSpread(value.spread)
        if (value.fit != pageFit) updateFit(value.fit)
        if (value.manga != mangaMode) updateManga(value.manga)
        if (value.crop != cropMargins) updateCrop(value.crop)
        if (value.book3d != comic3d) updateComic3d(value.book3d)
    }

    var tapZones by mutableStateOf(runCatching { TapZones.valueOf(prefs.getString("taps", null) ?: "") }.getOrDefault(TapZones.Sides))
        private set
    /** A light tick under the finger at each page turn. */
    var turnHaptic by mutableStateOf(prefs.getBoolean("haptic", true))
        private set
    var ground by mutableStateOf(runCatching { ReaderGround.valueOf(prefs.getString("ground", null) ?: "") }.getOrDefault(ReaderGround.Black))
        private set
    /** Comics as a 3D book in a place (the places and their sound are shared with books). */
    var comic3d by mutableStateOf(prefs.getBoolean("comic3d", false))
        private set
    /** The rustle of paper at each page turn. */
    var turnSound by mutableStateOf(prefs.getBoolean("sound", false))
        private set
    /** Scans touched up: whiter paper, darker ink and crisper lines. */
    var fixColors by mutableStateOf(prefs.getBoolean("fixColors", false))
        private set
    /** Wide (double) pages split in two when only one page fits on screen. */
    var splitWide by mutableStateOf(prefs.getBoolean("splitWide", false))
        private set


    private fun gesture(key: String, default: GestureAction) =
        runCatching { GestureAction.valueOf(prefs.getString(key, null) ?: "") }.getOrDefault(default)
    var gestureDoubleTap by mutableStateOf(gesture("gDouble", GestureAction.Zoom))
        private set
    var gestureLongPress by mutableStateOf(gesture("gLong", GestureAction.None))
        private set
    var gestureSwipeUp by mutableStateOf(gesture("gUp", GestureAction.Pages))
        private set
    var gestureSwipeDown by mutableStateOf(gesture("gDown", GestureAction.Close))
        private set



    fun updateManga(value: Boolean) { mangaMode = value; prefs.edit().putBoolean("manga", value).apply() }
    fun updateTurn(value: TurnStyle) { turnStyle = value; prefs.edit().putString("turn2", value.name).apply() }
    fun updateSpread(value: SpreadMode) { spreadMode = value; prefs.edit().putString("spread", value.name).apply() }
    fun updateFit(value: PageFit) { pageFit = value; prefs.edit().putString("fit", value.name).apply() }
    fun updateVolume(value: Boolean) { volumeKeys = value; prefs.edit().putBoolean("volume", value).apply() }
    fun updateCrop(value: Boolean) { cropMargins = value; prefs.edit().putBoolean("crop", value).apply() }
    fun updateTapZones(value: TapZones) { tapZones = value; prefs.edit().putString("taps", value.name).apply() }
    fun updateGround(value: ReaderGround) { ground = value; prefs.edit().putString("ground", value.name).apply() }
    fun updateComic3d(value: Boolean) { comic3d = value; prefs.edit().putBoolean("comic3d", value).apply() }
    fun updateTurnHaptic(value: Boolean) { turnHaptic = value; prefs.edit().putBoolean("haptic", value).apply() }
    fun updateTurnSound(value: Boolean) { turnSound = value; prefs.edit().putBoolean("sound", value).apply() }
    fun updateFixColors(value: Boolean) { fixColors = value; prefs.edit().putBoolean("fixColors", value).apply() }
    fun updateGestureDoubleTap(value: GestureAction) { gestureDoubleTap = value; prefs.edit().putString("gDouble", value.name).apply() }
    fun updateGestureLongPress(value: GestureAction) { gestureLongPress = value; prefs.edit().putString("gLong", value.name).apply() }
    fun updateGestureSwipeUp(value: GestureAction) { gestureSwipeUp = value; prefs.edit().putString("gUp", value.name).apply() }
    fun updateGestureSwipeDown(value: GestureAction) { gestureSwipeDown = value; prefs.edit().putString("gDown", value.name).apply() }
    fun updateSplitWide(value: Boolean) { splitWide = value; prefs.edit().putBoolean("splitWide", value).apply() }

    /** Back to how a new install reads. */
    fun reset() {
        changeSetup(null, PageSetup())
        updateVolume(true); updateTapZones(TapZones.Sides); updateGround(ReaderGround.Black)
        updateTurnHaptic(true); updateTurnSound(false); updateFixColors(false); updateSplitWide(false)
        updateGestureDoubleTap(GestureAction.Zoom); updateGestureLongPress(GestureAction.None)
        updateGestureSwipeUp(GestureAction.Pages); updateGestureSwipeDown(GestureAction.Close)
    }

    /** Everything worth carrying to another device in a backup. */
    fun toJson(): org.json.JSONObject = setup.toJson()
        // The name earlier versions know it by.
        .put("comic3d", comic3d)
        .put("volume", volumeKeys).put("taps", tapZones.name)
        .put("haptic", turnHaptic).put("sound", turnSound)
        .put("ground", ground.name).put("fixColors", fixColors).put("splitWide", splitWide)
        .put("gDouble", gestureDoubleTap.name).put("gLong", gestureLongPress.name).put("gUp", gestureSwipeUp.name).put("gDown", gestureSwipeDown.name)
        .put("series", org.json.JSONObject().apply { seriesSetups.forEach { (k, v) -> put(k, v.toJson()) } })

    fun fromJson(o: org.json.JSONObject) {
        if (o.has("comic3d") && !o.has("book3d")) o.put("book3d", o.getBoolean("comic3d"))
        changeSetup(null, PageSetup.fromJson(o, setup))
        if (o.has("volume")) updateVolume(o.getBoolean("volume"))
        runCatching { updateTapZones(TapZones.valueOf(o.getString("taps"))) }
        if (o.has("haptic")) updateTurnHaptic(o.getBoolean("haptic"))
        if (o.has("sound")) updateTurnSound(o.getBoolean("sound"))
        runCatching { updateGround(ReaderGround.valueOf(o.getString("ground"))) }
        if (o.has("fixColors")) updateFixColors(o.getBoolean("fixColors"))
        if (o.has("splitWide")) updateSplitWide(o.getBoolean("splitWide"))
        runCatching { updateGestureDoubleTap(GestureAction.valueOf(o.getString("gDouble"))) }
        runCatching { updateGestureLongPress(GestureAction.valueOf(o.getString("gLong"))) }
        runCatching { updateGestureSwipeUp(GestureAction.valueOf(o.getString("gUp"))) }
        runCatching { updateGestureSwipeDown(GestureAction.valueOf(o.getString("gDown"))) }
        o.optJSONObject("series")?.let { all ->
            all.keys().forEach { k -> all.optJSONObject(k)?.let { changeSetup(k, PageSetup.fromJson(it), own = true) } }
        }
    }

    companion object {
        @Volatile private var instance: ReaderSettings? = null
        fun get(context: Context): ReaderSettings =
            instance ?: synchronized(this) { instance ?: ReaderSettings(context.applicationContext).also { instance = it } }
    }
}

/**
 * Key presses forwarded from the activity while the reader is open. +1 = next, -1 = previous
 * (volume keys, page keys, space, media keys, remotes); +2 / -2 = the right / left arrow, which
 * follow the screen (in manga the left arrow goes forward).
 */
object ReaderKeys {
    /** Volume keys turn pages (they always change the volume otherwise). */
    @Volatile var active: Boolean = false
    /** A reader is open (other keys turn pages whatever the volume setting). */
    @Volatile var reading: Boolean = false
    val events = MutableSharedFlow<Int>(extraBufferCapacity = 8)
}
