@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.github.christiandonatti.fwip.reader

import io.github.christiandonatti.fwip.ui.tick
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.christiandonatti.fwip.R
import io.github.christiandonatti.fwip.balloons.BalloonStore
import io.github.christiandonatti.fwip.balloons.Detection
import io.github.christiandonatti.fwip.balloons.panelOrder
import io.github.christiandonatti.fwip.balloons.readingOrder
import io.github.christiandonatti.fwip.data.Comic
import io.github.christiandonatti.fwip.data.ComicMeta
import io.github.christiandonatti.fwip.data.ComicSource
import io.github.christiandonatti.fwip.data.ComicSources
import io.github.christiandonatti.fwip.data.LibraryItem
import io.github.christiandonatti.fwip.str
import io.github.christiandonatti.fwip.ui.PillButton
import io.github.christiandonatti.fwip.ui.PillStyle
import io.github.christiandonatti.fwip.ui.theme.FwipColors
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Everything the page views need to draw a comic, fixed for a given layout. */
@Stable
class ReaderHost(
    val spreads: List<List<Int>>,
    val double: Boolean,
    val rtl: Boolean,
    val cache: PageCache,
    /** Size pages are decoded at: half the screen width per page in double mode. */
    val decodeW: Int,
    val decodeH: Int,
    /** Pages that are a double-page image and stand alone across the whole screen. */
    val wide: Set<Int> = emptySet(),
    /** Pages take the whole width and are read downwards. */
    val fill: Boolean = false,
) {
    fun isWide(page: Int) = page in wide

    /** Decode width for a page: wide pages in double mode get the full screen width. */
    fun wFor(page: Int) = if (double && page in wide) decodeW * 2 else decodeW
}

sealed interface NavCommand {
    data class Go(val delta: Int) : NavCommand
    data class Seek(val spread: Int) : NavCommand
}

private sealed interface Loaded {
    data object Loading : Loaded
    data class Ready(val source: ComicSource) : Loaded
    data class Failed(val message: String, val detail: String? = null, val canRetry: Boolean = false) : Loaded
}

private enum class PendingStop { First, Last }

enum class GuideKind { Panels, Balloons }

/** The paper of the 3D book's pages. */
private val PAPER_3D = androidx.compose.ui.graphics.Color(0xFFF4F0E6)

@Composable
fun ReaderScreen(
    comic: Comic,
    title: String,
    meta: ComicMeta?,
    next: LibraryItem?,
    onOpenNext: () -> Unit,
    startPage: Int,
    onClose: () -> Unit,
    onProgress: (page: Int, pageCount: Int) -> Unit,
    seriesNote: String? = null,
    /** The series it belongs to (key and name): it may have a page setup of its own. */
    series: Pair<String, String>? = null,
) {
    val context = LocalContext.current
    val settings = remember { ReaderSettings.get(context) }
    val light = remember { LightSettings.get(context) }

    var attempt by remember(comic.id) { mutableStateOf(0) }
    val loaded by produceState<Loaded>(Loaded.Loading, comic.id, attempt) {
        value = Loaded.Loading
        value = withContext(Dispatchers.IO) {
            runCatching { ComicSources.open(context, comic) }.fold(
                onSuccess = { src -> if (src.pageCount > 0) Loaded.Ready(src) else { src.close(); Loaded.Failed(str(R.string.error_no_pages)) } },
                onFailure = { e ->
                    val f = io.github.christiandonatti.fwip.ui.friendlyError(e, comic)
                    Loaded.Failed(f.message, f.detail, f.canRetry)
                },
            )
        }
    }
    // Capture the value: reading `loaded` inside onDispose would see the newer state and close
    // the source that was just opened.
    val current = loaded
    DisposableEffect(current) {
        onDispose { (current as? Loaded.Ready)?.source?.close() }
    }

    BackHandler(onBack = onClose)
    // E-ink pages sit on e-ink paper (read here, so a change redraws at once).
    // In 3D the pages lie on paper (set here, in one place: two writers would keep redrawing each other).
    val setup = settings.setupFor(series?.first)
    val ground = when {
        // On an e-ink screen the paper goes on to the edge: no dark frame, no shadow left behind.
        io.github.christiandonatti.fwip.ui.EReader.active -> androidx.compose.ui.graphics.Color.White
        setup.book3d && setup.turn != TurnStyle.Scroll -> PAPER_3D
        light.ink != InkLook.Off -> androidx.compose.ui.graphics.Color(0xFFE6E3DA)
        else -> androidx.compose.ui.graphics.Color(settings.ground.argb)
    }
    SideEffect {
        FwipColors.ReaderBg = ground
    }

    Box(Modifier.fillMaxSize().background(FwipColors.ReaderBg)) {
        when (val l = loaded) {
            Loaded.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = FwipColors.Text)
            is Loaded.Failed -> Column(
                Modifier.align(Alignment.Center).padding(32.dp).widthIn(max = 460.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                Text(l.message, style = MaterialTheme.typography.bodyLarge, color = FwipColors.TextSoft, textAlign = TextAlign.Center)
                l.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = FwipColors.TextMuted, textAlign = TextAlign.Center, maxLines = 3) }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (l.canRetry) PillButton(str(R.string.try_again), { attempt++ }, style = PillStyle.Amber)
                    PillButton(str(R.string.back), onClose, style = if (l.canRetry) PillStyle.Ghost else PillStyle.Solid)
                }
            }
            is Loaded.Ready -> Reader(comic, title, meta, next, onOpenNext, l.source, startPage, settings, light, onClose, onProgress, seriesNote, series)
        }
    }
}

