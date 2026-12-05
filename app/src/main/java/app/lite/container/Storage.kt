package app.lite.container

import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What the app keeps on the device, and a ceiling on the part that can be thrown away.
 *
 * Every profile has a page cache of its own in WebView, and with many profiles those caches
 * are where the space goes. They only save downloading a page's files again, so the least
 * recently used ones are deleted once all of them together pass the ceiling the user chose.
 * Cookies, logins and whatever sites store are never touched here.
 *
 * WebView must not be using a cache while it is deleted, so the work is done when the app
 * starts, on a thread of its own, and [settle] ends it before a profile is loaded.
 */
object Storage {
    /** Ceilings on offer, in MB. 0 is none. */
    val LIMITS = listOf(100, 300, 1000, 0)
    const val DEFAULT_LIMIT = 300
    private const val MB = 1024L * 1024L

    /** Folders inside WebView's data that it fills again by itself: the page cache, compiled scripts, and drawing caches. */
    private val REBUILT = setOf("cache", "code cache", "gpucache", "grshadercache", "shadercache", "dawncache", "dawngraphitecache", "dawnwebgpucache", "graphitedawncache")

    class Usage(
        /** Logins, cookies and what sites store. */
        val site: Long,
        /** What can be thrown away. */
        val cache: Long,
        /** Profiles, cookie copies for the backup, tabs and bookmarks. */
        val database: Long,
        val other: Long,
    ) {
        val total get() = site + cache + database + other
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("storage", Context.MODE_PRIVATE)

    /** The ceiling in MB, 0 for none. */
    fun limit(ctx: Context): Int = prefs(ctx).getInt("limit", DEFAULT_LIMIT).let { if (it in LIMITS) it else DEFAULT_LIMIT }

    fun setLimit(ctx: Context, mb: Int) {
        prefs(ctx).edit().putInt("limit", if (mb in LIMITS) mb else DEFAULT_LIMIT).apply()
    }

    /** Asks for every cache to be emptied the next time the app starts, which is the only time none of them is in use. */
    fun askClear(ctx: Context) {
        // Written at once: the process is ended right after this.
        prefs(ctx).edit().putBoolean("clear", true).commit()
    }

    private fun webData(ctx: Context): File = ctx.getDir("webview", Context.MODE_PRIVATE)
    private fun webCache(ctx: Context) = File(ctx.cacheDir, "WebView")

    /** A folder or file that can be deleted as a whole. */
    private class Part(val root: File, var bytes: Long = 0, var newest: Long = 0)

    /** Bytes under [f] and the time its newest file was written, without following links out of it. */
    private fun measure(f: File, stop: () -> Boolean = { false }): Pair<Long, Long> {
        var bytes = 0L
        var newest = 0L
        val todo = ArrayDeque<File>()
        todo.add(f)
        while (todo.isNotEmpty() && !stop()) {
            val at = todo.removeLast()
            val children = at.listFiles()
            if (children == null) {
                bytes += at.length()
                newest = maxOf(newest, at.lastModified())
                continue
            }
            for (c in children) {
                // A link could point anywhere; only what is really inside is counted or deleted.
                if (java.nio.file.Files.isSymbolicLink(c.toPath())) continue
                if (c.isDirectory) todo.add(c) else {
                    bytes += c.length()
                    newest = maxOf(newest, c.lastModified())
                }
            }
        }
        return bytes to newest
    }

    /** Everything that can be thrown away: each profile's cache folder, and the rebuilt folders inside the site data. */
    private fun units(ctx: Context, stop: () -> Boolean): List<Part> {
        val out = ArrayList<Part>()
        webCache(ctx).listFiles()?.forEach { out.add(Part(it)) }
        val todo = ArrayDeque<File>()
        todo.add(webData(ctx))
        while (todo.isNotEmpty() && !stop()) {
            for (c in todo.removeLast().listFiles() ?: continue) {
                if (!c.isDirectory || java.nio.file.Files.isSymbolicLink(c.toPath())) continue
                if (c.name.lowercase() in REBUILT) out.add(Part(c)) else todo.add(c)
            }
        }
        for (u in out) {
            if (stop()) break
            val (bytes, newest) = measure(u.root, stop)
            u.bytes = bytes
            u.newest = newest
        }
        return out
    }

    private fun delete(f: File, stop: () -> Boolean) {
        if (java.nio.file.Files.isSymbolicLink(f.toPath())) {
            f.delete()
            return
        }
        f.listFiles()?.forEach { if (!stop()) delete(it, stop) }
        if (!stop()) f.delete()
    }

    /**
     * Deletes caches, least recently used first, until what is left is no more than [limitBytes].
     * Returns the bytes freed. [stop] ends it early; whatever is left is dealt with at the next start.
     */
    fun trim(ctx: Context, limitBytes: Long, stop: () -> Boolean = { false }): Long {
        val all = units(ctx, stop)
        if (stop()) return 0
        var total = all.sumOf { it.bytes }
        var freed = 0L
        for (u in all.sortedBy { it.newest }) {
            if (total <= limitBytes || stop()) break
            delete(u.root, stop)
            total -= u.bytes
            freed += u.bytes
        }
        return freed
    }

    fun usage(ctx: Context): Usage {
        val parts = units(ctx) { false }
        val cache = parts.sumOf { it.bytes }
        val inData = parts.filter { it.root.path.startsWith(webData(ctx).path + File.separator) }.sumOf { it.bytes }
        val site = measure(webData(ctx)).first - inData
        val db = ctx.getDatabasePath("lite.db").let { f -> listOf("", "-wal", "-shm", "-journal").sumOf { File(f.path + it).length() } }
        val other = measure(ctx.filesDir).first + (measure(ctx.cacheDir).first - measure(webCache(ctx)).first).coerceAtLeast(0)
        return Usage(site.coerceAtLeast(0), cache, db, other)
    }

    /** "12,4 MB", "1,2 GB", "640 KB". */
    fun size(bytes: Long): String {
        val b = bytes.coerceAtLeast(0)
        fun one(v: Double) = "%.1f".format(java.util.Locale.US, v).replace('.', ',')
        return when {
            b >= 1024 * MB -> one(b / (1024.0 * MB)) + " GB"
            b >= MB -> one(b / MB.toDouble()) + " MB"
            else -> "${(b + 1023) / 1024} KB"
        }
    }

    // ---- at the start of the process ---------------------------------------------------------------

    private val stop = AtomicBoolean(false)
    @Volatile private var worker: Thread? = null
    private val waiting = ArrayList<() -> Unit>()

    /**
     * Called once when the process starts, before WebView is loaded. A clean-up the user asked for
     * is done here and now; keeping to the ceiling is left to a thread, so a start is never held up.
     */
    fun atStart(ctx: Context) {
        val app = ctx.applicationContext
        val p = prefs(app)
        if (p.getBoolean("clear", false)) {
            p.edit().remove("clear").apply()
            trim(app, 0)
            return
        }
        val limit = limit(app)
        if (limit == 0 || (!webCache(app).exists() && !webData(app).exists())) return
        stop.set(false)
        worker = Thread({
            try {
                trim(app, limit * MB) { stop.get() }
            } catch (_: Exception) {
                // A folder that cannot be read or deleted is left for another time.
            }
            val callbacks = synchronized(waiting) {
                worker = null
                ArrayList(waiting).also { waiting.clear() }
            }
            callbacks.forEach { it() }
        }, "storage-trim").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    /** Ends the clean-up, if it is still under way, and waits for it. Call before a profile is loaded. */
    fun settle() {
        val t = worker ?: return
        stop.set(true)
        try {
            t.join(5000)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /** Runs [then] once the clean-up is over (at once if it is not running), on whichever thread that is. */
    fun afterTrim(then: () -> Unit) {
        synchronized(waiting) {
            if (worker != null) {
                waiting.add(then)
                return
            }
        }
        then()
    }
}
