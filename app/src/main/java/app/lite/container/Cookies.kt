package app.lite.container

import android.content.Context
import android.webkit.CookieManager
import androidx.webkit.CookieManagerCompat
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class Ck(
    var name: String,
    var value: String,
    var domain: String,
    var path: String = "/",
    /** Unix seconds; 0 means a session cookie. */
    var expires: Long = 0,
    var secure: Boolean = false,
    var httpOnly: Boolean = false,
    /** "", "lax", "strict" or "no_restriction". */
    var sameSite: String = "",
    var hostOnly: Boolean = false,
    /** CHIPS cookie, stored per top-level site. */
    var partitioned: Boolean = false,
) {
    val key get() = "$name\n${domain.trimStart('.')}\n$path"
    val host get() = domain.trimStart('.')
    /** The website this cookie belongs to, e.g. `x.com` for `.api.x.com`. */
    val site get() = Sites.of(host)
}

/** Groups hosts into websites, so one site's cookies can be taken without the others. */
object Sites {
    // Second-level labels that act as public suffixes under country domains (co.id, com.au, ...).
    private val second = setOf("co", "com", "net", "org", "gov", "go", "ac", "edu", "or", "ne", "web", "my", "sch", "mil", "biz", "desa")

    /**
     * Registrable domain of [host]: `www.x.com` -> `x.com`, `a.b.tokopedia.co.id` -> `tokopedia.co.id`.
     * A heuristic instead of the full public-suffix list, which would outweigh the rest of the app.
     */
    fun of(host: String): String {
        val h = host.trim('.').lowercase(Locale.US)
        if (h.isEmpty() || h.contains(':') || h.all { it.isDigit() || it == '.' }) return h
        val p = h.split('.')
        if (p.size <= 2) return h
        val n = if (p[p.size - 1].length == 2 && p[p.size - 2] in second) 3 else 2
        return p.takeLast(n).joinToString(".")
    }

    fun contains(site: String, host: String): Boolean {
        val h = host.trim('.').lowercase(Locale.US)
        return h == site || h.endsWith(".$site")
    }
}

