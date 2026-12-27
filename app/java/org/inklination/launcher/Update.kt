package org.inklination.launcher

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/** A version of this app on GitHub. */
class Release(val version: String, val notes: String, val url: String, val size: Long, val sha: String) {
    fun json(): JSONObject = JSONObject().put("version", version).put("notes", notes).put("url", url).put("size", size).put("sha", sha)

    /** The notes as headings with their lines. What only matters for a first download is left out. */
    val news: List<Pair<String, List<String>>> get() {
        val out = ArrayList<Pair<String, ArrayList<String>>>()
        for (raw in notes.lines()) {
            val l = raw.trim()
            val head = Regex("^(?:\\*\\*([^*]+)\\*\\*|#+\\s+(.+))$").find(l)
            if (head != null) out.add(head.groupValues.drop(1).first { it.isNotEmpty() }.trim() to ArrayList())
            else if (l.startsWith("- ") || l.startsWith("* ")) out.lastOrNull()?.second?.add(plain(l.drop(2)))
        }
        val useful = out.filter { it.second.isNotEmpty() && it.first != "Good to know" }
        return useful.ifEmpty { listOf("" to listOf(plain(notes.lines().firstOrNull { it.isNotBlank() } ?: "There are no notes for this version."))) }
    }
    private fun plain(s: String) = s.replace(Regex("\\[([^]]+)]\\([^)]*\\)"), "$1").replace("**", "").replace("`", "").trim()

    companion object { fun saved(s: String): Release? = try { JSONObject(s).let { Release(it.getString("version"), it.getString("notes"), it.getString("url"), it.getLong("size"), it.getString("sha")) } } catch (e: JSONException) { null } }
}

/** Finds, fetches and installs newer versions of this app. Nothing is installed unless the person asks for it. */
object Updates {
    enum class Step { NONE, LOADING, READY, INSTALLING, FAILED }
    private const val FEED = "https://api.github.com/repos/sglewis100/inklination/releases"
    private val pool = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    var changed: (() -> Unit)? = null
    /** Android's own question, to be shown as soon as this app is in front. */
    @Volatile var question: Intent? = null

    @Volatile var step = Step.NONE
        private set
    @Volatile var got = 0L
        private set
    @Volatile var error = ""
        private set
    @Volatile private var line: HttpURLConnection? = null
    @Volatile private var stop = false
    @Volatile private var asking = false
    private var tried = 0L

