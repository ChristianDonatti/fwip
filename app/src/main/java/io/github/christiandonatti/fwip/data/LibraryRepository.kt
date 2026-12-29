package io.github.christiandonatti.fwip.data

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import androidx.palette.graphics.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Everything the library keeps on the device: chosen folders, the list of comics found in them,
 * generated covers and reading progress. Plain JSON files, no database needed at this size.
 */
class LibraryRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences("fwip", Context.MODE_PRIVATE)
    private val comicsFile = File(context.filesDir, "library.json")
    private val progressFile = File(context.filesDir, "progress.json")
    private val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
    private val colorsFile = File(context.filesDir, "colors.json")
    private val collectionsFile = File(context.filesDir, "collections.json")

    private val progress: MutableMap<String, ReadingProgress> = loadProgress()
    private val colors: MutableMap<String, Int> = loadColors()

    // ---------- Folders ----------

    fun folders(): List<Uri> =
        (prefs.getStringSet(KEY_FOLDERS, emptySet()) ?: emptySet()).map(Uri::parse)

    fun addFolder(uri: Uri) {
        // Write access too, so comics can be deleted or moved from the app.
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }.recoverCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val set = (prefs.getStringSet(KEY_FOLDERS, emptySet()) ?: emptySet()).toMutableSet()
        set.add(uri.toString())
        prefs.edit().putStringSet(KEY_FOLDERS, set).apply()
    }

    fun removeFolder(uri: Uri) {
        val set = (prefs.getStringSet(KEY_FOLDERS, emptySet()) ?: emptySet()).toMutableSet()
        set.remove(uri.toString())
        prefs.edit().putStringSet(KEY_FOLDERS, set).apply()
        runCatching {
            context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    // ---------- When comics first showed up ----------

    private val seenFile = File(context.filesDir, "seen.json")
    private val seen: MutableMap<String, Long> by lazy {
        SafeFile.read(seenFile) {
            val o = JSONObject(it)
            o.keys().asSequence().associateWith { k -> o.getLong(k) }.toMutableMap()
        } ?: mutableMapOf()
    }

    /** When [comic] first appeared in the library (0 for comics that were there before this was kept). */
    fun firstSeen(comic: Comic): Long? = synchronized(SEEN_LOCK) { seen[comic.syncKey()] }

    /**
     * Notes comics never seen before and returns them. The very first time, everything already
     * there counts as old, so the library does not light up as "new" all at once.
     */
    fun markSeen(comics: List<Comic>, now: Long = System.currentTimeMillis()): List<Comic> = synchronized(SEEN_LOCK) {
        val first = !SafeFile.exists(seenFile)
        // Another process (the background check) may have written meanwhile.
        if (!first) SafeFile.read(seenFile) {
            val o = JSONObject(it)
            o.keys().forEach { k -> if (k !in seen) seen[k] = o.getLong(k) }
        }
        val fresh = comics.filter { it.syncKey() !in seen }.distinctBy { it.syncKey() }
        if (fresh.isEmpty() && !first) return emptyList()
        fresh.forEach { seen[it.syncKey()] = if (first) 0L else now }
        val o = JSONObject()
        seen.forEach { (k, v) -> o.put(k, v) }
        SafeFile.write(seenFile, o.toString())
        if (first) emptyList() else fresh
    }

    // ---------- Comics ----------

    fun cachedComics(): List<Comic> {
        return SafeFile.read(comicsFile) {
            val array = JSONArray(it)
            (0 until array.length()).mapNotNull { i ->
                val o = array.getJSONObject(i)
                val format = runCatching { ComicFormat.valueOf(o.getString("format")) }.getOrNull()
                    ?: return@mapNotNull null
                Comic(
                    id = o.getString("id"),
                    uri = Uri.parse(o.getString("uri")),
                    fileName = o.getString("fileName"),
                    title = o.getString("title"),
                    folder = o.optString("folder"),
                    format = format,
                    size = o.optLong("size"),
                    lastModified = o.optLong("lastModified"),
                )
            }
        }.orEmpty()
    }

    /** Takes deleted or moved files out of the saved list right away (the next scan agrees). */
    fun forgetComics(ids: Set<String>) = saveComics(cachedComics().filterNot { it.id in ids })

    /** A moved comic keeps its progress, bookmarks, edits, list and collections under its new id. */
    fun migrate(old: String, new: String) {
        progressFor(old)?.let { putProgress(new, it) }
        val marks = BookmarkStore.get(context)
        marks.all()[old]?.let { marks.set(new, it.pages, it.updated) }
        onlineFor(old)?.let { setOnline(new, it) }
        wantedAt(old)?.let { setWant(new, true, it) }
        saveCollections(collections().map { c -> if (old in c.comicIds) c.copy(comicIds = c.comicIds.map { if (it == old) new else it }) else c })
        val oldKey = sha1(old)
        val newKey = sha1(new)
        File(context.filesDir, "covers_custom").listFiles { f -> f.name.startsWith("$oldKey-") }
            ?.forEach { it.renameTo(File(it.parentFile, it.name.replaceFirst(oldKey, newKey))) }
    }

    private fun saveComics(comics: List<Comic>) {
        val array = JSONArray()
        comics.forEach { c ->
            array.put(
                JSONObject()
                    .put("id", c.id)
                    .put("uri", c.uri.toString())
                    .put("fileName", c.fileName)
                    .put("title", c.title)
                    .put("folder", c.folder)
                    .put("format", c.format.name)
                    .put("size", c.size)
                    .put("lastModified", c.lastModified)
            )
        }
        SafeFile.write(comicsFile, array.toString())
    }

    /** Walks every chosen folder (and its subfolders) looking for comic files. */
    /** A folder the last scan could not read: access lost, or a network place not answering. */
    data class ScanProblem(val uri: android.net.Uri, val unreachable: Boolean)

    @Volatile var lastProblems: List<ScanProblem> = emptyList()
        private set

    /** Files found by the scan running now (read from another thread while it walks the folders). */
    @Volatile var foundSoFar = 0
        private set

    suspend fun scan(): List<Comic> = withContext(Dispatchers.IO) {
        foundSoFar = 0
        val found = object : LinkedHashMap<String, Comic>() {
            override fun put(key: String, value: Comic): Comic? = super.put(key, value).also { foundSoFar = size }
        }
        val cached by lazy { cachedComics() }
        val problems = ArrayList<ScanProblem>()
        val granted = runCatching { context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }.toSet() }.getOrDefault(emptySet())
        for (tree in folders()) {
            if (io.github.christiandonatti.fwip.remote.NetUris.isNet(tree)) {
                try {
                    val client = io.github.christiandonatti.fwip.remote.NetClients.forUri(context, tree)
                    val path = io.github.christiandonatti.fwip.remote.NetUris.path(tree)
                    io.github.christiandonatti.fwip.remote.NetComics.walk(
                        client, io.github.christiandonatti.fwip.remote.NetUris.serverId(tree), path, path.substringAfterLast('/'), 0, found,
                    )
                } catch (e: Exception) {
                    // Away from home or the NAS is asleep: keep what was found last time.
                    val prefix = tree.toString().trimEnd('/') + "/"
                    cached.filter { it.id.startsWith(prefix) }.forEach { found[it.id] = it }
                    problems += ScanProblem(tree, unreachable = true)
                }
                continue
            }
            val walked = runCatching {
                val rootId = DocumentsContract.getTreeDocumentId(tree)
                walk(tree, rootId, folderName = "", depth = 0, out = found)
            }
            val err = walked.exceptionOrNull()
            if (tree.scheme == "content" && err != null && (err is SecurityException || tree !in granted)) {
                problems += ScanProblem(tree, unreachable = false)
            }
        }
        lastProblems = problems
        // Books downloaded from servers live in the app's own "Baixadas" folder.
        io.github.christiandonatti.fwip.remote.RemoteComics.downloadsDir(context).listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") }
            ?.forEach { f -> localComic(f)?.let { found[it.id] = it } }
        val list = found.values.sortedWith(compareBy(NaturalOrder) { it.folder + "/" + it.fileName })
        saveComics(list)
        list
    }

    /** A comic for a file in the app's own storage (downloads). */
    fun localComic(f: File): Comic? {
        val format = ComicFormat.fromFileName(f.name) ?: return null
        val uri = Uri.fromFile(f)
        return Comic(
            id = uri.toString(),
            uri = uri,
            fileName = f.name,
            title = prettyTitle(f.name),
            folder = io.github.christiandonatti.fwip.str(io.github.christiandonatti.fwip.R.string.downloads_folder),
            format = format,
            size = f.length(),
            lastModified = f.lastModified(),
        )
    }

    private fun walk(tree: Uri, docId: String, folderName: String, depth: Int, out: MutableMap<String, Comic>) {
        if (depth > 8) return
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val subfolders = mutableListOf<Pair<String, String>>()
        context.contentResolver.query(children, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: continue
                val mime = cursor.getString(2) ?: ""
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (!name.startsWith(".")) subfolders += id to name
                    continue
                }
                val format = ComicFormat.fromFileName(name) ?: continue
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                out[uri.toString()] = Comic(
                    id = uri.toString(),
                    uri = uri,
                    fileName = name,
                    title = prettyTitle(name),
                    folder = folderName,
                    format = format,
                    size = if (cursor.isNull(3)) 0L else cursor.getLong(3),
                    lastModified = if (cursor.isNull(4)) 0L else cursor.getLong(4),
                )
            }
        }
        for ((id, name) in subfolders) walk(tree, id, name, depth + 1, out)
    }

    // ---------- Covers ----------

    // Book covers carry a version: when the covers drawn for books without one change, they are made again.
    fun coverFile(comic: Comic): File = File(coversDir, sha1(comic.id) + (if (comic.format.isBook) "-b2" else "") + ".jpg")

    fun coverPathIfReady(comic: Comic): String? =
        customCoverFor(comic)?.absolutePath ?: coverFile(comic).takeIf { it.exists() }?.absolutePath

    // ---------- Covers chosen by the user ----------

    private val customDir = File(context.filesDir, "covers_custom").apply { mkdirs() }

    /** A new file name each time, so image caches never show the old cover. */
    private fun customCoverFor(comic: Comic): File? =
        customDir.listFiles { f -> f.name.startsWith(sha1(comic.id) + "-") }?.maxByOrNull { it.name }

    /** Uses [bitmap] (a page of the comic, or any picture) as the cover. */
    suspend fun setCustomCover(comic: Comic, bitmap: Bitmap) = withContext(Dispatchers.IO) {
        clearCustomCover(comic)
        val scale = minOf(1f, COVER_H / bitmap.height.toFloat(), (COVER_W * 2) / bitmap.width.toFloat())
        val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true) else bitmap
        File(customDir, sha1(comic.id) + "-" + System.currentTimeMillis() + ".jpg").outputStream().use {
            scaled.compress(Bitmap.CompressFormat.JPEG, 90, it)
        }
        synchronized(colors) {
            colors[comic.id] = ambientColor(scaled)
            saveColors()
        }
        if (scaled !== bitmap) scaled.recycle()
    }

    /** Back to the first page as the cover. */
    fun clearCustomCover(comic: Comic) {
        customDir.listFiles { f -> f.name.startsWith(sha1(comic.id) + "-") }?.forEach { it.delete() }
    }

    /** Renders the cover from the first page again (after a failed read, or to drop a custom cover). */
    suspend fun resetCover(comic: Comic) {
        clearCustomCover(comic)
        coverFile(comic).delete()
        synchronized(colors) { colors.remove(comic.id); saveColors() }
        analyze(comic)
    }

    fun colorFor(comic: Comic): Int? = colors[comic.id]

    /** Renders the first page as a small cover and remembers its ambient color. */
    fun isAnalyzed(comic: Comic): Boolean =
        (coverFile(comic).exists() || customCoverFor(comic) != null) && colors.containsKey(comic.id) &&
            synchronized(metas) { metas.containsKey(comic.id) }

    /**
     * Opens a comic once to render its cover, pick its ambient colour and read its
     * ComicInfo.xml, skipping whatever is already known.
     */
    suspend fun analyze(comic: Comic): Unit = withContext(Dispatchers.IO) {
        val file = coverFile(comic)
        val needCover = customCoverFor(comic) == null && !(file.exists() && colors.containsKey(comic.id))
        val needMeta = synchronized(metas) { !metas.containsKey(comic.id) }
        if (!needCover && !needMeta) return@withContext
        try {
            ComicSources.open(context, comic).use { source ->
                if (needCover && source.pageCount > 0) {
                    val bitmap = source.decodePage(0, COVER_W, COVER_H)
                    if (bitmap != null) {
                        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
                        val color = ambientColor(bitmap)
                        bitmap.recycle()
                        synchronized(colors) {
                            colors[comic.id] = color
                            saveColors()
                        }
                    }
                }
                val known = progress[comic.id]
                // A book's length comes from the book reader (its positions), not from this cover source.
                if (!comic.format.isBook && source.pageCount > 0 && (known == null || known.pageCount != source.pageCount)) {
                    setProgress(comic.id, known?.page ?: 0, source.pageCount, touch = false)
                }
                if (needMeta) {
                    val meta = runCatching { source.readComicInfo() }.getOrNull()?.let(ComicMeta::parse)
                    synchronized(metas) {
                        metas[comic.id] = meta
                        saveMetas()
                    }
                }
            }
        } catch (e: Exception) {
            // Unreadable file: keep the placeholder cover and try the metadata again next time.
        }
    }

    // ---------- Metadata ----------

    private val metasFile = File(context.filesDir, "metadata.json")

    /** ComicInfo per comic; a null value means "looked, there is none". */
    private val metas: MutableMap<String, ComicMeta?> = loadMetas()

    /** ComicInfo.xml, with what was found online or typed in by the user on top. */
    fun metaFor(comic: Comic): ComicMeta? {
        val file = synchronized(metas) { metas[comic.id] }
        val extra = onlineFor(comic.id)?.meta ?: return file
        return file?.overlaidWith(extra) ?: extra
    }

    // ---------- Metadata found online or edited by hand ----------

    private val onlineFile = File(context.filesDir, "metadata_online.json")
    private val online: MutableMap<String, OnlineMeta> = loadOnline()

    fun onlineFor(id: String): OnlineMeta? = synchronized(online) { online[id] }

    fun allOnline(): Map<String, OnlineMeta> = synchronized(online) { online.toMap() }

    fun setOnline(id: String, value: OnlineMeta?) {
        synchronized(online) {
            if (value == null) online.remove(id) else online[id] = value
            runCatching {
                val o = JSONObject()
                online.forEach { (k, v) -> o.put(k, v.toJson()) }
                SafeFile.write(onlineFile, o.toString())
            }
        }
    }

    private fun loadOnline(): MutableMap<String, OnlineMeta> = SafeFile.read(onlineFile) {
        val o = JSONObject(it)
        o.keys().asSequence().associateWith { k -> OnlineMeta.fromJson(o.getJSONObject(k)) }.toMutableMap()
    } ?: mutableMapOf()

    private fun loadMetas(): MutableMap<String, ComicMeta?> = SafeFile.read(metasFile) {
        val root = JSONObject(it)
        if (root.optInt("v") != META_VERSION) return@read mutableMapOf<String, ComicMeta?>()
        val items = root.getJSONObject("items")
        val out = mutableMapOf<String, ComicMeta?>()
        items.keys().forEach { k ->
            val o = items.optJSONObject(k)
            out[k] = if (o == null || o.length() == 0) null else ComicMeta.fromJson(o)
        }
        out
    } ?: mutableMapOf()

    /** Called once per comic while a new library is read, so it is written in the background. */
    private fun saveMetas() = SafeFile.writeLater(metasFile) {
        val items = JSONObject()
        synchronized(metas) { metas.forEach { (k, v) -> items.put(k, v?.toJson() ?: JSONObject()) } }
        JSONObject().put("v", META_VERSION).put("items", items).toString()
    }

    private fun ambientColor(bitmap: Bitmap): Int {
        val palette = Palette.from(bitmap).maximumColorCount(16).generate()
        return palette.vibrantSwatch?.rgb
            ?: palette.darkVibrantSwatch?.rgb
            ?: palette.dominantSwatch?.rgb
            ?: DEFAULT_COLOR
    }

    private fun loadColors(): MutableMap<String, Int> = SafeFile.read(colorsFile) {
        val o = JSONObject(it)
        o.keys().asSequence().associateWith { k -> o.getInt(k) }.toMutableMap()
    } ?: mutableMapOf()

    private fun saveColors() = SafeFile.writeLater(colorsFile) {
        val o = JSONObject()
        synchronized(colors) { colors.forEach { (k, v) -> o.put(k, v) } }
        o.toString()
    }

    // ---------- Progress ----------

    fun progressFor(id: String): ReadingProgress? = synchronized(progress) { progress[id] }

    fun setProgress(id: String, page: Int, pageCount: Int, touch: Boolean = true) {
        synchronized(progress) {
            val old = progress[id]
            val at = if (touch) System.currentTimeMillis() else (old?.lastRead ?: 0L)
            progress[id] = old?.movedTo(page, pageCount, at) ?: ReadingProgress(page, pageCount, at)
            writeProgress()
        }
    }

    /** Back to the first page. A comic already read once stays read. */
    fun restart(id: String) {
        val known = progressFor(id) ?: return
        putProgress(id, ReadingProgress(0, known.pageCount, System.currentTimeMillis(), known.finished))
    }

    /** Marks a comic as read (last page) or unread (back to the start). */
    fun setRead(id: String, read: Boolean) {
        val known = progressFor(id)
        val count = known?.pageCount ?: 0
        if (read) {
            putProgress(id, ReadingProgress((count - 1).coerceAtLeast(0), count.coerceAtLeast(1), System.currentTimeMillis(), finished = true))
        } else {
            // Kept as "page 0, now" rather than removed, so the change also reaches synced devices.
            putProgress(id, ReadingProgress(0, count, System.currentTimeMillis(), finished = false))
        }
    }

    /** Every page turn ends up here: written in the background, never holding up the page. */
    private fun writeProgress() = SafeFile.writeLater(progressFile) {
        val o = JSONObject()
        allProgress().forEach { (k, v) ->
            o.put(k, JSONObject().put("page", v.page).put("count", v.pageCount).put("last", v.lastRead).put("done", v.finished))
        }
        o.toString()
    }

    // ---------- Collections ----------

    fun collections(): List<ComicCollection> = SafeFile.read(collectionsFile) {
        val arr = JSONArray(it)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val ids = o.getJSONArray("comics")
            val foreign = o.optJSONArray("foreign")
            ComicCollection(
                o.getString("id"),
                o.getString("name"),
                (0 until ids.length()).map { ids.getString(it) },
                updated = o.optLong("t"),
                foreign = foreign?.let { f -> (0 until f.length()).map { f.getString(it) } }.orEmpty(),
            )
        }
    }.orEmpty()

    fun saveCollections(list: List<ComicCollection>) {
        val arr = JSONArray()
        list.forEach { c ->
            arr.put(
                JSONObject().put("id", c.id).put("name", c.name).put("comics", JSONArray(c.comicIds))
                    .put("t", c.updated).put("foreign", JSONArray(c.foreign))
            )
        }
        SafeFile.write(collectionsFile, arr.toString())
    }

    // ---------- Want to read ----------

    private val wantFile = File(context.filesDir, "want.json")

    /** Comic id to (on the list, when it changed). Removals are kept so sync carries them too. */
    private val want: MutableMap<String, Pair<Boolean, Long>> = SafeFile.read(wantFile) { text ->
        val o = JSONObject(text)
        o.keys().asSequence().associateWith { k -> o.getJSONObject(k).let { it.optBoolean("on") to it.optLong("t") } }.toMutableMap()
    } ?: mutableMapOf()

    fun wantedAt(id: String): Long? = synchronized(want) { want[id]?.takeIf { it.first }?.second }

    fun allWant(): Map<String, Pair<Boolean, Long>> = synchronized(want) { want.toMap() }

    fun setWant(id: String, on: Boolean, time: Long = System.currentTimeMillis()) {
        synchronized(want) {
            want[id] = on to time
            val o = JSONObject()
            want.forEach { (k, v) -> o.put(k, JSONObject().put("on", v.first).put("t", v.second)) }
            SafeFile.write(wantFile, o.toString())
        }
    }

    private val deletedFile = File(context.filesDir, "collections_deleted.json")

    /** Collections deleted here, with when, so a sync does not bring them back. */
    fun deletedCollections(): Map<String, Long> = SafeFile.read(deletedFile) {
        val o = JSONObject(it)
        o.keys().asSequence().associateWith { k -> o.getLong(k) }.toMap()
    }.orEmpty()

    fun markCollectionsDeleted(ids: Map<String, Long>) {
        if (ids.isEmpty()) return
        val all = deletedCollections() + ids
        val o = JSONObject()
        all.forEach { (k, v) -> o.put(k, v) }
        SafeFile.write(deletedFile, o.toString())
    }

    /** Every comic's progress (for sync and backups). */
    fun allProgress(): Map<String, ReadingProgress> = synchronized(progress) { progress.toMap() }

    /** Progress from another device or a backup, with its original time. */
    fun putProgress(id: String, value: ReadingProgress) {
        synchronized(progress) {
            progress[id] = value
            writeProgress()
        }
    }

    private fun loadProgress(): MutableMap<String, ReadingProgress> = SafeFile.read(progressFile) {
        val o = JSONObject(it)
        o.keys().asSequence().associateWith { key ->
            val p = o.getJSONObject(key)
            progressFrom(p, "last")
        }.toMutableMap()
    } ?: mutableMapOf()

    companion object {
        private val SEEN_LOCK = Any()
        /** How long a comic shows as new. */
        const val NEW_FOR_MS = 14L * 24 * 60 * 60 * 1000
        private const val KEY_FOLDERS = "folders"
        const val COVER_W = 480
        const val COVER_H = 720
        const val DEFAULT_COLOR = 0xFF2E6BB0.toInt()
        private const val META_VERSION = 1

        /** Before 2.0 "finished" was not kept: it was being on the last page. */
        internal fun progressFrom(o: JSONObject, time: String): ReadingProgress {
            val page = o.optInt("page")
            val count = o.optInt("count")
            return ReadingProgress(page, count, o.optLong(time), o.optBoolean("done", ReadingProgress.atEnd(page, count)))
        }
    }
}
