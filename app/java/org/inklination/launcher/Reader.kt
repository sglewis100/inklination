package org.inklination.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.content.*
import android.content.pm.ActivityInfo
import android.graphics.*
import android.net.Uri
import android.os.*
import android.provider.OpenableColumns
import android.view.*
import android.webkit.*
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Where the reader is, in the terms the status bars use. */
class Now {
    var part = 0f
    var page = 1
    var pages = 1
    var chapter = ""
    var chapterNo = 0
    var chapters = 0
    var toc = -1
    /** Screens, or pages of a PDF, in this chapter. */
    var screen = 1
    var screens = 1
    /** How much of what is left of the book is left of this chapter. */
    var share = 0f
    var print = ""
    var end = false
    var cfi: String? = null
}

/** The book's page itself, in Android's WebView. */
@SuppressLint("ViewConstructor")
class WebPage(c: Context, private val swipe: (Boolean) -> Unit) : WebView(c) {
    var selecting = false
    private val px = c.resources.displayMetrics.density
    private var from: PointF? = null
    /** Android's own menu for selected text stays empty: the reader has one that fits books. */
    override fun startActionMode(cb: ActionMode.Callback, type: Int): ActionMode? = super.startActionMode(object : ActionMode.Callback2() {
        override fun onCreateActionMode(m: ActionMode, menu: Menu): Boolean { cb.onCreateActionMode(m, menu); menu.clear(); return true }
        override fun onPrepareActionMode(m: ActionMode, menu: Menu): Boolean { menu.clear(); return true }
        override fun onActionItemClicked(m: ActionMode, i: MenuItem) = false
        override fun onDestroyActionMode(m: ActionMode) = cb.onDestroyActionMode(m)
        override fun onGetContentRect(m: ActionMode, v: View, r: Rect) { if (cb is ActionMode.Callback2) cb.onGetContentRect(m, v, r) else super.onGetContentRect(m, v, r) }
    }, type)
    private var held: PointF? = null
    private var since = 0L
    /** The finger's own touch was given up for one of ours. */
    private var taken = false
    private val lift = Runnable { held?.let { own(MotionEvent.ACTION_UP, it) }; held = null }
    private fun own(action: Int, p: PointF) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) since = now
        val e = MotionEvent.obtain(since, now, action, p.x, p.y, 0)
        e.source = InputDevice.SOURCE_TOUCHSCREEN
        super.dispatchTouchEvent(e); e.recycle()
    }
    /** Moves a long press that hit no word onto the word the page found beside it. Only a long press gets Android's handles for selecting more. */
    fun press(p: PointF) {
        if (held != null) return
        own(MotionEvent.ACTION_CANCEL, p)
        taken = true; from = null; held = p
        own(MotionEvent.ACTION_DOWN, p)
        postDelayed(lift, ViewConfiguration.getLongPressTimeout() + 150L)
    }
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { taken = false; held?.let { removeCallbacks(lift); own(MotionEvent.ACTION_CANCEL, it) }; held = null }
        if (taken) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> from = if (selecting) null else PointF(e.x, e.y)
            MotionEvent.ACTION_POINTER_DOWN -> from = null
            MotionEvent.ACTION_UP -> from?.let { f -> val dx = e.x - f.x; val dy = e.y - f.y
                if (!selecting && e.eventTime - e.downTime < 700 && abs(dx) > 40 * px && abs(dx) > 1.7f * abs(dy)) swipe(dx < 0) }
        }
        return super.dispatchTouchEvent(e)
    }
    override fun onScrollChanged(l: Int, t: Int, ol: Int, ot: Int) { if (l != 0 || t != 0) scrollTo(0, 0) }
}

class ReaderActivity : Activity(), PaperView.Listener {
    lateinit var b: Book
        private set
    lateinit var j: Journal
        private set
    lateinit var look: Look
    lateinit var kit: Kit
        private set
    val now = Now()
    var toc: List<Entry> = emptyList()
        private set
    /** Where chapters start, as parts of the book. */
    var starts: List<Float> = emptyList()
        private set
    var rtl = false
        private set
    var web: WebPage? = null
        private set
    var paper: PaperView? = null
        private set
    var sheets: Sheets? = null
        private set
    val pdf get() = sheets as? Pdf
    val comic get() = sheets is Comic
    val panels = ArrayList<Panel>()
    lateinit var timer: Timer
        private set

    private lateinit var file: File
    private lateinit var root: FrameLayout
    private lateinit var holder: FrameLayout
    private lateinit var topBar: BarView
    private lateinit var bottomBar: BarView
    private lateinit var ui: Fill
    private lateinit var flash: View
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(3)
    private val disk = Executors.newSingleThreadExecutor()
    private var shown = false
    private var said: String? = null
    private var turns = 0
    private var acted = false
    private var turned = 0L
    private var before = 0f
    private var jumps = ArrayList<Pair<String, Int>>()
    private var sinceJump = 0
    private var ahead: Place? = null
    private var picker: ((List<Uri>) -> Unit)? = null
    private var minutes = 0f
    /** The page the menu was last drawn for. */
    private var drawn = 0
    private var early: JSONObject? = null

