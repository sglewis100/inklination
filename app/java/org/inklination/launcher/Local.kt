package org.inklination.launcher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Books saved on this device. */
object Local {
    private val index get() = File(Prefs.dir("data"), "books.json")
    private val books = LinkedHashMap<Int, Pair<Book, String>>()
    /** Books already finished when they were downloaded, or when tidying was switched on: kept until removed by hand. */
    private val keep = HashSet<Int>()

    @Synchronized fun load() {
        books.clear(); keep.clear()
        if (!index.exists()) return
        val o = try { JSONObject(index.readText()) } catch (e: Exception) { return }
        for (k in o.keys()) try {
            val e = o.getJSONObject(k)
            // Kept even if the file is not there now: storage may only not be ready yet.
            books[k.toInt()] = Book.saved(e.getJSONObject("book")) to e.getString("path")
            if (e.optBoolean("keep")) keep.add(k.toInt())
        } catch (e: Exception) { }
    }

    @Synchronized private fun save() {
        val o = JSONObject()
        for ((id, e) in books) o.put(id.toString(), JSONObject().put("book", e.first.json()).put("path", e.second).put("keep", id in keep))
        val t = File(index.path + ".new")
        t.writeText(o.toString())
        t.renameTo(index)
    }

    @Synchronized fun all(): List<Book> = books.values.filter { File(it.second).exists() }.map { it.first }.reversed()
    @Synchronized fun file(id: Int): File? = books[id]?.let { File(it.second) }?.takeIf { it.exists() }
    @Synchronized fun book(id: Int): Book? = if (file(id) == null) null else books[id]?.first
    @Synchronized fun add(b: Book, f: File) { books.remove(b.id); books[b.id] = b to f.path; keep.remove(b.id); if (b.finished || ended(b)) keep.add(b.id); save() }
    @Synchronized fun remove(id: Int) { books.remove(id)?.let { File(it.second).delete() }; keep.remove(id); save() }
    @Synchronized fun keepFinished() { for ((b, _) in books.values) if (b.finished || ended(b)) keep.add(b.id); save() }

    /**
     * Removes books that were finished on this tablet. The server has to agree that they are, which
     * also shows that KOReader has finished syncing them. Blocks.
     */
    fun tidy(c: Context): Int {
        if (!Prefs.tidy || !Api.signedIn) return 0
        // A book may still be open in KOReader behind the home screen.
        val open = c.getSystemService(android.app.ActivityManager::class.java).runningAppProcesses.orEmpty().any { it.processName.endsWith(":reader") }
        val done = synchronized(this) { books.values.map { it.first }.filter { it.id !in keep && ended(it) && !(open && it.id == Prefs.lastOpened) } }
        var n = 0
        for (b in done) {
            val s = JSONObject(Api.get("/books/${b.id}")).optJSONObject("readStatus")?.optString("status")
            if (s == "read" || s == "skimmed") { remove(b.id); n++ }
        }
        return n
    }

    fun place(b: Book): File {
        fun clean(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().trim('.').take(70)
        return File(Prefs.shared("books"), "${clean(b.author)} - ${clean(b.title)} (${b.id}).${b.format}")
    }

    /** The notes file KOReader keeps beside a book. */
    private fun notes(b: Book): String? {
        val f = file(b.id) ?: return null
        return File(f.path.substringBeforeLast('.') + ".sdr", "metadata.${f.extension}.lua").takeIf { it.exists() }?.readText()
    }
    /** How far KOReader says this book has been read. */
    fun progress(b: Book): Float? =
        notes(b)?.let { Regex("\\[\"percent_finished\"\\]\\s*=\\s*([0-9.eE-]+)").find(it)?.groupValues?.get(1)?.toFloatOrNull() } ?: b.progress
    /** Marked finished in KOReader. */
    private fun ended(b: Book) = notes(b)?.contains(Regex("\\[\"status\"\\]\\s*=\\s*\"complete\"")) == true

    fun read(c: Context, b: Book) {
        val f = file(b.id) ?: return
        Prefs.lastOpened = b.id
        Prefs.tellReader()
        c.startActivity(Intent(Intent.ACTION_VIEW, Uri.fromFile(f)).setClass(c, org.koreader.launcher.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
    }
}

/** Downloads run one at a time and carry on while other screens are open. */
object Downloads {
    class State(val book: Book) { @Volatile var pct = 0f; @Volatile var running = false; @Volatile var error: String? = null }

    private val pool = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val states = ConcurrentHashMap<Int, State>()
    /** Told about coarse steps only, because every redraw makes an e-ink screen flash. */
    var changed: (() -> Unit)? = null

    fun state(id: Int): State? = states[id]
    fun active(): List<State> = states.values.filter { it.error == null }.sortedByDescending { it.running }

    private fun tell() { main.post { changed?.invoke() } }

    const val NO_MOBILE = "Not on Wi-Fi. Downloads over mobile data are off in Settings."

    fun start(c: Context, b: Book) {
        states[b.id]?.let { if (it.error == null) return }
        val s = State(b)
        states[b.id] = s
        if (!Prefs.mobileDown && Net.mobile(c)) { s.error = NO_MOBILE; tell(); return }
        val app = c.applicationContext
        tell()
        pool.execute {
            s.running = true
            tell()
            try {
                // A queued download may start after the tablet has left Wi-Fi.
                if (!Prefs.mobileDown && Net.mobile(app)) throw ApiError(0, NO_MOBILE)
                var shown = 0f
                val f = Local.place(b)
                Api.download("/books/files/${b.fileId}/download", f) { p -> s.pct = p; if (p - shown >= .2f) { shown = p; tell() } }
                Local.add(b, f)
                states.remove(b.id)
            } catch (e: IOException) {
                s.error = if (e is ApiError && e.code == 403) "Your account may not download books." else e.message ?: "The download failed."
            }
            tell()
        }
    }
}
