package io.github.christiandonatti.fwip

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.christiandonatti.fwip.data.Comic
import io.github.christiandonatti.fwip.data.ComicCollection
import io.github.christiandonatti.fwip.data.Shelf
import io.github.christiandonatti.fwip.data.SmartKind
import io.github.christiandonatti.fwip.data.SortOrder
import io.github.christiandonatti.fwip.data.matches
import io.github.christiandonatti.fwip.data.seriesKey
import io.github.christiandonatti.fwip.data.sortedFor
import io.github.christiandonatti.fwip.data.LibraryItem
import io.github.christiandonatti.fwip.data.LibraryRepository
import io.github.christiandonatti.fwip.data.alignTwins
import io.github.christiandonatti.fwip.data.syncKey
import io.github.christiandonatti.fwip.data.isBook
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/** "DC Comics", "dc comics " and "DC Comics, Inc." count as one publisher. */
fun publisherKey(name: String?): String = name.orEmpty().lowercase()
    .replace(Regex(",?\\s*(inc|llc|ltd)\\.?$"), "")
    .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

/** What the sync screen shows. */
data class SyncInfo(
    val place: Uri? = null,
    val lastSync: Long = 0L,
    val devices: List<io.github.christiandonatti.fwip.data.SyncDevice> = emptyList(),
    val busy: Boolean = false,
    /** Last result or problem, shown once under the buttons. */
    val message: String? = null,
    val failed: Boolean = false,
    /** Devices asking to join the GitHub sync. */
    val requests: List<io.github.christiandonatti.fwip.data.JoinRequest> = emptyList(),
    val github: GitHubStep = GitHubStep.Idle,
    /** GitHub account of the sync, when it goes through GitHub. */
    val githubUser: String? = null,
)

/** Where signing in to GitHub for sync stands. */
sealed interface GitHubStep {
    data object Idle : GitHubStep
    data object Working : GitHubStep
    /** Type [code] at [url] (on any device) to let Fwip in. */
    data class Code(val code: String, val url: String) : GitHubStep
    /** Waiting for a device already in to approve this one; both show [code]. */
    data class Waiting(val code: String) : GitHubStep
    data class Failed(val message: String) : GitHubStep
}

/** Files being deleted or moved. */
data class FileWork(val label: String, val progress: Float, val detail: String? = null)

/** Something just done that can still be taken back, shown as a bar with Undo for a few seconds. */
data class UndoOffer(val message: String, val id: Long)

data class LibraryState(
    val items: List<LibraryItem> = emptyList(),
    val folders: List<Uri> = emptyList(),
    val scanning: Boolean = false,
    /** While the folders are walked: how many comics and books were found so far. */
    val scanFound: Int = 0,
    /** Folders the last scan could not read (access lost, network place not answering). */
    val scanProblems: List<io.github.christiandonatti.fwip.data.LibraryRepository.ScanProblem> = emptyList(),
    /** Reading covers and details of new files: how many done out of how many (0 of 0 when idle). */
    val analyzed: Int = 0,
    val toAnalyze: Int = 0,
    val loaded: Boolean = false,
    val openComicId: String? = null,
    /** The collection a comic was opened from, so "next" follows its reading order. */
    val openContext: String? = null,
    val collections: List<ComicCollection> = emptyList(),
    val servers: List<io.github.christiandonatti.fwip.remote.Server> = emptyList(),
    /** A book opened straight from a server or a fresh download, not (yet) in the library. */
    val outsideComic: Comic? = null,
    val sync: SyncInfo = SyncInfo(),
    val fileWork: FileWork? = null,
    /** Result of the last delete or move, shown once. */
    val fileMessage: String? = null,
    /** Copies not shown (the same comic on the NAS) to the copy shown in their place. */
    val aliases: Map<String, String> = emptyMap(),
    /** A screen a widget asked to open. */
    val requestedScreen: String? = null,
    /** A reading list just read from a .cbl file, waiting to become a collection. */
    val readingList: io.github.christiandonatti.fwip.data.CblMatch? = null,
    val undo: UndoOffer? = null,
    /** Comics deleted with Undo still possible: hidden now, removed when the offer ends. */
    val pendingDelete: Set<String> = emptySet(),
) {
    /** Started but not finished, most recent first. */
    val continueReading: List<LibraryItem>
        get() = items.filter { it.progress?.inProgress == true }
            .sortedByDescending { it.progress?.lastRead ?: 0L }

    /**
     * The next issue of each series (or reading list) you finished most recently, when it is not
     * started yet: what you would pick up next. Most recent first.
     */
    val upNext: List<LibraryItem> by lazy {
        val reading = continueReading.map { it.comic.id }.toSet()
        items.asSequence()
            .filter { it.progress?.finished == true }
            .sortedByDescending { it.progress?.lastRead ?: 0L }
            .take(40)
            .mapNotNull { done -> nextAfter(done) }
            .filter { it.progress?.started != true && it.comic.id !in reading }
            .distinctBy { it.comic.id }
            .take(12)
            .toList()
    }

    /**
     * What the home carousel shows, in the order you would want it: what you are reading, the next
     * issue of what you just finished, what you marked to read, new arrivals not opened yet, the
     * rest, and last what you have finished.
     */
    val homeRow: List<LibraryItem> by lazy {
        val seen = HashSet<String>()
        val out = ArrayList<LibraryItem>(items.size)
        fun add(list: List<LibraryItem>) { list.forEach { if (seen.add(it.comic.id)) out += it } }
        add(continueReading)
        add(upNext)
        add(items.filter { it.wanted && it.progress?.finished != true }.sortedByDescending { it.wantedAt ?: 0L })
        val (done, rest) = items.partition { it.progress?.finished == true }
        add(rest.sortedByDescending { it.comic.lastModified })
        add(done.sortedByDescending { it.progress?.lastRead ?: 0L })
        out
    }

    /** Ids in [upNext], for the label on their cards. */
    val upNextIds: Set<String> by lazy { upNext.mapTo(HashSet()) { it.comic.id } }

    val openComic: Comic? get() = items.firstOrNull { it.comic.id == openComicId }?.comic

    /** What the reader shows: a library comic, or one from outside the library. */
    val readerComic: Comic? get() = outsideComic ?: openComic

    fun item(id: String): LibraryItem? =
        items.firstOrNull { it.comic.id == id } ?: aliases[id]?.let { a -> items.firstOrNull { it.comic.id == a } }

    /** What to read after [item]: the next issue of its series, or else the next file in its folder. */
    fun nextAfter(item: LibraryItem, context: String? = null): LibraryItem? {
        collections.firstOrNull { it.id == context }?.let { c ->
            val at = c.comicIds.indexOfFirst { it == item.comic.id || aliases[it] == item.comic.id }
            if (at >= 0) return c.comicIds.drop(at + 1).firstNotNullOfOrNull(::item)
        }
        val key = seriesKey(item.series.name)
        val series = items.filter { seriesKey(it.series.name) == key }.sortedFor(SortOrder.Title)
        if (series.size >= 2) {
            return series.getOrNull(series.indexOfFirst { it.comic.id == item.comic.id } + 1)
        }
        val folder = items.filter { it.comic.folder == item.comic.folder }
            .sortedWith(compareBy(io.github.christiandonatti.fwip.data.NaturalOrder) { it.comic.fileName })
        return folder.getOrNull(folder.indexOfFirst { it.comic.id == item.comic.id } + 1)
    }

    /** Every series, even with a single issue so far, in alphabetical order. */
    val series: List<Pair<Shelf.Series, List<LibraryItem>>>
        get() = items.groupBy { seriesKey(it.series.name) }
            .map { (key, list) -> Shelf.Series(key, list.first().series.name) to list.sortedFor(SortOrder.Title) }
            .sortedWith(compareBy(io.github.christiandonatti.fwip.data.NaturalOrder) { it.first.title })

    /** Series for the home screen: the ones with several issues or being read, most recent first. */
    val homeSeries: List<Pair<Shelf.Series, List<LibraryItem>>>
        get() = series
            .filter { (_, list) -> list.size >= 2 || list.any { it.progress?.started == true } }
            .sortedByDescending { (_, list) -> list.maxOf { it.progress?.lastRead ?: 0L } }

    /** Publishers with their comics, the biggest first ("DC Comics" and "DC" kept apart only if written apart). */
    val publisherShelves: List<Pair<Shelf.Publisher, List<LibraryItem>>>
        get() = items.filter { !it.meta?.publisher.isNullOrBlank() }
            .groupBy { publisherKey(it.meta?.publisher) }
            .map { (_, list) ->
                val name = list.groupingBy { it.meta!!.publisher!!.trim() }.eachCount().maxBy { it.value }.key
                Shelf.Publisher(name) to list.sortedFor(SortOrder.Title)
            }
            .sortedByDescending { it.second.size }

    val folderShelves: List<Pair<Shelf.Folder, List<LibraryItem>>>
        get() = items.groupBy { it.comic.folder }
            .map { (name, list) -> Shelf.Folder(name) to list.sortedFor(SortOrder.Title) }
            .sortedBy { it.first.title.lowercase() }

    fun itemsOf(shelf: Shelf, order: SortOrder = SortOrder.Title): List<LibraryItem> = when (shelf) {
        is Shelf.Series -> items.filter { seriesKey(it.series.name) == shelf.key }.sortedFor(SortOrder.Title)
        is Shelf.Folder -> items.filter { it.comic.folder == shelf.name }.sortedFor(order)
        is Shelf.Publisher -> items.filter { publisherKey(it.meta?.publisher) == publisherKey(shelf.name) }.sortedFor(SortOrder.Title)
        is Shelf.Custom -> collections.firstOrNull { it.id == shelf.id }?.comicIds.orEmpty().mapNotNull(::item).distinctBy { it.comic.id }
        is Shelf.Smart -> when (shelf.kind) {
            SmartKind.Recent -> items.sortedFor(SortOrder.Added).take(30)
            SmartKind.Reading -> continueReading
            SmartKind.Want -> items.filter { it.matches(SmartKind.Want) }.sortedByDescending { it.wantedAt ?: 0L }
            else -> items.filter { it.matches(shelf.kind) }.sortedFor(order)
        }
    }
}