    fun mine(c: Context): String = c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "0"
    /** Whether [a] is a later version than [b]. */
    fun later(a: String, b: String): Boolean {
        fun parts(s: String) = s.split('.').map { it.toIntOrNull() ?: 0 }
        val x = parts(a); val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) { val d = (x.getOrNull(i) ?: 0) - (y.getOrNull(i) ?: 0); if (d != 0) return d > 0 }
        return false
    }
    /** The newest version, if it is newer than this one. */
    fun newer(c: Context): Release? = Release.saved(Prefs.release)?.takeIf { later(it.version, mine(c)) }
    /** The same for the home screen, which also leaves out what the person put off. */
    fun notice(c: Context): Release? = newer(c)?.takeIf { it.version != Prefs.skipUpdate && Prefs.laterUpdate != Days.key(Days.today()) }

    private fun tell() { main.post { changed?.invoke() } }

    private fun feed(c: Context): String =
        // A build made for testing can be pointed at a test server.
        (if (c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) Prefs.sp.getString("updateFeed", null) else null) ?: FEED

    private fun open(url: String, type: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15000; readTimeout = 30000
        setRequestProperty("Accept", type); setRequestProperty("User-Agent", "Inklination")
    }

    private fun ask(url: String): JSONObject {
        val h = open(url, "application/vnd.github+json")
        try {
            val code = try { h.responseCode } catch (e: IOException) { throw ApiError(0, "GitHub, where the updates are, could not be reached.") }
            if (code == 403 || code == 429) throw ApiError(code, "GitHub is not taking more questions from this network right now. Try again in an hour.")
            if (code != 200) throw ApiError(code, "GitHub, where the updates are, answered with error $code.")
            return JSONObject(h.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
        } finally { h.disconnect() }
    }

    private fun read(o: JSONObject): Release {
        val v = o.getString("tag_name").removePrefix("v")
        val f = o.getJSONArray("assets").objects().firstOrNull { it.getString("name") == "inklination-$v.apk" } ?: throw ApiError(0, "The newest version has no file for this app yet. Try again later.")
        return Release(v, o.optString("body"), f.getString("browser_download_url"), f.getLong("size"), if (f.isNull("digest")) "" else f.optString("digest").removePrefix("sha256:"))
    }

    /** Asks GitHub for the newest version. Blocks. */
    fun check(c: Context) {
        val r = read(ask(feed(c) + "/latest"))
        if (r.version != Release.saved(Prefs.release)?.version && step != Step.INSTALLING) { cancel(); clear() }
        Prefs.release = r.json().toString()
        Prefs.checked = System.currentTimeMillis()
    }

    /** What was new in the version that is running. Blocks. */
    fun notes(c: Context): Release {
        val v = mine(c)
        return listOf(Prefs.release, Prefs.ownNotes).firstNotNullOfOrNull { s -> Release.saved(s)?.takeIf { it.version == v } }
            ?: ask(feed(c) + "/tags/v$v").let { Release(v, it.optString("body"), "", 0, "") }.also { Prefs.ownNotes = it.json().toString() }
    }

    /** The daily look: only when it is switched on, on Wi-Fi, and not again soon after one that failed. */
    fun daily(c: Context) {
        val now = System.currentTimeMillis()
        // A clock that was set back must not stop the looks for good.
        if (!Prefs.lookDaily || now - Prefs.checked in 0..20 * 3600_000L || now - tried in 0..3600_000L || Net.mobile(c)) return
        tried = now
        val app = c.applicationContext
        pool.execute { try { val was = notice(app)?.version; check(app); if (notice(app)?.version != was) tell() } catch (e: Exception) { android.util.Log.w("Inklination", "no update check: ${e.javaClass.simpleName}") } }
    }

    // Fetching ----------------------------------------------------------------------------------

    private fun file(r: Release) = File(Prefs.dir("update"), "inklination-${r.version}.apk")
    private fun clear() { Prefs.dir("update").listFiles()?.forEach { it.delete() }; if (step != Step.NONE) step = Step.NONE }
    fun allowed(c: Context) = c.packageManager.canRequestPackageInstalls()

    fun load(c: Context, known: Release) {
        if (step == Step.LOADING || step == Step.INSTALLING) return
        val again = step == Step.FAILED
        if (!Prefs.mobileDown && Net.mobile(c)) { step = Step.FAILED; error = Downloads.NO_MOBILE; return tell() }
        val app = c.applicationContext
        step = Step.LOADING; got = 0; stop = false
        tell()
        pool.execute {
            // After a failure GitHub is asked anew, as what is known about the file may be out of date.
            val r = if (!again) known else try { read(ask(feed(app) + "/latest")).takeIf { later(it.version, mine(app)) }?.also { Prefs.release = it.json().toString() } ?: known } catch (e: Exception) { known }
            val f = file(r); val part = File(f.path + ".part")
            try {
                Prefs.dir("update").listFiles()?.forEach { it.delete() }
                if (part.parentFile!!.usableSpace < r.size * 3) throw ApiError(0, "There is not enough free space on this tablet.")
                val h = open(r.url, "application/octet-stream")
                line = h
                try {
                    if (h.responseCode != 200) throw ApiError(h.responseCode, "GitHub answered with error ${h.responseCode}.")
                    var shown = 0L
                    h.inputStream.use { i -> part.outputStream().use { o ->
                        val b = ByteArray(65536)
                        while (true) {
                            val n = i.read(b); if (n < 0) break
                            if (stop) throw IOException("stopped")
                            o.write(b, 0, n); got += n
                            if (got > r.size) break
                            if (got - shown >= r.size / 5) { shown = got; tell() }
                        }
                    } }
                } finally { line = null; h.disconnect() }
                if (stop) throw IOException("stopped")
                if (part.length() != r.size || !part.renameTo(f)) throw ApiError(0, "The download stopped early.")
                sound(app, r, f)
                step = Step.READY
            } catch (e: Exception) {
                part.delete(); f.delete()
                if (stop) step = Step.NONE else { step = Step.FAILED; error = if (e is ApiError) e.message!! else "The download stopped because the connection was lost." }
            }
            tell()
        }
    }

    fun cancel() { if (step == Step.LOADING) { stop = true; val h = line; Thread { h?.disconnect() }.start() } }
    fun reset() { if (step == Step.FAILED) step = Step.NONE }

    /** Throws unless [f] is whole, is this app in a later version, and has the signature this app has. Android checks the last again. */
    private fun sound(c: Context, r: Release, f: File) {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(65536); while (true) { val n = i.read(b); if (n < 0) break; d.update(b, 0, n) } }
        if (r.sha.isNotEmpty() && d.digest().joinToString("") { "%02x".format(it) } != r.sha) throw ApiError(0, "The downloaded file is damaged.")
        val pm = c.packageManager
        val new = pm.getPackageArchiveInfo(f.path, PackageManager.GET_SIGNING_CERTIFICATES)
        val old = pm.getPackageInfo(c.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        if (new == null || new.packageName != c.packageName || new.longVersionCode <= old.longVersionCode) throw ApiError(0, "The downloaded file is not a newer version of this app.")
        fun keys(p: android.content.pm.PackageInfo) = p.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet() ?: emptySet()
        if (keys(new).isEmpty() || keys(new) != keys(old)) throw ApiError(0, "The downloaded file was not signed by the maker of this app, so it was not installed.")
    }

    // Installing --------------------------------------------------------------------------------

    /** Hands the file to Android. This app is stopped while Android replaces it. */
    fun install(c: Context, r: Release) {
        if (asking) return
        asking = true
        step = Step.INSTALLING
        tell()
        val app = c.applicationContext
        pool.execute {
            try {
                val f = file(r)
                sound(app, r, f)
                val pi = app.packageManager.packageInstaller
                pi.mySessions.forEach { try { pi.abandonSession(it.sessionId) } catch (e: RuntimeException) { } }
                val p = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                p.setAppPackageName(app.packageName); p.setSize(f.length())
                // The person has just asked for it, so Android may leave out asking again.
                if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                val id = pi.createSession(p)
                pi.openSession(id).use { s ->
                    s.openWrite("inklination", 0, f.length()).use { o -> f.inputStream().use { it.copyTo(o, 65536) }; s.fsync(o) }
                    Prefs.installing = r.json().toString()
                    val i = Intent(app, UpdateReceiver::class.java)
                    s.commit(PendingIntent.getBroadcast(app, id, i, PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0).intentSender)
                }
            } catch (e: Exception) { failed(if (e is ApiError) e.message!! else "Android did not take the file.") }
            asking = false
        }
    }

    fun failed(s: String) { Prefs.installing = ""; question = null; step = Step.FAILED; error = s; tell() }
    /** Android's question was turned down. The file stays, so it can be asked again. */
    fun declined() { Prefs.installing = ""; question = null; step = Step.READY; tell() }
    fun asked(i: Intent?) { question = i; tell() }

    /** Looks at what is left of the last update when the app starts. Returns the version that was just installed, if any. */
    fun arrived(c: Context): Release? {
        val done = Release.saved(Prefs.installing)
        if (step != Step.NONE) return null
        Prefs.installing = ""
        if (done?.version == mine(c)) { Prefs.ownNotes = done.json().toString(); clear(); return done }
        // Android stops the app when the permission to install is given, so a file that waits for it is taken up again.
        val r = newer(c)
        if (r != null && file(r).length() == r.size) step = Step.READY else clear()
        return null
    }
}