@Composable
private fun Reader(
    comic: Comic,
    title: String,
    meta: ComicMeta?,
    next: LibraryItem?,
    onOpenNext: () -> Unit,
    source: ComicSource,
    startPage: Int,
    settings: ReaderSettings,
    light: LightSettings,
    onClose: () -> Unit,
    onProgress: (Int, Int) -> Unit,
    seriesNote: String? = null,
    series: Pair<String, String>? = null,
) {
    val context = LocalContext.current
    val setup = settings.setupFor(series?.first)

    // Webtoons: pages much taller than wide always scroll vertically.
    var strips by remember(source) { mutableStateOf(false) }
    LaunchedEffect(source) {
        if (comic.remote != null) return@LaunchedEffect
        strips = withContext(Dispatchers.IO) {
            val sizes = (0 until minOf(3, source.pageCount)).mapNotNull { runCatching { source.pageSize(it) }.getOrNull() }
            sizes.isNotEmpty() && sizes.all { it.height > it.width * 2.2f }
        }
    }
    val scroll = setup.turn == TurnStyle.Scroll || strips
    // With "remove animations" on, pages change at once whatever turn was chosen.
    val a11yContext = androidx.compose.ui.platform.LocalContext.current
    val reduceMotion = remember { io.github.christiandonatti.fwip.ui.A11y.reduceMotion(a11yContext) }
    // The 3D book: the comic lies in a place, as a book with boards and pages that curl.
    val books3d = remember { io.github.christiandonatti.fwip.book.BookSettings.get(context) }
    val in3d = setup.book3d && !scroll && !io.github.christiandonatti.fwip.ui.EReader.active
    val turnStyle = when {
        reduceMotion && setup.turn != TurnStyle.Scroll -> TurnStyle.Instant
        in3d -> TurnStyle.Curl
        else -> setup.turn
    }
    val paper3d = PAPER_3D
    io.github.christiandonatti.fwip.book.scene.SceneSound(in3d && books3d.ambientSound, books3d.scene, books3d.ambientVolume)
    val a11yView = androidx.compose.ui.platform.LocalView.current
    val screenReader = remember { io.github.christiandonatti.fwip.ui.A11y.screenReader(a11yContext) }

    val config = LocalConfiguration.current
    val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
    val double = !scroll && when (setup.spread) {
        SpreadMode.Single -> false
        SpreadMode.Double -> true
        SpreadMode.Auto -> landscape && config.smallestScreenWidthDp >= 600
    }
    // Manga flagged in ComicInfo.xml reads right to left whatever the global setting says.
    val rtl = setup.manga || meta?.rightToLeft == true
    // Wide (double-page) images: known from ComicInfo.xml and earlier visits, then found as pages are measured.
    val wideStore = remember { WidePages(context) }
    var wide by remember(source) { mutableStateOf(wideStore.load(comic.id).first + meta?.doublePages.orEmpty()) }
    LaunchedEffect(source) {
        val (known, done) = wideStore.load(comic.id)
        // Measuring every page of a streamed book would download all of it up front.
        if (done || comic.remote != null) return@LaunchedEffect
        val found = (known + meta?.doublePages.orEmpty()).toMutableSet()
        withContext(Dispatchers.IO) {
            for (i in 0 until source.pageCount) {
                if (!isActive) return@withContext
                val size = runCatching { source.pageSize(i) }.getOrNull() ?: continue
                if (size.width > size.height * 1.1f && found.add(i)) {
                    val snapshot = found.toSet()
                    withContext(Dispatchers.Main) { wide = snapshot }
                }
            }
            if (isActive) wideStore.save(comic.id, found, done = true)
        }
    }
    // With one page on screen, wide pages can be shown a half at a time (as their own "pages").
    val split = settings.splitWide && !double && !scroll
    val pageMap = remember(source.pageCount, split, wide, rtl) { PageMap(source.pageCount, if (split) wide else emptySet(), rtl) }
    val view: ComicSource = remember(source, pageMap) { if (pageMap.identity) source else SplitSource(source, pageMap) }
    val shownWide = if (pageMap.identity) wide else emptySet()

    val eReader = io.github.christiandonatti.fwip.ui.EReader
    val filters = PageFilters(
        color = settings.fixColors,
        // Whiter paper brings out how soft a scan is; a light sharpening goes with it.
        sharp = if (settings.fixColors) Sharpness.Light else Sharpness.Off,
        ink = light.ink,
        eink = if (eReader.active) eReader.pages else io.github.christiandonatti.fwip.ui.EReader.Pages.Off,
        einkBoost = eReader.boost,
        einkDither = eReader.active && eReader.smoothGreys,
    )
    // Strips have to line up with the next one: their margins stay.
    val crop = setup.crop && !scroll
    val fill = setup.fit == PageFit.Width && !in3d
    val cache = remember(view, crop, filters) { PageCache(view, crop, PageCache.budgetFor(context), filters) }
    DisposableEffect(cache) { onDispose { cache.clear() } }

    val spreads = remember(view.pageCount, double, shownWide) { buildSpreads(view.pageCount, double, shownWide) }

    // The first page in view (a real page number), kept across layout changes (rotation, single/double, split).
    var lastPage by rememberSaveable { mutableIntStateOf(startPage.coerceIn(0, source.pageCount - 1)) }

    var chrome by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showPages by remember { mutableStateOf(false) }
    val bookmarkStore = remember { io.github.christiandonatti.fwip.data.BookmarkStore.get(context) }
    var marks by remember(comic.id) { mutableStateOf(bookmarkStore.pages(comic.id)) }
    ImmersiveMode(visibleBars = chrome || showSettings)

    val scope = rememberCoroutineScope()
    val commands = remember { MutableSharedFlow<NavCommand>(extraBufferCapacity = 8) }
    val store = remember { BalloonStore.get(context) }
    // Detections are relative to the page as shown, so cropped and uncropped pages are kept apart.
    val storeKey = comic.id + (if (crop) "#crop" else "") + (if (pageMap.identity) "" else "#split")

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val fullW = with(density) { maxWidth.toPx() }
        val fullH = with(density) { maxHeight.toPx() }
        // In 3D the pages are the book's, smaller than the screen; otherwise the whole screen.
        val edition = books3d.comicEdition.resolve(comic = true, pages = source.pageCount)
        val bookPage = if (in3d) {
            val top = WindowInsets.statusBarsIgnoringVisibility.getTop(density) + with(density) { 22.dp.toPx() }
            val bottom = WindowInsets.navigationBarsIgnoringVisibility.getBottom(density) + with(density) { 48.dp.toPx() }
            io.github.christiandonatti.fwip.book.bookPageRect(fullW, fullH, top, bottom, books3d.bookScale, double, io.github.christiandonatti.fwip.book.COMIC_ASPECT)
        } else Rect.Zero
        // The live pages sit a little inside the paper, whose edges curve around them.
        val pageRect = if (in3d) {
            io.github.christiandonatti.fwip.book.BookShape(bookPage, double, edition, 0f, source.pageCount).content
        } else Rect(0f, 0f, fullW, fullH)
        val wPx = pageRect.width.roundToInt().coerceAtLeast(1)
        val hPx = pageRect.height.roundToInt().coerceAtLeast(1)
        val host = remember(spreads, double, rtl, cache, wPx, hPx, shownWide, fill) {
            val pageW = if (double) wPx / 2 else wPx
            // Pages as wide as the screen go on below it, and are decoded that tall.
            ReaderHost(spreads, double, rtl, cache, pageW, if (fill) maxOf(hPx, pageW * 2) else hPx, shownWide, fill)
        }
        val startSpread = remember(host) { spreads.indexOfFirst { p -> p.any { pageMap.real(it) == lastPage } }.coerceAtLeast(0) }
        var spread by remember(host) { mutableIntStateOf(startSpread) }
        var zoom by remember { mutableStateOf<ZoomState?>(null) }

        var showEnd by remember { mutableStateOf(false) }

        // ---------- Guided reading: panel by panel, or balloon by balloon ----------
        var guide by rememberSaveable {
            val ereader = io.github.christiandonatti.fwip.ui.EReader
            mutableStateOf<GuideKind?>(if (ereader.active && ereader.startPanels && !scroll) GuideKind.Panels else null)
        }
        LaunchedEffect(scroll) { if (scroll) guide = null }
        var stop by remember { mutableIntStateOf(-1) }
        var pending by remember { mutableStateOf<PendingStop?>(null) }

        /** What the model and the gutter cutter found on each page of the current spread; null while working. */
        val analysis by produceState<List<Pair<PlacedPage, List<Detection>>>?>(null, host, spread) {
            value = null
            val pages = spreads[spread]
            // Outside guided reading this only serves double taps, so let page turns finish first.
            if (guide == null) delay(700)
            val found = store.detectionsFor(storeKey, pages) { p -> cache.get(p, host.wFor(p), host.decodeH) }
            val placed = SpreadLayout.place(pages, double, rtl, wPx.toFloat(), hPx.toFloat(), isWide = host::isWide, fill = fill, sizeOf = { p ->
                cache.peek(p, host.wFor(p), host.decodeH)?.let { IntSize(it.width, it.height) }
            })
            value = placed.map { it to found[it.page].orEmpty() }
        }

        fun toReader(pp: PlacedPage, r: android.graphics.RectF) = Rect(
            pp.rect.left + r.left * pp.rect.width,
            pp.rect.top + r.top * pp.rect.height,
            pp.rect.left + r.right * pp.rect.width,
            pp.rect.top + r.bottom * pp.rect.height,
        )

        val balloons = remember(analysis, rtl) {
            analysis?.flatMap { (pp, d) -> readingOrder(d, rtl).map { toReader(pp, it) } }
        }
        // A page without detectable panels is a single stop showing the whole page.
        val panels = remember(analysis, rtl) {
            analysis?.flatMap { (pp, d) -> panelOrder(d, rtl).map { toReader(pp, it) }.ifEmpty { listOf(pp.rect) } }
        }
        val stops: List<Rect>? = when (guide) {
            GuideKind.Panels -> panels
            GuideKind.Balloons -> balloons
            null -> null
        }

        // While reading guided, look ahead so the next page is ready instantly.
        LaunchedEffect(guide, spread, host) {
            if (guide == null) return@LaunchedEffect
            spreads.getOrNull(spread + 1)?.let { next ->
                store.detectionsFor(storeKey, next) { p -> cache.get(p, host.wFor(p), host.decodeH) }
            }
        }

        fun zoomToStop(i: Int) {
            val list = stops ?: return
            val z = zoom ?: return
            if (i !in list.indices) return
            stop = i
            scope.launch {
                if (guide == GuideKind.Panels) z.animateToRect(list[i], fill = 0.97f, maxScale = 3.5f)
                else z.animateToRect(list[i])
            }
        }

        fun showWholePage() {
            stop = -1
            zoom?.let { z -> scope.launch { z.animateTo(1f) } }
        }

        fun nextStop() {
            val list = stops ?: return
            if (stop + 1 < list.size) {
                zoomToStop(stop + 1)
            } else if (spread < spreads.lastIndex) {
                pending = PendingStop.First
                showWholePage()
                commands.tryEmit(NavCommand.Go(1))
            } else {
                showEnd = true
            }
        }

        fun prevStop() {
            when {
                stop > 0 -> zoomToStop(stop - 1)
                stop == 0 -> showWholePage()
                spread > 0 -> {
                    pending = PendingStop.Last
                    commands.tryEmit(NavCommand.Go(-1))
                }
            }
        }

        fun setGuide(kind: GuideKind?) {
            guide = kind
            chrome = false
            stop = -1
            if (kind != null) {
                pending = PendingStop.First
            } else {
                pending = null
                showWholePage()
            }
        }

        // After a turn (or when guided reading starts), go straight to the first or last stop.
        LaunchedEffect(stops, zoom, pending) {
            val list = stops ?: return@LaunchedEffect
            val p = pending ?: return@LaunchedEffect
            if (zoom == null) return@LaunchedEffect
            stop = -1
            if (list.isEmpty()) {
                pending = null
                return@LaunchedEffect
            }
            delay(120)
            // Zoom first, then clear: clearing restarts this effect (pending is one of its keys),
            // which would cancel it before the zoom if done earlier.
            zoomToStop(if (p == PendingStop.First) 0 else list.lastIndex)
            pending = null
        }

        // ---------- Navigation & input ----------
        val feedback = rememberTurnFeedback()
        val turnFeedback = { feedback.turn(settings.turnHaptic, settings.turnSound, TurnSoundKind.Comic) }
        val onSpreadChanged: (Int) -> Unit = { s ->
            // The paper reader announces its turns as they start; the others once they land.
            if (!scroll && turnStyle != TurnStyle.Curl && s != spread) turnFeedback()
            if (s != spread) {
                stop = -1
                if (guide != null && pending == null) pending = PendingStop.First
            }
            spread = s
            spreads.getOrNull(s)?.let { pages ->
                lastPage = pageMap.real(pages.first())
                onProgress(pageMap.real(pages.last()), source.pageCount)
                if (screenReader) a11yView.announceForAccessibility(str(R.string.a11y_page, pageMap.real(pages.first()) + 1, source.pageCount))
            }
        }

        /** Forward or back: down the page first when it goes on below the screen, then to the next one. */
        fun move(d: Int) {
            val z = zoom
            if (!scroll && z != null && z.canStep(d)) scope.launch { z.step(d) } else commands.tryEmit(NavCommand.Go(d))
        }

        val onTap: (Offset, IntSize, ZoomState) -> Unit = { pos, size, z ->
            val x = pos.x / size.width.coerceAtLeast(1)
            if (guide != null) {
                // Tap anywhere to move on; the edge where reading comes from goes back.
                val back = if (rtl) x > 0.75f else x < 0.25f
                val list = stops
                val layoutPos = z.toLayout(pos)
                val hit = if (guide == GuideKind.Balloons) list?.indexOfFirst { it.inflate(12f).contains(layoutPos) } ?: -1 else -1
                when {
                    back -> prevStop()
                    hit >= 0 && hit != stop -> zoomToStop(hit)
                    else -> nextStop()
                }
            } else {
                val side = when {
                    x < 0.28f -> -1
                    x > 0.72f -> 1
                    else -> 0
                }
                when (val move = settings.tapZones.move(side, rtl)) {
                    0 -> chrome = !chrome
                    else -> move(move)
                }
            }
        }

        fun toggleBookmark() {
            val pages = spreads.getOrNull(spread).orEmpty().map(pageMap::real)
            if (pages.isEmpty()) return
            a11yView.tick()
            marks = if (pages.any { it in marks }) marks - pages.toSet() else marks + pages.first()
            bookmarkStore.set(comic.id, marks)
        }

        /** Runs what the user chose for a gesture. Returns false for "nothing" (and for zoom, done elsewhere). */
        fun runGesture(action: GestureAction): Boolean {
            when (action) {
                GestureAction.None, GestureAction.Zoom -> return false
                GestureAction.Controls -> chrome = !chrome
                GestureAction.Pages -> showPages = true
                GestureAction.Bookmark -> toggleBookmark()
                GestureAction.Guided -> if (!scroll) setGuide(if (guide == GuideKind.Panels) null else GuideKind.Panels)
                GestureAction.Settings -> showSettings = true
                GestureAction.Close -> onClose()
            }
            return true
        }

        // Double tap on a balloon zooms right into it; anywhere else it is a normal zoom (or the chosen action).
        val onDoubleTap: (Offset, ZoomState) -> Boolean = handler@{ pos, z ->
            if (settings.gestureDoubleTap != GestureAction.Zoom && !z.isZoomed) return@handler runGesture(settings.gestureDoubleTap) || true
            if (z.isZoomed) return@handler false
            val list = balloons ?: return@handler false
            val layoutPos = z.toLayout(pos)
            val hit = list.indexOfFirst { it.inflate(16f).contains(layoutPos) }
            if (hit < 0) return@handler false
            if (guide == GuideKind.Balloons) stop = hit
            scope.launch { z.animateToRect(list[hit]) }
            true
        }

        // Volume keys: down = forward, up = back. In balloon mode they step through balloons.
        DisposableEffect(settings.volumeKeys) {
            ReaderKeys.active = settings.volumeKeys
            ReaderKeys.reading = true
            onDispose { ReaderKeys.active = false; ReaderKeys.reading = false }
        }
        LaunchedEffect(host) {
            ReaderKeys.events.collect { k ->
                // Arrows follow the screen: in manga the left one goes forward.
                val d = when (k) {
                    2 -> if (rtl) -1 else 1
                    -2 -> if (rtl) 1 else -1
                    else -> k
                }
                if (guide != null) {
                    if (d > 0) nextStop() else prevStop()
                } else {
                    move(d)
                }
            }
        }

        val pageGestures = PageGestures(
            onLongPress = if (settings.gestureLongPress == GestureAction.None) null else ({ _ -> runGesture(settings.gestureLongPress) }),
            onSwipe = { d -> if (guide == null) runGesture(if (d < 0) settings.gestureSwipeUp else settings.gestureSwipeDown) },
        )
        val flatZoom = remember { ZoomState() }
        val spots = remember { ScrollSpots(context) }
        // The paper reader follows layout changes itself; the others start over with them.
        val readerKey: Any = if (scroll || turnStyle != TurnStyle.Curl) host else listOf(double, rtl, cache, wPx, hPx, fill)
        // ---------- The place and the book around the pages (3D) ----------
        val cover by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null, cache, in3d) {
            if (in3d) value = runCatching { cache.get(0, host.wFor(0), host.decodeH) }.getOrNull()
        }
        val board = remember(cover, books3d.scene) { io.github.christiandonatti.fwip.book.boardColor(cover, androidx.compose.ui.graphics.Color(books3d.scene.cover)) }
        var opened by rememberSaveable { mutableStateOf(false) }
        val scenePhoto = books3d.isPhoto(books3d.scene) && io.github.christiandonatti.fwip.book.scene.scenePhotoExists(context, books3d.scene)
        val sceneMotion = books3d.sceneMotion && !reduceMotion && light.ink == InkLook.Off
        val sceneParallax = books3d.parallax && !reduceMotion
        val fraction = if (spreads.size > 1) spread.toFloat() / (spreads.size - 1) else 0f
        val shape = remember(bookPage, double, edition, spread, rtl) {
            io.github.christiandonatti.fwip.book.BookShape(bookPage, double, edition, if (rtl) 1f - fraction else fraction, source.pageCount)
        }
        val sceneLight = io.github.christiandonatti.fwip.book.SceneLight.of(books3d.scene).let { if (books3d.sceneLight) it else it.copy(strength = 0f) }
        var comicTurning by remember { mutableStateOf(false) }
        if (in3d) {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(rtl, guide) {
                        detectTapGestures { p ->
                            val x = p.x / size.width
                            val side = when { x < 0.3f -> -1; x > 0.7f -> 1; else -> 0 }
                            if (guide != null && side != 0) { if ((side > 0) != rtl) nextStop() else prevStop(); return@detectTapGestures }
                            when (val move = settings.tapZones.move(side, rtl)) {
                                0 -> chrome = !chrome
                                else -> commands.tryEmit(NavCommand.Go(move))
                            }
                        }
                    },
            ) {
                io.github.christiandonatti.fwip.book.scene.SceneBackground(books3d.scene, scenePhoto, sceneMotion, sceneParallax)
            }
            io.github.christiandonatti.fwip.book.BookBody(shape, board, paper3d, sceneLight)
        }
        Box(
            if (in3d) {
                Modifier
                    .offset { IntOffset(pageRect.left.roundToInt(), pageRect.top.roundToInt()) }
                    .size(with(density) { pageRect.width.toDp() }, with(density) { pageRect.height.toDp() })
                    // The turn paints its whole canvas: kept to the book, or the place would vanish.
                    .clipToBounds()
                    .background(paper3d)
            } else Modifier.fillMaxSize(),
        ) {
        androidx.compose.runtime.CompositionLocalProvider(LocalPageGestures provides pageGestures) {
        key(readerKey, turnStyle, scroll) {
            if (scroll) {
                ScrollReader(
                    host = host,
                    startSpread = spread,
                    commands = commands,
                    onSpreadChanged = onSpreadChanged,
                    onTap = { pos, size -> onTap(pos, size, flatZoom) },
                    onEnd = { showEnd = true },
                    onDoubleTap = { settings.gestureDoubleTap != GestureAction.Zoom && (runGesture(settings.gestureDoubleTap) || true) },
                    fill = fill,
                    spot = remember(host) { spots.load(comic.id) },
                    onSpot = { page, part -> spots.save(comic.id, page, part) },
                )
            } else if (turnStyle == TurnStyle.Curl) {
                CurlReader(
                    host = host,
                    startSpread = spread,
                    commands = commands,
                    onSpreadChanged = onSpreadChanged,
                    onZoomState = { zoom = it },
                    onTap = onTap,
                    onDoubleTap = onDoubleTap,
                    onEnd = { showEnd = true },
                    onTurn = turnFeedback,
                    onTurning = { comicTurning = it },
                    veil = if (in3d) sceneLight.veil else androidx.compose.ui.graphics.Color.Transparent,
                )
            } else {
                PagerReader(
                    host = host,
                    style = turnStyle,
                    startSpread = spread,
                    commands = commands,
                    onSpreadChanged = onSpreadChanged,
                    onZoomState = { zoom = it },
                    onTap = onTap,
                    onDoubleTap = onDoubleTap,
                    onEnd = { showEnd = true },
                )
            }
        }
        }
        }
        // The light and shade of the paper's curve is left out while a page turns or the page is
        // zoomed in: it belongs to the paper, not to what moves over it.
        if (in3d) {
            if (!comicTurning && zoom?.isZoomed != true) io.github.christiandonatti.fwip.book.BookFront(shape, sceneLight)
            // Staples show only on the middle pages of a stapled comic, as on paper.
            val centre = spreads.getOrNull(spread)?.map(pageMap::real)?.let { p -> p.size == 2 && (source.pageCount / 2) in p && (source.pageCount / 2 - 1) in p } == true
            if (edition == io.github.christiandonatti.fwip.book.Edition.Stapled && centre) io.github.christiandonatti.fwip.book.Staples(shape)
            io.github.christiandonatti.fwip.book.BookCover(
                shape, remember(cover) { cover?.asImageBitmap() }, board,
                ready = cover != null,
                // On its first page a comic is a closed comic: the cover is the cover, not a page
                // lying open. The first turn opens it, turning back shuts it, and so does the end.
                closed = showEnd || (spread == 0 && spreads.size > 1),
                startOpen = opened && spread != 0,
                place = { io.github.christiandonatti.fwip.book.scene.SceneBackground(books3d.scene, scenePhoto, sceneMotion, sceneParallax) },
            ) { opened = true }
        }

        // Front light over the pages: warmth, the veil below the minimum, the matte e-ink film
        // (the controls stay true to colour).
        ReadingLightLayer(light)
        ReaderFlash(spread, chrome || showSettings || showPages || showEnd)
        if (!chrome) ReadingStatus(light.showClock)

        // Spotlight on the panel or balloon being read.
        val spotAlpha by animateFloatAsState(if (guide != null && stop >= 0) 1f else 0f, label = "spot")
        val target = stops?.getOrNull(stop)
        val z = zoom
        if (target != null && z != null) {
            GuideSpotlight(
                Rect(z.toScreen(target.topLeft), z.toScreen(target.bottomRight)).translate(pageRect.topLeft),
                spotAlpha,
                panel = guide == GuideKind.Panels,
            )
        }

        ReaderChrome(
            visible = chrome,
            title = title,
            pageLabel = spreads.getOrNull(spread)?.map(pageMap::real)?.distinct()?.let { p ->
                if (p.size == 2) str(R.string.pages_x_y_of_n, p[0] + 1, p[1] + 1, source.pageCount) else str(R.string.page_x_of_n, p[0] + 1, source.pageCount)
            } ?: "",
            spreadIndex = spread,
            spreadCount = spreads.size,
            rtl = rtl,
            guide = guide,
            onSeek = { commands.tryEmit(NavCommand.Seek(it)) },
            onBack = onClose,
            onSettings = { showSettings = true },
            onGuide = { kind -> setGuide(if (guide == kind) null else kind) },
            bookmarked = spreads.getOrNull(spread)?.any { pageMap.real(it) in marks } == true,
            onBookmark = ::toggleBookmark,
            onPages = { showPages = true },
            extra = { RotationLockButton(light, size = 48.dp) },
            guidedAvailable = !scroll,
            scrubPreview = { s -> ScrubPreview(spreads.getOrNull(s).orEmpty(), cache, rtl) },
            scrubThumb = { s, m -> StripThumb(spreads.getOrNull(s).orEmpty(), cache, rtl, m) },
        )

        AnimatedVisibility(
            visible = guide != null,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            val list = stops
            val panelsMode = guide == GuideKind.Panels
            GuideBar(
                label = when {
                    list == null -> ""
                    list.isEmpty() -> if (panelsMode) str(R.string.whole_page) else str(R.string.no_balloons)
                    stop >= 0 -> str(if (panelsMode) R.string.panel_x_of_y else R.string.balloon_x_of_y, stop + 1, list.size)
                    panelsMode -> if (list.size == 1) str(R.string.whole_page) else str(R.string.n_panels, list.size)
                    else -> if (list.size == 1) str(R.string.one_balloon) else str(R.string.n_balloons, list.size)
                },
                busy = list == null,
                busyLabel = if (panelsMode) str(R.string.finding_panels) else str(R.string.finding_balloons),
                rtl = rtl,
                onPrev = ::prevStop,
                onNext = ::nextStop,
                onExit = { setGuide(null) },
            )
        }

        if (showPages) {
            // The overview always shows the real pages, whole.
            val gridCache = remember(cache, source) { if (pageMap.identity) cache else PageCache(source) }
            PageGrid(
                pageCount = source.pageCount,
                cache = gridCache,
                current = spreads.getOrNull(spread)?.first()?.let(pageMap::real) ?: 0,
                bookmarks = marks,
                rtl = rtl,
                onPick = { page ->
                    showPages = false
                    chrome = false
                    val target = spreads.indexOfFirst { p -> p.any { pageMap.real(it) == page } }
                    if (target >= 0) commands.tryEmit(NavCommand.Seek(target))
                },
                onDismiss = { showPages = false },
            )
        }

        // In 3D the comic closes first, then the card comes over a lighter veil.
        val endCard by androidx.compose.runtime.produceState(false, showEnd, in3d) {
            if (showEnd && in3d) kotlinx.coroutines.delay(1300)
            value = showEnd
        }
        if (showEnd && endCard) {
            EndCard(
                title = title,
                next = next,
                onNext = { showEnd = false; onOpenNext() },
                onLibrary = onClose,
                onDismiss = { showEnd = false },
                seriesNote = seriesNote,
                veil = if (in3d) 0.72f else 0.94f,
            )
        }

        // The first time: where to tap and which gestures do what.
        val uiTips = remember { io.github.christiandonatti.fwip.ui.UiSettings.get(context) }
        if (!uiTips.comicTips && !screenReader) {
            ComicReaderTips(settings, rtl) { uiTips.setComicTipsSeen() }
        }
    }

    if (showSettings) {
        QuickSettings(settings, light, series, onDismiss = { showSettings = false })
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Hides the status and navigation bars while reading; a swipe from the edge brings them back. */
@Composable
private fun ImmersiveMode(visibleBars: Boolean) {
    val view = LocalView.current
    val activity = view.context.findActivity() ?: return
    DisposableEffect(visibleBars) {
        val controller = WindowCompat.getInsetsController(activity.window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (visibleBars) controller.show(WindowInsetsCompat.Type.systemBars())
        else controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { }
    }
    DisposableEffect(Unit) {
        onDispose {
            WindowCompat.getInsetsController(activity.window, view).show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

/** Remembers which pages of each comic are wide double-page images, so later visits lay out instantly. */
private class WidePages(context: Context) {
    private val dir = java.io.File(context.filesDir, "wide").apply { mkdirs() }

    private fun file(id: String) = java.io.File(
        dir,
        java.security.MessageDigest.getInstance("SHA-1").digest(id.toByteArray()).joinToString("") { "%02x".format(it) } + ".txt",
    )

    /** Known wide pages, and whether every page has already been measured. */
    fun load(id: String): Pair<Set<Int>, Boolean> = runCatching {
        val lines = file(id).readLines()
        val pages = lines.firstOrNull().orEmpty().split(',').mapNotNull { it.trim().toIntOrNull() }.toSet()
        pages to (lines.getOrNull(1) == "done")
    }.getOrDefault(emptySet<Int>() to false)

    fun save(id: String, pages: Set<Int>, done: Boolean) {
        runCatching { file(id).writeText(pages.sorted().joinToString(",") + "\n" + (if (done) "done" else "")) }
    }
}
