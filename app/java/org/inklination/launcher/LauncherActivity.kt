package org.inklination.launcher

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.*
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.*
import android.provider.OpenableColumns
import android.view.*
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** One page of the launcher. It is built again from its own fields whenever something changes. */
abstract class Screen(a: LauncherActivity) {
    /** The screen fills the space above the bottom bar itself, down to its line. */
    open val low = false
    var a = a
        internal set
    val k: Kit get() = a.kit
    val m: Metrics get() = a.kit.m
    open val tab = "Home"
    /** Bare screens fill the panel and draw no navigation. */
    var pager: Pager? = null
    abstract fun build(): View
    open fun open() {}
    fun redraw() { if (a.current === this) a.show() }

    fun <T> work(run: () -> T, fail: (String) -> Unit = {}, done: (T) -> Unit) = a.work(run, fail, done)

    /** Draws the last answer at once, then asks the server and redraws only if something is different. */
    fun live(path: String, body: org.json.JSONObject? = null, fail: (String) -> Unit = {}, use: (String) -> Unit) {
        val old = Api.cached(path, body)
        if (old != null) try { use(old) } catch (e: org.json.JSONException) { }
        a.work({ Api.fetch(path, body) }, fail) { fresh ->
            Prefs.lastSync = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
            if (fresh != old) { use(fresh); redraw() }
        }
    }
}