    private val ticks = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = bars() }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        Prefs.init(this); Theme.load(this); Local.ready(); Asleep.watch(this)
        val id = intent.getIntExtra("book", 0)
        val book = Local.book(id); val f = Local.file(id)
        if (book == null || f == null) { toast("That book is not on this device."); finish(); return }
        reading = id
        b = book; file = f; j = Journal.of(id); look = Look.of(j)
        timer = Timer(j, b.fileId) { now.part }
        Prefs.lastOpened = id; Prefs.openedAt = System.currentTimeMillis(); Prefs.again = if (b.finished) id else 0; Prefs.elsewhere = 0
        requestedOrientation = when (Prefs.turn) { "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT; "landscape" -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE; else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        if (Prefs.awake != "off") window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        topBar = BarView(this, true); bottomBar = BarView(this, false)
        holder = FrameLayout(this)
        flash = View(this).apply { visibility = View.GONE }
        ui = Fill(this) { w, h ->
            // This runs for every panel as well, and the page must only be laid out again when its size is new.
            val m = Metrics(w, h, resources.displayMetrics.density)
            if (!sized || kit.m.wpx != m.wpx || kit.m.hpx != m.hpx) { kit = Kit(this, m); bars(); if (shown) sendLook(); early?.let { early = null; heard(it) } }
            overlay() }
        root = FrameLayout(this).apply { setBackgroundColor(WHITE)
            addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(topBar, LinearLayout.LayoutParams(MATCH, WRAP)); addView(holder, LinearLayout.LayoutParams(MATCH, 0, 1f)); addView(bottomBar, LinearLayout.LayoutParams(MATCH, WRAP)) }, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(ui, FrameLayout.LayoutParams(MATCH, MATCH)); addView(flash, FrameLayout.LayoutParams(MATCH, MATCH)) }
        setContentView(root)
        Rest(root)
        registerReceiver(ticks, IntentFilter().apply { addAction(Intent.ACTION_TIME_TICK); addAction(Intent.ACTION_BATTERY_CHANGED) })
        // A book never opened here starts where it was left elsewhere, so that answer is waited for a moment.
        if (j.place == null && Api.signedIn && j.tracked) {
            var gone = false
            val go = { p: Place? -> if (!gone) { gone = true; if (p != null) synchronized(j) { j.place = p; j.save() }; begin(null) } }
            main.postDelayed({ go(null) }, 6000)
            work({ remote() }, { go(null) }) { r -> r?.let { synchronized(j) { j.known = it.second } }; go(r?.first) }
        } else { begin(null); if (Api.signedIn && j.tracked) work({ remote() }, {}) { r -> if (r != null) compare(r.first, r.second) } }
        Sync.book(b.id) { main.post { if (!isDestroyed) { sendMarks(); bars() } } }
    }

    /** Where BookOrbit has this book, and since when. */
    private fun remote(): Pair<Place, String>? = JSONObject(Api.get("/reading-progress?fileId=${b.fileId}")).getJSONArray("items").objects().firstOrNull()?.let { o -> Place.sent(o)?.let { it to Place.time(o) } }

    private fun compare(p: Place, at: String) {
        val mine = j.place ?: return
        if (at == j.known || at.isEmpty()) return
        val time = try { java.time.Instant.parse(at).toEpochMilli() - Api.skew } catch (e: java.time.DateTimeException) { 0L }
        if (j.moved && time < j.placed) return
        val same = if (p.cfi != null && mine.cfi != null) p.cfi == mine.cfi else if (p.page != null && mine.page != null) p.page == mine.page else false
        synchronized(j) { j.known = at; j.save() }
        if (same || abs(p.part - mine.part) < .003f) return
        ahead = p
        if (shown) offer()
    }
    private fun offer() { val p = ahead ?: return; ahead = null; open(OtherPlace(this, p)) }

    // Opening ------------------------------------------------------------------------------------------

    fun begin(password: String?) {
        if (isDestroyed) return
        if (b.format == "pdf" || b.format == "cbz") return openPaper(password)
        openWeb()
    }

    private fun openPaper(password: String?) {
        work({ Sheets.open(file, b.format, password).also { it.size(0) } to password }, { e -> if (e == "locked") open(PasswordPanel(this, password != null)) else broken(e) }) { (s, _) ->
            if (isDestroyed) { s.close(); return@work }
            sheets = s
            val v = PaperView(this, s, look, this)
            paper = v; holder.addView(v, FrameLayout.LayoutParams(MATCH, MATCH))
            rtl = s.rtl
            v.work { val l = s.contents; main.post { toc = l; starts = l.filter { it.level == 0 }.map { it.target.toFloat() / s.count }; bars() } }
            val p = j.place
            v.goTo(p?.page ?: ((p?.part ?: Local.progress(b) ?: 0f) * s.count - 1).let { Math.round(it) }.coerceIn(0, s.count - 1))
            sendMarks()
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun openWeb() {
        val version = try { WebView.getCurrentWebViewPackage()?.versionName?.substringBefore('.')?.toIntOrNull() } catch (e: Exception) { null }
        if (version == null) return broken("This tablet has no Android System WebView, which shows the pages of books. Install or turn it on in Android's settings.")
        if (version < OLDEST) return broken("Android System WebView on this tablet is version $version. Books need version $OLDEST or newer. Update it in the Play Store or from your tablet's maker.")
        val w = WebPage(this) { left -> if (Prefs.swipe && panels.isEmpty()) turn(left != rtl) }
        web = w
        w.setBackgroundColor(WHITE)
        w.overScrollMode = View.OVER_SCROLL_NEVER
        w.isVerticalScrollBarEnabled = false; w.isHorizontalScrollBarEnabled = false
        w.settings.apply { javaScriptEnabled = true; allowFileAccess = false; allowContentAccess = false; setSupportZoom(false); setGeolocationEnabled(false); textZoom = zoom(); cacheMode = WebSettings.LOAD_NO_CACHE; standardFontFamily = "serif" }
        w.addJavascriptInterface(object { @JavascriptInterface fun post(s: String) { main.post { if (!isDestroyed) try { heard(JSONObject(s)) } catch (e: org.json.JSONException) { } } } }, "Native")
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse = serve(r.url)
            // Chapters are shown in frames made from the book itself; nothing else may load.
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = r.isForMainFrame || r.url.scheme != "blob"
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                android.util.Log.w("Inklination", "page process ended, crash ${d.didCrash()}")
                holder.removeView(v); v.destroy(); web = null
                if (shown && !isDestroyed) { shown = false; openWeb() } else broken("This book is too large for this tablet to open.")
                return true
            }
        }
        w.webChromeClient = object : WebChromeClient() { override fun onConsoleMessage(m: ConsoleMessage): Boolean { if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) android.util.Log.w("Inklination", "page: ${m.message().take(200)}"); return true } }
        holder.addView(w, FrameLayout.LayoutParams(MATCH, MATCH))
        w.loadUrl("https://${Faces.HOST}/index.html")
    }

    /** Answers everything the page asks for from this app. Nothing in a book can reach the network. */
    private fun serve(u: Uri): WebResourceResponse {
        fun answer(type: String, code: Int, s: java.io.InputStream, h: Map<String, String> = emptyMap()) = WebResourceResponse(type, if (type.startsWith("text") || type.contains("javascript")) "utf-8" else null, code, if (code == 200) "OK" else "Not found", h, s)
        val none = { answer("text/plain", 404, ByteArrayInputStream(ByteArray(0))) }
        if (u.host != Faces.HOST) return none()
        return try {
            val p = u.path ?: ""
            when {
                p == "/book" -> answer("application/octet-stream", 200, file.inputStream(), mapOf("Content-Length" to file.length().toString()))
                p == "/font" -> Faces.open(u.getQueryParameter("at") ?: "")?.let { answer("font/" + it.extension.lowercase(), 200, it.inputStream(), mapOf("Access-Control-Allow-Origin" to "*")) } ?: none()
                p.contains("..") -> none()
                p.endsWith(".html") -> answer("text/html", 200, assets.open("reader$p"), mapOf("Content-Security-Policy" to
                    "default-src 'none'; script-src 'self'; style-src 'self' blob: data: 'unsafe-inline'; img-src 'self' blob: data:; font-src 'self' blob: data:; media-src blob: data:; connect-src 'self' blob: data:; frame-src blob:; object-src 'none'; base-uri blob:; form-action 'none'"))
                p.endsWith(".js") -> answer("text/javascript", 200, assets.open("reader$p"))
                else -> none()
            }
        } catch (e: IOException) { none() }
    }

    private fun broken(s: String) { said = s; overlayNow() }
    private fun zoom() = Math.round(look.size / 16f * 100)

    private fun js(s: String) { web?.evaluateJavascript(s, null) }
    private fun q(s: String) = JSONObject.quote(s)

    private fun lookJson(): JSONObject {
        val d = resources.displayMetrics.density
        fun px(v: Int) = (kit.m.px(v) / d).toDouble()
        val wide = kit.m.w > kit.m.h
        return JSONObject().put("css", look.css()).put("top", px(look.top)).put("bottom", px(look.bottom)).put("left", px(look.left)).put("right", px(look.right))
            .put("columns", if (look.columns == 0) if (wide) 2 else 1 else look.columns).put("color", Theme.color)
    }
    private fun sendLook() { web?.let { it.settings.textZoom = zoom(); js("R.look(${lookJson()})") }; paper?.apply(look) }
    /** Puts changed settings into effect and keeps them. */
    fun looked(all: Boolean) { Look.save(look, if (all) null else j); sendLook(); main.removeCallbacks(renew); main.postDelayed(renew, 600) }

    // The page changes at once, but a second change right after the first can get lost on e-ink, so once
    // the last tap is a moment ago the page is laid out as if just opened and the screen drawn in full.
    private var fresh: (() -> Unit)? = null
    private var renews = 0
    private val renew = Runnable {
        if (!shown) return@Runnable
        flash.setBackgroundColor(if (Prefs.flash > 0) BLACK else WHITE); flash.visibility = View.VISIBLE
        val me = ++renews
        val done = { if (fresh != null && me == renews) { fresh = null
            flash.setBackgroundColor(WHITE); main.postDelayed({ flash.visibility = View.GONE; web?.invalidate(); paper?.invalidate(); root.invalidate() }, 160) } }
        fresh = done
        if (web != null) { js("R.fresh()"); main.postDelayed({ done() }, 4000) } else main.postDelayed({ done() }, 200)
    }

    private fun markJson() = JSONArray(j.shown().filter { it.cfi != null }.map { JSONObject().put("value", it.cfi).put("color", String.format("#%06x", Ink.paint(it.color) and 0xFFFFFF)).put("style", it.style).put("tag", Ink.tag(it.color)).put("note", it.note.isNotEmpty()) })
    fun sendMarks() { if (web != null) { if (shown) js("R.marks(${markJson()})") }; paper?.marks = j.shown().filter { it.pdf != null } }

    private fun heard(o: JSONObject) {
        when (o.optString("type")) {
            // The page can be ready before Android has measured the screen.
            "loaded" -> if (!sized) early = o else { val p = j.place
                js("R.open(${JSONObject().put("name", "book.${b.format}").put("format", b.format).put("title", b.title).put("look", lookJson()).put("marks", markJson()).put("at", p?.cfi ?: JSONObject.NULL).put("fraction", (p?.part ?: Local.progress(b) ?: 0f).toDouble())})") }
            "ready" -> {
                toc = o.getJSONArray("toc").objects().map { Entry(it.optString("label").ifEmpty { "Untitled" }, it.optString("href"), it.optInt("level"), it.optInt("id")) }
                starts = o.getJSONArray("starts").let { a -> List(a.length()) { a.getDouble(it).toFloat() } }; rtl = o.optBoolean("rtl") }
            "shown" -> arrived()
            "place" -> { now.apply { part = o.getDouble("fraction").toFloat(); page = o.getInt("page"); pages = o.getInt("pages"); page = min(page, pages); chapter = o.optString("chapter"); chapterNo = o.optInt("chapterNo"); chapters = o.optInt("chapters")
                toc = o.optInt("tocId", -1); screen = o.optInt("screen"); screens = o.optInt("screens"); share = o.optDouble("left", 0.0).toFloat(); print = o.optString("print"); end = o.optBoolean("end"); cfi = if (o.isNull("cfi")) null else o.getString("cfi") }
                minutes = now.pages * 1500f / 1600f * 1.4f
                placed(now.cfi, null) }
            "tap" -> tap(o.getDouble("x").toFloat(), o.getDouble("y").toFloat())
            "fresh" -> fresh?.invoke()
            "select" -> { web?.selecting = true; val top = o.optDouble("top").toFloat(); val bottom = o.optDouble("bottom").toFloat(); val h = holder.height / resources.displayMetrics.density
                choose(Pick(o.getString("text"), o.getString("cfi"), null), over(o), (top + bottom) / 2 > h / 2) }
            "grip" -> web?.let { it.press(PointF(o.optDouble("x").toFloat() * it.width, o.optDouble("y").toFloat() * it.height)) }
            "unselect" -> { web?.selecting = false; unpicked() }
            "mark" -> { val a = over(o); if (a.marks.isEmpty() || panels.isNotEmpty()) return; val h = holder.height / resources.displayMetrics.density
                open(MarkSheet(this, null, a, (o.optDouble("top") + o.optDouble("bottom")) / 2 > h / 2)) }
            "note" -> { val href = o.getString("href"); open(TextSheet(this, "Note", o.getString("text"), "Go to it") { jump(href) }) }
            "jump" -> jump(o.getString("href"))
            "web" -> outside(o.getString("href"))
            "found", "searched" -> panels.filterIsInstance<SearchPanel>().forEach { it.heard(o) }
            "error" -> if (!shown) broken(if (b.format in listOf("mobi", "azw", "azw3")) "This book could not be opened. Kindle books with copy protection cannot be read outside Kindle." else "This book could not be opened. Its file may be damaged or protected.")
        }
    }

    /** The marks the page says are touched, and what they cover together. */
    private fun over(o: JSONObject): Over {
        val l = o.optJSONArray("over")?.strings() ?: emptyList()
        val m = j.shown().filter { it.cfi != null && it.cfi in l }
        return Over(m, o.optJSONObject("whole")?.let { Pick(it.getString("text"), it.getString("cfi"), null) }, o.optBoolean("one") && m.size == 1)
    }

    /** The first page is on the screen. */
    private fun arrived() { shown = true; overlayNow(); sendMarks(); timer.touch(); turned = SystemClock.elapsedRealtime(); before = now.part; bars(); offer() }

    // Moving about -----------------------------------------------------------------------------------------

    private fun placed(cfi: String?, page: Int?) {
        if (acted) {
            acted = false
            synchronized(j) { j.place = Place(cfi, page, now.part); j.placed = System.currentTimeMillis(); j.moved = true }
            if (!disk.isShutdown) disk.execute { j.save() }
            main.removeCallbacks(tell); main.postDelayed(tell, 60_000)
        } else if (j.place == null) synchronized(j) { j.place = Place(cfi, page, now.part) }
        bars()
        if (panels.lastOrNull() is BookMenu && now.page != drawn) { drawn = now.page; overlayNow() }
    }
    private val tell = Runnable { Sync.book(b.id) { main.post { if (!isDestroyed) { sendMarks(); bars() } } } }

    fun turn(on: Boolean) {
        if (!shown) return
        val t = SystemClock.elapsedRealtime()
        timer.touch()
        // Only ordinary page turns say how fast somebody reads.
        val dt = (t - turned) / 1000.0
        if (on && dt in 3.0..240.0 && now.part > before && now.part - before < .05f) synchronized(j) { j.seconds += dt; j.covered += (now.part - before).toDouble() }
        turned = t; before = now.part
        if (on && now.end && web != null) { open(EndPanel(this)); return }
        acted = true
        if (jumps.isNotEmpty() && ++sinceJump > 8) { jumps.clear(); overlayNow() }
        if (web != null) js(if (on) "R.next()" else "R.prev()") else if (on) paper?.next() else paper?.prev()
        if (Prefs.flash > 0 && ++turns >= Prefs.flash) { turns = 0; main.postDelayed({ refresh() }, 250) }
    }

    /** Turns the whole screen black and white once, which clears what earlier pages left behind on e-ink. */
    fun refresh() {
        flash.setBackgroundColor(BLACK); flash.visibility = View.VISIBLE
        main.postDelayed({ flash.setBackgroundColor(WHITE) }, 160)
        main.postDelayed({ flash.visibility = View.GONE }, 320)
    }

    /** Goes to a place away from the page, which can be undone with a button. */
    fun jump(to: String) {
        val here = if (web != null) now.cfi else paper?.index?.toString()
        if (here != null) { jumps.add(here to now.page); if (jumps.size > 20) jumps.removeAt(0); sinceJump = 0 }
        go(to); overlayNow()
    }
    private fun go(to: String) { acted = true; timer.touch(); turned = SystemClock.elapsedRealtime(); before = 2f
        if (web != null) js("R.goTo(${q(to)})") else to.toFloatOrNull()?.let { paper?.goTo(it.toInt()) } }
    fun jumpPart(f: Float) {
        val here = if (web != null) now.cfi else paper?.index?.toString()
        if (here != null) { jumps.add(here to now.page); sinceJump = 0 }
        if (web != null) { acted = true; before = 2f; js("R.goToFraction(${f.coerceIn(0f, 1f)})") } else go("${(f * (sheets?.count ?: 1)).toInt().coerceAtMost((sheets?.count ?: 1) - 1)}")
        overlayNow()
    }
    fun jumpPage(n: Int) = if (web != null) jumpPart(((n - 1).toFloat() + .02f) / now.pages) else jump("${n - 1}")
    fun jumpPlace(p: Place) = if (web != null) { if (p.cfi != null) jump(p.cfi) else jumpPart(p.part) } else jump("${p.page ?: (p.part * now.pages).toInt()}")
    fun chapter(d: Int) {
        val at = if (web != null) starts.indexOfLast { it <= now.part - .5f / now.pages } else starts.indexOfLast { it <= (now.page - 1f) / now.pages + 1e-4 }
        val i = (if (d < 0 && now.screen > 1) at else at + d)
        if (i in starts.indices) if (web != null) toc.filter { it.level == 0 }.getOrNull(now.chapterNo - 1 + if (d < 0 && now.screen > 1) 0 else d)?.let { jump(it.target) } else jump("${Math.round(starts[i] * now.pages)}")
    }
    private fun goBack() { val (to, _) = jumps.removeLastOrNull() ?: return; go(to); overlayNow() }

    override fun tap(x: Float, y: Float) {
        if (panels.isNotEmpty()) return
        if (x in .3f.. .7f && y in .25f.. .75f || y < .08f) return open(BookMenu(this))
        val on = when (Prefs.taps) { "right" -> x > .3f || y > .75f; "left" -> x < .7f || y > .75f; "none" -> return open(BookMenu(this)); else -> x > .5f }
        turn(if (Prefs.taps == "sides") on != rtl else on)
    }

    // From the pages of a PDF or a comic
    override fun swipe(left: Boolean) { if (Prefs.swipe) turn(left != (when (look.order) { 1 -> false; 2 -> true; else -> rtl })) }
    override fun moved(index: Int, last: Int, end: Boolean) {
        val s = sheets ?: return
        val i = toc.indexOfLast { it.target.toInt() <= last }; val name = toc.getOrNull(i)?.label ?: ""
        val top = toc.filter { it.level == 0 }
        val n = top.indexOfLast { it.target.toInt() <= last }
        val from = top.getOrNull(n)?.target?.toInt() ?: 0
        val to = top.getOrNull(n + 1)?.target?.toInt()?.takeIf { it > from } ?: s.count
        now.apply { part = (last + 1f) / s.count; page = index + 1; pages = s.count; chapter = name; toc = i; chapterNo = n + 1; chapters = top.size
            screen = last - from + 1; screens = to - from; share = if (last + 1 >= s.count) 0f else (to - last - 1f) / (s.count - last - 1f); this.end = end }
        minutes = s.count * if (comic) .4f else 1.8f
        if (pdf != null) paper?.work { val l = s.label(index); main.post { if (now.page == index + 1 && l != now.print) { now.print = l; bars() } } }
        val first = !shown
        placed(null, index)
        if (first) arrived()
    }
    override fun link(to: String) { if (to.toIntOrNull() != null) jump(to) else outside(to) }
    private fun over(a: Pdf.Around): Over { val m = a.over.filter { !it.gone }; return Over(m, a.whole?.let { Pick(it.text, null, PaperView.position(it)) }, a.one && m.size == 1) }
    override fun mark(a: Pdf.Around, top: Float, bottom: Float) { val o = over(a); if (o.marks.isNotEmpty() && panels.isEmpty()) open(MarkSheet(this, null, o, (top + bottom) / 2 > holder.height / 2)) }
    override fun picked(p: Pdf.Picked, a: Pdf.Around, top: Float, bottom: Float) = choose(Pick(p.text, null, PaperView.position(p)), over(a), (top + bottom) / 2 > holder.height / 2)
    override fun unpicked() { (panels.lastOrNull() as? MarkSheet)?.let { if (it.pick != null) close(it) } }
    override fun ends() = open(EndPanel(this))

    private fun outside(u: String) {
        val to = Uri.parse(u)
        if (to.scheme?.lowercase() !in listOf("http", "https", "mailto")) return
        open(TextSheet(this, "Leave the book?", "This link opens outside the reader:\n\n$u", "Open it") { try { startActivity(Intent(Intent.ACTION_VIEW, to)) } catch (e: ActivityNotFoundException) { toast("This device has no app for that link.") } })
    }

    // Marks ---------------------------------------------------------------------------------------------------

    /** Selected words, and where they are. */
    class Pick(val text: String, val cfi: String?, val pdf: JSONObject?)
    /** Marks that are there already, all that they and a selection cover together, and whether they are [one] mark that covers it alone. */
    class Over(val marks: List<Mark>, val whole: Pick?, val one: Boolean)
    private fun choose(p: Pick, o: Over, low: Boolean) {
        val last = panels.lastOrNull()
        if (last is MarkSheet && last.pick != null) { val same = last.low == low && last.over.marks == o.marks; last.pick = p; last.over = o; last.low = low; if (!same) overlayNow(); return }
        if (last != null) return
        open(MarkSheet(this, p, o, low))
    }
    fun unselect() { js("R.unselect()"); web?.selecting = false; paper?.unpick() }

    fun highlight(p: Pick, color: String, style: String, note: String = ""): Mark {
        val m = Mark(UUID.randomUUID().toString(), 0, p.cfi, p.pdf, null, p.text, color, style, note, now.chapter, Journal.now())
        synchronized(j) { p.cfi?.let { c -> j.marks.filter { it.cfi == c }.forEach { it.gone = true } }; j.marks.add(m); j.save() }
        marked(); return m
    }
    /** Puts one mark in the place of those in [o], so that no words are marked twice. */
    fun join(o: Over, color: String, style: String, note: String): Mark? {
        val w = o.whole ?: return null
        synchronized(j) { o.marks.forEach { it.gone = true } }
        return highlight(w, color, style, note)
    }
    fun change(m: Mark, run: (Mark) -> Unit) { synchronized(j) { run(m); m.turn++; m.changed = true; j.save() }; marked() }
    fun remove(m: Mark) { synchronized(j) { m.gone = true; j.save() }; marked() }
    /** A note on a whole page, for comics. */
    fun pageNote(old: Mark?, note: String) {
        if (old != null) { if (note.isEmpty()) remove(old) else change(old) { it.note = note }; return }
        if (note.isEmpty()) return
        synchronized(j) { j.marks.add(Mark(UUID.randomUUID().toString(), 0, null, null, now.page - 1, "", "yellow", "highlight", note, "", Journal.now())); j.save() }; marked()
    }
    private fun marked() { sendMarks(); bars(); main.removeCallbacks(tell); main.postDelayed(tell, 8_000) }

    fun rename(s: Star, title: String) { if (title.isEmpty()) return; synchronized(j) { s.title = title; s.changed = true; j.save() }; marked() }
    fun drop(s: Star) { synchronized(j) { s.gone = true; j.save() }; marked() }

    fun starHere(): Star? = j.starred().firstOrNull { s -> if (web != null) s.cfi != null && s.cfi == now.cfi else s.page == now.page - 1 }
    fun star() {
        val s = starHere()
        synchronized(j) {
            if (s != null) s.gone = true
            else j.stars.add(Star(UUID.randomUUID().toString(), 0, if (web != null) now.cfi else null, if (web != null) null else now.page - 1, (now.chapter.ifEmpty { b.title }) + ", page ${now.page}", Journal.now()))
            j.save()
        }
        marked(); overlayNow()
    }

    // Status bars -------------------------------------------------------------------------------------------------

    /** Seconds left in the book, from how fast this book was read so far. */
    private fun left(): Double { val rate = if (j.covered > .004 && j.seconds > 90) j.seconds / j.covered else minutes * 60.0; return rate * (1 - now.part) }
    private fun span(s: Double): String { val m = max(1, Math.round(s / 60).toInt()); return if (m < 60) "$m min" else "${m / 60} h ${m % 60} min" }

    fun field(key: String): String = when (key) {
        "title" -> b.title
        "author" -> b.author
        "series" -> b.series ?: ""
        "format" -> b.format.uppercase()
        "chapter" -> now.chapter
        "chapterNo" -> if (now.chapterNo > 0) "Chapter ${now.chapterNo} of ${now.chapters}" else ""
        "chapterLeft" -> if (toc.isEmpty() && paper != null) field("pagesLeft") else (now.screens - now.screen).let { if (it <= 0) "Last page of chapter" else if (it == 1) "1 page left in chapter" else "$it pages left in chapter" }
        "chapterPercent" -> "${now.screen * 100 / max(1, now.screens)}% of chapter"
        "page" -> "Page ${now.page}"
        "pageOf" -> "${now.page} of ${now.pages}"
        "pagesLeft" -> (now.pages - now.page).let { if (it <= 0) "Last page" else if (it == 1) "1 page left" else "$it pages left" }
        "percent" -> percent(now.part)
        "print" -> if (now.print.isEmpty()) "" else "p. ${now.print}"
        "clock" -> android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date())
        "chapterTime" -> if (shown) span(left() * now.share) + " left in chapter" else ""
        "bookTime" -> if (shown) span(left()) + " left in book" else ""
        "session" -> "${timer.session() / 60000} min now"
        "today" -> Days.time(Today.seconds() + (timer.session() / 1000).toInt()) + " today"
        "goal" -> "${(Today.seconds() + timer.session() / 1000) / 60} of ${Prefs.goal} min"
        "battery" -> "Battery ${getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%"
        "wifi" -> { val m = getSystemService(android.net.ConnectivityManager::class.java); val n = m.getNetworkCapabilities(m.activeNetwork); if (n == null) "Offline" else if (n.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) "Wi-Fi" else "Online" }
        "sync" -> if (!j.tracked) "Not tracked" else if (!Api.signedIn) "Not signed in" else if (Sync.busy) "Syncing" else if (j.waiting) "To be synced" else "Synced"
        "bookmark" -> if (starHere() != null) "Bookmarked" else ""
        "highlights" -> j.shown().count { it.cfi != null || it.pdf != null }.let { if (it == 1) "1 highlight" else "$it highlights" }
        else -> ""
    }
    val sized get() = ::kit.isInitialized
    fun bars() { if (sized) { topBar.refresh(); bottomBar.refresh() } }

    // Panels ---------------------------------------------------------------------------------------------------------

    fun open(p: Panel) { if (p !is BookMenu) panels.removeAll { it is BookMenu }; panels.add(p); drawn = now.page; p.opened(); overlayNow() }
    fun close(p: Panel? = panels.lastOrNull()) { if (p == null) return; hideKeyboard(); panels.remove(p); p.closed(); overlayNow() }
    fun closeAll() { hideKeyboard(); val l = panels.toList(); panels.clear(); l.forEach { it.closed() }; overlayNow() }
    fun overlayNow() { if (::kit.isInitialized) ui.rebuild() }

    private fun overlay(): View {
        val m = kit.m
        val f = FrameLayout(this)
        val p = panels.lastOrNull()
        said?.let { s ->
            f.setBackgroundColor(WHITE); f.setPadding(m.pad, m.top, m.pad, m.top); f.isClickable = true
            f.addView(with(kit) { col(m.gap, title(b.title, 28, lines = 3), text(s, 18, lines = 10), button("Close") { finish() }.size(MATCH, m.tap)) }); return f
        }
        if (!shown && p == null) { f.addView(kit.text("Opening ${b.title}", 18, lines = 3).apply { gravity = Gravity.CENTER; setPadding(m.pad, 0, m.pad, 0) }, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER)); return f }
        if (p == null) {
            jumps.lastOrNull()?.let { (_, n) -> f.addView(kit.button("Back to page $n", filled = false, icon = R.drawable.ic_prev) { goBack() }, FrameLayout.LayoutParams(WRAP, m.tap, Gravity.BOTTOM or Gravity.START).apply { leftMargin = m.px(12); bottomMargin = bottomBar.height + m.px(8) }) }
            return f
        }
        // What opens over a list leaves the list in view.
        if (p.kind != Panel.FULL) panels.dropLast(1).lastOrNull { it.kind == Panel.FULL }?.let { f.addView(FrameLayout(this).apply { setBackgroundColor(WHITE); isClickable = true; setPadding(m.pad, m.top, m.pad, m.top); addView(it.build(kit), FrameLayout.LayoutParams(MATCH, MATCH)) }, FrameLayout.LayoutParams(MATCH, MATCH)) }
        p.pager = null
        val v = p.build(kit)
        when (p.kind) {
            Panel.FULL -> { f.setBackgroundColor(WHITE); f.isClickable = true; f.setPadding(m.pad, m.top, m.pad, m.top); f.addView(v, FrameLayout.LayoutParams(MATCH, MATCH)) }
            Panel.OVER -> f.addView(v, FrameLayout.LayoutParams(MATCH, MATCH))
            else -> {
                if (p.away) with(kit) { f.isClickable = true; f.setOnClickListener { close(p) } }
                val box = FrameLayout(this).apply { background = kit.box(); isClickable = true; val e = m.s(14); setPadding(e, e, e, e); addView(v, FrameLayout.LayoutParams(MATCH, if (p.high > 0) MATCH else WRAP)) }
                val e = m.px(if (m.narrow) 6 else 16)
                f.addView(box, FrameLayout.LayoutParams(min(m.wpx - 2 * e, m.px(760)), if (p.high > 0) (m.hpx * p.high).toInt() else WRAP, (if (p.kind == Panel.LOW) Gravity.BOTTOM else Gravity.TOP) or Gravity.CENTER_HORIZONTAL).apply { setMargins(e, e, e, e) })
            }
        }
        return f
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val volume = e.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || e.keyCode == KeyEvent.KEYCODE_VOLUME_UP
        val typing = currentFocus is android.widget.EditText
        val on = when (e.keyCode) {
            KeyEvent.KEYCODE_PAGE_DOWN -> true
            KeyEvent.KEYCODE_PAGE_UP -> false
            KeyEvent.KEYCODE_VOLUME_DOWN -> if (Prefs.volume) true else null
            KeyEvent.KEYCODE_VOLUME_UP -> if (Prefs.volume) false else null
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_MEDIA_NEXT -> if (typing || panels.isNotEmpty()) null else true
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> if (typing || panels.isNotEmpty()) null else false
            KeyEvent.KEYCODE_MENU -> { if (e.action == KeyEvent.ACTION_UP && panels.isEmpty() && shown) open(BookMenu(this)); return true }
            else -> null
        }?.let { if (Prefs.flip) !it else it } ?: return super.dispatchKeyEvent(e)
        val p = panels.lastOrNull()
        if (p != null && p.pager == null) return if (volume) super.dispatchKeyEvent(e) else true
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) { if (p != null) p.pager?.let { if (on) it.next() else it.prev() } else turn(on) }
        return true
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() { if (said == null && panels.isNotEmpty()) { val p = panels.last(); close(p) } else finish() }

    fun hideKeyboard() { currentFocus?.let { (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(it.windowToken, 0); it.clearFocus() } }

    // The rest -----------------------------------------------------------------------------------------------------------

    fun <T> work(run: () -> T, fail: (String) -> Unit, done: (T) -> Unit) {
        if (pool.isShutdown) return
        pool.execute {
            try { val r = run(); main.post { if (!isDestroyed) done(r) else (r as? Pair<*, *>)?.first?.let { (it as? Sheets)?.close() } } }
            catch (e: Exception) { android.util.Log.w("Inklination", "work failed: ${e.javaClass.simpleName}"); val s = if (e is Locked) "locked" else if (e is ApiError || e is IOException && e.message?.endsWith(".") == true) e.message!! else "This could not be opened."; main.post { if (!isDestroyed) fail(s) } }
        }
    }
    fun search(q: String) = js("R.search(${q(q)})")
    fun toast(s: String) = android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show()
    fun pick(use: (List<Uri>) -> Unit) {
        picker = use
        try { @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), 7) }
        catch (e: ActivityNotFoundException) { toast("This device has no file picker.") }
    }
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        val use = picker; picker = null
        if (request != 7 || result != RESULT_OK || data == null) return
        val c = data.clipData
        val l = if (c != null) List(c.itemCount) { c.getItemAt(it).uri } else listOfNotNull(data.data)
        if (l.isNotEmpty()) use?.invoke(l)
    }
    fun nameOf(u: Uri): String = contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: u.lastPathSegment ?: "file"

    /** Goes on to another book: opens it, or shows its page when it is not on this tablet. */
    fun other(id: Int) {
        if (Local.file(id) != null) startActivity(Intent(this, ReaderActivity::class.java).putExtra("book", id).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
        else startActivity(Intent(this, LauncherActivity::class.java).putExtra("find", id).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
        finish()
    }

    override fun onWindowFocusChanged(has: Boolean) {
        super.onWindowFocusChanged(has)
        if (has) window.insetsController?.let { it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; it.hide(WindowInsets.Type.systemBars()) }
    }
    /** Keeps the lock screen's picture current while a book is open: its cover, and every quarter of an hour what was read. */
    private val picture = object : Runnable { override fun run() { LockArt.update(this@ReaderActivity); main.postDelayed(this, 15 * 60_000L) } }
    override fun onResume() { super.onResume(); main.removeCallbacks(picture); if (::timer.isInitialized) main.postDelayed(picture, 3000); if (::timer.isInitialized && shown) { timer.touch(); turned = SystemClock.elapsedRealtime(); bars() } }
    override fun onPause() {
        super.onPause()
        if (!::timer.isInitialized) return
        timer.stop(); main.removeCallbacks(tell); main.removeCallbacks(picture)
        Prefs.openedAt = System.currentTimeMillis()
        j.save(); LockArt.update(this)
        val c = applicationContext
        Sync.book(b.id) { if (it) LockArt.refresh(c) }
    }
    override fun onDestroy() {
        if (::holder.isInitialized) { unregisterReceiver(ticks); main.removeCallbacksAndMessages(null); web?.let { holder.removeView(it); it.destroy() }; paper?.close() ?: sheets?.close() }
        pool.shutdown(); disk.shutdown()
        if (::b.isInitialized && reading == b.id) reading = 0
        super.onDestroy()
    }

    companion object {
        const val OLDEST = 90
        /** The book that is open, or 0. */
        @Volatile var reading = 0
            private set
    }
}

/** What a status bar can show. The names are kept in settings. */
val FIELDS = listOf(
    "Book" to listOf("title" to "Title", "author" to "Author", "series" to "Series", "format" to "File format"),
    "Chapter" to listOf("chapter" to "Chapter name", "chapterNo" to "Chapter number", "chapterLeft" to "Pages left in chapter", "chapterPercent" to "Percent of chapter"),
    "Position" to listOf("page" to "Page number", "pageOf" to "Page and total", "pagesLeft" to "Pages left in book", "percent" to "Percent of book", "print" to "Page in print edition"),
    "Time" to listOf("clock" to "Clock", "chapterTime" to "Time left in chapter", "bookTime" to "Time left in book", "session" to "This session", "today" to "Read today", "goal" to "Daily goal"),
    "Device" to listOf("battery" to "Battery", "wifi" to "Wi-Fi", "sync" to "Sync status", "bookmark" to "Bookmark", "highlights" to "Highlight count"))

/** One of the two status bars. */
@SuppressLint("ViewConstructor")
class BarView(private val r: ReaderActivity, private val top: Boolean) : View(r) {
    private var words = listOf("", "", "")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val on get() = if (top) Prefs.topBar else Prefs.bottomBar
    private val line get() = Prefs.barLine == if (top) "top" else "bottom"
    private var part = -1f

    fun refresh() {
        val w = if (!on) listOf("", "", "") else (if (top) Prefs.topFields else Prefs.bottomFields).split(",").let { l -> List(3) { i -> l.getOrNull(i)?.let { r.field(it) } ?: "" } }
        val h = height()
        if (layoutParams.height != h) { layoutParams = layoutParams.also { it.height = h }; requestLayout() }
        val p = if (line) r.now.part else -1f
        // Nothing is drawn again unless something is different, because every change shows on e-ink.
        if (w != words || p != part) { words = w; part = p; contentDescription = w.filter { it.isNotEmpty() }.joinToString(", "); invalidate() }
    }
    private fun height(): Int { val m = r.kit.m; return (if (on) m.s(26) else 0) + if (line) m.s(9) else 0 }

    override fun onDraw(g: Canvas) {
        if (!r.sized) return
        val m = r.kit.m
        val edge = m.px(max(14, min(r.look.left, 40))).toFloat()
        val lh = m.s(9).toFloat()
        if (line) {
            val y = if (top) lh * .55f else height - lh * .55f
            val x0 = edge; val x1 = width - edge
            paint.color = 0xFF8C8C8C.toInt(); g.drawRect(x0, y - m.px(1), x1, y + m.px(1), paint)
            paint.color = BLACK; val at = x0 + (x1 - x0) * r.now.part.coerceIn(0f, 1f)
            g.drawRect(x0, y - m.px(2), at, y + m.px(2), paint)
            if (r.starts.size < 120) for (s in r.starts) { val x = x0 + (x1 - x0) * s; g.drawRect(x - m.px(.7f), y - m.px(4), x + m.px(.7f), y + m.px(4), paint) }
        }
        if (!on) return
        paint.color = BLACK; paint.typeface = Theme.sans; paint.textSize = m.text(12.5f)
        val y = (if (top && line) lh else 0f) + m.s(26) / 2f - (paint.ascent() + paint.descent()) / 2
        val full = width - 2 * edge; val gap = m.px(12)
        val (l, c, e) = words
        val tp = android.text.TextPaint(paint)
        fun cut(s: String, w: Float) = if (w <= 0) "" else android.text.TextUtils.ellipsize(s, tp, w, android.text.TextUtils.TruncateAt.END).toString()
        // The sides get what they need up to a share; the middle gets what is left on both sides of it.
        val share = if (c.isEmpty()) if (l.isEmpty() || e.isEmpty()) full else full * .62f else full * .36f
        val rs = cut(e, min(share, full)); val rw = paint.measureText(rs)
        val ls = cut(l, if (c.isEmpty()) full - rw - gap else share); val lw = paint.measureText(ls)
        paint.textAlign = Paint.Align.LEFT; g.drawText(ls, edge, y, paint)
        paint.textAlign = Paint.Align.RIGHT; g.drawText(rs, width - edge, y, paint)
        if (c.isNotEmpty()) { val s = cut(c, full - 2 * max(lw, rw) - 2 * gap); paint.textAlign = Paint.Align.CENTER; g.drawText(s, width / 2f, y, paint) }
    }
}
