package app.lite.container

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** One file being saved, or already saved, for profile [pid]. */
class Download(val id: Int, val pid: Long, @Volatile var name: String) {
    enum class State { Running, Done, Failed, Cancelled }

    @Volatile var state = State.Running
    /** Size in bytes, or -1 while unknown. */
    @Volatile var total = -1L
    @Volatile var done = 0L
    @Volatile var error = ""
    /** Where the finished file can be opened from. */
    @Volatile var uri: Uri? = null
    @Volatile var cancelled = false
    @Volatile internal var target: DownloadTarget? = null
}

/** A file being written. [commit] makes it visible and returns its address; [drop] deletes it. */
class DownloadTarget(val out: OutputStream, val commit: () -> Uri?, val drop: () -> Unit)

/**
 * Saves files for the browser.
 *
 * Android's own download manager would fetch the file outside the app, with
 * the device's real IP and without the profile's cookies. So `http(s)` links are
 * fetched here instead, through the profile's local forwarder and with the
 * profile's cookies. `blob:` links exist only inside the page, so the page is
 * asked to hand the bytes over through [Bridge]. `data:` links are decoded.
 *
 * Downloads live as long as the profile is open: the forwarder stops with it.
 */
object Downloads {
    /** Folder inside the device's shared storage where files are saved on Android 10 and later. */
    const val FOLDER = "Download/Prisma"

    /** Where saved files are, as shown to the user. Android 8 and 9 use the app's own folder (see [publicTarget]). */
    val where: String get() = if (Build.VERSION.SDK_INT >= 29) FOLDER else "Android/data/app.lite.container/files/Download"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("downloads", Context.MODE_PRIVATE)

    /** The folder the user chose for downloads, as the address of a document tree, or "" for [where]. */
    fun tree(ctx: Context): String = prefs(ctx).getString("tree", "") ?: ""

    fun setTree(ctx: Context, tree: String) = prefs(ctx).edit().putString("tree", tree).apply()

    /** Where the next download goes, as shown to the user. */
    fun place(ctx: Context): String = tree(ctx).let { if (it.isEmpty()) where else AutoBackup.folderLabel(it) }

    /**
     * The file name the user typed in place of [suggested]. Characters a file name cannot have are
     * replaced, an empty name falls back to the suggestion, and a name typed without an extension
     * keeps the suggestion's, so a renamed PDF still opens as a PDF.
     */
    fun named(typed: String, suggested: String): String {
        val s = clean(typed)
        if (s.isEmpty()) return suggested
        val ext = suggested.substringAfterLast('.', "")
        return if (!s.contains('.') && ext.length in 1..10) clean("$s.$ext") else s
    }

    /** Name under which [Bridge] is visible to pages. */
    const val BRIDGE = "PrismaDl"
    private const val MAX_REDIRECTS = 10

    val items = CopyOnWriteArrayList<Download>()
    /** Called on the main thread, at most a few times a second, while anything changes. */
    @Volatile var onChange: (() -> Unit)? = null
    /** Called on the main thread when a download ends, however it ends. */
    @Volatile var onFinish: ((Download) -> Unit)? = null
    /** Opens the file to write; replaced in tests. */
    @Volatile var targets: (Context, String) -> DownloadTarget = ::publicTarget

    private val ids = AtomicInteger()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val scheduled = AtomicBoolean()
    private val pending = ConcurrentHashMap<String, Download>()

    private fun changed() {
        if (scheduled.compareAndSet(false, true)) main.postDelayed({
            scheduled.set(false)
            onChange?.invoke()
        }, 200)
    }

    private fun add(pid: Long, name: String) = Download(ids.incrementAndGet(), pid, name).also {
        items.add(0, it)
        changed()
    }

    // A cancel from the screen and the end of the transfer can arrive together; only one of them may close the file.
    private fun finish(d: Download, state: Download.State, error: String = "") = synchronized(d) { finishLocked(d, state, error) }