class LauncherActivity : Activity() {
    lateinit var kit: Kit
        private set
    private lateinit var root: Fill
    private val stack = ArrayList<Screen>()
    private val pool = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())
    private var fling: GestureDetector? = null
    private var picked: ((List<Uri>) -> Unit)? = null
    private var seen = false
    private var resumed = false
    /** A home screen drawn without a connection is filled in as soon as there is one. */
    private val online = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) { Sync.rest(); main.postDelayed({ (current as? HomeScreen)?.let { if (it.offline && !isDestroyed) it.open() } }, 3000) }
    }
    val current: Screen? get() = stack.lastOrNull()

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        Prefs.init(this)
        Theme.load(this)
        Local.load()
        window.statusBarColor = WHITE
        window.navigationBarColor = WHITE
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        fling = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                val from = e1 ?: return false
                val dx = e2.x - from.x
                val dy = e2.y - from.y
                if (max(abs(dx), abs(dy)) < kit.m.px(60) || max(abs(dx), abs(dy)) < 2 * min(abs(dx), abs(dy))) return false
                // Swiping left or up both go on to the next page.
                current?.pager?.let { if ((if (abs(dx) > abs(dy)) dx else dy) < 0) it.next() else it.prev() }
                return true
            }
        })
        root = Fill(this) { w, h -> kit = Kit(this, Metrics(w, h, resources.displayMetrics.density)); frame() }
        root.setBackgroundColor(WHITE)
        val all = android.widget.FrameLayout(this).apply { addView(root, android.widget.FrameLayout.LayoutParams(MATCH, MATCH)) }
        setContentView(all)
        Rest(all)
        @Suppress("DEPRECATION", "UNCHECKED_CAST")
        val kept = lastNonConfigurationInstance as? List<Screen>
        if (kept.isNullOrEmpty()) go(HomeScreen(this), clear = true) else { kept.forEach { it.a = this }; stack.addAll(kept); show() }
        whenStored { applyScreen(); show(); if (saved == null) { find(intent); work({ leftovers(); Adding.tidy() }, {}) {} }; news() }
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(online)
        Downloads.changed = { val c = current; if (c is BookScreen && resumed) c.arrived(); if (c is AddScreen || c is AddListScreen || c is BookScreen || c is SearchScreen || c is HomeScreen) show() }
        Updates.changed = { val c = current; if (c is UpdateScreen && resumed) c.arrived(); if (c is UpdateScreen || c is AboutScreen || c is HomeScreen) show() }
        Adding.changed = { val c = current; if (c is AddingScreen) c.arrived() else if (c is AddScreen || c is CatBookScreen) show() }
    }

    /** After an update, what was new; after the permission to install was given, on with the installation. */
    private fun news() {
        val done = Updates.arrived(this)
        val waits = Prefs.updateWait
        if (done != null) go(NewsScreen(this, done, true))
        else if (waits.isNotEmpty() && Updates.step == Updates.Step.READY && Updates.newer(this)?.version == waits && Updates.allowed(this)) { go(UpdateScreen(this, true)); if (resumed) (current as UpdateScreen).arrived() }
        Prefs.updateWait = ""
    }

    /** Android 12 and newer restart the activity when the wallpaper changes, so the open screens are carried over. */
    @Deprecated("Deprecated in Java")
    override fun onRetainNonConfigurationInstance(): Any = ArrayList(stack)

    override fun onNewIntent(i: Intent?) {
        super.onNewIntent(i)
        if (i?.hasExtra("find") == true) find(i) else if (i?.hasCategory(Intent.CATEGORY_HOME) == true && current !is HomeScreen) go(HomeScreen(this), clear = true)
    }
    /** Shows the book that the reader wants to go on with. */
    private fun find(i: Intent?) { val id = i?.getIntExtra("find", 0) ?: 0; if (id != 0) go(FindScreen(this, id, "Home")) }

    /** Until version 0.2 this app came with KOReader, whose program files and login are of no use any more. Its settings folder stays. */
    private fun leftovers() {
        if (File(filesDir, "reader.lua").exists()) filesDir.listFiles()?.forEach { it.deleteRecursively() }
        File(getExternalFilesDir(null), "koreader/bookorbit_provision.lua").delete()
        Prefs.sp.edit().remove("koUser").remove("koPass").remove("koKey").apply()
    }

    override fun onResume() {
        super.onResume()
        // Coming back from a book, the progress shown here is out of date.
        if (seen) { (current as? HomeScreen)?.open(); show() }
        seen = true
        resumed = true
        (current as? UpdateScreen)?.arrived()
        Sync.rest()
        tidy()
        LockArt.update(this)
        Asleep.watch(this)
    }

    /** After a restart Android opens the home app before shared storage is there, so what needs it waits. */
    private fun whenStored(run: () -> Unit) {
        if (isDestroyed) return
        if (Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED) run() else main.postDelayed({ whenStored(run) }, 1000)
    }

    override fun onPause() { resumed = false; super.onPause() }

    /** What was read may still be on its way to the server when a book is closed so a second look follows. */
    private fun tidy() {
        if (!Prefs.tidy) return
        val look = Runnable { if (resumed) work({ Local.tidy(this) }, {}) { if (it > 0) show() } }
        look.run()
        main.postDelayed(look, 45_000)
    }

    /** Puts the orientation and keep-awake settings into effect. */
    fun applyScreen() {
        val turn = when (Prefs.turn) { "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT; "landscape" -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE; else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        if (requestedOrientation != turn) requestedOrientation = turn
        if (Prefs.awake == "always") window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onDestroy() { Downloads.changed = null; Updates.changed = null; Adding.changed = null; getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(online); pool.shutdown(); super.onDestroy() }

    fun go(s: Screen, clear: Boolean = false) { hideKeyboard(); if (clear) stack.clear(); stack.add(s); s.open(); show() }
    /** Shows [s] in place of [old], so that going back skips it. */
    fun swap(old: Screen, s: Screen) { val i = stack.indexOf(old); if (i < 0) return; stack[i] = s; s.open(); if (current === s) show() }
    fun back() { hideKeyboard(); if (stack.size > 1) { stack.removeAt(stack.size - 1); show() } }
    fun show() { if (::kit.isInitialized) root.rebuild() }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() = back()

    fun <T> work(run: () -> T, fail: (String) -> Unit, done: (T) -> Unit) {
        if (pool.isShutdown) return
        pool.execute {
            try { val r = run(); main.post { if (!isFinishing) done(r) } }
            catch (e: Exception) {
                android.util.Log.w("Inklination", "request failed: ${e.javaClass.simpleName}")
                val said = if (e is ApiError) e.message!! else if (e is IOException) "Something went wrong. Try again." else "The server sent an answer this app does not understand."
                main.post { if (!isFinishing) fail(said) }
            }
        }
    }

    private fun frame(): View {
        val s = current ?: return View(this)
        s.pager = null
        val m = kit.m
        val body = s.build()
        val holder = FrameLayout(this)
        if (Prefs.background != "none") { holder.background = Backdrop.drawable(this, m); holder.tag = Backdrop }
        holder.setPadding(m.pad, m.top, m.pad, if (s.low) 0 else m.foot)
        holder.addView(body, FrameLayout.LayoutParams(MATCH, MATCH))
        return LinearLayout(this).apply {
            orientation = if (m.rail) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            val main = if (m.rail) LinearLayout.LayoutParams(0, MATCH, 1f) else LinearLayout.LayoutParams(MATCH, 0, 1f)
            if (m.rail) { addView(nav(s.tab), LinearLayout.LayoutParams(m.railW, MATCH)); addView(kit.line().apply { layoutParams = LinearLayout.LayoutParams(m.px(2), MATCH) }); addView(holder, main) }
            else { addView(holder, main); addView(kit.line()); addView(nav(s.tab), LinearLayout.LayoutParams(MATCH, m.navH)) }
        }
    }

    private fun nav(on: String): View = LinearLayout(this).apply {
        val m = kit.m
        orientation = if (m.rail) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        val tabs = listOf<Triple<String, Int, () -> Screen>>(
            Triple("Home", R.drawable.ic_home) { HomeScreen(this@LauncherActivity) },
            Triple("Library", R.drawable.ic_all) { LibraryScreen(this@LauncherActivity, Shelf("All Books")) },
            Triple("Stats", R.drawable.ic_stats) { StatsScreen(this@LauncherActivity) },
            Triple("Apps", R.drawable.ic_apps) { AppsScreen(this@LauncherActivity) },
            Triple("Settings", R.drawable.ic_gear) { SettingsScreen(this@LauncherActivity) })
        for ((name, icon, make) in tabs) {
            val sel = name == on
            val ink = if (sel) Theme.ink(Theme.accent) else BLACK
            val cell = kit.col(m.s(3), kit.icon(icon, ink, 24).also { (it.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER },
                kit.text(name, 13, bold = sel, color = ink).apply { gravity = Gravity.CENTER })
            cell.gravity = Gravity.CENTER
            cell.background = kit.tappable(android.graphics.drawable.ColorDrawable(if (sel) Theme.accent else WHITE), sel)
            cell.contentDescription = name
            cell.isSelected = sel
            with(kit) { cell.click { go(make(), clear = true) } }
            addView(cell, if (m.rail) LinearLayout.LayoutParams(MATCH, (m.railW * 1.05f).toInt().coerceAtMost(m.hpx / 5)) else LinearLayout.LayoutParams(0, MATCH, 1f))
        }
    }

    // Page keys and swipes ----------------------------------------------------------------------

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (::kit.isInitialized && fling?.onTouchEvent(e) == true) {
            super.dispatchTouchEvent(MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL })
            return true
        }
        return super.dispatchTouchEvent(e)
    }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        val p = current?.pager
        when (code) {
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN -> if (p != null) { p.next(); return true }
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_VOLUME_UP -> if (p != null) { p.prev(); return true }
        }
        return super.onKeyDown(code, e)
    }
    override fun onKeyUp(code: Int, e: KeyEvent): Boolean =
        (current?.pager != null && (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP)) || super.onKeyUp(code, e)

    fun hideKeyboard() {
        val v = currentFocus ?: return
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
        v.clearFocus()
    }

    // Files the person picks ----------------------------------------------------------------------

    fun pick(type: String, many: Boolean = false, use: (List<Uri>) -> Unit) {
        picked = use
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, many)
        try { @Suppress("DEPRECATION") startActivityForResult(i, 7) }
        catch (e: android.content.ActivityNotFoundException) { toast("This device has no file picker.") }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        if (request != 7) return
        val use = picked
        picked = null
        if (result != RESULT_OK || data == null) return
        val clip = data.clipData
        val uris = if (clip != null) List(clip.itemCount) { clip.getItemAt(it).uri } else listOfNotNull(data.data)
        if (uris.isNotEmpty()) use?.invoke(uris)
    }

    fun nameOf(u: Uri): String = contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        ?: u.lastPathSegment ?: "file"
    fun copy(u: Uri, to: File) {
        val part = File(to.path + ".part")
        (contentResolver.openInputStream(u) ?: throw IOException("cannot open")).use { i -> part.outputStream().use { i.copyTo(it) } }
        if (!part.renameTo(to)) throw IOException("cannot save")
    }
    fun toast(s: String) = android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show()
    fun launch(i: Intent): Boolean = try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)); true }
        catch (e: Exception) { toast("This device does not offer that."); false }
}

