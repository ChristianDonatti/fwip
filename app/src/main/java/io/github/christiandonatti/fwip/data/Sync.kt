package io.github.christiandonatti.fwip.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import io.github.christiandonatti.fwip.remote.BlockReader
import io.github.christiandonatti.fwip.remote.NetClients
import io.github.christiandonatti.fwip.remote.NetUris
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Name of a comic that is the same on every device: its file name and size. A folder synced
 * with Syncthing, or read from the same NAS, gives the same key on the tablet and the phone.
 */
fun Comic.syncKey(): String = fileName.trim().lowercase() + "|" + size

/**
 * Reading state shared between devices and saved in backups: progress, bookmarks and
 * collections, all keyed by [syncKey]. Merging keeps the newest of each piece.
 */
class SyncState(
    val progress: Map<String, ReadingProgress>,
    val bookmarks: Map<String, BookmarkStore.Entry>,
    val collections: List<SharedCollection>,
    val deleted: Map<String, Long>,
    /** Titles and series found online or typed in, so identifying once is enough for every device. */
    val meta: Map<String, OnlineMeta> = emptyMap(),
    /** The "Want to read" list: on or off, and when. */
    val want: Map<String, Pair<Boolean, Long>> = emptyMap(),
    /** Books: the exact place (Readium locator), bookmarks, highlights and notes. */
    val books: Map<String, BookSync> = emptyMap(),
) {
    data class SharedCollection(val id: String, val name: String, val updated: Long, val keys: List<String>)

    val isEmpty: Boolean get() = progress.isEmpty() && bookmarks.isEmpty() && collections.isEmpty() && deleted.isEmpty() && meta.isEmpty() && want.isEmpty() && books.isEmpty()

    fun toJson(): JSONObject {
        val p = JSONObject()
        progress.forEach { (k, v) -> p.put(k, JSONObject().put("page", v.page).put("count", v.pageCount).put("t", v.lastRead)) }
        val b = JSONObject()
        bookmarks.forEach { (k, v) -> b.put(k, JSONObject().put("pages", JSONArray(v.pages.sorted())).put("t", v.updated)) }
        val c = JSONArray()
        collections.forEach { col ->
            c.put(JSONObject().put("id", col.id).put("name", col.name).put("t", col.updated).put("comics", JSONArray(col.keys)))
        }
        val d = JSONObject()
        deleted.forEach { (k, v) -> d.put(k, v) }
        val m = JSONObject()
        meta.forEach { (k, v) -> m.put(k, v.toJson()) }
        val w = JSONObject()
        want.forEach { (k, v) -> w.put(k, JSONObject().put("on", v.first).put("t", v.second)) }
        val bk = JSONObject()
        books.forEach { (k, v) -> bk.put(k, v.toJson()) }
        return JSONObject().put("progress", p).put("bookmarks", b).put("collections", c).put("deleted", d).put("meta", m).put("want", w).put("books", bk)
    }

    companion object {
        fun fromJson(o: JSONObject): SyncState {
            val progress = mutableMapOf<String, ReadingProgress>()
            o.optJSONObject("progress")?.let { p ->
                p.keys().forEach { k ->
                    val e = p.getJSONObject(k)
                    progress[k] = ReadingProgress(e.optInt("page"), e.optInt("count"), e.optLong("t"))
                }
            }
            val bookmarks = mutableMapOf<String, BookmarkStore.Entry>()
            o.optJSONObject("bookmarks")?.let { b ->
                b.keys().forEach { k ->
                    val e = b.getJSONObject(k)
                    val arr = e.optJSONArray("pages") ?: JSONArray()
                    bookmarks[k] = BookmarkStore.Entry((0 until arr.length()).map { arr.getInt(it) }.toSet(), e.optLong("t"))
                }
            }
            val collections = mutableListOf<SharedCollection>()
            o.optJSONArray("collections")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val e = arr.getJSONObject(i)
                    val keys = e.optJSONArray("comics") ?: JSONArray()
                    collections += SharedCollection(e.getString("id"), e.optString("name"), e.optLong("t"), (0 until keys.length()).map { keys.getString(it) })
                }
            }
            val deleted = mutableMapOf<String, Long>()
            o.optJSONObject("deleted")?.let { d -> d.keys().forEach { k -> deleted[k] = d.getLong(k) } }
            val meta = mutableMapOf<String, OnlineMeta>()
            o.optJSONObject("meta")?.let { m -> m.keys().forEach { k -> runCatching { meta[k] = OnlineMeta.fromJson(m.getJSONObject(k)) } } }
            val want = mutableMapOf<String, Pair<Boolean, Long>>()
            o.optJSONObject("want")?.let { w -> w.keys().forEach { k -> w.optJSONObject(k)?.let { e -> want[k] = e.optBoolean("on") to e.optLong("t") } } }
            val books = mutableMapOf<String, BookSync>()
            o.optJSONObject("books")?.let { bk -> bk.keys().forEach { k -> runCatching { books[k] = BookSync.fromJson(bk.getJSONObject(k)) } } }
            return SyncState(progress, bookmarks, collections, deleted, meta, want, books)
        }

        /** This device's state, keyed for sharing. */
        fun local(repo: LibraryRepository, bookmarks: BookmarkStore, comics: List<Comic>, pending: SyncState?): SyncState {
            val keyOf = comics.associate { it.id to it.syncKey() }
            val progress = mutableMapOf<String, ReadingProgress>()
            // What could not be matched yet (comic not scanned here) still travels on.
            pending?.progress?.let(progress::putAll)
            repo.allProgress().forEach { (id, p) ->
                val key = keyOf[id] ?: return@forEach
                val old = progress[key]
                if (old == null || p.lastRead >= old.lastRead) progress[key] = p
            }
            val marks = mutableMapOf<String, BookmarkStore.Entry>()
            pending?.bookmarks?.let(marks::putAll)
            bookmarks.all().forEach { (id, e) ->
                val key = keyOf[id] ?: return@forEach
                val old = marks[key]
                if (old == null || e.updated >= old.updated) marks[key] = e
            }
            val collections = repo.collections().map { c ->
                SharedCollection(c.id, c.name, c.updated, (c.comicIds.mapNotNull { keyOf[it] } + c.foreign).distinct())
            }
            val meta = mutableMapOf<String, OnlineMeta>()
            pending?.meta?.let(meta::putAll)
            repo.allOnline().forEach { (id, m) ->
                val key = keyOf[id] ?: return@forEach
                val old = meta[key]
                if (old == null || m.updated >= old.updated) meta[key] = m
            }
            val want = mutableMapOf<String, Pair<Boolean, Long>>()
            pending?.want?.let(want::putAll)
            repo.allWant().forEach { (id, w) ->
                val key = keyOf[id] ?: return@forEach
                val old = want[key]
                if (old == null || w.second >= old.second) want[key] = w
            }
            val books = mutableMapOf<String, BookSync>()
            pending?.books?.let(books::putAll)
            val app = io.github.christiandonatti.fwip.FwipApp.instance
            comics.filter { it.format.isBook }.forEach { c ->
                val key = keyOf[c.id] ?: return@forEach
                val notes = io.github.christiandonatti.fwip.book.BookNotes.loadIfAny(app, c.id)?.takeIf { !it.isBlank } ?: return@forEach
                val mine = BookSync.of(notes, repo.progressFor(c.id)?.lastRead ?: 0L)
                books[key] = books[key]?.let { mine.mergedWith(it) } ?: mine
            }
            return SyncState(progress, marks, collections, repo.deletedCollections(), meta, want, books)
        }
    }
}