    private fun finishLocked(d: Download, state: Download.State, error: String) {
        if (d.state != Download.State.Running) return
        val t = d.target
        d.target = null
        if (t != null) {
            try {
                t.out.close()
            } catch (_: IOException) {
            }
            if (state == Download.State.Done) {
                try {
                    d.uri = t.commit()
                } catch (e: Exception) {
                    t.drop()
                    d.error = e.message ?: "tidak bisa menyimpan berkas"
                    d.state = Download.State.Failed
                    changed()
                    main.post { onFinish?.invoke(d) }
                    return
                }
            } else {
                t.drop()
            }
        }
        d.error = error
        d.state = state
        changed()
        main.post { onFinish?.invoke(d) }
    }

    fun cancel(d: Download) {
        d.cancelled = true
        // A page-fed download has no thread of its own to notice the flag.
        if (pending.values.remove(d)) finish(d, Download.State.Cancelled)
    }

    /** Stops everything profile [pid] is still downloading; called when the profile closes. */
    fun cancelAll(pid: Long) = items.filter { it.pid == pid && it.state == Download.State.Running }.forEach { cancel(it) }

    fun clearFinished() {
        items.removeAll { it.state != Download.State.Running }
        changed()
    }

    // ---- http and https -------------------------------------------------------------------

    /**
     * Fetches [url] in the background. [proxyPort] is the profile's forwarder on
     * 127.0.0.1, or 0 or less for a profile without a proxy.
     */
    fun start(
        ctx: Context, pid: Long, url: String, proxyPort: Int, userAgent: String?, referer: String?,
        disposition: String?, mime: String?, cookies: CookieEngine?, onRefused: ((Download, String) -> Boolean)? = null,
        name: String? = null,
    ): Download {
        // A name the user typed is kept; without one the server's answer may still improve the guess.
        val d = add(pid, name ?: fileName(url, disposition, mime))
        val app = ctx.applicationContext
        val host = Native.host
        Thread({ fetch(app, d, url, proxyPort, userAgent, referer, disposition, mime, cookies, host, onRefused, name != null) }, "download-${d.id}").start()
        return d
    }

