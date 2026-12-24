package io.github.christiandonatti.fwip.data

import android.net.Uri

enum class ComicFormat(val label: String) {
    ZIP("CBZ"),
    RAR("CBR"),
    SEVEN_ZIP("CB7"),
    PDF("PDF"),
    // Books: text that reflows, read in the book reader.
    EPUB("EPUB"),
    MOBI("MOBI"),
    FB2("FB2"),
    TXT("TXT");

    companion object {
        fun fromFileName(name: String): ComicFormat? =
            when (name.substringAfterLast('.', "").lowercase()) {
                "cbz", "zip" -> ZIP
                "cbr", "rar" -> RAR
                "cb7", "7z" -> SEVEN_ZIP
                "pdf" -> PDF
                "epub", "kepub" -> EPUB
                "mobi", "azw", "azw3", "prc" -> MOBI
                "fb2" -> FB2
                "txt" -> TXT
                else -> null
            }
    }
}

data class Comic(
    val id: String,
    val uri: Uri,
    val fileName: String,
    val title: String,
    val folder: String,
    val format: ComicFormat,
    val size: Long,
    val lastModified: Long,
    /** Set for books read straight from a server; never saved with the library. */
    val remote: io.github.christiandonatti.fwip.remote.RemoteBook? = null,
)

data class ReadingProgress(
    val page: Int,
    val pageCount: Int,
    val lastRead: Long,
    /** Read to the end at least once. Stays when the comic is opened again, until marked unread. */
    val finished: Boolean = atEnd(page, pageCount),
) {
    val started: Boolean get() = page > 0

    /** Finished before, and now well into another read (a look at the first pages does not count). */
    val rereading: Boolean get() = finished && page > 2 && !atEnd(page, pageCount)

    /** Being read now: started and not finished, or read once and being read again. */
    val inProgress: Boolean get() = (started && !finished) || rereading

    /** Where to open: the page left at, or the start for a comic already read through. */
    val resumePage: Int get() = if (finished && !rereading) 0 else page

    val fraction: Float get() = when {
        finished && !rereading -> 1f
        pageCount <= 1 -> 0f
        else -> page.toFloat() / (pageCount - 1)
    }

    /** After a turn to [toPage]: once finished, always finished. */
    fun movedTo(toPage: Int, count: Int, at: Long): ReadingProgress =
        ReadingProgress(toPage, count, at, finished = finished || atEnd(toPage, count))

    companion object {
        fun atEnd(page: Int, pageCount: Int) = pageCount > 0 && page >= pageCount - 1
    }
}

data class LibraryItem(
    val comic: Comic,
    val coverPath: String?,
    val color: Int?,
    val progress: ReadingProgress?,
    val meta: ComicMeta? = null,
    /** When it went on the "Want to read" list; null when it is not there. */
    val wantedAt: Long? = null,
    /** On this device and, as a second copy, on the NAS. */
    val alsoOnNas: Boolean = false,
    /** When the library first saw this comic, if that was recently; null otherwise. */
    val arrived: Long? = null,
) {
    val wanted: Boolean get() = wantedAt != null

    /** Arrived lately and not opened yet. */
    val isNew: Boolean get() = arrived != null && progress?.started != true && progress?.finished != true

    /** What the file name says, for comics without metadata. */
    val parsed: ParsedName by lazy { parseFileName(comic.fileName) }

    /** "Series #Number" from the metadata when known, otherwise read from the file name. Books keep their own title. */
    val title: String = if (comic.format.isBook) meta?.title?.takeIf { it.isNotBlank() } ?: prettyTitle(comic.fileName)
    else meta?.displayTitle ?: parseFileName(comic.fileName).display

    val isBook: Boolean get() = comic.format.isBook

    /** A book's author(s), from its metadata. */
    val author: String? get() = meta?.writer?.takeIf { it.isNotBlank() }

    /**
     * Series from the metadata when known, otherwise from the file name. A start year in the
     * metadata keeps relaunches apart: "Batman (2011)" and "Batman (2016)" are two shelves.
     */
    val series: SeriesInfo = meta?.series?.takeIf { it.isNotBlank() }
        ?.let { SeriesInfo(seriesLabel(it, meta.volume), meta.numberValue) }
        // A book outside a series is a shelf of its own, under its title.
        ?: if (comic.format.isBook) SeriesInfo(title, null)
        else parseFileName(comic.fileName).let { SeriesInfo(it.series, it.sortNumber) }

    /** Issue number to match against an online database. */
    val issueNumber: String?
        get() = meta?.issue ?: parsed.number ?: parsed.volume?.toString()
}

/** "Batman (2016)" when the volume is a start year. */
fun seriesLabel(name: String, volume: Int?): String = if (volume != null && volume > 1900) "$name ($volume)" else name

/** Turns "Batman_Vol.2_#07" into "Batman Vol.2 #07". */
fun prettyTitle(fileName: String): String =
    fileName.substringBeforeLast('.')
        .replace('_', ' ')
        .replace(Regex("\\s+"), " ")
        .trim()
        .ifEmpty { fileName }

/**
 * Natural ordering so "page2.jpg" comes before "page10.jpg".
 * Compares runs of digits by numeric value and everything else case-insensitively.
 */
object NaturalOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ei = i
                while (ei < a.length && a[ei].isDigit()) ei++
                var ej = j
                while (ej < b.length && b[ej].isDigit()) ej++
                val na = a.substring(i, ei).trimStart('0')
                val nb = b.substring(j, ej).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val cmp = na.compareTo(nb)
                if (cmp != 0) return cmp
                i = ei
                j = ej
            } else {
                val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (cmp != 0) return cmp
                i++
                j++
            }
        }
        return (a.length - i) - (b.length - j)
    }
}