/** What [SyncState.applyTo] changed, and what it could not place because the comic is not here (yet). */
class MergeResult(val changed: Boolean, val unmatched: SyncState)

/** Brings newer progress, bookmarks and collections from [this] into the local library. */
fun SyncState.applyTo(repo: LibraryRepository, bookmarks: BookmarkStore, comics: List<Comic>): MergeResult {
    val idsByKey = comics.groupBy({ it.syncKey() }, { it.id })
    var changed = false

    // Books first: the exact place is taken when this side's progress is older (checked before it is replaced).
    val leftBooks = mutableMapOf<String, BookSync>()
    val app = io.github.christiandonatti.fwip.FwipApp.instance
    books.forEach { (key, b) ->
        val ids = idsByKey[key]
        if (ids == null) { leftBooks[key] = b; return@forEach }
        for (id in ids) {
            val mineAt = repo.progressFor(id)?.lastRead ?: -1L
            val notes = io.github.christiandonatti.fwip.book.BookNotes.load(app, id)
            if (notes.merge(b.locator, b.locatorAt > mineAt, b.marks, b.highlights, b.gone)) {
                notes.save()
                changed = true
            }
        }
    }

    val leftProgress = mutableMapOf<String, ReadingProgress>()
    progress.forEach { (key, p) ->
        val ids = idsByKey[key]
        if (ids == null) { leftProgress[key] = p; return@forEach }
        for (id in ids) {
            val mine = repo.progressFor(id)
            if (mine == null || p.lastRead > mine.lastRead) {
                // Keep the page count measured here if the other side never opened the file.
                repo.putProgress(id, p.copy(pageCount = if (p.pageCount > 0) p.pageCount else mine?.pageCount ?: 0))
                changed = true
            }
        }
    }

    val leftMarks = mutableMapOf<String, BookmarkStore.Entry>()
    this.bookmarks.forEach { (key, e) ->
        val ids = idsByKey[key]
        if (ids == null) { leftMarks[key] = e; return@forEach }
        for (id in ids) {
            val mine = bookmarks.all()[id]
            if (mine == null || e.updated > mine.updated) {
                bookmarks.set(id, e.pages, e.updated)
                changed = true
            }
        }
    }

    val localCollections = repo.collections()
    val tombstones = repo.deletedCollections()
    val byId = localCollections.associateBy { it.id }.toMutableMap()
    val newTombstones = mutableMapOf<String, Long>()
    deleted.forEach { (id, t) ->
        val mine = byId[id]
        if (mine != null && t >= mine.updated) {
            byId.remove(id)
            changed = true
        }
        if ((tombstones[id] ?: 0L) < t) newTombstones[id] = t
    }
    for (c in collections) {
        if ((tombstones[c.id] ?: -1L) >= c.updated || (deleted[c.id] ?: -1L) >= c.updated) continue
        val mine = byId[c.id]
        if (mine == null || c.updated > mine.updated) {
            val local = c.keys.flatMap { idsByKey[it].orEmpty() }
            val foreign = c.keys.filter { it !in idsByKey }
            byId[c.id] = ComicCollection(c.id, c.name, local.distinct(), c.updated, foreign)
            changed = true
        }
    }
    if (changed || newTombstones.isNotEmpty()) {
        // Keep the user's order; new ones go at the end.
        val order = localCollections.map { it.id }
        val merged = order.mapNotNull { byId[it] } + byId.values.filter { it.id !in order }
        repo.saveCollections(merged)
        repo.markCollectionsDeleted(newTombstones)
    }

    val leftMeta = mutableMapOf<String, OnlineMeta>()
    meta.forEach { (key, m) ->
        val ids = idsByKey[key]
        if (ids == null) { leftMeta[key] = m; return@forEach }
        for (id in ids) {
            val mine = repo.onlineFor(id)
            if (mine == null || m.updated > mine.updated) {
                repo.setOnline(id, m)
                changed = true
            }
        }
    }

    val leftWant = mutableMapOf<String, Pair<Boolean, Long>>()
    want.forEach { (key, w) ->
        val ids = idsByKey[key]
        if (ids == null) { leftWant[key] = w; return@forEach }
        val mine = repo.allWant()
        for (id in ids) {
            if ((mine[id]?.second ?: -1L) < w.second) {
                repo.setWant(id, w.first, w.second)
                changed = true
            }
        }
    }

    return MergeResult(changed, SyncState(leftProgress, leftMarks, emptyList(), emptyMap(), leftMeta, leftWant, leftBooks))
}