/** Hears from Android how an installation goes. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Prefs.init(c)
        when (val s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> @Suppress("DEPRECATION") Updates.asked(i.getParcelableExtra(Intent.EXTRA_INTENT))
            PackageInstaller.STATUS_SUCCESS -> { }
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updates.declined()
            else -> {
                android.util.Log.w("Inklination", "not installed: $s ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                Updates.failed(when (s) {
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "There is not enough free space on this tablet."
                    PackageInstaller.STATUS_FAILURE_BLOCKED -> "This tablet does not allow apps to be installed this way."
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "This version does not run on this tablet."
                    else -> "Android did not accept the file."
                })
            }
        }
    }
}

// Screens -----------------------------------------------------------------------------------------

private fun mb(n: Long) = Math.round(n / 1e6).toString()

/** The lines of a version's notes, as sections for [flow]. */
internal fun Screen.news(r: Release): List<View> = with(k) {
    r.news.flatMap { (h, lines) -> lines.mapIndexed { i, l ->
        val b = row(m.s(10), text("\u2022", 17), text(l, 17, lines = 0).weight(), align = android.view.Gravity.TOP)
        if (i == 0 && h.isNotEmpty()) col(m.s(8), head(h), b) else b
    } }
}

/** The line on the home screen that tells of a new version. */
internal fun Screen.updateNotice(): View? {
    val r = Updates.notice(a) ?: return null
    return with(k) { row(m.s(12), col(m.s(2), text("Inklination ${r.version} is ready", 16, bold = true), text("See what is new", 14)).weight(), icon(R.drawable.ic_next)).apply {
        background = tappable(box()); setPadding(m.s(14), 0, m.s(14), 0); click { a.go(UpdateScreen(a)) }; contentDescription = "Inklination ${r.version} is ready. See what is new."; size(MATCH, m.s(64)) } }
}

