package io.github.christiandonatti.fwip.data

import org.json.JSONObject
import java.io.File
import java.time.LocalDate

/** One day of reading on this device. */
data class DayStats(
    val millis: Long = 0L,
    val pages: Int = 0,
    val finished: Int = 0,
    /** Books apart: time, positions (about a page of text each) and books finished. */
    val bookMillis: Long = 0L,
    val bookPages: Int = 0,
    val bookFinished: Int = 0,
) {
    val allMillis: Long get() = millis + bookMillis
    val allPages: Int get() = pages + bookPages

    operator fun plus(o: DayStats) = DayStats(
        millis + o.millis, pages + o.pages, finished + o.finished,
        bookMillis + o.bookMillis, bookPages + o.bookPages, bookFinished + o.bookFinished,
    )
}

/**
 * Reading time, pages and finished comics per day. Time only counts while pages are being
 * turned (at most a few minutes per page), so a reader left open on the nightstand does not
 * add hours.
 */
class ReadingStats(private val dir: File) {
    private val file = File(dir, "stats.json")
    private val days: MutableMap<String, DayStats> = load()

    private var sessionComic: String? = null
    private var sessionBook = false
    private var lastEvent = 0L
    private var lastPage = -1

    /** Every day, with the reading done on the other synced devices added in. */
    fun all(): Map<LocalDate, DayStats> {
        val sum = synchronized(days) { days.toMutableMap() }
        others(dir).values.forEach { device ->
            device.forEach { (k, v) -> sum[k] = sum[k]?.plus(v) ?: v }
        }
        return sum.mapNotNull { (k, v) -> runCatching { LocalDate.parse(k) }.getOrNull()?.let { it to v } }.toMap()
    }

    /** Only this device's days, to share with the others. */
    fun toJson(): JSONObject = synchronized(days) { daysToJson(days) }

    private fun add(millis: Long = 0, pages: Int = 0, finished: Int = 0, book: Boolean = sessionBook) {
        synchronized(days) {
            val key = LocalDate.now().toString()
            val d = days[key] ?: DayStats()
            days[key] = if (book) d.copy(bookMillis = d.bookMillis + millis, bookPages = d.bookPages + pages, bookFinished = d.bookFinished + finished)
            else d.copy(millis = d.millis + millis, pages = d.pages + pages, finished = d.finished + finished)
            save()
        }
    }

    /** A comic was opened at [page]. */
    fun start(comicId: String, page: Int, book: Boolean = false) {
        sessionComic = comicId
        sessionBook = book
        lastEvent = System.currentTimeMillis()
        lastPage = page
    }

    /** The reader moved to [page]; [justFinished] when this turn reached the last page. */
    fun turned(comicId: String, page: Int, justFinished: Boolean, book: Boolean = false) {
        val now = System.currentTimeMillis()
        if (sessionComic != comicId) start(comicId, page, book)
        val time = (now - lastEvent).coerceIn(0, MAX_PER_PAGE)
        // Forward turns count as pages read; jumps (the page grid) count at most one spread.
        val pages = (page - lastPage).coerceIn(0, 2)
        lastEvent = now
        lastPage = maxOf(lastPage, page)
        add(millis = time, pages = pages, finished = if (justFinished) 1 else 0)
    }

    /** The reader closed or the app went to the background. */
    fun stop() {
        if (sessionComic == null) return
        add(millis = (System.currentTimeMillis() - lastEvent).coerceIn(0, MAX_PER_PAGE))
        sessionComic = null
    }

    private fun load(): MutableMap<String, DayStats> = runCatching { daysFromJson(JSONObject(file.readText())) }.getOrDefault(mutableMapOf())

    private fun save() {
        runCatching { file.writeText(daysToJson(days).toString()) }
    }

    companion object {
        private fun othersFile(dir: File) = File(dir, "stats_others.json")

        fun daysFromJson(o: JSONObject): MutableMap<String, DayStats> = o.keys().asSequence().associateWith { k ->
            o.getJSONObject(k).let { DayStats(it.optLong("ms"), it.optInt("pages"), it.optInt("done"), it.optLong("bms"), it.optInt("bpages"), it.optInt("bdone")) }
        }.toMutableMap()

        fun daysToJson(days: Map<String, DayStats>): JSONObject {
            val o = JSONObject()
            days.forEach { (k, v) ->
                val d = JSONObject().put("ms", v.millis).put("pages", v.pages).put("done", v.finished)
                if (v.bookMillis > 0 || v.bookPages > 0 || v.bookFinished > 0) d.put("bms", v.bookMillis).put("bpages", v.bookPages).put("bdone", v.bookFinished)
                o.put(k, d)
            }
            return o
        }

        /** The other devices' days, by device file name, as last synced. */
        fun others(dir: File): Map<String, Map<String, DayStats>> = runCatching {
            val o = JSONObject(othersFile(dir).readText())
            o.keys().asSequence().associateWith { daysFromJson(o.getJSONObject(it)) }
        }.getOrDefault(emptyMap())

        /** Keeps what the other devices read (each replaces its own earlier copy). */
        @Synchronized
        fun saveOthers(dir: File, incoming: Map<String, JSONObject>) {
            if (incoming.isEmpty()) return
            val o = runCatching { JSONObject(othersFile(dir).readText()) }.getOrDefault(JSONObject())
            incoming.forEach { (k, v) -> o.put(k, v) }
            runCatching { othersFile(dir).writeText(o.toString()) }
        }

        /** Forgets the other devices (when sync is turned off). */
        fun clearOthers(dir: File) { othersFile(dir).delete() }

        private const val MAX_PER_PAGE = 3 * 60 * 1000L
    }
}
