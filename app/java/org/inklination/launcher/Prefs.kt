package org.inklination.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import java.io.File
import kotlin.reflect.KProperty

/**
 * Settings and private folders. KOReader empties the app's `files` folder whenever it installs a new
 * version of itself, so nothing of ours may be kept there: folders come from getDir instead.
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
    /** Where books and KOReader's own data live. App folder on shared storage, so no permission is needed. */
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
    var sort by Str("sort", "lastReadAt")
    var sortDesc by Flag("sortDesc", true)
    var lastOpened by Num("lastOpened", 0)
    var lastSync by Str("lastSync", "")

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

    /** The parts of these that KOReader, in its own process, has to know. */
    fun tellReader() {
        val turned = when (turn) { "portrait" -> 0; "landscape" -> 1; else -> -1 }
        try { File(shared("koreader"), "inklination_screen.txt").writeText("$turned ${if (awake == "off") 0 else 1}\n") }
        catch (e: java.io.IOException) { android.util.Log.w("Inklination", "screen settings not saved for KOReader") }
    }

    var recent: List<String>
        get() = JSONArray(sp.getString("recent", "[]")).let { a -> List(a.length()) { a.getString(it) } }
        set(v) { sp.edit().putString("recent", JSONArray(v).toString()).apply() }
}
