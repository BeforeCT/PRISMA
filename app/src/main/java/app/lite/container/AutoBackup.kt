package app.lite.container

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Whole-app backups written on a schedule into a folder the user picked.
 *
 * A backup is due when the chosen number of days has passed since the last good one. Two things
 * look for a due backup: a job the system runs a few times a day ([BackupJob]), and the profile
 * list every time it comes to the front, because some phones never run jobs of apps they have
 * put to sleep.
 *
 * Rules it keeps:
 * - A file counts only after it has been read back from the folder and found whole. Anything
 *   less is removed, also when the app was killed halfway (the name is noted before writing).
 * - Only files this install wrote and checked are ever removed to make room. Backups already in
 *   the folder, for instance from before a reinstall, are never touched.
 * - Nothing is written while a profile is open, since WebView may be in the middle of writing
 *   its files, and nothing is written when there are no profiles: an empty app must not push
 *   good backups out of the folder.
 */
object AutoBackup {
    private const val PREFS = "auto-backup"
    private const val JOB_ID = 7301
    private const val HOUR = 3_600_000L
    private const val DAY = 24 * HOUR
    val DAYS = listOf(1, 3, 7)
    val KEEP = listOf(3, 7, 14)
    private val NAME = Regex("prisma-otomatis-\\d{8}-\\d{6}(-\\d+)?\\.lcb")

    /** A file in the backup folder. [ref] is whatever the folder needs to find it again. */
    class Entry(val name: String, val ref: Any)

    /** The backup folder. The real one goes through the system's document provider; tests use a directory. */
    interface Folder {
        fun list(): List<Entry>
        fun create(name: String): Entry
        fun write(e: Entry): OutputStream
        fun read(e: Entry): InputStream
        fun delete(e: Entry)
    }

    class Settings(
        val on: Boolean,
        /** The picked folder as a tree address, or "". */
        val tree: String,
        val days: Int,
        val keep: Int,
        val password: String,
        /** When the last good backup was written; 0 for never. */
        val lastOk: Long,
        val lastError: String,
        val lastErrorAt: Long,
        /** When the schedule was switched on. */
        val since: Long,
    )

    sealed class Result {
        class Done(val file: String, val summary: Backup.Summary, val removed: Int) : Result()
        /** Not time yet, switched off, or nothing to back up. */
        object NotDue : Result()
        /** A profile is open or the run was told to stop; it is tried again later. */
        object Later : Result()
        /** Another backup is being written right now. */
        object Busy : Result()
        class Failed(val message: String) : Result()
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun settings(ctx: Context): Settings = prefs(ctx).let { p ->
        Settings(
            p.getBoolean("on", false), p.getString("tree", "").orEmpty(),
            p.getInt("days", 1).let { if (it in DAYS) it else 1 }, p.getInt("keep", 7).let { if (it in KEEP) it else 7 },
            p.getString("password", "").orEmpty(), p.getLong("lastOk", 0), p.getString("lastError", "").orEmpty(), p.getLong("lastErrorAt", 0), p.getLong("since", 0),
        )
    }

    /** Stores what the settings sheet holds and updates the system job to match. */
    fun save(ctx: Context, on: Boolean, days: Int, keep: Int, password: String, now: Long = System.currentTimeMillis()) {
        val was = settings(ctx)
        prefs(ctx).edit().putBoolean("on", on).putInt("days", days).putInt("keep", keep).putString("password", password)
            .apply { if (on && !was.on) putLong("since", now).putString("lastError", "").putLong("lastErrorAt", 0) }.apply()
        schedule(ctx)
    }

    fun setTree(ctx: Context, tree: String) {
        // Files written into another folder are not this folder's to clean up.
        prefs(ctx).edit().putString("tree", tree).remove("good").remove("pending").putString("lastError", "").putLong("lastErrorAt", 0).apply()
    }

    /** The folder as people know it, for example "Download/Prisma". */
    fun folderLabel(tree: String): String = try {
        if (tree.isEmpty()) "" else DocumentsContract.getTreeDocumentId(Uri.parse(tree)).substringAfter(':').ifEmpty { "Penyimpanan internal" }
    } catch (_: Exception) {
        "Folder terpilih"
    }

    fun due(s: Settings, now: Long): Boolean {
        if (!s.on || s.tree.isEmpty()) return false
        // After a failure, wait an hour before trying again. A clock that was set back does not hold things up.
        if (s.lastErrorAt != 0L && now >= s.lastErrorAt && now - s.lastErrorAt < HOUR) return false
        return s.lastOk == 0L || now < s.lastOk || now - s.lastOk >= s.days * DAY - HOUR
    }