/** A new version, from its notes to its installation. */
class UpdateScreen(a: LauncherActivity, go: Boolean = false) : Screen(a) {
    override val tab = "Settings"
    private var page = 0
    /** The person tapped Download and install here, so it goes on by itself when the file or the permission arrives. */
    private var wanted = go || Updates.step == Updates.Step.LOADING
    private var told = false

    /** Called when something about the update changed, and when the app comes back to the front. */
    fun arrived() {
        val r = Updates.newer(a) ?: return
        Updates.question?.let { q -> Updates.question = null; told = true; try { a.startActivity(q) } catch (e: Exception) { Updates.failed("Android could not ask for your permission.") }; return }
        if (wanted && Updates.step == Updates.Step.READY && Updates.allowed(a)) { wanted = false; Updates.install(a, r) }
    }

    /** Opens Android's switch in this app's own task, so that going back leads here. */
    private fun permit(r: Release) {
        wanted = true; Prefs.updateWait = r.version
        for (i in listOf(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")), Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)))
            try { return a.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)) } catch (e: android.content.ActivityNotFoundException) { }
        a.toast("This device does not offer that.")
    }

    override fun build(): View = with(k) {
        val r = Updates.newer(a) ?: return@with col(m.gap, header("Updates"), text("You have the newest version.", 17))
        fun big(s: String, on: () -> Unit) = button(s, h = m.s(56), size = 17) { on() }.size(MATCH, m.s(56))
        fun wide(s: String, on: () -> Unit) = button(s, filled = false, size = if (m.narrow) 14 else 16) { on() }.weight(1f, m.tap)
        fun later() { Prefs.laterUpdate = Days.key(Days.today()); Updates.reset(); a.back() }
        fun load() { wanted = true; Updates.load(a, r); redraw() }
        val head = header("Version ${r.version}")
        val still = "You still have ${Updates.mine(a)}, and nothing has changed."
        when (Updates.step) {
            Updates.Step.LOADING -> col(m.gap, head, head("Downloading"), progress(Updates.got.toFloat() / r.size), text("${mb(Updates.got)} of ${mb(r.size)} MB", 16),
                text("You can leave this screen. The download goes on.", 15, lines = 2), spring(), button("Cancel", filled = false) { wanted = false; Updates.cancel() }.size(MATCH, m.tap))
            Updates.Step.FAILED -> col(m.gap, head, head("Not installed"), text("${Updates.error} $still", 17, lines = 6), spring(), big("Try again") { load() }, row(0, wide("Later") { later() }).size(MATCH, m.tap))
            Updates.Step.INSTALLING -> col(m.gap, head, head("Installing"), text("Android is replacing the app. It closes for a moment, then you can open it again.", 17, lines = 4), spring(),
                if (told) button("Ask Android again", filled = false) { told = false; Updates.install(a, r) }.size(MATCH, m.tap) else null)
            Updates.Step.READY -> if (!Updates.allowed(a)) col(m.gap, head, head("One switch to turn on"),
                text("Android needs your permission before Inklination can install its own updates. On the next screen, turn on \u201cAllow from this source\u201d, then go back.", 17, lines = 8),
                text("You only do this once. If Inklination closes, open it again and it goes on from here.", 16, lines = 4), spring(),
                big("Open Android settings") { permit(r) },
                row(0, wide("Not now") { later() }).size(MATCH, m.tap))
                else col(m.gap, head, head("Ready to install"), text("Version ${r.version} is on this tablet. The app closes for a moment while Android replaces it.", 17, lines = 4), spring(),
                    big("Install") { Updates.install(a, r); redraw() }, row(0, wide("Later") { later() }).size(MATCH, m.tap))
            else -> col(m.gap, head, text("You have ${Updates.mine(a)}. The download is ${mb(r.size)} MB.", 16, lines = 2), flow({ page }, { page = it; redraw() }, news(r)).fillH(),
                big("Download and install") { load() }, row(m.s(12), wide("Later") { later() }, wide("Not this one") { Prefs.skipUpdate = r.version; a.back() }).size(MATCH, m.tap))
        }
    }
}

