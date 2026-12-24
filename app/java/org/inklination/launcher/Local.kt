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

    @Synchronized fun load() {
        books.clear()
        if (!index.exists()) return
        val o = try { JSONObject(index.readText()) } catch (e: Exception) { return }
        for (k in o.keys()) try {
            val e = o.getJSONObject(k)
            if (File(e.getString("path")).exists()) books[k.toInt()] = Book.saved(e.getJSONObject("book")) to e.getString("path")
        } catch (e: Exception) { }
    }

    @Synchronized private fun save() {
        val o = JSONObject()
        for ((id, e) in books) o.put(id.toString(), JSONObject().put("book", e.first.json()).put("path", e.second))
        val t = File(index.path + ".new")
        t.writeText(o.toString())
        t.renameTo(index)
    }

    @Synchronized fun all(): List<Book> = books.values.map { it.first }.reversed()
    @Synchronized fun file(id: Int): File? = books[id]?.let { File(it.second) }?.takeIf { it.exists() }
    @Synchronized fun book(id: Int): Book? = books[id]?.first
    @Synchronized fun add(b: Book, f: File) { books.remove(b.id); books[b.id] = b to f.path; save() }
    @Synchronized fun remove(id: Int) { books.remove(id)?.let { File(it.second).delete() }; save() }

    fun place(b: Book): File {
        fun clean(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().trim('.').take(70)
        return File(Prefs.shared("books"), "${clean(b.author)} - ${clean(b.title)} (${b.id}).${b.format}")
    }

    /** How far KOReader says this book has been read, from the notes file it keeps beside it. */
    fun progress(b: Book): Float? {
        val f = file(b.id) ?: return b.progress
        val meta = File(f.path.substringBeforeLast('.') + ".sdr", "metadata.${f.extension}.lua")
        if (!meta.exists()) return b.progress
        return Regex("\\[\"percent_finished\"\\]\\s*=\\s*([0-9.eE-]+)").find(meta.readText())?.groupValues?.get(1)?.toFloatOrNull() ?: b.progress
    }

    fun read(c: Context, b: Book) {
        val f = file(b.id) ?: return
        Prefs.lastOpened = b.id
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

    fun start(b: Book) {
        states[b.id]?.let { if (it.error == null) return }
        val s = State(b)
        states[b.id] = s
        tell()
        pool.execute {
            s.running = true
            tell()
            try {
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