class FwipViewModel(app: Application) : AndroidViewModel(app) {

    val repository = LibraryRepository(app)
    private val serverStore = io.github.christiandonatti.fwip.remote.ServerStore(app)
    private val sync = io.github.christiandonatti.fwip.data.SyncManager(app, repository)
    val stats = io.github.christiandonatti.fwip.data.ReadingStats(app.filesDir)

    private val _state = MutableStateFlow(LibraryState())
    val state: StateFlow<LibraryState> = _state.asStateFlow()

    private var scanJob: Job? = null

    /** Which copy of each comic shows, when it is in more than one place. */
    private var twins = io.github.christiandonatti.fwip.data.Twins.split(emptyList())

    init {
        twins = io.github.christiandonatti.fwip.data.Twins.split(repository.cachedComics())
        _state.value = LibraryState(
            items = twins.visible.map(::itemFor),
            aliases = twins.aliases,
            folders = repository.folders(),
            loaded = true,
            collections = repository.collections(),
            servers = serverStore.load(),
            sync = SyncInfo(sync.place?.uri, sync.lastSync, sync.devices, githubUser = githubUser()),
        )
        refresh()
    }

    private fun itemFor(comic: Comic) = LibraryItem(
        comic = comic,
        coverPath = repository.coverPathIfReady(comic),
        color = repository.colorFor(comic),
        progress = repository.progressFor(comic.id),
        meta = repository.metaFor(comic),
        wantedAt = repository.wantedAt(comic.id),
        alsoOnNas = comic.id in twins.onNas,
        arrived = repository.firstSeen(comic)?.takeIf { it > 0 && System.currentTimeMillis() - it < LibraryRepository.NEW_FOR_MS },
    )

    fun addFolder(uri: Uri) {
        repository.addFolder(uri)
        _state.update { it.copy(folders = repository.folders()) }
        refresh()
        // The upload walks the folders itself, so it can start even if the app is closed before the scan ends.
        io.github.christiandonatti.fwip.data.NasUpload.schedule(getApplication())
    }

    fun removeFolder(uri: Uri) {
        repository.removeFolder(uri)
        _state.update { it.copy(folders = repository.folders()) }
        refresh()
    }