/** What is new, shown once after an update, or whenever it is asked for in Settings. */
class NewsScreen(a: LauncherActivity, private var r: Release?, private val done: Boolean) : Screen(a) {
    override val tab = if (done) "Home" else "Settings"
    private var page = 0
    private var said = "Loading"
    override fun open() { if (r == null) work({ Updates.notes(a) }, { said = it; redraw() }) { r = it; redraw() } }
    override fun build(): View = with(k) {
        val v = r
        col(m.gap, if (done) title("Updated to ${v?.version}").size(MATCH, m.tap) else header("Version ${Updates.mine(a)}"),
            if (v == null) text(said, 17, lines = 4).fillH() else flow({ page }, { page = it; redraw() }, news(v)).fillH(),
            if (done) button("Close", h = m.s(56), size = 17) { a.back() }.size(MATCH, m.s(56)) else null)
    }
}

class AboutScreen(a: LauncherActivity) : Screen(a) {
    override val tab = "Settings"
    private var page = 0
    private var busy = false
    private var said: String? = null

    private fun check() {
        if (busy) return
        busy = true; said = null; redraw()
        work({ Updates.check(a) }, { busy = false; said = it; redraw() }) { busy = false; if (Updates.newer(a) != null) a.go(UpdateScreen(a)) else redraw() }
    }

