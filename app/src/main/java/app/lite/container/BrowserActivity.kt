package app.lite.container

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.text.Editable
import android.text.TextWatcher
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.webkit.ProfileStore
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

/**
 * Shows one profile, with any number of tabs that share the profile's cookies,
 * storage and proxy.
 *
 * WebViews exist only while this activity does, so however many profiles are
 * stored, only the open one costs rendering memory. Within the profile, the
 * visible tab plus the [LIVE_BACKGROUND_TABS] most recently used ones keep a
 * WebView; older tabs are reduced to their address and reload when reopened.
 *
 * WebView's proxy override is process-wide, which is why a single profile is
 * live at a time: its traffic goes to the Rust forwarder on 127.0.0.1, and the
 * forwarder chains to the profile's own proxy.
 */
class BrowserActivity : Activity() {
    private class Tab(var url: String, var title: String = "", var web: WebView? = null, var lastUsed: Long = 0, /** Shown as a desktop site. */ var desktop: Boolean = false)

    private lateinit var profile: Profile
    private lateinit var db: Db
    private lateinit var frame: FrameLayout
    private lateinit var urlBar: EditText
    private lateinit var progress: ProgressBar
    private lateinit var tabCount: TextView
    private lateinit var star: ImageView
    private val tabs = ArrayList<Tab>()
    private var current = -1
    private val web: WebView? get() = tabs.getOrNull(current)?.web
    private var store: CookieStore? = null
    private var ready = false
    /** Time zone shown to pages of this profile; "" leaves the device's. Set before the first tab is made. */
    private var zone = ""
    private var port = -1
    private var destroyed = false
    private val seenHosts: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val savedHosts = HashSet<String>()
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private lateinit var findBar: LinearLayout
    private lateinit var findField: EditText
    private lateinit var findCount: TextView
    private var fullscreen: View? = null
    private var fullscreenDone: WebChromeClient.CustomViewCallback? = null
    /** When WebView's page process last died, to stop reloading a page that keeps killing it. */
    private val rendererDeaths = ArrayList<Long>()