    /** The blocking part of [start]. Never falls back to a direct connection when [proxyPort] is set. */
    internal fun fetch(
        ctx: Context, d: Download, startUrl: String, proxyPort: Int, userAgent: String?, referer: String?,
        disposition: String?, mime: String?, cookies: CookieEngine?, proxyHost: String = "127.0.0.1",
        onRefused: ((Download, String) -> Boolean)? = null, keepName: Boolean = false,
    ) {
        val proxy = if (proxyPort > 0) Proxy(Proxy.Type.HTTP, InetSocketAddress(proxyHost, proxyPort)) else Proxy.NO_PROXY
        var url = startUrl
        var conn: HttpURLConnection? = null
        try {
            for (hop in 0..MAX_REDIRECTS) {
                if (d.cancelled) return finish(d, Download.State.Cancelled)
                val c = URL(url).openConnection(proxy) as HttpURLConnection
                conn = c
                // Redirects are followed by hand so each hop gets the cookies of its own site.
                c.instanceFollowRedirects = false
                c.connectTimeout = 30_000
                c.readTimeout = 60_000
                c.setRequestProperty("Accept", "*/*")
                c.setRequestProperty("Accept-Encoding", "identity")
                if (!userAgent.isNullOrBlank()) c.setRequestProperty("User-Agent", userAgent)
                if (!referer.isNullOrBlank() && referer.startsWith("http")) c.setRequestProperty("Referer", referer)
                cookies?.plain(url)?.takeIf { it.isNotBlank() }?.let { c.setRequestProperty("Cookie", it) }
                val code = c.responseCode
                for ((key, values) in c.headerFields) {
                    if (key != null && key.equals("Set-Cookie", ignoreCase = true)) values.forEach { cookies?.set(url, it) }
                }
                if (code in 300..399 && code != 304) {
                    val location = c.getHeaderField("Location") ?: throw IOException("pengalihan tanpa tujuan")
                    url = URL(URL(url), location).toString()
                    if (!url.startsWith("http://") && !url.startsWith("https://")) throw IOException("pengalihan ke alamat yang tidak didukung")
                    c.disconnect()
                    conn = null
                    continue
                }
                if (code in 400..499) throw Refused(code)
                if (code !in 200..299) throw IOException("server menjawab $code")
                // The answer knows the file better than the link did.
                val answered = c.getHeaderField("Content-Disposition")
                if (!keepName) d.name = fileName(url, answered ?: if (hop == 0) disposition else null, c.contentType ?: mime)
                d.total = c.contentLengthLong
                val t = targets(ctx, d.name)
                d.target = t
                changed()
                c.inputStream.use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (d.cancelled) return finish(d, Download.State.Cancelled)
                        val n = input.read(buf)
                        if (n < 0) break
                        t.out.write(buf, 0, n)
                        d.done += n
                        changed()
                    }
                }
                if (d.total >= 0 && d.done < d.total) throw IOException("koneksi terputus sebelum selesai")
                return finish(d, Download.State.Done)
            }
            throw IOException("terlalu banyak pengalihan")
        } catch (e: Exception) {
            if (e is Refused && onRefused != null && !d.cancelled) handOver(d, e.message.orEmpty(), onRefused)
            else finish(d, if (d.cancelled) Download.State.Cancelled else Download.State.Failed, e.message ?: e.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }

    /** The site turned the request down (401, 403, 404 and the like). */
    private class Refused(code: Int) : IOException("server menjawab $code")

    /**
     * A site can turn down a request made from here that it serves to its own page: the page sent
     * a form, or headers only the browser has. The download is then offered to [take], on the main
     * thread, with a token for [Bridge]; a page that fetches the file itself feeds it in through that.
     * When [take] says no, the download fails with the site's answer.
     */
    private fun handOver(d: Download, error: String, take: (Download, String) -> Boolean) {
        val token = await(d)
        main.post {
            val taken = try {
                take(d, token)
            } catch (_: RuntimeException) {
                false
            }
            if (!taken && pending.remove(token) != null) finish(d, Download.State.Failed, error)
        }
    }

    /** Lets a page feed [d] through [Bridge] with the token returned, for as long as it starts within half a minute. */
    private fun await(d: Download): String {
        val token = UUID.randomUUID().toString()
        pending[token] = d
        main.postDelayed({
            if (d.target == null && pending.remove(token) != null) finish(d, Download.State.Failed, "halaman tidak mengirim berkasnya")
        }, 30_000)
        return token
    }

    // ---- data: ------------------------------------------------------------------------------

    fun saveData(ctx: Context, pid: Long, url: String, suggested: String?): Download {
        val comma = url.indexOf(',')
        val meta = if (comma > 5) url.substring(5, comma) else ""
        val mime = meta.substringBefore(';').trim()
        val d = add(pid, suggested?.let { clean(it) }?.takeIf { it.isNotBlank() } ?: fileName("", null, mime))
        try {
            require(url.startsWith("data:") && comma > 0) { "tautan data tidak valid" }
            val body = url.substring(comma + 1)
            val bytes = if (meta.endsWith(";base64", ignoreCase = true)) Base64.decode(body, Base64.DEFAULT)
            else URLDecoder.decode(body.replace("+", "%2B"), "UTF-8").toByteArray()
            d.total = bytes.size.toLong()
            val t = targets(ctx.applicationContext, d.name)
            d.target = t
            t.out.write(bytes)
            d.done = d.total
            finish(d, Download.State.Done)
        } catch (e: Exception) {
            finish(d, Download.State.Failed, e.message ?: "tidak bisa membaca data")
        } catch (_: OutOfMemoryError) {
            finish(d, Download.State.Failed, "berkas terlalu besar untuk memori perangkat")
        }
        return d
    }

    // ---- blob: ------------------------------------------------------------------------------

    /**
     * Runs in every page before its own scripts. Pages often create a blob link,
     * click it and revoke it at once; by the time the app hears of the download
     * the link is dead. This keeps the last few blobs, and the file name a page
     * gave with `<a download>`, so the download can still be served.
     */
    const val HOOK_JS = "(function(){if(window.__prismaBlobs)return;var m=window.__prismaBlobs=new Map();" +
        "var c=URL.createObjectURL;URL.createObjectURL=function(o){var u=c.apply(this,arguments);" +
        "try{if(o instanceof Blob){m.set(u,o);if(m.size>6)m.delete(m.keys().next().value)}}catch(e){}return u};" +
        "function note(a){try{if(a&&a.hasAttribute&&a.hasAttribute('download'))window.__prismaName={n:a.download,u:a.href}}catch(e){}}" +
        "var k=HTMLAnchorElement.prototype.click;HTMLAnchorElement.prototype.click=function(){note(this);return k.apply(this,arguments)};" +
        "document.addEventListener('click',function(e){var t=e.target;note(t&&t.closest?t.closest('a'):null)},true);" +
        // A form sent with POST whose answer is a file: the app hears only the address, so the form is kept to be sent again.
        "function form(f,s){try{if(!f||!f.getAttribute)return;var g=function(a,b){return(s&&s.getAttribute&&s.getAttribute(a))||f.getAttribute(b)||''};" +
        "if(g('formmethod','method').toLowerCase()!=='post'){window.__prismaForm=null;return}var d;try{d=s?new FormData(f,s):new FormData(f)}catch(e){d=new FormData(f)}" +
        "window.__prismaForm={u:new URL(g('formaction','action'),location.href).href,e:g('formenctype','enctype').toLowerCase(),d:d}}catch(e){}}" +
        "document.addEventListener('submit',function(e){form(e.target,e.submitter)},true);" +
        "var fs=HTMLFormElement.prototype.submit;HTMLFormElement.prototype.submit=function(){form(this,null);return fs.apply(this,arguments)}})()"

    /** Script that answers with the file name the page gave blob [url] through `<a download>`, or "". */
    fun blobNameScript(url: String) = "(function(u){var n=window.__prismaName;return n&&n.u===u?String(n.n||''):''})(${JSONObject.quote(url)})"

    /** The most a page may send for one blob download whose size it did not state. */
    const val MAX_BLOB = 2L * 1024 * 1024 * 1024

    /** Registers a download the page will feed through [Bridge]; returns its secret token. */
    fun expect(pid: Long, suggested: String): Pair<String, Download> {
        val d = add(pid, suggested)
        return await(d) to d
    }

    /** The part of a page script that sends a Blob to [Bridge] in pieces. */
    private const val SENDER = "var B=window.$BRIDGE;function fail(e){B.end(t,String((e&&e.message)||e||'gagal'))}" +
        "var n=window.__prismaName;var name=(n&&n.u===u)?n.n:'';" +
        "function send(b){var s=0,z=b.size,C=393216;B.begin(t,b.type||'',String(z),name);" +
        "(function next(){if(s>=z){B.end(t,'');return}var r=new FileReader();" +
        "r.onload=function(){var d=r.result;B.chunk(t,d.substring(d.indexOf(',')+1));s+=C;next()};" +
        "r.onerror=function(){fail('data tidak terbaca')};r.readAsDataURL(b.slice(s,s+C))})()}"

    /** Script that tells whether the page last sent a POST form to [url]. */
    fun postedScript(url: String) = "(function(u){var f=window.__prismaForm;return !!(f&&f.u===u)})(${JSONObject.quote(url)})"

    /**
     * Script that makes the page fetch [url] itself, with its own cookies and headers, and send the
     * answer to [Bridge]. A POST form the page sent to that address is sent again as it was.
     */
    fun pageScript(url: String, token: String) = "(function(u,t){$SENDER" +
        "var f=window.__prismaForm,o={credentials:'include'};" +
        "if(f&&f.u===u){o.method='POST';o.body=f.e==='multipart/form-data'?f.d:new URLSearchParams(f.d)}" +
        "fetch(u,o).then(function(r){if(!r.ok)throw new Error('server menjawab '+r.status);return r.blob()}).then(send).catch(fail)})" +
        "(${JSONObject.quote(url)},${JSONObject.quote(token)})"

    /** Script that reads blob [url] in the page and sends it to [Bridge] in pieces. */
    fun blobScript(url: String, token: String) = "(function(u,t){$SENDER" +
        "var m=window.__prismaBlobs&&window.__prismaBlobs.get(u);" +
        "if(m)send(m);else fetch(u).then(function(r){return r.blob()}).then(send).catch(fail)})" +
        "(${JSONObject.quote(url)},${JSONObject.quote(token)})"

    /**
     * What pages can call. Every method needs the token from [expect], which only
     * the app knows, so a page cannot write a file the user did not ask for.
     */
    class Bridge(ctx: Context) {
        private val app = ctx.applicationContext

        @JavascriptInterface
        fun begin(token: String, type: String, size: String, name: String) {
            val d = pending[token] ?: return
            if (d.target != null) return
            try {
                // The name was settled when the user was asked. One the page sends now is not used:
                // it could differ from the one shown.
                if (!d.name.contains('.')) d.name = fileName("", null, type)
                d.total = size.toLongOrNull()?.takeIf { it >= 0 } ?: -1
                d.target = targets(app, d.name)
                changed()
            } catch (e: Exception) {
                pending.remove(token)
                finish(d, Download.State.Failed, e.message ?: "tidak bisa menyimpan berkas")
            }
        }

        @JavascriptInterface
        fun chunk(token: String, base64: String) {
            val d = pending[token] ?: return
            val t = d.target ?: return
            try {
                val bytes = Base64.decode(base64, Base64.DEFAULT)
                // A page that keeps sending past the size it stated would fill the storage.
                if (d.done + bytes.size > (if (d.total >= 0) d.total else MAX_BLOB)) throw IOException("halaman mengirim lebih banyak dari ukuran berkasnya")
                t.out.write(bytes)
                d.done += bytes.size
                changed()
            } catch (e: Exception) {
                pending.remove(token)
                finish(d, Download.State.Failed, e.message ?: "tidak bisa menulis berkas")
            } catch (_: OutOfMemoryError) {
                pending.remove(token)
                finish(d, Download.State.Failed, "berkas terlalu besar untuk memori perangkat")
            }
        }

        @JavascriptInterface
        fun end(token: String, error: String) {
            val d = pending.remove(token) ?: return
            when {
                error.isNotEmpty() -> finish(d, Download.State.Failed, error)
                d.target == null -> finish(d, Download.State.Failed, "berkas kosong")
                else -> finish(d, Download.State.Done)
            }
        }
    }

    // ---- names and sizes ----------------------------------------------------------------------

    private val extensions = mapOf(
        "text/plain" to "txt", "text/csv" to "csv", "text/html" to "html", "text/xml" to "xml",
        "application/json" to "json", "application/pdf" to "pdf", "application/zip" to "zip", "application/xml" to "xml",
        "application/vnd.android.package-archive" to "apk", "application/gzip" to "gz",
        "image/jpeg" to "jpg", "image/png" to "png", "image/gif" to "gif", "image/webp" to "webp", "image/svg+xml" to "svg",
        "video/mp4" to "mp4", "video/webm" to "webm", "audio/mpeg" to "mp3", "audio/mp4" to "m4a",
    )

    /** File name for a download: from Content-Disposition, else the link, else the type. */
    fun fileName(url: String, disposition: String?, mime: String?): String {
        var name = dispositionName(disposition.orEmpty())
        if (name.isBlank() && (url.startsWith("http://") || url.startsWith("https://"))) {
            name = try {
                Uri.parse(url).lastPathSegment.orEmpty()
            } catch (_: Exception) {
                ""
            }
        }
        name = clean(name)
        if (name.isBlank()) name = "unduhan"
        if (!name.substringAfterLast('/').contains('.')) {
            extensions[mime.orEmpty().substringBefore(';').trim().lowercase()]?.let { name += ".$it" }
        }
        return name
    }

    private fun dispositionName(d: String): String {
        Regex("filename\\*\\s*=\\s*([^'\\s]*)'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(d)?.let { m ->
            try {
                return URLDecoder.decode(m.groupValues[2].trim().replace("+", "%2B"), m.groupValues[1].ifBlank { "UTF-8" })
            } catch (_: Exception) {
                // Fall through to the plain form.
            }
        }
        Regex("filename\\s*=\\s*\"((?:[^\"\\\\]|\\\\.)*)\"", RegexOption.IGNORE_CASE).find(d)?.let {
            return it.groupValues[1].replace(Regex("\\\\(.)"), "$1")
        }
        Regex("filename\\s*=\\s*([^;]+)", RegexOption.IGNORE_CASE).find(d)?.let { return it.groupValues[1].trim() }
        return ""
    }

    /** Makes a name safe to use as a file name: no folders, no control characters, not hidden, not too long. */
    fun clean(raw: String): String {
        // Also drops the invisible direction marks that can make "exe.txt" look like "txt.exe".
        var s = raw.replace(Regex("[\u202A-\u202E\u2066-\u2069\u200E\u200F]"), "")
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trimStart('.').trim()
        if (s.length > 120) {
            val ext = s.substringAfterLast('.', "").takeIf { it.length in 1..10 }
            s = if (ext != null) s.take(119 - ext.length) + "." + ext else s.take(120)
        }
        return s
    }

    fun size(bytes: Long): String = when {
        bytes < 0 -> ""
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.forLanguageTag("id"), "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> String.format(Locale.forLanguageTag("id"), "%.1f MB", bytes / 1048576.0)
        else -> String.format(Locale.forLanguageTag("id"), "%.2f GB", bytes / 1073741824.0)
    }

    /** One-line status for the downloads list. */
    fun status(d: Download): String = when (d.state) {
        Download.State.Running -> if (d.total > 0) "${size(d.done)} dari ${size(d.total)}" else if (d.done > 0) size(d.done) else "Menghubungkan…"
        Download.State.Done -> "${size(d.done)}  ·  tersimpan di $where"
        Download.State.Failed -> "Gagal: ${d.error}"
        Download.State.Cancelled -> "Dibatalkan"
    }

    // ---- where files go -----------------------------------------------------------------------

    /**
     * The shared Downloads folder on Android 10 and later, where no permission is
     * needed. Older versions need a storage permission for that folder, so there the
     * file goes to the app's own folder on shared storage, which file managers can open.
     */
    internal fun publicTarget(ctx: Context, name: String): DownloadTarget {
        val chosen = tree(ctx)
        if (chosen.isNotEmpty()) return treeTarget(ctx.contentResolver, Uri.parse(chosen), name)
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = ctx.contentResolver
            // No MIME type on purpose: with one, the system may append a second extension to the name.
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("penyimpanan tidak tersedia")
            val out = resolver.openOutputStream(uri) ?: throw IOException("penyimpanan tidak tersedia")
            return DownloadTarget(out, {
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                uri
            }, { resolver.delete(uri, null, null) })
        }
        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: throw IOException("penyimpanan tidak tersedia")
        dir.mkdirs()
        var file = File(dir, name)
        var n = 1
        while (file.exists()) {
            val dot = name.lastIndexOf('.')
            file = File(dir, if (dot > 0) "${name.substring(0, dot)} ($n)${name.substring(dot)}" else "$name ($n)")
            n++
        }
        return DownloadTarget(file.outputStream(), {
            androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
        }, { file.delete() })
    }

    /**
     * A new file in the folder the user chose with the system's folder picker. The folder can
     * stop being writable at any time (removed, or its permission taken away in Settings); the
     * download then fails with a message that says what to do, and nothing is written elsewhere.
     */
    internal fun treeTarget(resolver: ContentResolver, tree: Uri, name: String): DownloadTarget {
        val gone = "folder unduhan tidak bisa dipakai, pilih folder lagi saat mengunduh"
        // A general type on purpose: with a specific one the folder may add a second extension to the name.
        val made = (try {
            DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)), "application/octet-stream", name)
        } catch (_: Exception) {
            null
        }) ?: throw IOException(gone)
        val drop = {
            try {
                DocumentsContract.deleteDocument(resolver, made)
            } catch (_: Exception) {
            }
            Unit
        }
        val out = (try {
            resolver.openOutputStream(made, "wt")
        } catch (_: Exception) {
            null
        }) ?: run {
            drop()
            throw IOException(gone)
        }
        return DownloadTarget(out, { made }, drop)
    }
}