    private fun stamp(now: Long) = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))

    /** A name for a backup made at [now] that no file in the folder has yet. */
    internal fun freeName(taken: Collection<String>, now: Long): String {
        val base = "prisma-otomatis-${stamp(now)}"
        if ("$base.lcb" !in taken) return "$base.lcb"
        var n = 2
        while ("$base-$n.lcb" in taken) n++
        return "$base-$n.lcb"
    }

    private val running = AtomicBoolean(false)

    /**
     * Writes one backup into [folder], reads it back, and then removes this install's oldest
     * backups beyond [Settings.keep]. Returns what happened; never throws.
     *
     * Without [force] it does nothing unless a backup is due, and holds off while a profile is open.
     */
    fun run(ctx: Context, force: Boolean, folder: Folder? = null, now: Long = System.currentTimeMillis(), abort: () -> Boolean = { false }): Result {
        val s = settings(ctx)
        if (!force && !due(s, now)) return Result.NotDue
        if (folder == null && s.tree.isEmpty()) return Result.Failed("Folder cadangan belum dipilih.")
        val db = Db.get(ctx)
        if (!force && db.count() == 0L) return Result.NotDue
        val stop = { abort() || (!force && BrowserActivity.open.get() > 0) }
        if (stop()) return Result.Later
        if (!running.compareAndSet(false, true)) return Result.Busy
        val p = prefs(ctx)
        var entry: Entry? = null
        var f: Folder? = null
        try {
            val target = folder ?: TreeFolder(ctx, Uri.parse(s.tree))
            f = target
            val before = target.list()
            // A file left by a run that never finished (the app was killed) is not a backup.
            p.getString("pending", "")?.takeIf { it.isNotEmpty() }?.let { left ->
                before.filter { it.name == left }.forEach { target.delete(it) }
                p.edit().remove("pending").apply()
            }
            val name = freeName(before.map { it.name }, now)
            val made = target.create(name)
            entry = made
            p.edit().putString("pending", made.name).commit()
            val summary = target.write(made).use { Backup.export(ctx, it, s.password, stop) {} }
            // Trust nothing that has not been read back: a full disk or a flaky card shows up here.
            val seen = target.read(made).use { Backup.verify(BufferedInputStream(it), s.password) }
            if (seen != summary.profiles) throw IOException("Berkas cadangan tidak utuh setelah ditulis.")
            val good = LinkedHashSet(p.getStringSet("good", emptySet()) ?: emptySet<String>()).apply { add(made.name) }
            // Newest first. The new file always stays, whatever the clock says about its name.
            val mine = target.list().filter { it.name in good && NAME.matches(it.name) && it.name != made.name }.sortedByDescending { it.name }
            var removed = 0
            for (old in mine.drop(maxOf(s.keep - 1, 0))) {
                try {
                    target.delete(old)
                    good.remove(old.name)
                    removed++
                } catch (_: Exception) {
                    // It stays for now and is tried again after the next backup.
                }
            }
            // Names of files that someone removed by hand are forgotten too.
            good.retainAll(mine.map { it.name }.toSet() + made.name)
            p.edit().putStringSet("good", good).remove("pending").putLong("lastOk", now).putString("lastError", "").putLong("lastErrorAt", 0).apply()
            entry = null
            return Result.Done(made.name, summary, removed)
        } catch (_: Backup.Interrupted) {
            return Result.Later
        } catch (_: Backup.WrongPassword) {
            return failed(p, now, "Berkas cadangan rusak saat dibaca ulang dari folder.")
        } catch (_: SecurityException) {
            return failed(p, now, "Izin ke folder cadangan sudah tidak ada. Pilih foldernya lagi.")
        } catch (e: Exception) {
            return failed(p, now, e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName)
        } catch (_: OutOfMemoryError) {
            return failed(p, now, "Memori perangkat tidak cukup.")
        } finally {
            // Half a backup looks like a backup. Remove it so it is never relied on.
            entry?.let { half ->
                try {
                    f?.delete(half)
                    p.edit().remove("pending").apply()
                } catch (_: Exception) {
                    // Still noted as pending; the next run removes it.
                }
            }
            running.set(false)
        }
    }

    private fun failed(p: android.content.SharedPreferences, now: Long, message: String): Result {
        p.edit().putString("lastError", message.take(300)).putLong("lastErrorAt", now).apply()
        return Result.Failed(message)
    }

    /**
     * Starts a backup in the background if one is due. Call on the main thread. Returns null when
     * work was started, in which case [done] is called on the worker thread with its result;
     * otherwise returns why nothing was started.
     */
    fun kick(ctx: Context, abort: () -> Boolean = { false }, done: (Result) -> Unit = {}): Result? {
        val app = ctx.applicationContext
        if (!due(settings(app), System.currentTimeMillis())) return Result.NotDue
        if (BrowserActivity.open.get() > 0) return Result.Later
        // A profile closed a moment ago may still be writing its cookie snapshot; a backup must not miss it.
        CookieStore.whenIdle {
            thread(name = "auto-backup") {
                done(run(app, false, abort = abort))
            }
        }
        return null
    }

    /**
     * Text for a warning when backups have been failing for longer than they should take, or null.
     * Given at most once a day, so it informs without nagging.
     */
    fun warning(ctx: Context, now: Long = System.currentTimeMillis()): String? {
        val s = settings(ctx)
        if (!s.on || s.lastError.isEmpty()) return null
        val from = maxOf(s.lastOk, s.since)
        if (now - from < s.days * DAY + DAY) return null
        val p = prefs(ctx)
        val warned = p.getLong("warnedAt", 0)
        if (warned != 0L && now >= warned && now - warned < DAY) return null
        p.edit().putLong("warnedAt", now).apply()
        val last = if (s.lastOk == 0L) "Belum ada cadangan otomatis yang berhasil." else "Cadangan otomatis terakhir yang berhasil: ${date(s.lastOk)}."
        return "$last\n\nPenyebab terakhir: ${s.lastError}"
    }

    fun date(at: Long): String = SimpleDateFormat("d MMM yyyy HH:mm", Locale("id")).format(Date(at))

    /** Registers the system job when the schedule is on, and removes it when it is off. */
    fun schedule(ctx: Context) {
        val jobs = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        val s = settings(ctx)
        try {
            if (!s.on || s.tree.isEmpty()) {
                jobs.cancel(JOB_ID)
                return
            }
            // The job only looks whether a backup is due, so it runs more often than backups are made.
            val info = JobInfo.Builder(JOB_ID, ComponentName(ctx, BackupJob::class.java))
                .setPeriodic(6 * HOUR)
                .setPersisted(true)
                .setRequiresBatteryNotLow(true)
                .build()
            jobs.schedule(info)
        } catch (_: RuntimeException) {
            // A system that refuses the job still gets backups when the app is opened.
        }
    }

    /** The picked folder, reached through the system's document provider. */
    class TreeFolder(ctx: Context, private val tree: Uri) : Folder {
        private val resolver = ctx.contentResolver
        private val rootId: String = DocumentsContract.getTreeDocumentId(tree)

        override fun list(): List<Entry> {
            val out = ArrayList<Entry>()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId)
            val cursor = resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?: throw IOException("Folder cadangan tidak bisa dibuka. Pilih foldernya lagi.")
            cursor.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    out.add(Entry(c.getString(1).orEmpty(), DocumentsContract.buildDocumentUriUsingTree(tree, id)))
                }
            }
            return out
        }

        override fun create(name: String): Entry {
            val made = DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, rootId), "application/octet-stream", name)
                ?: throw IOException("Tidak bisa membuat berkas di folder cadangan.")
            // Some providers change the name they were asked for; the one they chose is what the folder shows.
            val shown = try {
                resolver.query(made, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            } catch (_: Exception) {
                null
            }
            return Entry(shown?.takeIf { it.isNotEmpty() } ?: name, made)
        }

        override fun write(e: Entry): OutputStream = resolver.openOutputStream(e.ref as Uri, "wt") ?: throw IOException("Tidak bisa menulis ke folder cadangan.")
        override fun read(e: Entry): InputStream = resolver.openInputStream(e.ref as Uri) ?: throw IOException("Tidak bisa membaca ulang berkas cadangan.")
        override fun delete(e: Entry) {
            if (!DocumentsContract.deleteDocument(resolver, e.ref as Uri)) throw IOException("Tidak bisa menghapus berkas di folder cadangan.")
        }
    }
}

/** Run by the system a few times a day; writes a backup when one is due. */
class BackupJob : JobService() {
    private val stopped = AtomicBoolean(false)

    override fun onStartJob(params: JobParameters): Boolean {
        stopped.set(false)
        // "Later" asks the system to come back sooner than the next regular run.
        val now = AutoBackup.kick(this, abort = { stopped.get() }) { result -> jobFinished(params, result is AutoBackup.Result.Later) }
            ?: return true
        if (now !is AutoBackup.Result.Later) return false
        android.os.Handler(android.os.Looper.getMainLooper()).post { jobFinished(params, true) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        // The system wants the time back: stop writing; the half-written file is removed.
        stopped.set(true)
        return true
    }
}
