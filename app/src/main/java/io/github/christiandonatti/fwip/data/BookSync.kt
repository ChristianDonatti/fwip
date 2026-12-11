package io.github.christiandonatti.fwip.data

import io.github.christiandonatti.fwip.book.BookHighlight
import io.github.christiandonatti.fwip.book.BookMark
import io.github.christiandonatti.fwip.book.BookNotes
import org.json.JSONArray
import org.json.JSONObject

/** What a book shares with the other devices: the exact place, bookmarks, highlights with notes, and removals. */
data class BookSync(
    val locator: String?,
    /** When that place was reached (the progress time), to tell which device read last. */
    val locatorAt: Long,
    val marks: List<BookMark>,
    val highlights: List<BookHighlight>,
    val gone: Map<String, Long>,
) {
    /** Both sides together: the newer place, and the newest version of every mark and highlight. */
    fun mergedWith(o: BookSync): BookSync {
        val goneAll = (gone.keys + o.gone.keys).associateWith { maxOf(gone[it] ?: 0L, o.gone[it] ?: 0L) }
        val m = (marks + o.marks).groupBy { it.id }.mapValues { (_, l) -> l.maxBy { it.created } }.values
            .filter { (goneAll[it.id] ?: -1L) < it.created }
        val h = (highlights + o.highlights).groupBy { it.id }.mapValues { (_, l) -> l.maxBy { it.edited } }.values
            .filter { (goneAll[it.id] ?: -1L) < it.edited }
        val newer = if (o.locatorAt > locatorAt && o.locator != null) o else this
        return BookSync(newer.locator, newer.locatorAt, m.toList(), h.toList(), goneAll)
    }

    fun toJson(): JSONObject = JSONObject()
        .put("loc", locator ?: JSONObject.NULL)
        .put("lt", locatorAt)
        .put("marks", JSONArray().apply {
            marks.forEach { put(JSONObject().put("id", it.id).put("loc", it.locator).put("ch", it.chapter).put("p", it.progression).put("t", it.created)) }
        })
        .put("hl", JSONArray().apply {
            highlights.forEach { h ->
                put(JSONObject().put("id", h.id).put("loc", h.locator).put("text", h.text).put("color", h.color).put("note", h.note)
                    .put("ch", h.chapter).put("p", h.progression).put("t", h.created).put("e", h.edited))
            }
        })
        .put("gone", JSONObject().apply { gone.forEach { (k, v) -> put(k, v) } })

    companion object {
        fun of(notes: BookNotes, progressAt: Long) = BookSync(notes.lastLocator, progressAt, notes.marks.toList(), notes.highlights.toList(), notes.gone.toMap())

        fun fromJson(o: JSONObject): BookSync {
            val marks = mutableListOf<BookMark>()
            o.optJSONArray("marks")?.let { a ->
                for (i in 0 until a.length()) a.getJSONObject(i).let { m ->
                    marks += BookMark(m.getString("id"), m.getString("loc"), m.optString("ch"), m.optDouble("p", 0.0), m.optLong("t"))
                }
            }
            val hls = mutableListOf<BookHighlight>()
            o.optJSONArray("hl")?.let { a ->
                for (i in 0 until a.length()) a.getJSONObject(i).let { h ->
                    hls += BookHighlight(
                        h.getString("id"), h.getString("loc"), h.optString("text"), h.optInt("color"), h.optString("note"),
                        h.optString("ch"), h.optDouble("p", 0.0), h.optLong("t"), h.optLong("e", h.optLong("t")),
                    )
                }
            }
            val gone = mutableMapOf<String, Long>()
            o.optJSONObject("gone")?.let { g -> g.keys().forEach { gone[it] = g.optLong(it) } }
            return BookSync(o.optString("loc").takeIf { o.has("loc") && !o.isNull("loc") && it.isNotBlank() }, o.optLong("lt"), marks, hls, gone)
        }
    }
}