/** The pattern or picture behind every screen. */
object Backdrop {
    private var kept: Pair<String, Bitmap?>? = null
    /** The chosen picture, kept so that it is not read again for every page. */
    private fun photo(w: Int): Bitmap? {
        val f = File(Prefs.dir("pictures"), "background")
        val key = "${f.lastModified()} $w"
        return (kept?.takeIf { it.first == key } ?: (key to decode(f, w)).also { kept = it }).second
    }

    /** Halfway to white, so that a pattern stays behind the words. */
    private fun pale(c: Int) = Color.rgb((Color.red(c) + 255) / 2, (Color.green(c) + 255) / 2, (Color.blue(c) + 255) / 2)

    /** Whether [v] is drawn straight onto the backdrop, with no box of its own or around it. */
    fun behind(v: View): Boolean {
        var x: View? = v
        while (x != null) { if (x.tag === Backdrop) return true; if (x.background != null) return false; x = x.parent as? View }
        return false
    }

    /** Runs [draw] with [p] set to a white outline, which keeps the words drawn next readable on the backdrop. */
    fun outline(p: Paint, m: Metrics, draw: () -> Unit) {
        val c = p.color
        p.color = WHITE; p.style = Paint.Style.STROKE; p.strokeWidth = m.px(5).toFloat(); p.strokeJoin = Paint.Join.ROUND
        draw()
        p.color = c; p.style = Paint.Style.FILL; p.strokeWidth = 0f
    }