    /** What the licenses ask for. BookOrbit wants its part shown here and not behind another link. */
    private fun notices(): List<View> = with(k) {
        fun web(n: String, url: String) = button(n, filled = false, trailing = R.drawable.ic_out, spread = true, size = if (m.narrow) 14 else 16) { a.launch(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }.size(MATCH, m.tap)
        val app = col(m.gap, text("Inklination is a home screen for e-ink tablets that opens your BookOrbit library, with a reader of its own.", 17, lines = 9),
            text("Free software under the GNU Affero General Public License, version 3, without warranty. You may use, study, share and change it.", 15, lines = 8),
            web("Inklination source code", "https://github.com/sglewis100/inklination"))
        // The wording here is set by BookOrbit's ADDITIONAL_TERMS.md, in app/assets/reader. Keep it, and keep the date current.
        val orbit = col(m.gap, web("Powered by BookOrbit", "https://github.com/bookorbit/bookorbit"),
            text("Copyright (C) 2025-2026 neon.\nAdditional copyright is held by the respective BookOrbit contributors.\nOriginal project: https://github.com/bookorbit/bookorbit", 15, lines = 8))
        val terms = col(m.gap, text("Licensed under the GNU Affero General Public License, version 3 only, with additional terms. This software is provided without warranty. You may redistribute and modify it under those terms.", 15, lines = 10),
            text("This is a modified version of BookOrbit and is not an official BookOrbit release. Modified 27 December 2026.", 15, bold = true, lines = 6))
        val others = col(m.gap, head("Also inside"),
            text("foliate-js by John Factotum, which lays out books. MIT License. Changed by BookOrbit and for Inklination.", 15, lines = 5),
            text("MuPDF by Artifex Software, which shows PDF files. GNU Affero General Public License, version 3.", 15, lines = 5),
            text("zip.js by Gildas Lormeau (BSD License) and fflate by Arjun Barrett (MIT License), which unpack books. noble-hashes by Paul Miller (MIT License).", 15, lines = 5),
            text("Text is set in Noto Serif and Noto Sans, under the SIL Open Font License.", 15, lines = 4))
        listOf(app, orbit, terms, others)
    }

    override fun build(): View = with(k) {
        val new = Updates.newer(a)
        val at = Prefs.checked.takeIf { it > 0 }?.let { "Checked " + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(it)) + "." }
        val state = when { busy -> "Looking for a newer version"; said != null -> said!!; new != null -> "Version ${new.version} is ready. ${at ?: ""}"; at != null -> "You have the newest version. $at"; else -> "Not checked for updates yet." }
        fun link(n: String, about: String?, on: () -> Unit) = col(0, row(m.s(12), col(m.s(2), text(n, 17, bold = true), about?.let { text(it, 14) }).weight(), icon(R.drawable.ic_next)).apply { click { on() }; contentDescription = n; size(MATCH, m.s(64)) }, line())
        val top = col(m.gap, col(m.s(4), text("Inklination ${Updates.mine(a)}", 22, font = Theme.display), text(state, 16, lines = 4)),
            (if (new != null) button("See version ${new.version}", h = m.s(56), size = 17) { a.go(UpdateScreen(a)) } else button("Check now", h = m.s(56), size = 17) { check() }).size(MATCH, m.s(56)))
        val daily = row(m.s(12), col(m.s(3), text("Look for updates every day", 16, bold = true, lines = 2), text("On Wi-Fi, from the home screen. It never installs by itself.", 14, lines = 3)).weight(),
            segments(listOf("Off", "On"), if (Prefs.lookDaily) 1 else 0, if (m.narrow) 13 else 15) { Prefs.lookDaily = it == 1; redraw() }.size(m.s(116), m.tap).also { it.contentDescription = "Look for updates every day" })
        val links = col(0, line(), link("What was new in ${Updates.mine(a)}", null) { a.go(NewsScreen(a, null, false)) })
        col(m.gap, header(if (m.narrow) "About" else "About and updates"), flow({ page }, { page = it; redraw() }, listOf(top, daily, links) + notices()).fillH())
    }
}