    fun refresh() {
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            _state.update { it.copy(scanning = true, scanFound = 0) }
            // The count of files found so far, shown while the folders are walked.
            val counter = launch {
                while (true) {
                    kotlinx.coroutines.delay(300)
                    val n = repository.foundSoFar
                    if (n != _state.value.scanFound) _state.update { it.copy(scanFound = n) }
                }
            }
            val comics = try { repository.scan() } finally { counter.cancel() }
            _state.update { it.copy(scanProblems = repository.lastProblems) }
            // Moved comics: carry their reading state over to the file's new place.
            synchronized(pendingMoves) {
                for (m in pendingMoves) {
                    comics.firstOrNull { it.fileName == m.newName && it.size == m.size && it.id != m.oldId && it.id.startsWith(m.targetPrefix) }
                        ?.let { repository.migrate(m.oldId, it.id) }
                }
                pendingMoves.clear()
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                sync.afterScan(comics)
                repository.alignTwins(comics, io.github.christiandonatti.fwip.data.BookmarkStore.get(getApplication()))
                repository.markSeen(comics)
            }
            twins = io.github.christiandonatti.fwip.data.Twins.split(comics)
            _state.update { it.copy(items = twins.visible.map(::itemFor), aliases = twins.aliases, collections = repository.collections()) }
            scheduleSync(0)
            // New comics on this device go to the NAS, when that is turned on.
            io.github.christiandonatti.fwip.data.NasUpload.schedule(getApplication())
            // Covers and metadata are read one comic at a time so the shelves fill in while you watch.
            val todo = twins.visible.filterNot { repository.isAnalyzed(it) }
            _state.update { it.copy(analyzed = 0, toAnalyze = todo.size) }
            try {
                todo.forEachIndexed { i, comic ->
                    repository.analyze(comic)
                    val fresh = itemFor(comic)
                    _state.update { s -> s.copy(items = s.items.map { if (it.comic.id == comic.id) fresh else it }, analyzed = i + 1) }
                }
            } finally {
                _state.update { it.copy(scanning = false, analyzed = 0, toAnalyze = 0) }
            }
            refreshHomeScreen()
        }
    }

    fun open(comic: Comic, context: String? = null) {
        _state.update { it.copy(openComicId = comic.id, openContext = context) }
    }

    /** A collection's own reading order (an event, a crossover). */
    fun reorderCollection(id: String, comicIds: List<String>) =
        updateCollections { list -> list.map { if (it.id == id) it.copy(comicIds = comicIds) else it } }

    /** From a shortcut or the widget. */
    fun openById(id: String, context: String? = null) {
        val comic = _state.value.item(id)?.comic ?: repository.cachedComics().firstOrNull { it.id == id } ?: return
        _state.update { it.copy(openComicId = comic.id, openContext = context, outsideComic = if (it.item(id) == null) comic else null) }
    }

    /** "Surprise me": an unread comic picked at random (a first issue or the next one of a series, preferably). */
    fun openRandom() {
        val s = _state.value
        val unread = s.items.filter { it.progress?.started != true && it.progress?.finished != true }
        if (unread.isEmpty()) return
        // Prefer comics that can be read without missing earlier issues.
        val bySeries = s.series.associate { (shelf, list) -> shelf.key to list }
        val good = unread.filter { item ->
            val list = bySeries[io.github.christiandonatti.fwip.data.seriesKey(item.series.name)].orEmpty()
            val before = list.takeWhile { it.comic.id != item.comic.id }
            before.all { it.progress?.finished == true }
        }
        val pick = (good.ifEmpty { unread }).random()
        _state.update { it.copy(openComicId = pick.comic.id, openContext = null) }
    }

    /** A screen asked for from outside (a widget): "wifi", "stats" or "new"; read once by the library screen. */
    fun requestScreen(screen: String?) = _state.update { it.copy(requestedScreen = screen) }

    fun screenShown() = _state.update { it.copy(requestedScreen = null) }

    /** Home screen widget and icon shortcuts follow what is being read. */
    private fun refreshHomeScreen() {
        viewModelScope.launch { io.github.christiandonatti.fwip.widget.ContinueReadingWidget.refresh(getApplication()) }
    }

    /** Goes straight from one comic to another (the "next issue" button). */
    fun switchTo(comic: Comic) {
        _state.update { s ->
            s.copy(
                openComicId = comic.id,
                items = s.items.map { it.copy(progress = repository.progressFor(it.comic.id)) },
            )
        }
    }

    fun closeReader() {
        // A downloaded comic just finished, with its copy still on the NAS, can go if the user asked for that.
        val closing = _state.value.openComicId?.let { id ->
            _state.value.item(id)?.comic?.takeIf { c ->
                c.uri.scheme == "file" && c.id in twins.onNas && repository.progressFor(c.id)?.finished == true &&
                    io.github.christiandonatti.fwip.ui.StorageSettings.autoClean(getApplication())
            }
        }
        _state.update { s ->
            s.copy(
                openComicId = null,
                openContext = null,
                outsideComic = null,
                items = s.items.map { it.copy(progress = repository.progressFor(it.comic.id)) },
            )
        }
        scheduleSync(0)
        refreshHomeScreen()
        stats.stop()
        closing?.let { deleteComics(listOf(it.id)) }
    }

    /**
     * The app went to the background: reading time stops counting, what was read is on disk before
     * anything else, and it goes to the other devices now, not some time later.
     */
    fun onPause() {
        stats.stop()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { io.github.christiandonatti.fwip.data.SafeFile.flush() }
        if (unsynced) scheduleSync(0)
    }

    /** Reading that no other device knows about yet. */
    @Volatile private var unsynced = false

    // ---------- Sync & backup ----------

    private var syncTimer: Job? = null
    private val syncLock = kotlinx.coroutines.sync.Mutex()

    /** Syncs after [delayMs]; a newer call replaces a waiting one, so bursts of changes sync once. */
    fun scheduleSync(delayMs: Long = 6000) {
        if (sync.place == null) return
        unsynced = true
        syncTimer?.cancel()
        syncTimer = viewModelScope.launch {
            kotlinx.coroutines.delay(delayMs)
            syncNow()
        }
    }

    /** Coming back to the app: pick up what the other device read meanwhile. */
    fun onResume() {
        if (System.currentTimeMillis() - sync.lastSync > 20_000) scheduleSync(0)
    }

    fun syncNow(manual: Boolean = false) {
        if (sync.place == null) return
        viewModelScope.launch {
            syncLock.withLock {
                unsynced = false
                _state.update { it.copy(sync = it.sync.copy(busy = true, message = null, failed = false)) }
                val comics = _state.value.items.map { it.comic }
                val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { sync.syncNow(comics) } }
                if (result.isFailure) unsynced = true
                result.onSuccess { changed -> if (changed) { reloadReadingState(); refreshHomeScreen() } }
                _state.update {
                    it.copy(
                        sync = it.sync.copy(
                            requests = sync.requests,
                            place = sync.place?.uri,
                            lastSync = sync.lastSync,
                            devices = sync.devices,
                            busy = false,
                            message = result.exceptionOrNull()?.let { e -> str(R.string.sync_failed, io.github.christiandonatti.fwip.ui.errorText(e)) }
                                ?: if (manual) str(R.string.sync_done) else null,
                            failed = result.isFailure,
                        ),
                    )
                }
            }
        }
    }

    /** Progress, collections, bookmarks and metadata may have changed underneath (sync, restore). */
    private fun reloadReadingState() {
        _state.update { s ->
            s.copy(
                items = s.items.map { itemFor(it.comic) },
                collections = repository.collections(),
            )
        }
    }

    // ---------- Names, series and covers fixed by hand ----------

    private fun refreshItems(ids: Collection<String>) {
        val set = ids.toSet()
        _state.update { s -> s.copy(items = s.items.map { if (it.comic.id in set) itemFor(it.comic) else it }) }
        refreshHomeScreen()
    }

    private fun saveEdited(id: String, change: (io.github.christiandonatti.fwip.data.ComicMeta) -> io.github.christiandonatti.fwip.data.ComicMeta) {
        val base = repository.onlineFor(id)
        val meta = change(base?.meta ?: io.github.christiandonatti.fwip.data.ComicMeta())
        repository.setOnline(id, io.github.christiandonatti.fwip.data.OnlineMeta(meta, "manual", updated = System.currentTimeMillis()))
    }

    /** Series, number, title and year typed in by the user. */
    fun saveManual(id: String, series: String, number: String, title: String, year: String, publisher: String = "") {
        saveEdited(id) {
            it.copy(
                series = series.trim().ifBlank { null },
                number = number.trim().ifBlank { null },
                title = title.trim().ifBlank { null },
                year = year.trim().toIntOrNull(),
                publisher = publisher.trim().ifBlank { null },
            )
        }
        refreshItems(listOf(id))
        scheduleSync()
    }

    /**
     * Puts these comics in one series (renaming it, or joining comics the file names split up).
     * Each keeps its own issue number; [startYear] tells relaunches apart ("Batman (2016)").
     */
    fun renameSeries(ids: List<String>, name: String, startYear: String, publisher: String = "") {
        val year = startYear.trim().toIntOrNull()?.takeIf { it > 1900 }
        ids.forEach { id ->
            val item = _state.value.item(id) ?: return@forEach
            saveEdited(id) {
                it.copy(
                    series = name.trim().ifBlank { null },
                    volume = year,
                    // Keep the number the file name gave, so the issues stay in order.
                    number = it.issue ?: item.issueNumber,
                    publisher = publisher.trim().ifBlank { it.publisher ?: item.meta?.publisher },
                )
            }
        }
        refreshItems(ids)
        scheduleSync()
    }

    /** Back to what the file itself says. */
    fun clearEdited(ids: List<String>) {
        ids.forEach { repository.setOnline(it, null) }
        refreshItems(ids)
        scheduleSync()
    }

    /** One of the comic's own pages as its cover. */
    fun coverFromPage(id: String, page: Int) {
        val comic = _state.value.item(id)?.comic ?: return
        viewModelScope.launch {
            runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    io.github.christiandonatti.fwip.data.ComicSources.open(getApplication(), comic).use { source ->
                        source.decodePage(page, LibraryRepository.COVER_W * 2, LibraryRepository.COVER_H)
                    }
                }?.let { repository.setCustomCover(comic, it) }
            }
            refreshItems(listOf(id))
        }
    }

    /** Any picture from the device (a scan, a download) as the cover. */
    fun coverFromImage(id: String, uri: Uri) {
        val comic = _state.value.item(id)?.comic ?: return
        viewModelScope.launch {
            runCatching {
                val bitmap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val bytes = getApplication<Application>().contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                    io.github.christiandonatti.fwip.data.ImageDecoding.decodeBytes(bytes, LibraryRepository.COVER_W * 2, LibraryRepository.COVER_H)
                }
                if (bitmap != null) repository.setCustomCover(comic, bitmap)
            }
            refreshItems(listOf(id))
        }
    }

    /** First page again, also retrying comics whose cover could not be read before. */
    fun resetCover(id: String) {
        val comic = _state.value.item(id)?.comic ?: return
        viewModelScope.launch {
            runCatching { repository.resetCover(comic) }
            refreshItems(listOf(id))
        }
    }

    // ---------- Sync through GitHub ----------

    private var githubJob: Job? = null

    private fun githubUser(): String? = sync.place?.uri
        ?.takeIf(io.github.christiandonatti.fwip.data.GistPlace::isGist)
        ?.let { io.github.christiandonatti.fwip.data.GitHubAccount.get(getApplication())?.user }

    private fun setGitHubStep(step: GitHubStep) = _state.update { it.copy(sync = it.sync.copy(github = step)) }

    private fun githubError(e: Throwable): String = when {
        e is IllegalArgumentException -> str(R.string.gh_bad_code)
        e is io.github.christiandonatti.fwip.data.GitHubException && e.status == 401 -> str(R.string.gh_revoked)
        else -> io.github.christiandonatti.fwip.ui.errorText(e)
    }

    /** Uses the gist this device now has the key for. */
    private fun useGist(creds: io.github.christiandonatti.fwip.data.GitHubAccount.Creds) {
        setGitHubStep(GitHubStep.Idle)
        setSyncPlace(io.github.christiandonatti.fwip.data.GistPlace.uriFor(creds.gistId!!))
        _state.update { it.copy(sync = it.sync.copy(githubUser = creds.user)) }
    }

    /** Signs in with the device flow, then uses the account's sync or asks to join it. */
    fun githubSignIn() {
        githubJob?.cancel()
        githubJob = viewModelScope.launch {
            val app = getApplication<Application>()
            setGitHubStep(GitHubStep.Working)
            runCatching {
                val api = io.github.christiandonatti.fwip.data.GitHubApi(null)
                val start = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { api.deviceStart() }
                setGitHubStep(GitHubStep.Code(start.userCode, start.verificationUri))
                var interval = start.interval.coerceAtLeast(5) * 1000L
                val until = System.currentTimeMillis() + start.expiresIn * 1000L
                var token: String? = null
                while (token == null) {
                    if (System.currentTimeMillis() > until) throw java.io.IOException(str(R.string.gh_expired))
                    kotlinx.coroutines.delay(interval)
                    when (val p = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { api.devicePoll(start.deviceCode) }) {
                        is io.github.christiandonatti.fwip.data.GitHubApi.Poll.Token -> token = p.token
                        io.github.christiandonatti.fwip.data.GitHubApi.Poll.SlowDown -> interval += 5000
                        io.github.christiandonatti.fwip.data.GitHubApi.Poll.Waiting -> Unit
                        is io.github.christiandonatti.fwip.data.GitHubApi.Poll.Failed ->
                            throw java.io.IOException(if (p.error == "access_denied") str(R.string.gh_denied) else str(R.string.gh_expired))
                    }
                }
                setGitHubStep(GitHubStep.Working)
                val creds = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    io.github.christiandonatti.fwip.data.GitHubJoin.afterSignIn(app, token!!)
                }
                if (creds.key != null) useGist(creds) else waitForApproval()
            }.onFailure { e ->
                if (e !is kotlinx.coroutines.CancellationException) setGitHubStep(GitHubStep.Failed(githubError(e)))
            }
        }
    }

    /** Asks the devices already in to let this one in, and waits (up to 15 minutes) for the answer. */
    private suspend fun waitForApproval() {
        val app = getApplication<Application>()
        val code = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            io.github.christiandonatti.fwip.data.GitHubJoin.ask(app, sync.deviceId, sync.deviceName)
        }
        setGitHubStep(GitHubStep.Waiting(code))
        val until = System.currentTimeMillis() + 15 * 60_000L
        while (System.currentTimeMillis() < until) {
            kotlinx.coroutines.delay(5000)
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { io.github.christiandonatti.fwip.data.GitHubJoin.check(app, sync.deviceId) }.getOrDefault(false)
            }
            if (ok) {
                io.github.christiandonatti.fwip.data.GitHubAccount.get(app)?.let(::useGist)
                return
            }
        }
        throw java.io.IOException(str(R.string.gh_wait_expired))
    }

    fun githubCancel() {
        githubJob?.cancel()
        setGitHubStep(GitHubStep.Idle)
    }

    /** Joins with a pairing code copied from another device. */
    fun githubPaste(code: String) {
        githubJob?.cancel()
        githubJob = viewModelScope.launch {
            setGitHubStep(GitHubStep.Working)
            runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    io.github.christiandonatti.fwip.data.GitHubJoin.usePairCode(getApplication(), code)
                }
            }.onSuccess(::useGist).onFailure { e -> setGitHubStep(GitHubStep.Failed(githubError(e))) }
        }
    }

    /** The code another device can paste to join, or null when this device is not in. */
    fun githubPairCode(): String? = io.github.christiandonatti.fwip.data.GitHubJoin.pairCode(getApplication())

    fun githubAnswer(request: io.github.christiandonatti.fwip.data.JoinRequest, allow: Boolean) {
        viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { io.github.christiandonatti.fwip.data.GitHubJoin.answer(getApplication(), request, allow) }
            }
            _state.update {
                it.copy(sync = it.sync.copy(
                    requests = it.sync.requests - request,
                    message = result.fold({ if (allow) str(R.string.gh_allowed, request.name) else null }, { e -> str(R.string.sync_failed, githubError(e)) }),
                    failed = result.isFailure,
                ))
            }
        }
    }

    /** While the sync screen is open: looks for devices asking to join, without a full sync. */
    fun githubCheckRequests() {
        if (sync.place?.uri?.let(io.github.christiandonatti.fwip.data.GistPlace::isGist) != true) return
        viewModelScope.launch {
            val list = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { io.github.christiandonatti.fwip.data.GitHubJoin.pending(getApplication()) }.getOrNull()
            } ?: return@launch
            sync.requests = list
            _state.update { it.copy(sync = it.sync.copy(requests = list)) }
        }
    }

    fun setSyncPlace(uri: Uri?) {
        val old0 = sync.place?.uri
        if (old0 != null && old0 != uri && io.github.christiandonatti.fwip.data.GistPlace.isGist(old0) && uri?.let(io.github.christiandonatti.fwip.data.GistPlace::isGist) != true) {
            // Leaving the GitHub sync: this device forgets the access; the data stays in the gist.
            io.github.christiandonatti.fwip.data.GitHubAccount.set(getApplication(), null)
            io.github.christiandonatti.fwip.data.ReadingStats.clearOthers(getApplication<Application>().filesDir)
            sync.requests = emptyList()
            _state.update { it.copy(sync = it.sync.copy(githubUser = null, requests = emptyList())) }
        }
        if (uri != null && !io.github.christiandonatti.fwip.remote.NetUris.isNet(uri) && !io.github.christiandonatti.fwip.data.GistPlace.isGist(uri)) {
            runCatching {
                getApplication<Application>().contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
        }
        val old = sync.place?.uri
        if (old != null && old != uri && !io.github.christiandonatti.fwip.remote.NetUris.isNet(old) && !io.github.christiandonatti.fwip.data.GistPlace.isGist(old) && old !in repository.folders()) {
            runCatching {
                getApplication<Application>().contentResolver.releasePersistableUriPermission(
                    old,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
        }
        sync.place = uri?.let(io.github.christiandonatti.fwip.data.SyncPlace::of)
        _state.update { it.copy(sync = it.sync.copy(place = uri, message = null, failed = false)) }
        if (uri != null) syncNow(manual = true)
    }

    fun exportBackup(target: Uri) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val o = io.github.christiandonatti.fwip.data.Backups.build(app, _state.value.items.map { it.comic }, _state.value.servers, repository.folders(), sync)
                    app.contentResolver.openOutputStream(target, "wt")!!.use { it.write(o.toString(2).toByteArray()) }
                }
            }
            _state.update {
                it.copy(sync = it.sync.copy(message = result.fold({ str(R.string.backup_saved) }, { e -> str(R.string.backup_failed, e.message ?: e.javaClass.simpleName) }), failed = result.isFailure))
            }
        }
    }

    fun importBackup(source: Uri) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val o = org.json.JSONObject(app.contentResolver.openInputStream(source)!!.use { it.readBytes().decodeToString() })
                    require(o.optString("app") == "fwip") { str(R.string.backup_not_fwip) }
                    o.optJSONObject("settings")?.let {
                        io.github.christiandonatti.fwip.reader.ReaderSettings.get(app).fromJson(it)
                        // Older backups kept brightness and warmth with the reader settings.
                        if (!o.has("light")) io.github.christiandonatti.fwip.reader.LightSettings.get(app).fromJson(it)
                    }
                    o.optJSONObject("light")?.let { io.github.christiandonatti.fwip.reader.LightSettings.get(app).fromJson(it) }
                    o.optJSONObject("ereader")?.let { io.github.christiandonatti.fwip.ui.EReader.fromJson(app, it) }
                    o.optJSONObject("books")?.let { io.github.christiandonatti.fwip.book.BookSettings.get(app).fromJson(it) }
                    val known = _state.value.servers.map { it.id }.toSet()
                    val added = mutableListOf<io.github.christiandonatti.fwip.remote.Server>()
                    o.optJSONArray("servers")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val s = arr.getJSONObject(i)
                            if (s.getString("id") in known) continue
                            added += io.github.christiandonatti.fwip.remote.Server(
                                id = s.getString("id"),
                                name = s.optString("name"),
                                kind = runCatching { io.github.christiandonatti.fwip.remote.ServerKind.valueOf(s.getString("kind")) }
                                    .getOrDefault(io.github.christiandonatti.fwip.remote.ServerKind.Opds),
                                url = s.getString("url"),
                                user = s.optString("user"),
                            )
                        }
                    }
                    val servers = _state.value.servers + added
                    if (added.isNotEmpty()) serverStore.save(servers)
                    val ids = servers.map { it.id }.toSet()
                    o.optJSONArray("netFolders")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val uri = Uri.parse(arr.getString(i))
                            if (io.github.christiandonatti.fwip.remote.NetUris.serverId(uri) in ids) repository.addFolder(uri)
                        }
                    }
                    val state = io.github.christiandonatti.fwip.data.SyncState.fromJson(o.getJSONObject("state"))
                    sync.merge(state, _state.value.items.map { it.comic })
                    servers to added.any { it.password.isEmpty() && it.user.isNotEmpty() }
                }
            }
            result.onSuccess { (servers, needPasswords) ->
                _state.update {
                    it.copy(
                        servers = servers,
                        folders = repository.folders(),
                        sync = it.sync.copy(message = str(if (needPasswords) R.string.backup_restored_passwords else R.string.backup_restored), failed = false),
                    )
                }
                reloadReadingState()
                refresh()
            }.onFailure { e ->
                _state.update { it.copy(sync = it.sync.copy(message = str(R.string.backup_failed, e.message ?: e.javaClass.simpleName), failed = true)) }
            }
        }
    }

    fun saveProgress(comic: Comic, page: Int, pageCount: Int) {
        val before = repository.progressFor(comic.id)
        val justFinished = io.github.christiandonatti.fwip.data.ReadingProgress.atEnd(page, pageCount) && before?.finished != true
        stats.turned(comic.id, page, justFinished, book = comic.format.isBook)
        repository.setProgress(comic.id, page, pageCount)
        scheduleSync(8000)
        comic.remote?.let { book ->
            syncJob?.cancel()
            // Wait a moment so flipping quickly through pages sends a single update.
            syncJob = viewModelScope.launch {
                kotlinx.coroutines.delay(1500)
                io.github.christiandonatti.fwip.remote.RemoteComics.syncProgress(book, page, pageCount)
            }
        }
    }

    private var syncJob: Job? = null

    // ---------- Servers ----------

    fun saveServer(server: io.github.christiandonatti.fwip.remote.Server) {
        io.github.christiandonatti.fwip.remote.NetClients.forget(server.id)
        val list = _state.value.servers.filterNot { it.id == server.id } + server
        serverStore.save(list)
        _state.update { it.copy(servers = list) }
    }

    fun deleteServer(id: String) {
        val list = _state.value.servers.filterNot { it.id == id }
        serverStore.save(list)
        io.github.christiandonatti.fwip.remote.NetClients.forget(id)
        // Its network folders go too, or the library would keep looking for them.
        val gone = repository.folders().filter {
            io.github.christiandonatti.fwip.remote.NetUris.isNet(it) && io.github.christiandonatti.fwip.remote.NetUris.serverId(it) == id
        }
        gone.forEach(repository::removeFolder)
        _state.update { it.copy(servers = list, folders = repository.folders()) }
        if (gone.isNotEmpty()) refresh()
    }

    fun addNetFolder(server: io.github.christiandonatti.fwip.remote.Server, path: String) {
        addFolder(io.github.christiandonatti.fwip.remote.NetUris.of(server.id, path))
    }

    /** Opens a comic that is not part of the library (streamed, or just downloaded). */
    fun openOutside(comic: Comic) {
        _state.update { it.copy(outsideComic = comic, openComicId = null) }
    }

    /** After a download: show it in the library and open it. */
    fun openDownloaded(file: java.io.File) {
        val comic = repository.localComic(file) ?: return
        openOutside(comic)
        refresh()
    }

    private fun refreshProgress() {
        _state.update { s -> s.copy(items = s.items.map { it.copy(progress = repository.progressFor(it.comic.id)) }) }
    }

    /** Puts comics on the "Want to read" list, or takes them off. */
    fun setWant(ids: List<String>, on: Boolean) {
        ids.forEach { repository.setWant(it, on) }
        refreshItems(ids)
        scheduleSync()
    }

    // ---------- Deleting and moving files ----------

    private data class PendingMove(val oldId: String, val newName: String, val size: Long, val targetPrefix: String)
    private val pendingMoves = mutableListOf<PendingMove>()

    fun dismissFileMessage() = _state.update { it.copy(fileMessage = null) }

    /** Saves an error report (device, version, settings, last crash, recent log) to [target]. */
    fun saveReport(target: Uri) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val s = _state.value
                    val ui = io.github.christiandonatti.fwip.ui.UiSettings.get(app)
                    val extra = buildString {
                        appendLine("Comics: ${s.items.size} " + s.items.groupingBy { it.comic.format.label }.eachCount())
                        appendLine("Folders: ${s.folders.size} (network ${s.folders.count(io.github.christiandonatti.fwip.remote.NetUris::isNet)})")
                        appendLine("Servers: " + s.servers.map { it.kind.name })
                        appendLine("Collections: ${s.collections.size}")
                        appendLine("Sync folder: " + if (s.sync.place != null) "yes" else "no")
                        appendLine("Look: ${ui.preset} accent ${ui.accentMode} #${ui.accentIndex}, font ${ui.titleFont}, backdrop ${ui.backdrop}, carousel ${ui.carousel}, icon ${ui.appIcon}, covers x${ui.coverScale}")
                        appendLine("Reader settings: " + io.github.christiandonatti.fwip.reader.ReaderSettings.get(app).toJson())
                        appendLine("Light: " + io.github.christiandonatti.fwip.reader.LightSettings.get(app).toJson())
                    }
                    io.github.christiandonatti.fwip.data.Reports.save(app, target, io.github.christiandonatti.fwip.data.Reports.build(app, extra))
                    io.github.christiandonatti.fwip.data.Reports.markSeen(app)
                }
            }
            _state.update {
                it.copy(fileMessage = result.fold({ str(R.string.report_saved) }, { e -> str(R.string.report_failed, e.message ?: e.javaClass.simpleName) }))
            }
        }
    }

    /** The app's own downloads folder, a place comics can be moved to as well. */
    val downloadsUri: Uri get() = Uri.fromFile(io.github.christiandonatti.fwip.remote.RemoteComics.downloadsDir(getApplication()))

    // ---------- Reading lists (.cbl) ----------

    /** Reads a ComicRack reading list and finds its issues in the library. */
    fun importReadingList(uri: Uri) {
        viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val app = getApplication<Application>()
                    val bytes = app.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error(str(R.string.error_read_file))
                    val list = io.github.christiandonatti.fwip.data.ReadingLists.parse(bytes)
                    val fallback = runCatching {
                        app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                            if (c.moveToFirst()) c.getString(0)?.substringBeforeLast('.') else null
                        }
                    }.getOrNull()
                    val named = if (list.name.isBlank()) list.copy(name = fallback ?: str(R.string.new_collection)) else list
                    val candidates = _state.value.items.map { item ->
                        io.github.christiandonatti.fwip.data.CblCandidate(
                            id = item.comic.id,
                            series = item.series.name,
                            number = item.meta?.issue ?: item.parsed.number,
                            volume = item.meta?.volume ?: item.parsed.year,
                            year = item.meta?.year ?: item.parsed.year,
                        )
                    }
                    io.github.christiandonatti.fwip.data.ReadingLists.match(named, candidates)
                }
            }
            result.onSuccess { m ->
                if (m.total == 0) _state.update { it.copy(fileMessage = str(R.string.cbl_empty)) }
                else _state.update { it.copy(readingList = m) }
            }.onFailure { e ->
                _state.update { it.copy(fileMessage = str(R.string.cbl_failed, io.github.christiandonatti.fwip.ui.errorText(e))) }
            }
        }
    }

    /** Turns the pending reading list into a collection, in its order. Returns the new collection's id. */
    fun createFromReadingList(): String? {
        val m = _state.value.readingList ?: return null
        _state.update { it.copy(readingList = null) }
        return createCollection(m.name, m.ids)
    }

    fun dismissReadingList() = _state.update { it.copy(readingList = null) }

    /** Copies comics from the NAS into this device's downloads, to read offline. The NAS copy stays. */
    /**
     * Copies files given to the app (dropped onto it, shared to it or opened with it) into its
     * downloads, then rescans. Only comic and book files are taken.
     */
    fun importFiles(uris: List<Uri>) {
        if (uris.isEmpty() || _state.value.fileWork != null) return
        val app = getApplication<Application>()
        viewModelScope.launch {
            var got = 0
            var skipped = 0
            var error: String? = null
            for ((i, uri) in uris.withIndex()) {
                val name = runCatching {
                    app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    }
                }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
                if (name.substringAfterLast('.', "").lowercase() !in IMPORTABLE) { skipped++; continue }
                _state.update { it.copy(fileWork = FileWork(str(R.string.importing_named, name), i / uris.size.toFloat())) }
                runCatching {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val dir = io.github.christiandonatti.fwip.remote.RemoteComics.downloadsDir(app)
                        val taken = dir.list()?.map { it.lowercase() }?.toSet().orEmpty()
                        val finalName = io.github.christiandonatti.fwip.data.NasUpload.freeName(name, taken)
                        val tmp = java.io.File(dir, "$finalName.part")
                        try {
                            app.contentResolver.openInputStream(uri)!!.use { input -> tmp.outputStream().buffered(1 shl 20).use { input.copyTo(it, 1 shl 20) } }
                            if (!tmp.renameTo(java.io.File(dir, finalName))) throw java.io.IOException("rename failed")
                        } catch (e: Exception) {
                            tmp.delete(); throw e
                        }
                    }
                }.onSuccess { got++ }.onFailure { error = io.github.christiandonatti.fwip.ui.errorText(it) }
            }
            _state.update {
                it.copy(
                    fileWork = null,
                    fileMessage = when {
                        error != null -> str(R.string.import_failed, error!!)
                        got == 0 -> str(R.string.import_none)
                        else -> str(R.string.import_done, got)
                    },
                )
            }
            if (got > 0) refresh()
        }
    }

    fun downloadComics(ids: List<String>) {
        val comics = ids.mapNotNull { _state.value.item(it)?.comic }
            .filter { io.github.christiandonatti.fwip.remote.NetUris.isNet(it.uri) }
            .distinctBy { it.id }
        if (comics.isEmpty() || _state.value.fileWork != null) return
        viewModelScope.launch {
            var got = 0
            var error: String? = null
            val start = System.nanoTime()
            var before = 0L
            for ((i, comic) in comics.withIndex()) {
                val label = str(R.string.downloading_named, comic.fileName)
                _state.update { it.copy(fileWork = FileWork(label, i / comics.size.toFloat())) }
                var lastShown = 0L
                // Speed over the last few seconds, so it follows the network as it changes.
                val samples = ArrayDeque<Pair<Long, Long>>()
                runCatching {
                    io.github.christiandonatti.fwip.remote.NetComics.download(getApplication(), comic) { p ->
                        val now = System.nanoTime()
                        if (now - lastShown < 250_000_000L && p < 1f) return@download
                        lastShown = now
                        val bytes = (p * comic.size).toLong()
                        samples.addLast(now to bytes)
                        while (samples.size > 2 && now - samples.first().first > 3_000_000_000L) samples.removeFirst()
                        val (t0, b0) = samples.first()
                        val mbs = if (now - t0 > 400_000_000L) (bytes - b0) / 1e6 / ((now - t0) / 1e9)
                        else (before + bytes) / 1e6 / ((now - start) / 1e9).coerceAtLeast(0.001)
                        val speed = "%.1f".format(mbs)
                        val detail = if (comics.size > 1) str(R.string.download_detail_n, io.github.christiandonatti.fwip.ui.sizeLabel(bytes), io.github.christiandonatti.fwip.ui.sizeLabel(comic.size), speed, i + 1, comics.size)
                        else str(R.string.download_detail, io.github.christiandonatti.fwip.ui.sizeLabel(bytes), io.github.christiandonatti.fwip.ui.sizeLabel(comic.size), speed)
                        _state.update { it.copy(fileWork = FileWork(label, (i + p) / comics.size, detail)) }
                    }
                }.onSuccess {
                    got++
                    android.util.Log.i("Fwip", "download: %s, %.1f MB, %.1f MB/s so far".format(java.util.Locale.US, comic.fileName, comic.size / 1e6, (before + comic.size) / 1e6 / ((System.nanoTime() - start) / 1e9)))
                }.onFailure { error = io.github.christiandonatti.fwip.ui.errorText(it) }
                before += comic.size
            }
            _state.update {
                it.copy(
                    fileWork = null,
                    fileMessage = error?.let { e -> str(R.string.download_some_failed, got, comics.size, e) }
                        ?: if (got == 1) str(R.string.downloaded_one) else str(R.string.downloaded_n, got),
                )
            }
            // The downloaded copies take the NAS ones' place, with the same progress.
            refresh()
        }
    }

    /** Deletes the files themselves (from the device or the NAS), not just from the library. */
    // ---------- Undo instead of "are you sure?" ----------
    private var undoJob: Job? = null
    private var undoCommit: (() -> Unit)? = null
    private var undoAction: (() -> Unit)? = null

    private fun offerUndo(message: String, commit: () -> Unit = {}, undo: () -> Unit) {
        finishUndo()
        undoCommit = commit
        undoAction = undo
        _state.update { it.copy(undo = UndoOffer(message, System.nanoTime())) }
        undoJob = viewModelScope.launch {
            kotlinx.coroutines.delay(7_000)
            finishUndo()
        }
    }

    /** The offer ends: what was waiting (deleting files) happens now. */
    fun finishUndo() {
        undoJob?.cancel()
        undoJob = null
        val commit = undoCommit
        undoCommit = null
        undoAction = null
        _state.update { it.copy(undo = null) }
        commit?.invoke()
    }

    fun undo() {
        undoJob?.cancel()
        undoJob = null
        val action = undoAction
        undoCommit = null
        undoAction = null
        _state.update { it.copy(undo = null) }
        action?.invoke()
    }

    /** Deleting files: they vanish at once and are really removed when the Undo bar goes. */
    fun deleteWithUndo(ids: List<String>) {
        val items = ids.mapNotNull { _state.value.item(it) }
        if (items.isEmpty()) return
        val set = items.map { it.comic.id }.toSet()
        _state.update { it.copy(pendingDelete = it.pendingDelete + set) }
        offerUndo(
            if (items.size == 1) str(R.string.undo_deleted_one, items[0].title) else str(R.string.undo_deleted_n, items.size),
            commit = { deleteComics(set.toList(), quiet = true) },
            undo = { _state.update { it.copy(pendingDelete = it.pendingDelete - set) } },
        )
    }

    fun deleteCollectionWithUndo(id: String) {
        val before = _state.value.collections
        val index = before.indexOfFirst { it.id == id }
        if (index < 0) return
        val removed = before[index]
        deleteCollection(id)
        offerUndo(str(R.string.undo_collection_deleted, removed.name)) {
            updateCollections { list -> if (list.any { it.id == id }) list else list.toMutableList().apply { add(index.coerceAtMost(size), removed) } }
        }
    }

    /** Adding to or taking off "Want to read", with Undo (used by the swipe on list rows). */
    fun setWantWithUndo(ids: List<String>, on: Boolean) {
        setWant(ids, on)
        offerUndo(str(if (on) R.string.undo_wanted else R.string.undo_unwanted)) { setWant(ids, !on) }
    }

    /** Marking read or unread, with the old place kept for Undo. */
    fun setReadWithUndo(ids: List<String>, read: Boolean) {
        val old = ids.associateWith { repository.progressFor(it) }
        setRead(ids, read)
        offerUndo(
            when {
                ids.size > 1 && read -> str(R.string.undo_marked_read_n, ids.size)
                ids.size > 1 -> str(R.string.undo_marked_unread_n, ids.size)
                read -> str(R.string.undo_marked_read)
                else -> str(R.string.undo_marked_unread)
            },
        ) {
            val now = System.currentTimeMillis()
            old.forEach { (id, p) -> if (p != null) repository.putProgress(id, p.copy(lastRead = maxOf(p.lastRead, now))) }
            refreshProgress()
            scheduleSync()
        }
    }

    fun deleteComics(ids: List<String>, quiet: Boolean = false) {
        val comics = ids.mapNotNull { _state.value.item(it)?.comic }
        if (comics.isEmpty() || (!quiet && _state.value.fileWork != null)) {
            _state.update { it.copy(pendingDelete = it.pendingDelete - ids.toSet()) }
            return
        }
        viewModelScope.launch {
            val gone = mutableSetOf<String>()
            var error: String? = null
            comics.forEachIndexed { i, comic ->
                if (!quiet) _state.update { it.copy(fileWork = FileWork(str(R.string.deleting, comic.fileName), i / comics.size.toFloat())) }
                runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { io.github.christiandonatti.fwip.data.FileOps.delete(getApplication(), comic) } }
                    .onSuccess { gone += comic.id }
                    .onFailure { error = it.message ?: it.javaClass.simpleName }
            }
            repository.forgetComics(gone)
            // A comic deleted here but still on the NAS: the NAS copy takes its place, collections included.
            val deleted = comics.filter { it.id in gone }
            val rest = (twins.visible + twins.hidden).filterNot { it.id in gone }
            for (d in deleted) {
                rest.firstOrNull { it.syncKey() == d.syncKey() }?.let { repository.migrate(d.id, it.id) }
            }
            twins = io.github.christiandonatti.fwip.data.Twins.split(rest)
            _state.update { s ->
                s.copy(
                    items = twins.visible.map(::itemFor),
                    aliases = twins.aliases,
                    collections = repository.collections(),
                    fileWork = if (quiet) s.fileWork else null,
                    pendingDelete = s.pendingDelete - ids.toSet(),
                    fileMessage = error?.let { str(R.string.delete_failed, gone.size, comics.size, it) }
                        ?: if (quiet) s.fileMessage else if (gone.size == 1) str(R.string.deleted_one) else str(R.string.deleted_n, gone.size),
                )
            }
            refreshHomeScreen()
        }
    }

    /** Moves comics into another library folder (or the app's downloads), keeping their progress. */
    fun moveComics(ids: List<String>, target: Uri) {
        val comics = ids.mapNotNull { _state.value.item(it)?.comic }
        if (comics.isEmpty() || _state.value.fileWork != null) return
        viewModelScope.launch {
            var moved = 0
            var error: String? = null
            for ((i, comic) in comics.withIndex()) {
                val label = str(R.string.moving, comic.fileName)
                _state.update { it.copy(fileWork = FileWork(label, i / comics.size.toFloat())) }
                runCatching {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        io.github.christiandonatti.fwip.data.FileOps.move(getApplication(), comic, target) { p ->
                            _state.update { it.copy(fileWork = FileWork(label, (i + p) / comics.size)) }
                        }
                    }
                }.onSuccess { name ->
                    moved++
                    synchronized(pendingMoves) {
                        pendingMoves += PendingMove(comic.id, name, comic.size, if (target.scheme == "file") "file:" else target.toString().trimEnd('/'))
                    }
                }.onFailure { error = it.message ?: it.javaClass.simpleName }
            }
            _state.update {
                it.copy(
                    fileWork = null,
                    fileMessage = error?.let { e -> str(R.string.move_failed, moved, comics.size, e) }
                        ?: if (moved == 1) str(R.string.moved_one) else str(R.string.moved_n, moved),
                )
            }
            refresh()
        }
    }

    /** "Start over": back to the first page, still counting as read if it was. */
    fun restart(id: String) {
        repository.restart(id)
        refreshProgress()
        scheduleSync()
        refreshHomeScreen()
    }

    fun setRead(ids: List<String>, read: Boolean) {
        ids.forEach { repository.setRead(it, read) }
        refreshProgress()
        scheduleSync()
    }

    private fun updateCollections(change: (List<ComicCollection>) -> List<ComicCollection>) {
        val before = _state.value.collections
        val now = System.currentTimeMillis()
        val old = before.associateBy { it.id }
        val next = change(before).map { c -> if (old[c.id] == c) c else c.copy(updated = now) }
        val kept = next.map { it.id }.toSet()
        repository.markCollectionsDeleted(before.filter { it.id !in kept }.associate { it.id to now })
        repository.saveCollections(next)
        _state.update { it.copy(collections = next) }
        scheduleSync()
    }

    fun createCollection(name: String, comicIds: List<String> = emptyList()): String {
        val id = java.util.UUID.randomUUID().toString()
        updateCollections { it + ComicCollection(id, name.trim().ifBlank { str(R.string.new_collection) }, comicIds.distinct()) }
        return id
    }

    fun renameCollection(id: String, name: String) =
        updateCollections { list -> list.map { if (it.id == id) it.copy(name = name.trim().ifBlank { it.name }) else it } }

    fun deleteCollection(id: String) = updateCollections { list -> list.filterNot { it.id == id } }

    fun setInCollection(collectionId: String, comicIds: List<String>, inside: Boolean) =
        updateCollections { list ->
            list.map { c ->
                if (c.id != collectionId) c
                else if (inside) c.copy(comicIds = (c.comicIds + comicIds).distinct())
                else {
                    // The collection may hold the NAS copy of a comic shown from the tablet.
                    val out = comicIds.toSet()
                    val aliases = _state.value.aliases
                    c.copy(comicIds = c.comicIds.filterNot { it in out || aliases[it] in out })
                }
            }
        }
}

/** Files the app takes in when dropped or shared onto it. */
internal val IMPORTABLE = setOf("cbz", "cbr", "cb7", "cbt", "zip", "rar", "7z", "pdf", "epub", "kepub", "fb2", "txt", "mobi", "azw", "azw3", "prc")