/** Moves collection members found by a new scan out of [ComicCollection.foreign]. */
fun LibraryRepository.resolveForeignMembers(comics: List<Comic>): Boolean {
    val idsByKey = comics.groupBy({ it.syncKey() }, { it.id })
    var changed = false
    val list = collections().map { c ->
        if (c.foreign.none { it in idsByKey }) return@map c
        changed = true
        c.copy(
            comicIds = (c.comicIds + c.foreign.flatMap { idsByKey[it].orEmpty() }).distinct(),
            foreign = c.foreign.filter { it !in idsByKey },
        )
    }
    if (changed) saveCollections(list)
    return changed
}

/** Where the shared state lives: a folder on this device (kept in step by Syncthing & co.) or a network folder. */
sealed interface SyncPlace {
    val uri: Uri

    fun readAll(context: Context): Map<String, JSONObject>
    fun write(context: Context, name: String, text: String)

    /** A folder picked with the system file picker (read and write access). */
    data class Local(override val uri: Uri) : SyncPlace {
        private fun dir(context: Context, create: Boolean): Uri? {
            val cr = context.contentResolver
            val rootId = DocumentsContract.getTreeDocumentId(uri)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, rootId)
            cr.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    if (c.getString(1) == SyncManager.DIR) return DocumentsContract.buildDocumentUriUsingTree(uri, c.getString(0))
                }
            }
            if (!create) return null
            val parent = DocumentsContract.buildDocumentUriUsingTree(uri, rootId)
            return DocumentsContract.createDocument(cr, parent, DocumentsContract.Document.MIME_TYPE_DIR, SyncManager.DIR)
        }

        private fun files(context: Context, dir: Uri): Map<String, Uri> {
            val out = mutableMapOf<String, Uri>()
            val dirId = DocumentsContract.getDocumentId(dir)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, dirId)
            context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                while (c.moveToNext()) out[c.getString(1)] = DocumentsContract.buildDocumentUriUsingTree(uri, c.getString(0))
            }
            return out
        }

        override fun readAll(context: Context): Map<String, JSONObject> {
            val dir = dir(context, create = false) ?: return emptyMap()
            return files(context, dir).filterKeys { it.endsWith(".json") }.mapNotNull { (name, doc) ->
                runCatching {
                    name to JSONObject(context.contentResolver.openInputStream(doc)!!.use { it.readBytes().decodeToString() })
                }.getOrNull()
            }.toMap()
        }

        override fun write(context: Context, name: String, text: String) {
            val dir = dir(context, create = true) ?: throw java.io.IOException("No sync folder")
            val cr = context.contentResolver
            val doc = files(context, dir)[name]
                ?: DocumentsContract.createDocument(cr, dir, "application/json", name)
                ?: throw java.io.IOException("Could not create $name")
            cr.openOutputStream(doc, "wt")!!.use { it.write(text.toByteArray()) }
        }
    }

    /** A folder of an SMB/WebDAV server (fwip-net://server/path). */
    data class Network(override val uri: Uri) : SyncPlace {
        private val dir get() = (NetUris.path(uri) + "/" + SyncManager.DIR).trim('/')

        override fun readAll(context: Context): Map<String, JSONObject> {
            val client = NetClients.forUri(context, uri)
            val entries = runCatching { client.list(dir) }.getOrElse { return emptyMap() }
            return entries.filter { !it.isDir && it.name.endsWith(".json") }.mapNotNull { e ->
                runCatching {
                    val bytes = BlockReader(client.open(e.path)).use { r -> r.inputStream().readBytes() }
                    e.name to JSONObject(bytes.decodeToString())
                }.getOrNull()
            }.toMap()
        }

        override fun write(context: Context, name: String, text: String) {
            val client = NetClients.forUri(context, uri)
            client.mkdirs(dir)
            client.write("$dir/$name", text.toByteArray())
        }
    }

    companion object {
        fun of(uri: Uri): SyncPlace = when {
            GistPlace.isGist(uri) -> GistPlace(uri)
            NetUris.isNet(uri) -> Network(uri)
            else -> Local(uri)
        }
    }
}