/** Cookie text formats: Cookie-Editor / EditThisCookie JSON, Netscape cookies.txt, `a=b; c=d` header. */
object CookieText {
    private fun httpDate(sec: Long): String =
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }
            .format(Date(sec * 1000))

    private fun parseDate(s: String): Long {
        for (p in arrayOf("EEE, dd MMM yyyy HH:mm:ss zzz", "EEE, dd-MMM-yyyy HH:mm:ss zzz", "EEE, dd-MMM-yy HH:mm:ss zzz")) {
            try {
                val f = SimpleDateFormat(p, Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }
                return (f.parse(s) ?: continue).time / 1000
            } catch (_: Exception) {
            }
        }
        return 0
    }

    /** Parses one `Set-Cookie`-style line as returned by getCookieInfo. */
    fun fromSetCookie(line: String, host: String): Ck? {
        val parts = line.split(';')
        val first = parts[0].trim()
        val eq = first.indexOf('=')
        if (eq <= 0) return null
        val ck = Ck(first.substring(0, eq), first.substring(eq + 1), host, hostOnly = true)
        var maxAge: Long? = null
        for (i in 1 until parts.size) {
            val p = parts[i].trim()
            val j = p.indexOf('=')
            val k = (if (j < 0) p else p.substring(0, j)).trim().lowercase(Locale.US)
            val v = if (j < 0) "" else p.substring(j + 1).trim()
            when (k) {
                // WebView writes the domain of every cookie: ".x.com" for a domain cookie,
                // "x.com" for a host-only one. Reading both as domain cookies would turn
                // host-only cookies into domain cookies, which `__Host-` cookies must not be.
                "domain" -> if (v.isNotEmpty()) {
                    ck.domain = v
                    ck.hostOnly = !v.startsWith(".")
                }
                "partitioned" -> ck.partitioned = true
                "path" -> if (v.isNotEmpty()) ck.path = v
                "expires" -> ck.expires = parseDate(v)
                "max-age" -> maxAge = v.toLongOrNull()
                "secure" -> ck.secure = true
                "httponly" -> ck.httpOnly = true
                "samesite" -> ck.sameSite = when (v.lowercase(Locale.US)) {
                    "lax" -> "lax"
                    "strict" -> "strict"
                    "none" -> "no_restriction"
                    else -> ""
                }
            }
        }
        maxAge?.let { ck.expires = System.currentTimeMillis() / 1000 + it }
        return ck
    }

    /** `Set-Cookie` value that writes [ck]; with [delete] it expires the cookie instead. */
    fun toSetCookie(ck: Ck, delete: Boolean = false): String {
        val sb = StringBuilder()
        sb.append(ck.name).append('=').append(if (delete) "" else ck.value)
        sb.append("; Path=").append(ck.path.ifEmpty { "/" })
        if (!ck.hostOnly) sb.append("; Domain=").append(ck.host)
        if (delete) sb.append("; Expires=Thu, 01 Jan 1970 00:00:00 GMT")
        else if (ck.expires > 0) sb.append("; Expires=").append(httpDate(ck.expires))
        val prefixed = ck.name.startsWith("__Host-") || ck.name.startsWith("__Secure-")
        if (ck.secure || ck.sameSite == "no_restriction" || ck.partitioned || prefixed) sb.append("; Secure")
        if (ck.httpOnly) sb.append("; HttpOnly")
        when (ck.sameSite) {
            "lax" -> sb.append("; SameSite=Lax")
            "strict" -> sb.append("; SameSite=Strict")
            "no_restriction" -> sb.append("; SameSite=None")
        }
        if (ck.partitioned) sb.append("; Partitioned")
        return sb.toString()
    }

    fun toJsonObject(c: Ck): JSONObject = JSONObject().apply {
        put("domain", c.domain)
        if (c.expires > 0) put("expirationDate", c.expires)
        put("hostOnly", c.hostOnly)
        put("httpOnly", c.httpOnly)
        put("name", c.name)
        put("path", c.path)
        put("sameSite", c.sameSite.ifEmpty { "unspecified" })
        put("secure", c.secure)
        put("session", c.expires <= 0)
        put("storeId", JSONObject.NULL)
        put("value", c.value)
        if (c.partitioned) put("partitioned", true)
    }

    fun toJson(list: List<Ck>): String = JSONArray().apply { list.forEach { put(toJsonObject(it)) } }.toString()

    fun fromJsonObject(o: JSONObject): Ck? {
        val name = o.optString("name")
        val domain = o.optString("domain")
        if (name.isEmpty() || domain.isEmpty()) return null
        val hostOnly = if (o.has("hostOnly")) o.optBoolean("hostOnly") else !domain.startsWith(".")
        val same = when (o.optString("sameSite").lowercase(Locale.US)) {
            "lax" -> "lax"
            "strict" -> "strict"
            "no_restriction", "none" -> "no_restriction"
            else -> ""
        }
        return Ck(
            name, o.optString("value"), domain, o.optString("path", "/").ifEmpty { "/" },
            if (o.optBoolean("session", false)) 0 else o.optDouble("expirationDate", 0.0).toLong(),
            o.optBoolean("secure"), o.optBoolean("httpOnly"), same, hostOnly, o.optBoolean("partitioned")
        )
    }

    fun fromJson(text: String): List<Ck> {
        val arr = JSONArray(text)
        val out = ArrayList<Ck>(arr.length())
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { o -> fromJsonObject(o)?.let { out.add(it) } }
        return out
    }

    fun toNetscape(list: List<Ck>): String {
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        for (c in list) {
            if (c.httpOnly) sb.append("#HttpOnly_")
            sb.append(c.domain).append('\t').append(if (c.hostOnly) "FALSE" else "TRUE").append('\t')
                .append(c.path).append('\t').append(if (c.secure) "TRUE" else "FALSE").append('\t')
                .append(c.expires).append('\t').append(c.name).append('\t').append(c.value).append('\n')
        }
        return sb.toString()
    }

    private fun fromNetscape(text: String): List<Ck> {
        val out = ArrayList<Ck>()
        for (raw in text.lines()) {
            var line = raw.trimEnd('\r')
            var httpOnly = false
            if (line.startsWith("#HttpOnly_")) {
                httpOnly = true
                line = line.substring(10)
            } else if (line.startsWith("#") || line.isBlank()) continue
            val f = line.split('\t')
            if (f.size < 7) continue
            out.add(
                Ck(
                    f[5], f[6], f[0], f[2].ifEmpty { "/" }, f[4].toLongOrNull() ?: 0,
                    f[3].equals("TRUE", true), httpOnly, "", !f[1].equals("TRUE", true)
                )
            )
        }
        return out
    }

    /**
     * Detects the format. [defaultHost] is used for a bare `a=b; c=d` header,
     * which carries no domain. Throws IllegalArgumentException when nothing parses.
     */
    fun parseAny(text: String, defaultHost: String): List<Ck> {
        val t = text.trim()
        if (t.startsWith("[")) return fromJson(t)
        if (t.startsWith("{")) {
            val o = JSONObject(t)
            o.optJSONArray("cookies")?.let { return fromJson(it.toString()) }
            return listOfNotNull(fromJsonObject(o))
        }
        if (t.contains('\t')) return fromNetscape(t)
        require(defaultHost.isNotEmpty()) { "Teks cookie tanpa domain; buka situsnya dulu atau pakai format JSON." }
        val out = ArrayList<Ck>()
        for (p in t.removePrefix("Cookie:").split(';')) {
            val i = p.indexOf('=')
            if (i > 0) out.add(Ck(p.substring(0, i).trim(), p.substring(i + 1).trim(), defaultHost, secure = true, hostOnly = true))
        }
        require(out.isNotEmpty()) { "Format cookie tidak dikenali." }
        return out
    }
}

