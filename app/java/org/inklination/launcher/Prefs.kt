package org.inklination.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import java.io.File
import kotlin.reflect.KProperty

/**
 * Settings and private folders.
 */
@SuppressLint("StaticFieldLeak")
object Prefs {
    private lateinit var app: Context
    lateinit var sp: SharedPreferences
        private set

    fun init(c: Context) {
        app = c.applicationContext
        sp = app.getSharedPreferences("inklination", Context.MODE_PRIVATE)
    }

    fun dir(name: String): File = app.getDir("bo_$name", Context.MODE_PRIVATE)
    /** Where books live. App folder on shared storage, so no permission is needed. */
    fun shared(name: String): File = File(app.getExternalFilesDir(null) ?: dir("shared"), name).apply { mkdirs() }

    private class Str(val k: String, val d: String) {
        operator fun getValue(o: Any?, p: KProperty<*>): String = sp.getString(k, d) ?: d
        operator fun setValue(o: Any?, p: KProperty<*>, v: String) { sp.edit().putString(k, v).commit() }
    }
    private class Num(val k: String, val d: Int) {
        operator fun getValue(o: Any?, p: KProperty<*>): Int = sp.getInt(k, d)
        operator fun setValue(o: Any?, p: KProperty<*>, v: Int) { sp.edit().putInt(k, v).apply() }
    }
    private class Flag(val k: String, val d: Boolean) {
        operator fun getValue(o: Any?, p: KProperty<*>): Boolean = sp.getBoolean(k, d)
        operator fun setValue(o: Any?, p: KProperty<*>, v: Boolean) { sp.edit().putBoolean(k, v).apply() }
    }

    var font by Str("font", "serif")
    var customFont by Str("customFont", "")
    var customFontName by Str("customFontName", "")
    var color by Flag("color", true)
    var accent by Num("accent", 0xFF000000.toInt())
    var background by Str("background", "none")
    var lock by Str("lock", "off")
    var lockShown by Str("lockShown", "")
    /** The picture file that the tablet's own sleep screen can show. */
    var sleepFile by Str("sleepFile", "")
    /** Whether Inklination puts a lock screen of its own up when the tablet wakes. */
    var greet by Flag("greet", false)
    var sort by Str("sort", "lastReadAt")
    var sortDesc by Flag("sortDesc", true)
    var lastOpened by Num("lastOpened", 0)
    /** When that book was last open here, in milliseconds. */
    var openedAt: Long get() = sp.getLong("openedAt", 0L); set(v) { sp.edit().putLong("openedAt", v).apply() }
    /** That book, if it already counted as finished when it was opened: it is being read again. */
    var again by Num("again", 0)
    /** A book that was read on another device after that, or 0. */
    var elsewhere by Num("elsewhere", 0)
    var lastSync by Str("lastSync", "")

    // Updates of this app
    /** Whether GitHub is asked for a newer version once a day. */
    var lookDaily by Flag("lookDaily", true)
    /** When it last answered, in milliseconds. */
    var checked: Long get() = sp.getLong("checked", 0L); set(v) { sp.edit().putLong("checked", v).apply() }
    /** The newest version there, and what was new in the one that is running. */
    var release by Str("release", "")
    var ownNotes by Str("ownNotes", "")
    /** The version that was handed to Android, until it is known how that went. */
    var installing by Str("installing", "")
    /** The version whose installation waits for Android's permission. */
    var updateWait by Str("updateWait", "")
    var skipUpdate by Str("skipUpdate", "")
    /** The day the notice was put off. */
    var laterUpdate by Str("laterUpdate", "")

    /** The other catalogs that books are added from, with their sign-ins. */
    var catalogs by Str("catalogs", "[]")

    /** "auto", "portrait" or "landscape". */
    var turn by Str("turn", "auto")
    /** "off", "reading" or "always". */
    var awake by Str("awake", "off")
    var mobileDown by Flag("mobileDown", false)
    var mobileUp by Flag("mobileUp", false)
    var autoGet by Flag("autoGet", true)
    var tidy by Flag("tidy", false)
    /** Home sections in order; one that is switched off starts with a minus. */
    var home by Str("home", "")
    var pins by Str("pins", "[]")
    /** The day "Discover unread" was last dealt, so it keeps still for a day. */
    var dealt by Str("dealt", "")

    // The reader
    /** Whose reading records are in use, kept after signing out so that downloaded books keep their places. */
    var account by Str("account", "")
    var look by Str("look", "{}")
    var today by Str("today", "")
    /** Of today's reading here: what BookOrbit was told, and what of that the saved statistics hold. */
    var todaySent by Str("todaySent", "")
    var todayKnown by Str("todayKnown", "")
    var goal by Num("goal", 20)
    /** "sides", "right", "left" or "none". */
    var taps by Str("taps", "sides")
    var swipe by Flag("swipe", true)
    var volume by Flag("volume", true)
    var flip by Flag("flip", false)
    /** The screen is cleared after this many pages; 0 is never. */
    var flash by Num("flash", 10)
    var tags by Flag("tags", true)
    var online by Flag("online", false)
    var inkColor by Str("inkColor", "#FACC15")
    var inkStyle by Str("inkStyle", "highlight")
    var topBar by Flag("topBar", true)
    var bottomBar by Flag("bottomBar", true)
    var topFields by Str("topFields", "title,,clock")
    var bottomFields by Str("bottomFields", "chapterLeft,,percent")
    /** "top", "bottom" or "none". */
    var barLine by Str("barLine", "bottom")

    var recent: List<String>
        get() = JSONArray(sp.getString("recent", "[]")).let { a -> List(a.length()) { a.getString(it) } }
        set(v) { sp.edit().putString("recent", JSONArray(v).toString()).apply() }
}