/** Other devices seen in the sync folder. */
data class SyncDevice(val name: String, val updated: Long)

/**
 * Keeps this device's file in the sync folder up to date and merges in the files of the others.
 * Each device writes only its own file, so tools like Syncthing never see conflicting edits.
 */
class SyncManager(private val context: Context, private val repo: LibraryRepository) {
    private val prefs = context.getSharedPreferences("fwip_sync", Context.MODE_PRIVATE)
    private val bookmarks = BookmarkStore.get(context)
    private val pendingFile = File(context.filesDir, "sync_pending.json")

    val deviceId: String = prefs.getString("device", null) ?: java.util.UUID.randomUUID().toString().also {
        prefs.edit().putString("device", it).apply()
    }

    val deviceName: String
        get() = runCatching {
            android.provider.Settings.Global.getString(context.contentResolver, android.provider.Settings.Global.DEVICE_NAME)
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: (android.os.Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + android.os.Build.MODEL)

    var place: SyncPlace?
        get() = prefs.getString("place", null)?.let { SyncPlace.of(Uri.parse(it)) }
        set(value) { prefs.edit().putString("place", value?.uri?.toString()).apply() }

    val lastSync: Long get() = prefs.getLong("last", 0L)

    /** Devices asking to join the GitHub sync, as of the last sync. */
    @Volatile var requests: List<JoinRequest> = emptyList()

    val devices: List<SyncDevice>
        get() = runCatching {
            val o = JSONObject(prefs.getString("devices", "{}")!!)
            o.keys().asSequence().map { k -> o.getJSONObject(k).let { SyncDevice(it.optString("name"), it.optLong("t")) } }.toList()
        }.getOrDefault(emptyList())

    private fun pending(): SyncState? = runCatching { SyncState.fromJson(JSONObject(pendingFile.readText())) }.getOrNull()

    private fun savePending(state: SyncState) {
        if (state.isEmpty) pendingFile.delete() else runCatching { pendingFile.writeText(state.toJson().toString()) }
    }

    /** Merges [incoming] into the library; what does not match a comic here is kept for later scans. */
    fun merge(incoming: SyncState, comics: List<Comic>): Boolean {
        val result = incoming.applyTo(repo, bookmarks, comics)
        val old = pending()
        val left = result.unmatched
        // Pending entries keep the newest value per key.
        val progress = (old?.progress.orEmpty() + left.progress).toMutableMap()
        old?.progress?.forEach { (k, v) -> if ((left.progress[k]?.lastRead ?: -1) < v.lastRead) progress[k] = v }
        val marks = (old?.bookmarks.orEmpty() + left.bookmarks).toMutableMap()
        old?.bookmarks?.forEach { (k, v) -> if ((left.bookmarks[k]?.updated ?: -1) < v.updated) marks[k] = v }
        val meta = (old?.meta.orEmpty() + left.meta).toMutableMap()
        old?.meta?.forEach { (k, v) -> if ((left.meta[k]?.updated ?: -1) < v.updated) meta[k] = v }
        val want = (old?.want.orEmpty() + left.want).toMutableMap()
        old?.want?.forEach { (k, v) -> if ((left.want[k]?.second ?: -1) < v.second) want[k] = v }
        val books = old?.books.orEmpty().toMutableMap()
        left.books.forEach { (k, v) -> books[k] = books[k]?.mergedWith(v) ?: v }
        savePending(SyncState(progress, marks, emptyList(), emptyMap(), meta, want, books))
        return result.changed
    }

    /** After a scan: places pending entries and collection members whose comics just showed up. */
    fun afterScan(comics: List<Comic>): Boolean {
        val foreign = repo.resolveForeignMembers(comics)
        val pending = pending() ?: return foreign
        val result = pending.applyTo(repo, bookmarks, comics)
        savePending(result.unmatched)
        return foreign || result.changed
    }

    fun localState(comics: List<Comic>): SyncState = SyncState.local(repo, bookmarks, comics, pending())

    /** Reads the other devices, merges, and writes this device's file. Returns whether anything changed here. */
    fun syncNow(comics: List<Comic>): Boolean {
        val target = place ?: return false
        val mine = "$deviceId.json"
        var changed = false
        val seen = JSONObject()
        val stats = mutableMapOf<String, JSONObject>()
        for ((name, o) in target.readAll(context)) {
            if (name == mine) continue
            runCatching {
                changed = merge(SyncState.fromJson(o.optJSONObject("state") ?: o), comics) || changed
                seen.put(name, JSONObject().put("name", o.optString("name")).put("t", o.optLong("updated")))
                o.optJSONObject("stats")?.let { stats[name] = it }
            }
        }
        ReadingStats.saveOthers(context.filesDir, stats)
        requests = (target as? GistPlace)?.requests().orEmpty()
        val out = JSONObject()
            .put("app", "fwip").put("v", 1)
            .put("device", deviceId).put("name", deviceName)
            .put("updated", System.currentTimeMillis())
            .put("state", localState(comics).toJson())
            .put("stats", ReadingStats(context.filesDir).toJson())
        target.write(context, mine, out.toString())
        prefs.edit().putLong("last", System.currentTimeMillis()).putString("devices", seen.toString()).apply()
        return changed
    }

    companion object {
        const val DIR = ".fwip"
    }
}

/**
 * The same comic in more than one place (in a tablet folder and on the NAS, or downloaded):
 * the library shows one copy, the closest, and every copy shares the reading state.
 */
object Twins {
    private fun rank(c: Comic) = when {
        io.github.christiandonatti.fwip.remote.NetUris.isNet(c.uri) -> 2
        c.uri.scheme == "file" -> 1
        else -> 0
    }