/** What the cookie editor needs from a profile's cookie jar. */
interface CookieSource {
    fun list(extraUrl: String? = null): List<Ck>
    fun delete(ck: Ck)
    fun setAll(list: List<Ck>)
    fun deleteAll(done: () -> Unit)
    fun applyPending()
    fun snapshot(extraUrl: String? = null)
    fun flush()

    /**
     * Reads the cookies as [list] does, saves them as the snapshot, and hands them to [done] on
     * the main thread. [done] may run before this returns, or later when there is a lot to read.
     */
    fun load(extraUrl: String? = null, done: (List<Ck>) -> Unit) {
        val all = list(extraUrl)
        snapshot(extraUrl)
        done(all)
    }
}

/** Opens the cookie jar of a profile, or returns null when this device's WebView cannot keep separate profiles. */
object CookieSources {
    @Volatile
    var open: (Context, Long) -> CookieSource? = { ctx, pid ->
        Storage.settle()
        val ok = try {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        } catch (_: RuntimeException) {
            false
        }
        try {
            if (ok) CookieStore(ctx, pid) else null
        } catch (_: RuntimeException) {
            // WebView is missing or being updated right now.
            null
        }
    }
}

/** The CookieManager calls the app relies on. Host tests supply their own engine in place of WebView. */
interface CookieEngine {
    /** One line per cookie that [url] would receive, with its attributes; null if this WebView cannot report attributes. */
    fun info(url: String): List<String>?
    /** `name=value; name=value` for [url], without attributes. */
    fun plain(url: String): String?
    fun set(url: String, setCookie: String)
    fun removeAll(done: () -> Unit)
    fun flush()
}

class WebViewCookies(val cm: CookieManager) : CookieEngine {
    private val rich = WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO)
    override fun info(url: String): List<String>? = if (rich) CookieManagerCompat.getCookieInfo(cm, url) else null
    override fun plain(url: String): String? = cm.getCookie(url)
    override fun set(url: String, setCookie: String) = cm.setCookie(url, setCookie)
    override fun removeAll(done: () -> Unit) = cm.removeAllCookies { done() }
    override fun flush() = cm.flush()
}