    private val home get() = Bulk.home(profile.home).ifBlank { Db.DEFAULT_HOME }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        open.incrementAndGet()
        // A cache that is about to be used must not be in the middle of being deleted.
        Storage.settle()
        styleWindow()
        db = Db.get(this)
        val p = db.profile(intent.getLongExtra("id", -1))
        if (p == null) {
            finish()
            return
        }
        profile = p
        buildUi()
        val supported = try {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)
        } catch (_: RuntimeException) {
            false
        }
        if (!supported) {
            fail("WebView perlu diperbarui", "Android System WebView di perangkat ini terlalu lama untuk profil terpisah. Perbarui lewat Play Store, lalu coba lagi.")
            return
        }
        try {
            db.touch(profile.id)
        } catch (_: android.database.sqlite.SQLiteException) {
            // Only the "last used" time is lost.
        }
        owner = this
        val direct = Executor { it.run() }
        if (profile.activeProxy.isBlank()) {
            ProxyController.getInstance().clearProxyOverride(direct) { findZone { startWeb() } }
        } else {
            port = Native.start(profile.activeProxy)
            if (port == Native.NO_LIBRARY) {
                fail("Aplikasi tidak lengkap", Native.MISSING)
                return
            }
            if (port <= 0) {
                fail("Proxy tidak valid", "Edit profil ini dan periksa alamat proxynya.")
                return
            }
            // Without removeImplicitRules, addresses of the phone itself and of the local network would skip the proxy.
            val cfg = ProxyConfig.Builder().addProxyRule("http://${Native.host}:$port").removeImplicitRules().build()
            ProxyController.getInstance().setProxyOverride(cfg, direct) { findZone { startWeb() } }
        }
    }

    private fun fail(title: String, msg: String) {
        val sheet = Sheet(this, title, msg).action("Tutup") { finish() }
        sheet.dialog.setCancelable(false)
        sheet.show()
    }

    /** Green shield: traffic goes through the profile's proxy. Orange: proxy switched off. Grey: no proxy set. */
    /** The colour of the menu button: orange while the profile has a proxy that is not in use. */
    private fun proxyColor() = if (profile.proxy.isNotBlank() && profile.activeProxy.isBlank()) pal.orange else pal.tint

    private fun proxyLabel() = when {
        profile.activeProxy.isNotBlank() -> "Proxy: aktif"
        profile.proxy.isNotBlank() -> "Proxy: mati"
        else -> "Proxy: tidak ada"
    }

    private fun buildUi() {
        val p = pal
        urlBar = EditText(this).apply {
            hint = "Cari atau ketik alamat"
            textSize = Type.Callout.sp
            setTextColor(p.label)
            setHintTextColor(p.label3)
            background = null
            isSingleLine = true
            setSelectAllOnFocus(true)
            setPadding(dp(6), dp(9), dp(8), dp(9))
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setOnEditorActionListener { v, action, ev ->
                if (action == EditorInfo.IME_ACTION_GO || ev?.keyCode == KeyEvent.KEYCODE_ENTER) {
                    go(v.text.toString())
                    true
                } else false
            }
        }
        val capsule = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(p.fill, dpf(12f))
            setPadding(dp(10), 0, 0, 0)
            addView(ImageView(context).apply { setImageDrawable(Icon(Glyph.Shield, proxyColor(), 2.1f)) }, LinearLayout.LayoutParams(dp(18), dp(18)))
            addView(urlBar, LinearLayout.LayoutParams(0, -2, 1f))
            // Empties the address in one tap. Shown only while the address is being edited and there is something to empty.
            val clear = ImageView(context).apply {
                setImageDrawable(Icon(Glyph.Close, p.label2, 2.1f))
                contentDescription = "Hapus alamat"
                setPadding(dp(9), dp(9), dp(9), dp(9))
                visibility = View.GONE
                setOnClickListener {
                    urlBar.setText("")
                    urlBar.requestFocus()
                    (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(urlBar, 0)
                }
            }
            addView(clear, LinearLayout.LayoutParams(dp(36), dp(36)))
            fun settle() {
                clear.visibility = if (urlBar.hasFocus() && urlBar.text.isNotEmpty()) View.VISIBLE else View.GONE
            }
            urlBar.setOnFocusChangeListener { _, _ -> settle() }
            urlBar.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) = settle()
            })
        }
        star = iconButton(Glyph.Star, description = "Bookmark") { bookmarkSheet() }
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(p.bg)
            setPadding(dp(4), dp(4), dp(4), dp(6))
            addView(iconButton(Glyph.Close, description = "Tutup profil") { finish() })
            addView(capsule, LinearLayout.LayoutParams(0, -2, 1f))
            addView(star)
            addView(iconButton(Glyph.Reload, description = "Muat ulang") { web?.reload() }.apply {
                (layoutParams as LinearLayout.LayoutParams).marginStart = -dp(6)
            })
        }
        findField = EditText(this).apply {
            hint = "Cari di halaman"
            textSize = Type.Callout.sp
            setTextColor(p.label)
            setHintTextColor(p.label3)
            background = rounded(p.fill, dpf(12f))
            isSingleLine = true
            setPadding(dp(12), dp(9), dp(12), dp(9))
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val q = s?.toString().orEmpty()
                    if (q.isEmpty()) {
                        web?.clearMatches()
                        findCount.text = ""
                    } else web?.findAllAsync(q)
                }
            })
            setOnEditorActionListener { _, _, _ ->
                web?.findNext(true)
                true
            }
        }
        findCount = text("", Type.Footnote, p.label2, 1).apply { setPadding(dp(10), 0, dp(2), 0) }
        findBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(p.bg)
            setPadding(dp(12), 0, dp(4), dp(6))
            visibility = View.GONE
            addView(findField, LinearLayout.LayoutParams(0, -2, 1f))
            addView(findCount)
            addView(iconButton(Glyph.Back, description = "Hasil sebelumnya") { web?.findNext(false) })
            addView(iconButton(Glyph.Forward, description = "Hasil berikutnya") { web?.findNext(true) })
            addView(iconButton(Glyph.Close, p.label2, "Tutup pencarian") { closeFind() })
        }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(p.tint)
            progressBackgroundTintList = ColorStateList.valueOf(0)
            visibility = View.INVISIBLE
        }
        frame = FrameLayout(this)
        // Tab button: a rounded square showing the number of tabs.
        tabCount = text("1", Type.Caption, p.tint).apply {
            gravity = Gravity.CENTER
            background = rounded(0, dpf(6f), p.tint, dp(2))
        }
        val tabButton = FrameLayout(this).apply {
            background = pressable(null, dpf(22f))
            contentDescription = "Tab"
            addView(tabCount, FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER))
            setOnClickListener { tabSheet() }
        }
        fun slot(v: View) = FrameLayout(this).apply {
            addView(v, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
        }
        val bottom = LinearLayout(this).apply {
            setBackgroundColor(p.bg)
            addView(slot(iconButton(Glyph.Back, description = "Mundur") { web?.takeIf { it.canGoBack() }?.goBack() }))
            addView(slot(iconButton(Glyph.Forward, description = "Maju") { web?.goForward() }))
            addView(slot(tabButton))
            addView(slot(iconButton(Glyph.Cookie, description = "Cookie situs ini") { openCookies() }))
            addView(slot(iconButton(Glyph.Key, description = "Kode 2FA") { TwoFactor.show(this@BrowserActivity, profile.id, codeFiles) }))
            // The proxy lives in this menu now. A proxy that is switched off still shows here, in orange.
            addView(slot(iconButton(Glyph.More, proxyColor(), "Lainnya") { moreMenu() }))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(p.bg)
            addView(top, LinearLayout.LayoutParams(-1, -2))
            addView(findBar, LinearLayout.LayoutParams(-1, -2))
            addView(FrameLayout(context).apply {
                addView(hairline(), FrameLayout.LayoutParams(-1, maxOf(1, dp(1) / 2), Gravity.BOTTOM))
                addView(progress, FrameLayout.LayoutParams(-1, dp(2), Gravity.BOTTOM))
            }, LinearLayout.LayoutParams(-1, dp(2)))
            addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(hairline())
            addView(bottom, LinearLayout.LayoutParams(-1, dp(50)))
        })
    }

    /** Runs once the proxy route is in place: prepares the profile and opens the first tab. */
    /**
     * Settles which time zone pages of this profile are shown, then runs [then] on the main thread.
     * A zone already known is used at once and checked again in the background for the next time.
     * An unknown one is asked for through the proxy first, so that even the first page sees it.
     * A profile without a proxy goes out through whatever the phone is on, a VPN for example,
     * and that can be somewhere else every time: its zone is asked for on every open and never kept.
     */
    private fun findZone(then: () -> Unit) {
        val proxy = profile.activeProxy
        if (!profile.tzOn) {
            then()
            return
        }
        if (proxy.isBlank()) {
            kotlin.concurrent.thread {
                val found = Web.zoneOf(Native.check("", ZONE_TIMEOUT_MS))
                frame.post {
                    if (destroyed) return@post
                    zone = found
                    if (found.isEmpty()) toast("Zona waktu jaringan tidak terbaca. Halaman memakai jam ponsel.")
                    then()
                }
            }
            return
        }
        val known = Web.zone(profile.tz)
        zone = known
        if (known.isNotEmpty()) then()
        val id = profile.id
        kotlin.concurrent.thread {
            val found = Web.zoneOf(Native.check(proxy, ZONE_TIMEOUT_MS))
            if (found.isNotEmpty() && found != known) db.setTz(id, found)
            frame.post {
                if (destroyed) return@post
                if (known.isEmpty()) {
                    zone = found
                    if (found.isEmpty()) toast("Zona waktu proxy tidak terbaca. Halaman memakai jam ponsel.")
                    then()
                } else if (found.isNotEmpty() && found != known) {
                    toast("Lokasi proxy berubah ke $found. Berlaku saat profil dibuka lagi.")
                }
            }
        }
    }

    /** The script every page of this profile starts with, or null when the profile needs none. */
    private fun guard(): String? = Web.guardScript(this, profile.fpSeed, profile.activeProxy.isNotBlank(), zone, profile.fpOn)

    private fun startWeb() {
        if (destroyed || ready) return
        try {
            ProfileStore.getInstance().getOrCreateProfile(profile.webName)
            val cookies = CookieStore(this, profile.id)
            cookies.applyPending()
            cookies.cm?.setAcceptCookie(true)
            store = cookies
        } catch (e: RuntimeException) {
            fail("WebView tidak bisa dibuka", "Android System WebView sedang diperbarui atau dinonaktifkan. Coba lagi sebentar lagi.\n\n${e.message.orEmpty().take(200)}")
            return
        }
        savedHosts.addAll(db.hosts(profile.id))
        ready = true
        Downloads.onFinish = { d ->
            if (d.pid == profile.id && !destroyed) toast(
                when (d.state) {
                    Download.State.Done -> "Unduhan selesai: ${d.name}"
                    Download.State.Failed -> "Unduhan gagal: ${d.error}"
                    else -> "Unduhan dibatalkan"
                }
            )
        }
        // Reopen the tabs from last time. Only the one on screen loads now; the rest load when selected.
        val (saved, active) = db.tabs(profile.id)
        if (saved.isEmpty()) {
            newTab(home)
        } else {
            saved.take(MAX_TABS).forEach { tabs.add(Tab(it.url, it.title, desktop = it.desktop)) }
            select(active.coerceIn(0, tabs.size - 1))
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWeb(tab: Tab): WebView {
        val w = WebView(this)
        // Must come before any other call on the WebView.
        WebViewCompat.setProfile(w, profile.webName)
        store?.cm?.setAcceptThirdPartyCookies(w, true)
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            builtInZoomControls = true
            displayZoomControls = false
            loadWithOverviewMode = true
            useWideViewPort = true
            // Pages come from the web only; nothing on the device is readable through a tab.
            allowFileAccess = false
            allowContentAccess = false
            // Links that ask for a new window open as a new tab.
            setSupportMultipleWindows(true)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) {
                androidx.webkit.WebSettingsCompat.setSafeBrowsingEnabled(this, false)
            }
        }
        applyDesktop(w, tab.desktop)
        // Blob downloads: pages hand their bytes to the bridge, and the hook keeps blobs that pages revoke early.
        w.addJavascriptInterface(Downloads.Bridge(this), Downloads.BRIDGE)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(w, Downloads.HOOK_JS, setOf("*"))
            // No WebRTC behind a proxy, the proxy's clock, and the profile's own fingerprint.
            guard()?.let { WebViewCompat.addDocumentStartJavaScript(w, it, setOf("*")) }
        }
        w.setFindListener { activeMatch, count, done ->
            if (done && isCurrent(tab)) findCount.text = if (count == 0) "0" else "${activeMatch + 1}/$count"
        }
        w.setOnLongClickListener { longPress(w) }
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                // Remember every host so the cookie editor can enumerate its cookies.
                // A page can ask for any number of made-up host names; a session remembers only so many.
                if (seenHosts.size < MAX_SEEN_HOSTS) request.url.host?.let { seenHosts.add(it.lowercase()) }
                return null
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                // WebView's page process crashed or was killed for memory. Unless this is handled, Android ends the app.
                frame.post { rendererGone() }
                return true
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                // On a WebView without document-start scripts this is the earliest point available.
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    guard()?.let { view.evaluateJavascript(it, null) }
                }
                tab.url = url
                if (isCurrent(tab)) {
                    if (!urlBar.hasFocus()) urlBar.setText(shown(url))
                    showStar()
                }
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                if (tab.desktop) view.evaluateJavascript(Desktop.VIEWPORT_JS, null)
            }

            override fun onPageFinished(view: WebView, url: String) {
                tab.url = url
                if (tab.desktop) view.evaluateJavascript(Desktop.VIEWPORT_JS, null)
                // Remember where this page's cookies live so the cookie editor and the backup find them.
                store?.note(url)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme ?: return false
                // Other apps would not use this profile's proxy, so nothing is handed off.
                return scheme != "http" && scheme != "https" && scheme != "about" && scheme != "data" && scheme != "blob"
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, p: Int) {
                if (isCurrent(tab)) showProgress(p)
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                tab.title = title ?: ""
            }

            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                // Only a tap may open a tab; scripted pop-ups are dropped.
                if (!isUserGesture || destroyed || tabs.size >= MAX_TABS) return false
                // A page opened from this one looks like this one.
                val child = Tab("", desktop = tab.desktop)
                child.web = try {
                    createWeb(child)
                } catch (_: RuntimeException) {
                    return false
                }
                tabs.add(child)
                select(tabs.size - 1)
                (resultMsg.obj as WebView.WebViewTransport).webView = child.web
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView) {
                val i = tabs.indexOf(tab)
                if (i >= 0) closeTab(i)
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (fullscreen != null) {
                    callback.onCustomViewHidden()
                    return
                }
                fullscreen = view
                fullscreenDone = callback
                view.setBackgroundColor(0xFF000000.toInt())
                (window.decorView as FrameLayout).addView(view, FrameLayout.LayoutParams(-1, -1))
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            }

            override fun onHideCustomView() = exitFullscreen()

            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = cb
                return try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(params.createIntent(), REQ_FILE)
                    true
                } catch (_: Exception) {
                    fileCallback = null
                    false
                }
            }
        }
        w.setDownloadListener { url, userAgent, disposition, mime, length ->
            askDownload(tab, url, userAgent, disposition, mime, length)
        }
        return w
    }

    /** A video that asked for the whole screen gives it back. */
    private fun exitFullscreen() {
        val v = fullscreen ?: return
        fullscreen = null
        (window.decorView as FrameLayout).removeView(v)
        fullscreenDone?.onCustomViewHidden()
        fullscreenDone = null
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = 0
        styleWindow()
    }

    // ---- downloads ----------------------------------------------------------------------

    /** An export of 2FA keys waiting for the user to say where it goes, and what to do with a file picked for import. */
    private var codesOut: ByteArray? = null
    private var codesIn: ((ByteArray) -> Unit)? = null
    private val codeFiles = object : TwoFactor.Files {
        override fun save(name: String, bytes: ByteArray) {
            codesOut = bytes
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip").putExtra(Intent.EXTRA_TITLE, name), REQ_CODES_SAVE)
            } catch (_: android.content.ActivityNotFoundException) {
                codesOut = null
                toast("Tidak ada aplikasi pemilih berkas di perangkat ini.")
            }
        }

        override fun open(got: (ByteArray) -> Unit) {
            codesIn = got
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_CODES_OPEN)
            } catch (_: android.content.ActivityNotFoundException) {
                codesIn = null
                toast("Tidak ada aplikasi pemilih berkas di perangkat ini.")
            }
        }
    }

    /** Refreshes the folder line of the download question that is open, after the folder changed. */
    private var onFolder: (() -> Unit)? = null

    private fun askDownload(tab: Tab, url: String, userAgent: String?, disposition: String?, mime: String?, length: Long) {
        if (destroyed) return
        val w = tab.web ?: return
        val referer = w.url
        val ua = userAgent ?: w.settings.userAgentString
        val web = url.startsWith("http://") || url.startsWith("https://")
        val guessed = Downloads.fileName(url, disposition, mime)
        if (url.startsWith("blob:")) {
            // The page may have named the file itself (<a download="...">). That name is asked for
            // before the question is shown, so what the user agrees to is what gets saved.
            w.evaluateJavascript(Downloads.blobNameScript(url)) { answer ->
                val given = Downloads.clean((try { org.json.JSONTokener(answer ?: "").nextValue() } catch (_: org.json.JSONException) { null }) as? String ?: "")
                confirmDownload(tab, url, ua, referer, disposition, mime, length, given.ifBlank { guessed }, web)
            }
        } else confirmDownload(tab, url, ua, referer, disposition, mime, length, guessed, web)
    }

    private fun confirmDownload(tab: Tab, url: String, ua: String?, referer: String?, disposition: String?, mime: String?, length: Long, name: String, web: Boolean) {
        if (destroyed) return
        val w = tab.web ?: return
        // A link that opened a tab only to download leaves that tab empty; close it.
        if (web && tabs.size > 1 && w.copyBackForwardList().size == 0) {
            val i = tabs.indexOf(tab)
            if (i >= 0) closeTab(i)
        }
        val route = if (profile.activeProxy.isNotBlank()) "lewat proxy profil" else "tanpa proxy"
        val details = listOfNotNull(
            if (web) CookieStore.hostOf(url) else referer?.let { CookieStore.hostOf(it) },
            Downloads.size(length).takeIf { length > 0 },
            route,
        ).joinToString("  ·  ")
        val nameField = field("Nama berkas", name)
        val folder = text("", Type.Body, pal.tint).apply { setPadding(dp(4), dp(12), dp(4), dp(2)) }
        val showFolder = { folder.text = "Simpan ke: ${Downloads.place(this)}" }
        showFolder()
        onFolder = showFolder
        folder.setOnClickListener { chooseFolder() }
        Sheet(this, "Unduh berkas?", details).add(caption("Nama berkas"), 4).add(nameField, 0).add(folder, 0).action("Unduh") {
            val chosen = Downloads.named(nameField.text.toString(), name)
            // Only a name the user changed is forced; otherwise the server may still give a better one.
            val fixed = chosen.takeIf { it != name }
            when {
                web -> {
                    // A site can refuse the app's own request for a file it serves to its page. The page then fetches it.
                    val viaPage: (Download, String) -> Boolean = { _, token ->
                        val page = tab.web
                        if (destroyed || page == null) false else {
                            page.evaluateJavascript(Downloads.pageScript(url, token), null)
                            true
                        }
                    }
                    val page = tab.web
                    if (page == null) Downloads.start(this, profile.id, url, port, ua, referer, disposition, mime, store?.jar, name = fixed)
                    else page.evaluateJavascript(Downloads.postedScript(url)) { posted ->
                        if (destroyed) return@evaluateJavascript
                        val still = tab.web
                        if (posted == "true" && still != null) {
                            // The file is the answer to a form the page sent with POST; asking for it with GET would get another answer.
                            val (token, _) = Downloads.expect(profile.id, chosen)
                            still.evaluateJavascript(Downloads.pageScript(url, token), null)
                        } else Downloads.start(this, profile.id, url, port, ua, referer, disposition, mime, store?.jar, viaPage, fixed)
                    }
                }
                url.startsWith("data:") -> Downloads.saveData(this, profile.id, url, fixed)
                url.startsWith("blob:") && tab.web != null -> {
                    val (token, _) = Downloads.expect(profile.id, chosen)
                    tab.web?.evaluateJavascript(Downloads.blobScript(url, token), null)
                }
                else -> {
                    toast("Tautan ini tidak bisa diunduh.")
                    return@action
                }
            }
            toast("Mengunduh ke ${Downloads.place(this)}")
        }.cancel().show()
    }

    /** Lets the user send downloads to another folder, or back to the usual one. The choice is remembered. */
    private fun chooseFolder() {
        val choices = arrayListOf(Choice("Pilih folder lain") {
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(TREE_FLAGS), REQ_FOLDER)
            } catch (_: android.content.ActivityNotFoundException) {
                toast("Tidak ada aplikasi pemilih folder di perangkat ini.")
            }
        })
        if (Downloads.tree(this).isNotEmpty()) choices.add(Choice("Kembali ke ${Downloads.where}") {
            Downloads.setTree(this, "")
            onFolder?.invoke()
        })
        actionSheet("Simpan unduhan ke", "Sekarang: ${Downloads.place(this)}. Pilihan ini diingat untuk unduhan berikutnya di semua profil.", choices)
    }

    private fun openDownload(d: Download) {
        val uri = d.uri ?: return
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, contentResolver.getType(uri) ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (_: Exception) {
            notice("Tidak ada aplikasi pembuka", "Berkas tersimpan sebagai ${d.name} di folder unduhan (${Downloads.place(this)}). Buka lewat aplikasi File.")
        }
    }

    private fun downloadSheet() {
        val p = pal
        // The newest ones; a sheet with thousands of rows would freeze the screen.
        val mine = Downloads.items.filter { it.pid == profile.id }.take(MAX_SHEET_ROWS)
        val sheet = Sheet(this, "Unduhan", if (mine.isEmpty()) "Belum ada unduhan di sesi ini. Berkas yang sudah diunduh ada di ${Downloads.place(this)}." else null)
        val lines = ArrayList<Pair<Download, TextView>>()
        if (mine.isNotEmpty()) {
            val group = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(p.sheetField, dpf(14f))
                clipToOutline = true
            }
            mine.forEachIndexed { i, d ->
                if (i > 0) group.addView(hairline())
                val line = text(Downloads.status(d), Type.Footnote, p.label2, 2).apply { setPadding(0, dp(3), 0, 0) }
                lines.add(d to line)
                group.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    background = pressable(null, 0f)
                    setPadding(dp(14), dp(8), dp(2), dp(8))
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(text(d.name, Type.Body, p.label, 1))
                        addView(line)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(iconButton(Glyph.Close, p.label2, "Batalkan atau hapus dari daftar") {
                        if (d.state == Download.State.Running) Downloads.cancel(d) else {
                            Downloads.items.remove(d)
                            sheet.dismiss()
                            downloadSheet()
                        }
                    })
                    setOnClickListener {
                        if (d.state == Download.State.Done) {
                            sheet.dismiss()
                            openDownload(d)
                        }
                    }
                })
            }
            sheet.add(group, 12)
            sheet.add(text("Ketuk unduhan yang selesai untuk membukanya. Unduhan berhenti kalau profil ditutup.", Type.Footnote, p.label2).apply { gravity = Gravity.CENTER }, 10)
        }
        Downloads.onChange = { for ((d, line) in lines) line.text = Downloads.status(d) }
        sheet.dialog.setOnDismissListener { Downloads.onChange = null }
        sheet.cancel("Selesai").show()
    }

    // ---- links, find in page, sharing ---------------------------------------------------------

    /** Long press on a link or picture. Anything else is left to WebView, so text selection still works. */
    private fun longPress(w: WebView): Boolean {
        val hit = w.hitTestResult
        return when (hit.type) {
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                linkMenu(hit.extra, null)
                true
            }
            WebView.HitTestResult.IMAGE_TYPE -> {
                linkMenu(null, hit.extra)
                true
            }
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                // The hit test only knows the picture; the link it sits in has to be asked for.
                val image = hit.extra
                val handler = Handler(Looper.getMainLooper()) { m ->
                    linkMenu(m.data.getString("url"), image)
                    true
                }
                w.requestFocusNodeHref(handler.obtainMessage())
                true
            }
            else -> false
        }
    }

    private fun linkMenu(link: String?, image: String?) {
        if (destroyed || (link.isNullOrEmpty() && image.isNullOrEmpty())) return
        val tab = tabs.getOrNull(current) ?: return
        val choices = ArrayList<Choice>()
        if (!link.isNullOrEmpty()) {
            if (Web.loadable(link)) choices.add(Choice("Buka di tab baru") { newTab(link) })
            choices.add(Choice("Salin tautan") { copy(link, "Tautan disalin") })
            choices.add(Choice("Unduh tautan") { askDownload(tab, link, null, null, null, -1) })
            choices.add(Choice("Bagikan tautan") { share(link) })
        }
        if (!image.isNullOrEmpty()) {
            choices.add(Choice("Unduh gambar") { askDownload(tab, image, null, null, null, -1) })
            if (Web.loadable(image)) choices.add(Choice("Buka gambar di tab baru") { newTab(image) })
        }
        actionSheet(null, (link ?: image).orEmpty().take(200), choices)
    }

    private fun copy(value: String, done: String) {
        if (value.length > MAX_HANDOFF) {
            toast("Alamat ini terlalu panjang untuk disalin.")
            return
        }
        try {
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("url", value))
            toast(done)
        } catch (_: RuntimeException) {
            toast("Tidak bisa menyalin.")
        }
    }

    private fun share(url: String) {
        if (url.isEmpty()) return
        if (url.length > MAX_HANDOFF) {
            toast("Alamat ini terlalu panjang untuk dibagikan.")
            return
        }
        try {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), null))
        } catch (_: RuntimeException) {
            toast("Tidak ada aplikasi untuk berbagi.")
        }
    }

    private fun openFind() {
        findBar.visibility = View.VISIBLE
        findField.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(findField, 0)
    }

    private fun closeFind() {
        if (findBar.visibility != View.VISIBLE) return
        findBar.visibility = View.GONE
        findField.setText("")
        web?.clearMatches()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(findField.windowToken, 0)
    }

    /** Sets the user agent (and, where WebView allows, its client hints) for mobile or desktop mode. */
    private fun applyDesktop(w: WebView, desktop: Boolean) {
        val s = w.settings
        val own = android.webkit.WebSettings.getDefaultUserAgent(this)
        val drawn = if (profile.uaRandom) RandomUa.of(profile.fpSeed, own) else null
        val ua = Desktop.effectiveUa(drawn?.ua ?: profile.ua, desktop, own)
        s.userAgentString = ua.ifEmpty { null }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            try {
                val now = androidx.webkit.WebSettingsCompat.getUserAgentMetadata(s)
                val meta = androidx.webkit.UserAgentMetadata.Builder(now).setMobile(!desktop)
                if (desktop) meta.setPlatform("Linux").setModel("")
                // The hints a page can ask for name the same phone as the user agent does.
                else if (drawn != null) meta.setModel(drawn.model).setPlatformVersion("${drawn.android}.0.0")
                androidx.webkit.WebSettingsCompat.setUserAgentMetadata(s, meta.build())
            } catch (_: RuntimeException) {
                // Client hints stay as they were; the user-agent string above still applies.
            }
        }
    }

    /**
     * Switches the tab on screen between the desktop and the mobile site. Other tabs keep their own
     * mode; what new tabs start with is set in the profile's edit sheet.
     */
    private fun setDesktop(on: Boolean) {
        val tab = tabs.getOrNull(current) ?: return
        tab.desktop = on
        tab.web?.let {
            applyDesktop(it, on)
            it.reload()
        }
        toast(if (on) "Mode desktop menyala di tab ini" else "Tab ini kembali ke tampilan seluler")
    }

    private fun isCurrent(tab: Tab) = tabs.getOrNull(current) === tab

    /** Addresses can be megabytes long (data: links); the address bar shows the start. */
    private fun shown(url: String) = if (url.length > MAX_SHOWN_URL) url.take(MAX_SHOWN_URL) + "…" else url

    /**
     * Every tab of the profile lives in the page process that just died, so all
     * their WebViews are useless. They are dropped; the tab on screen reloads now
     * and the others when selected. A page that kills the process again and
     * again is not reloaded a third time.
     */
    private fun rendererGone() {
        if (destroyed) return
        exitFullscreen()
        frame.removeAllViews()
        for (tab in tabs) {
            val w = tab.web ?: continue
            tab.web = null
            w.destroy()
        }
        val now = android.os.SystemClock.elapsedRealtime()
        rendererDeaths.removeAll { now - it > 30_000 }
        rendererDeaths.add(now)
        val tab = tabs.getOrNull(current) ?: return
        if (rendererDeaths.size >= 3) {
            rendererDeaths.clear()
            val bad = tab.url
            tab.url = ""
            tab.title = ""
            select(current)
            notice("Halaman dihentikan", "Halaman ini berulang kali membuat WebView berhenti, jadi tidak dimuat lagi.\n\n${shown(bad).take(200)}")
        } else {
            select(current)
            toast("Halaman dimuat ulang karena WebView kehabisan memori atau berhenti.")
        }
    }

    /** The system is short of memory: keep only the tab on screen alive. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (destroyed || level < TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_UI_HIDDEN) return
        for (tab in tabs) {
            if (isCurrent(tab)) continue
            val w = tab.web ?: continue
            tab.url = w.url ?: tab.url
            tab.web = null
            w.stopLoading()
            w.destroy()
        }
    }

    private fun showProgress(p: Int) {
        progress.progress = p
        progress.visibility = if (p >= 100) View.INVISIBLE else View.VISIBLE
    }

    /**
     * "Tab baru": with pages saved, asks whether to start at the start page or at one of them;
     * with none saved there is nothing to ask and the start page opens at once.
     */
    private fun newTabSheet() {
        val choices = Web.newTabChoices(home, Db.get(this).bookmarks(profile.id))
        if (choices.isEmpty()) newTab(home)
        else actionSheet("Tab baru", null, choices.map { (label, url) -> Choice(label) { newTab(url) } })
    }

    private fun newTab(url: String) {
        if (!ready) return
        if (!Web.loadable(url)) {
            toast("Alamat ini tidak bisa dibuka di sini.")
            return
        }
        if (tabs.size >= MAX_TABS) {
            toast("Paling banyak $MAX_TABS tab per profil. Tutup tab lain dulu.")
            return
        }
        tabs.add(Tab(url, desktop = profile.desktop))
        select(tabs.size - 1)
    }

    /** Brings tab [index] to the front, creating or restoring its WebView if needed. */
    private fun select(index: Int) {
        if (destroyed || index !in tabs.indices) return
        closeFind()
        web?.onPause()
        frame.removeAllViews()
        current = index
        val tab = tabs[index]
        tab.lastUsed = System.nanoTime()
        val w = tab.web ?: try {
            createWeb(tab).also {
                tab.web = it
                if (Web.loadable(tab.url)) it.loadUrl(tab.url)
            }
        } catch (e: RuntimeException) {
            // WebView itself could not start: missing, disabled, or being updated by the Play Store.
            fail("WebView tidak bisa dibuka", "Android System WebView sedang diperbarui atau dinonaktifkan. Coba lagi sebentar lagi.\n\n${e.message.orEmpty().take(200)}")
            return
        }
        frame.addView(w, FrameLayout.LayoutParams(-1, -1))
        w.onResume()
        urlBar.setText(shown(w.url ?: tab.url))
        showProgress(w.progress.takeIf { tab.url.isNotEmpty() } ?: 100)
        showTabCount()
        showStar()
        trimBackground()
    }

    private fun showTabCount() {
        tabCount.text = if (tabs.size > 99) "99" else tabs.size.toString()
    }

    /** Frees the WebViews of the least recently used background tabs; the tabs themselves stay. */
    private fun trimBackground() {
        val live = tabs.filter { it.web != null && !isCurrent(it) }.sortedBy { it.lastUsed }
        for (tab in live.dropLast(LIVE_BACKGROUND_TABS)) {
            val w = tab.web ?: continue
            tab.url = w.url ?: tab.url
            tab.web = null
            w.stopLoading()
            w.destroy()
        }
    }

    private fun closeTab(index: Int) {
        if (index !in tabs.indices) return
        val tab = tabs.removeAt(index)
        if (index == current) frame.removeAllViews()
        tab.web?.let {
            it.stopLoading()
            it.destroy()
        }
        tab.web = null
        when {
            tabs.isEmpty() -> {
                current = -1
                newTab(home)
            }
            index == current -> {
                current = -1
                select(minOf(index, tabs.size - 1))
            }
            else -> {
                if (index < current) current--
                showTabCount()
            }
        }
    }

    private fun pageUrl() = web?.url ?: tabs.getOrNull(current)?.url ?: ""

    /** The star is filled while the page on screen is bookmarked. */
    private fun showStar() {
        val saved = pageUrl().let { it.isNotEmpty() && db.findBookmark(profile.id, it) != null }
        star.setImageDrawable(Icon(Glyph.Star, pal.tint, filled = saved))
    }

    private fun addBookmark(url: String, suggested: String) {
        val title = field("Judul", suggested)
        val (row, shared) = toggleRow("Tampilkan di semua profil", true)
        Sheet(this, "Tambah bookmark", CookieStore.hostOf(url) ?: url)
            .add(caption("Judul"), 0).add(title, 0).add(row)
            .action("Simpan") {
                db.addBookmark(if (shared.isOn) 0 else profile.id, title.text.toString(), url)
                showStar()
                toast("Bookmark disimpan")
            }.cancel().show()
    }

    private fun bookmarkSheet() {
        val p = pal
        val url = pageUrl()
        val here = if (url.startsWith("http")) db.findBookmark(profile.id, url) else null
        val every = db.bookmarks(profile.id)
        // A sheet builds one row per entry, so a very long list is cut off rather than freezing the screen.
        val all = every.take(MAX_SHEET_ROWS)
        val sheet = Sheet(this, "Bookmark", if (all.isEmpty()) "Belum ada bookmark. Simpan halaman yang sering dibuka supaya bisa dibuka dari profil mana pun." else null)
        if (all.isNotEmpty()) {
            val group = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(p.sheetField, dpf(14f))
                clipToOutline = true
            }
            all.forEachIndexed { i, b ->
                if (i > 0) group.addView(hairline())
                group.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    background = pressable(null, 0f)
                    setPadding(dp(14), dp(6), dp(2), dp(6))
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(text(b.title, Type.Body, if (b.url == url) p.tint else p.label, 1))
                        addView(text((CookieStore.hostOf(b.url) ?: b.url) + if (b.shared) "" else "  ·  profil ini saja", Type.Footnote, p.label2, 1).apply { setPadding(0, dp(3), 0, 0) })
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(iconButton(Glyph.Close, p.label2, "Hapus bookmark") {
                        db.deleteBookmark(b.id)
                        sheet.dismiss()
                        showStar()
                        bookmarkSheet()
                    })
                    setOnClickListener {
                        sheet.dismiss()
                        go(b.url)
                    }
                    setOnLongClickListener {
                        sheet.dismiss()
                        newTab(b.url)
                        true
                    }
                })
            }
            sheet.add(group, 12)
            val more = every.size - all.size
            sheet.add(text("Ketuk untuk membuka, tahan untuk membuka di tab baru." + if (more > 0) "\n$more bookmark lain tidak ditampilkan; hapus yang tidak dipakai." else "", Type.Footnote, p.label2).apply { gravity = Gravity.CENTER }, 10)
        }
        when {
            here != null -> sheet.action("Hapus halaman ini dari bookmark", filled = false, color = p.red) {
                db.deleteBookmark(here.id)
                showStar()
            }
            url.startsWith("http") -> sheet.action("Tambah halaman ini") { addBookmark(url, tabs.getOrNull(current)?.title.orEmpty().ifBlank { CookieStore.hostOf(url) ?: url }) }
        }
        sheet.cancel("Selesai").show()
    }

    private fun tabSheet() {
        if (!ready) return
        val p = pal
        val sheet = Sheet(this, "Tab", "${tabs.size} tab di ${profile.name}")
        val group = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(p.sheetField, dpf(14f))
            clipToOutline = true
        }
        tabs.forEachIndexed { i, tab ->
            if (i > 0) group.addView(hairline())
            val address = tab.web?.url ?: tab.url
            val host = CookieStore.hostOf(address) ?: address
            group.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = pressable(null, 0f)
                setPadding(dp(14), dp(6), dp(2), dp(6))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(text(tab.title.ifBlank { host.ifBlank { "Tab baru" } }, Type.Body, if (i == current) p.tint else p.label, 1))
                    addView(text(host.ifBlank { "kosong" }, Type.Footnote, p.label2, 1).apply { setPadding(0, dp(3), 0, 0) })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(iconButton(Glyph.Close, p.label2, "Tutup tab") {
                    sheet.dismiss()
                    closeTab(i)
                    if (tabs.size > 1) tabSheet()
                })
                setOnClickListener {
                    sheet.dismiss()
                    if (i != current) select(i)
                }
            })
        }
        sheet.add(group, 12).action("Tab baru") { newTabSheet() }.cancel("Selesai").show()
    }

    private fun go(input: String) {
        val t = input.trim()
        if (t.isEmpty()) return
        val url = when {
            t.startsWith("http://", true) || t.startsWith("https://", true) -> t
            t.contains('.') && !t.contains(' ') && !t.contains("://") -> "https://$t"
            else -> "https://www.google.com/search?q=" + Uri.encode(t)
        }
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(urlBar.windowToken, 0)
        urlBar.clearFocus()
        tabs.getOrNull(current)?.url = url
        web?.loadUrl(url)
    }

    private fun openCookies() {
        if (ready) persist()
        // Only a web address is passed on. A data: page can be megabytes long, more than one activity may hand another.
        val url = pageUrl().takeIf { (it.startsWith("http://") || it.startsWith("https://")) && it.length <= MAX_SHOWN_URL }.orEmpty()
        startActivity(Intent(this, CookiesActivity::class.java).putExtra("id", profile.id).putExtra("url", url))
    }

    private fun proxyMenu() {
        if (profile.proxy.isBlank()) {
            notice("Tanpa proxy", "Profil ini belum punya proxy. Tambahkan lewat Edit di daftar profil.")
            return
        }
        val on = profile.proxyOn
        actionSheet(
            if (on) "Proxy aktif" else "Proxy mati",
            if (on) maskProxy(profile.proxy) else "Profil ini sedang memakai koneksi langsung dengan IP asli perangkat.",
            listOf(
                Choice(if (on) "Matikan proxy" else "Nyalakan proxy", destructive = on) {
                    db.setProxyOn(profile.id, !on)
                    // Reopen the profile so every tab and the forwarder start with the new route.
                    recreate()
                },
                Choice("Cek IP di tab baru") { newTab("http://ip-api.com/json") },
            )
        )
    }

    private fun moreMenu() = actionSheet(profile.name, null, listOf(
        Choice("Tab baru") { newTabSheet() },
        Choice("Bookmark") { bookmarkSheet() },
        Choice("Unduhan") { downloadSheet() },
        Choice(proxyLabel()) { proxyMenu() },
        Choice("Cari di halaman") { openFind() },
        Choice(if (tabs.getOrNull(current)?.desktop == true) "Kembali ke tampilan seluler" else "Mode desktop") { setDesktop(tabs.getOrNull(current)?.desktop != true) },
        Choice("Halaman awal") { go(home) },
        Choice("Salin alamat") { copy(pageUrl(), "Alamat disalin") },
        Choice("Bagikan halaman") { share(pageUrl()) },
        Choice("Tutup tab ini") { if (current >= 0) closeTab(current) },
        Choice("Tutup profil", destructive = true) { finish() },
    ))

    /** Saves newly seen hosts and a cookie snapshot for the backup. */
    private fun persist() {
        try {
            save()
        } catch (_: android.database.sqlite.SQLiteException) {
            // Storage is full or failing. Losing this snapshot is better than losing the session on screen.
        }
    }

    private fun save() {
        val fresh = seenHosts.filter { it !in savedHosts }
        if (fresh.isNotEmpty()) {
            db.addHosts(profile.id, fresh)
            savedHosts.addAll(fresh)
        }
        // Only tabs that are loaded can have moved since their last page load was noted.
        for (tab in tabs) tab.web?.url?.takeIf { it.isNotEmpty() }?.let { store?.note(it) }
        store?.snapshotSoon(web?.url)
        // Remember the open tabs for next time.
        val open = tabs.map { SavedTab(it.web?.url ?: it.url, it.title, it.desktop) }
        val keep = open.filter { it.url.startsWith("http://") || it.url.startsWith("https://") }
        db.saveTabs(profile.id, keep, keep.indexOf(open.getOrNull(current)))
    }

    override fun onResume() {
        super.onResume()
        // Another profile took over the proxy route while this one was in the background.
        // Carrying on would send this profile's traffic through the wrong route, so it closes.
        if (ready && owner !== this) {
            finish()
            return
        }
        web?.onResume()
    }

    override fun onPause() {
        web?.onPause()
        if (ready && !destroyed) persist()
        if (isFinishing) teardown()
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val w = web
        when {
            fullscreen != null -> exitFullscreen()
            findBar.visibility == View.VISIBLE -> closeFind()
            w != null && w.canGoBack() -> w.goBack()
            tabs.size > 1 -> closeTab(current)
            else -> finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        if (req == REQ_FILE) {
            fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data))
            fileCallback = null
        }
        if (req == REQ_CODES_SAVE) {
            val bytes = codesOut
            codesOut = null
            val target = data?.data
            if (bytes != null && res == RESULT_OK && target != null) toast(if (TwoFactor.write(this, target, bytes)) "Kode 2FA diekspor" else "Tidak bisa menulis berkasnya")
            bytes?.fill(0)
        }
        if (req == REQ_CODES_OPEN) {
            val got = codesIn
            codesIn = null
            val source = data?.data
            if (got != null && res == RESULT_OK && source != null) {
                val bytes = TwoFactor.read(this, source)
                if (bytes == null) toast("Berkas tidak bisa dibaca") else got(bytes)
            }
        }
        if (req == REQ_FOLDER && res == RESULT_OK) {
            val uri = data?.data ?: return
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } catch (_: SecurityException) {
                toast("Folder itu tidak mengizinkan penyimpanan. Pilih folder lain.")
                return
            }
            Downloads.setTree(this, uri.toString())
            onFolder?.invoke()
        }
    }

    /**
     * Destroys every tab and the forwarder. Android may destroy this activity
     * after the next profile has already been created, so the process-wide proxy
     * override is cleared only while this activity still owns it; otherwise the
     * next profile would lose its proxy.
     */
    private fun teardown() {
        if (destroyed) return
        destroyed = true
        if (::profile.isInitialized) Downloads.cancelAll(profile.id)
        Downloads.onFinish = null
        Downloads.onChange = null
        if (::frame.isInitialized) frame.removeAllViews()
        for (tab in tabs) {
            tab.web?.let {
                it.stopLoading()
                it.destroy()
            }
            tab.web = null
        }
        tabs.clear()
        current = -1
        if (port > 0) Native.stop(port)
        if (owner === this) {
            owner = null
            // The route keeps pointing at the forwarder, now stopped, for a moment. A request the
            // page fired while closing (a beacon, a keep-alive fetch) then fails there. Clearing
            // the route at once could let it out directly, with the device's own address.
            if (port > 0) android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                // Unless another profile has taken the route over in the meantime.
                if (owner == null) {
                    try {
                        ProxyController.getInstance().clearProxyOverride({ it.run() }, {})
                    } catch (_: RuntimeException) {
                    }
                }
            }, ROUTE_LINGER_MS)
        }
    }

    override fun onDestroy() {
        teardown()
        // A backup that was waiting for the profiles to be closed can go ahead now.
        if (open.decrementAndGet() == 0) AutoBackup.kick(this)
        super.onDestroy()
    }

    companion object {
        /** Browser screens alive in this process. While there is one, WebView may be writing its files. */
        val open = java.util.concurrent.atomic.AtomicInteger(0)
        private const val REQ_FILE = 20
        private const val REQ_FOLDER = 21
        private const val REQ_CODES_SAVE = 22
        private const val REQ_CODES_OPEN = 23
        private const val TREE_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        /** How long opening a profile waits for the proxy to say where it is. */
        private const val ZONE_TIMEOUT_MS = 8000
        private const val MAX_SEEN_HOSTS = 5000
        /** How long the proxy route stays in place after a profile closes, see [teardown]. */
        private const val ROUTE_LINGER_MS = 1500L
        /** Most tabs one profile may have open. */
        private const val MAX_TABS = 100
        /** Most rows a bookmark or download sheet builds. */
        private const val MAX_SHEET_ROWS = 200
        /** Background tabs that keep a live WebView. */
        private const val LIVE_BACKGROUND_TABS = 2
        /** Longest address shown in the address bar or passed to the cookie screen. */
        private const val MAX_SHOWN_URL = 2000
        /** Longest text handed to the clipboard or another app; larger hand-offs fail inside Android. */
        private const val MAX_HANDOFF = 100_000
        private var owner: BrowserActivity? = null
    }
}
