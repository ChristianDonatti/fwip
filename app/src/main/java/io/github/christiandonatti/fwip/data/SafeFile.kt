package io.github.christiandonatti.fwip.data

import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/**
 * Small files the app cannot afford to lose (progress, collections, bookmarks...). A new version
 * is written beside the old one and swapped in whole, and the previous one stays as a ".bak":
 * if the battery dies halfway through, the reader still finds every issue where it was.
 */
object SafeFile {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "fwip-save").apply { isDaemon = true } }

    /** What is waiting to be written, by path; a newer version replaces a waiting one. */
    private val waiting = LinkedHashMap<String, () -> String>()
    private val writing = Any()

    private fun backup(file: File) = File(file.path + ".bak")

    /** Writes [text] now. Returns false if the disk refused it (the old version is then still there). */
    fun write(file: File, text: String): Boolean = synchronized(writing) {
        synchronized(waiting) { waiting.remove(file.path) }
        put(file, text)
    }

    private fun put(file: File, text: String): Boolean = runCatching {
        file.parentFile?.mkdirs()
        val fresh = File(file.path + ".tmp")
        FileOutputStream(fresh).use { out ->
            out.write(text.toByteArray())
            out.flush()
            runCatching { out.fd.sync() }
        }
        if (file.exists() && file.length() > 0) {
            backup(file).delete()
            file.renameTo(backup(file))
        }
        if (!fresh.renameTo(file)) {
            fresh.copyTo(file, overwrite = true)
            fresh.delete()
        }
        true
    }.getOrDefault(false)

    /** Writes in the background; [text] is made at the last moment, so quick changes are saved once. */
    fun writeLater(file: File, text: () -> String) {
        val first = synchronized(waiting) { waiting.put(file.path, text) == null }
        if (first) worker.execute { finish(file) }
    }

    // The text is made while holding the file, so an older version can never land on a newer one.
    private fun finish(file: File) = synchronized(writing) {
        synchronized(waiting) { waiting.remove(file.path) }?.let { put(file, it()) }
        Unit
    }

    /** Writes everything still waiting, before the app may be closed or the files read elsewhere. */
    fun flush() {
        val paths = synchronized(waiting) { waiting.keys.toList() }
        paths.forEach { finish(File(it)) }
        // One may be halfway through on the other thread: wait for it.
        synchronized(writing) { }
    }

    /**
     * Reads [file] with [parse]; if it is missing or damaged, its backup. Null when neither
     * can be read (a new install, for one).
     */
    fun <T : Any> read(file: File, parse: (String) -> T): T? {
        synchronized(waiting) { waiting[file.path] }?.let { finish(file) }
        return synchronized(writing) {
            sequenceOf(file, backup(file)).firstNotNullOfOrNull { f ->
                if (!f.exists()) null else runCatching { parse(f.readText()) }.getOrNull()
            }
        }
    }

    /** Whether there is anything to read, the backup included. */
    fun exists(file: File): Boolean = file.exists() || backup(file).exists()

    /** Removes the file and its backup. */
    fun delete(file: File) {
        synchronized(writing) {
            synchronized(waiting) { waiting.remove(file.path) }
            file.delete()
            backup(file).delete()
        }
    }
}