/** Reads and writes the cookies of one WebView profile. Main thread only. */
class CookieStore(
    ctx: Context,
    private val pid: Long,
    private val engine: CookieEngine = WebViewCookies(ProfileStore.getInstance().getOrCreateProfile(webName(pid)).cookieManager),
) : CookieSource {
    private val db = Db.get(ctx)
    /** The cookie jar itself, for code that sends requests on the profile's behalf. */
    val jar: CookieEngine get() = engine
    /** The WebView cookie manager behind this store, for per-WebView settings. */
    val cm: CookieManager? get() = (engine as? WebViewCookies)?.cm

    private fun read(url: String, host: String, into: LinkedHashMap<String, Ck>) {
        val lines = engine.info(url)
        if (lines != null) {
            for (line in lines) {
                CookieText.fromSetCookie(line, host)?.let { into.putIfAbsent(it.key + "\n" + it.hostOnly, it) }
            }
        } else {
            // Old WebView: only name=value is available.
            val all = engine.plain(url) ?: return
            for (p in all.split(';')) {
                val i = p.indexOf('=')
                if (i > 0) Ck(p.substring(0, i).trim(), p.substring(i + 1).trim(), host, hostOnly = true).let { into.putIfAbsent(it.key, it) }
            }
        }
    }

    /** All cookies visible to the hosts this profile has used, plus [extraUrl]. */
    override fun list(extraUrl: String?): List<Ck> {
        val out = LinkedHashMap<String, Ck>()
        if (!extraUrl.isNullOrEmpty() && extraUrl.startsWith("http")) {
            hostOf(extraUrl)?.let { read(extraUrl, it, out) }
        }
        for (h in db.hosts(pid)) readMark(h, out)
        return out.values.sortedWith(compareBy({ it.site }, { it.host }, { it.name }))
    }

    /** Reads the cookies behind one remembered entry: a host, or "host<TAB>/path" for cookies only sent below a path. */
    private fun readMark(h: String, out: LinkedHashMap<String, Ck>) {
        val tab = h.indexOf('\t')
        if (tab < 0) read("https://$h/", h, out) else read("https://" + h.substring(0, tab) + h.substring(tab + 1), h.substring(0, tab), out)
    }

    fun set(ck: Ck) {
        engine.set("https://${ck.host}${ck.path.ifEmpty { "/" }}", CookieText.toSetCookie(ck))
    }

    /**
     * Records what is needed to find this page's cookies again later: its host,
     * and the path of any cookie that is not sent to the site root.
     */
    fun note(url: String) {
        val host = hostOf(url) ?: return
        if (!url.startsWith("http")) return
        val found = LinkedHashMap<String, Ck>()
        read(url, host, found)
        val marks = HashSet<String>()
        marks.add(host)
        for (c in found.values) {
            marks.add(c.host)
            if (c.path.length > 1) marks.add(c.host + "\t" + c.path)
        }
        if (engine.info(url) == null) {
            // An old WebView does not tell a cookie's path. If this page gets cookies the
            // site root does not, remember the page's own path so they can be found again.
            fun names(u: String) = engine.plain(u).orEmpty().split(';').map { it.substringBefore('=').trim() }.toSet()
            val path = android.net.Uri.parse(url).path.orEmpty()
            if (path.length > 1 && (names(url) - names("https://$host/")).isNotEmpty()) marks.add(host + "\t" + path)
        }
        db.addHosts(pid, marks)
    }

    override fun delete(ck: Ck) {
        engine.set("https://${ck.host}${ck.path.ifEmpty { "/" }}", CookieText.toSetCookie(ck, delete = true))
    }

    override fun setAll(list: List<Ck>) {
        val marks = HashSet<String>()
        for (c in list) {
            marks.add(c.host)
            if (c.path.length > 1) marks.add(c.host + "\t" + c.path)
        }
        db.addHosts(pid, marks)
        list.forEach { set(it) }
        engine.flush()
    }

    override fun deleteAll(done: () -> Unit) {
        engine.removeAll {
            engine.flush()
            done()
        }
    }

    /** Writes imported cookies that are still waiting in the database into the WebView profile. */
    override fun applyPending() {
        val jar = db.jar(pid) ?: return
        if (!jar.second) return
        val cookies = try {
            CookieText.fromJson(jar.first)
        } catch (_: org.json.JSONException) {
            // Text from a restored database that is not a cookie list. The profile opens without it.
            emptyList()
        }
        setAll(cookies)
        db.setJar(pid, jar.first, false)
    }

    /** Saves the current cookies to the database so a backup never has to load this profile. */
    override fun flush() = engine.flush()

    override fun snapshot(extraUrl: String?) {
        running.remove(pid)
        engine.flush()
        try {
            db.setJar(pid, CookieText.toJson(list(extraUrl)), false)
        } finally {
            settled()
        }
    }

    /**
     * The same snapshot, without holding up the screen. Each remembered host costs
     * one cookie lookup, and a profile used for months remembers thousands of hosts
     * (every address a page loads from counts). Doing all of them while the app is
     * being put in the background would freeze it long enough for Android to offer
     * to close it. So this does what fits in [FIRST_SLICE_MS] now, which is the
     * whole job for an ordinary profile, and the rest in short slices afterwards.
     *
     * Until the last slice the database keeps the previous snapshot. Anything that
     * reads snapshots does so inside [whenIdle].
     */
    fun snapshotSoon(extraUrl: String? = null) = load(extraUrl) {}

    /** The cookie list for the editor, read the same way: at once when small, in slices when not. */
    override fun load(extraUrl: String?, done: (List<Ck>) -> Unit) {
        engine.flush()
        val job = Job(db.hosts(pid).iterator(), done)
        if (!extraUrl.isNullOrEmpty() && extraUrl.startsWith("http")) hostOf(extraUrl)?.let { read(extraUrl, it, job.out) }
        running[pid] = job
        slice(job, FIRST_SLICE_MS)
    }

    private inner class Job(val marks: Iterator<String>, val then: (List<Ck>) -> Unit, val out: LinkedHashMap<String, Ck> = LinkedHashMap()) {
        fun finish() {
            while (marks.hasNext()) readMark(marks.next(), out)
            done()
        }

        fun done() {
            running.remove(pid, this)
            try {
                // The profile may have been deleted while its snapshot was still being read.
                if (db.profile(pid) == null) return
                val all = out.values.sortedWith(compareBy({ it.site }, { it.host }, { it.name }))
                try {
                    db.setJar(pid, CookieText.toJson(all), false)
                } catch (_: android.database.sqlite.SQLiteException) {
                    // Storage is full or failing; the previous snapshot stays.
                }
                then(all)
            } finally {
                settled()
            }
        }
    }

    private fun slice(job: Job, budgetMs: Long) {
        // Replaced by a newer snapshot, or completed by finishPending.
        if (running[pid] !== job) return
        val until = clock() + budgetMs
        try {
            while (job.marks.hasNext()) {
                readMark(job.marks.next(), job.out)
                if (clock() >= until) break
            }
        } catch (_: RuntimeException) {
            // WebView went away under the read (updated, disabled, or the profile's data was removed).
            // The previous snapshot stays; nothing waits on this one any longer.
            running.remove(pid, job)
            settled()
            return
        }
        if (job.marks.hasNext()) later { slice(job, SLICE_MS) } else job.done()
    }

    companion object {
        /** Time on the main thread a snapshot may take at once, and per later slice. */
        const val FIRST_SLICE_MS = 40L
        const val SLICE_MS = 8L

        private val running = HashMap<Long, CookieStore.Job>()
        private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

        /** Milliseconds; replaced in tests. */
        @Volatile
        var clock: () -> Long = { android.os.SystemClock.uptimeMillis() }

        /** Runs the next slice after whatever the main thread has waiting; replaced in tests. */
        @Volatile
        var later: (() -> Unit) -> Unit = { main.post(it) }

        /** Snapshots still being written in slices. */
        val pending: Int get() = running.size

        private val waiting = ArrayList<() -> Unit>()

        /**
         * Runs [then] on the main thread once no snapshot is being written: now if none is, otherwise
         * after the last slice. Duplicating a profile and making a backup read snapshots from the
         * database, and must not get the one from before the profile's last session.
         */
        fun whenIdle(then: () -> Unit) {
            if (running.isEmpty()) then() else waiting.add(then)
        }

        /** Stops reading the cookies of a profile that is being deleted. */
        fun cancel(pid: Long) {
            if (running.remove(pid) != null) settled()
        }

        private fun settled() {
            if (running.isNotEmpty() || waiting.isEmpty()) return
            val ready = ArrayList(waiting)
            waiting.clear()
            for (w in ready) w()
        }

        /** Completes every snapshot still in progress at once, however long it takes. For tests and shutdown paths only. */
        fun finishPending() {
            for (job in running.values.toList()) job.finish()
        }

        fun hostOf(url: String): String? = try {
            android.net.Uri.parse(url).host?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }
}