    fun drawable(a: Activity, m: Metrics, kind: String = Prefs.background): Drawable = object : Drawable() {
        val photo = if (kind == "image") photo(m.wpx) else null
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(g: Canvas) {
            val b = bounds
            g.drawColor(WHITE)
            when (kind) {
                "dots" -> { p.color = pale(Theme.time); val s = m.px(18); for (y in b.top + s / 2..b.bottom step s) for (x in b.left + s / 2..b.right step s) g.drawCircle(x.toFloat(), y.toFloat(), m.px(2f).toFloat(), p) }
                "stripes" -> { p.color = pale(Theme.tone(0xFFA9C0A0.toInt())); p.strokeWidth = m.px(3).toFloat(); val h = b.height(); for (x in b.left - h..b.right step m.px(20)) g.drawLine(x.toFloat(), b.bottom.toFloat(), (x + h).toFloat(), b.top.toFloat(), p) }
                "image" -> {
                    if (photo != null) Covers.crop(g, photo, b.width().toFloat(), b.height().toFloat()) else LockArt.scene(g, b.width().toFloat(), b.height().toFloat())
                    p.color = 0xA6FFFFFF.toInt(); g.drawRect(b, p) // pale enough for black words, however dark the picture
                }
            }
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(f: ColorFilter?) {}
        @Suppress("OVERRIDE_DEPRECATION") override fun getOpacity() = PixelFormat.OPAQUE
    }

    fun decode(f: File, w: Int): Bitmap? {
        if (!f.exists()) return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (o.outWidth / (s * 2) >= w) s *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
    }
}