    class Split(val visible: List<Comic>, val hidden: List<Comic>) {
        /** Hidden copy id to the id shown in its place. */
        val aliases: Map<String, String> by lazy {
            val shown = visible.associateBy { it.syncKey() }
            hidden.mapNotNull { h -> shown[h.syncKey()]?.let { h.id to it.id } }.toMap()
        }

        /** Shown comics that also have a copy on the NAS. */
        val onNas: Set<String> by lazy {
            val net = hidden.filter { io.github.christiandonatti.fwip.remote.NetUris.isNet(it.uri) }.map { it.syncKey() }.toSet()
            visible.filter { it.syncKey() in net }.map { it.id }.toSet()
        }
    }

    fun split(all: List<Comic>): Split {
        val visible = ArrayList<Comic>(all.size)
        val hidden = ArrayList<Comic>()
        val best = all.groupBy { it.syncKey() }.mapValues { (_, list) -> list.minWith(compareBy(::rank)) }
        for (c in all) if (best[c.syncKey()] === c) visible += c else hidden += c
        return Split(visible, hidden)
    }
}

/** Gives every copy of the same comic the newest progress, bookmarks, edits and list state. */
fun LibraryRepository.alignTwins(all: List<Comic>, bookmarks: BookmarkStore): Boolean {
    val twins = all.groupBy { it.syncKey() }.values.filter { it.size > 1 }.flatten()
    if (twins.isEmpty()) return false
    val state = SyncState.local(this, bookmarks, twins, null)
    return SyncState(state.progress, state.bookmarks, emptyList(), emptyMap(), state.meta, state.want, state.books)
        .applyTo(this, bookmarks, twins).changed
}
