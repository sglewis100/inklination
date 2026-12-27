package org.inklination.launcher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * A highlight or a note. It is kept on this tablet first and sent to BookOrbit when there is a connection:
 * [id] is BookOrbit's number for it, 0 until it has one.
 */
class Mark(val key: String, @Volatile var id: Int, val cfi: String?, val pdf: JSONObject?, val page: Int?, val text: String, var color: String, var style: String,
           var note: String, val chapter: String, val made: String, var changed: Boolean = false, var gone: Boolean = false) {
    /** Goes up with every change, so that one made while the last is being sent is sent too. */
    var turn = 0
    fun json(): JSONObject = JSONObject().put("key", key).put("id", id).put("cfi", cfi).put("pdf", pdf).put("page", page).put("text", text).put("color", color)
        .put("style", style).put("note", note).put("chapter", chapter).put("made", made).put("changed", changed).put("gone", gone)

    companion object {
        private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k)
        fun saved(o: JSONObject) = Mark(o.getString("key"), o.optInt("id"), o.str("cfi"), o.optJSONObject("pdf"), if (o.isNull("page")) null else o.getInt("page"), o.optString("text"),
            o.optString("color"), o.optString("style"), o.optString("note"), o.optString("chapter"), o.optString("made"), o.optBoolean("changed"), o.optBoolean("gone"))
        fun sent(o: JSONObject) = Mark(UUID.randomUUID().toString(), o.getInt("id"), o.str("cfi"), o.optJSONObject("pdf"), o.optJSONObject("page")?.optInt("page"), o.str("text") ?: "",
            o.str("color") ?: "yellow", o.str("style") ?: "highlight", o.str("note") ?: "", o.str("chapterTitle") ?: "", o.str("highlightedAt") ?: o.str("createdAt") ?: "")
    }
}

/** A bookmark. */
class Star(val key: String, @Volatile var id: Int, val cfi: String?, val page: Int?, @Volatile var title: String, val made: String, var gone: Boolean = false, var changed: Boolean = false) {
    fun json(): JSONObject = JSONObject().put("key", key).put("id", id).put("cfi", cfi).put("page", page).put("title", title).put("made", made).put("gone", gone).put("changed", changed)
    companion object {
        fun saved(o: JSONObject) = Star(o.getString("key"), o.optInt("id"), if (o.isNull("cfi")) null else o.getString("cfi"), if (o.isNull("page")) null else o.getInt("page"),
            o.optString("title"), o.optString("made"), o.optBoolean("gone"), o.optBoolean("changed"))
        fun sent(o: JSONObject) = Star(UUID.randomUUID().toString(), o.getInt("id"), if (o.isNull("cfi")) null else o.getString("cfi"),
            if (o.isNull("pageIndex")) null else o.getInt("pageIndex"), o.optString("title"), o.optString("createdAt"))
    }
}

/** A place in a book. [page] counts from 0 and is only set for books made of pages. */
class Place(val cfi: String?, val page: Int?, val part: Float) {
    companion object {
        /** From one entry of BookOrbit's reading progress; null when nothing was ever saved. */
        fun sent(o: JSONObject): Place? {
            if (o.isNull("updatedAt")) return null
            val t = o.optJSONObject("text")
            return Place(t?.let { if (it.isNull("cfi")) null else it.getString("cfi") }, t?.let { if (it.isNull("page")) null else it.getInt("page") - 1 }, (o.optDouble("percentage", 0.0) / 100).toFloat())
        }
        fun time(o: JSONObject): String = (o.optJSONObject("text")?.let { if (it.isNull("updatedAt")) null else it.getString("updatedAt") }) ?: if (o.isNull("updatedAt")) "" else o.getString("updatedAt")
    }
}

/** Everything the reader remembers about one book. Read and changed under its own lock. */
class Journal(val book: Int, private val at: File) {
    var place: Place? = null
    var placed = 0L
    /** The place has moved since BookOrbit was last told. */
    var moved = false
    /** When BookOrbit last heard of a place that this tablet also knows about. */
    var known = ""
    val marks = ArrayList<Mark>()
    val stars = ArrayList<Star>()
    /** Reading times that still have to be sent. */
    val times = ArrayList<JSONObject>()
    var status: String? = null
    var stars5: Double? = null
    var finished = false
    /** Settings for this book only, or null to follow the ones for all books. */
    var look: JSONObject? = null
    /** Seconds spent on, and part of the book covered by, ordinary page turns: how fast this book is read. */
    var seconds = 0.0
    var covered = 0.0

    init {
        try { if (at.exists()) load(JSONObject(at.readText())) } catch (e: Exception) { android.util.Log.w("Inklination", "reading record not readable") }
    }

    private fun load(o: JSONObject) {
        o.optJSONObject("place")?.let { place = Place(if (it.isNull("cfi")) null else it.getString("cfi"), if (it.isNull("page")) null else it.getInt("page"), it.optDouble("part").toFloat()) }
        placed = o.optLong("placed"); moved = o.optBoolean("moved"); known = o.optString("known")
        o.optJSONArray("marks")?.objects()?.mapTo(marks) { Mark.saved(it) }
        o.optJSONArray("stars")?.objects()?.mapTo(stars) { Star.saved(it) }
        o.optJSONArray("times")?.objects()?.let { times.addAll(it) }
        status = if (o.isNull("status")) null else o.getString("status"); stars5 = if (o.isNull("rating")) null else o.getDouble("rating")
        finished = o.optBoolean("finished"); look = o.optJSONObject("look"); seconds = o.optDouble("seconds", 0.0); covered = o.optDouble("covered", 0.0)
    }

    @Synchronized fun save() {
        val o = JSONObject().put("placed", placed).put("moved", moved).put("known", known).put("marks", JSONArray(marks.map { it.json() })).put("stars", JSONArray(stars.map { it.json() }))
            .put("times", JSONArray(times)).put("status", status).put("rating", stars5).put("finished", finished).put("look", look).put("seconds", seconds).put("covered", covered)
        place?.let { o.put("place", JSONObject().put("cfi", it.cfi).put("page", it.page).put("part", it.part.toDouble())) }
        val t = File(at.path + ".new")
        try { t.writeText(o.toString()); if (!t.renameTo(at)) throw IOException() } catch (e: IOException) { android.util.Log.w("Inklination", "reading record not saved") }
    }

    /** Books with a number below zero are not in BookOrbit, so nothing about them is sent. */
    val tracked get() = book > 0
    val waiting: Boolean @Synchronized get() = tracked && (moved || times.isNotEmpty() || status != null || stars5 != null || marks.any { it.id == 0 || it.changed || it.gone } || stars.any { it.id == 0 || it.gone || it.changed })
    @Synchronized fun shown(): List<Mark> = marks.filter { !it.gone }
    @Synchronized fun starred(): List<Star> = stars.filter { !it.gone }

    companion object {
        private val open = ConcurrentHashMap<String, Journal>()
        /** Records belong to one account, so that another person signing in does not get or send them. */
        private fun folder(): File {
            if (Api.signedIn) { val key = Api.sha(Api.server + "\n" + Api.user).take(16); if (Prefs.account != key) Prefs.account = key }
            return File(Prefs.dir("reading"), Prefs.account.ifEmpty { "none" }).apply { mkdirs() }
        }
        fun of(book: Int): Journal { val f = File(folder(), "$book.json"); return open.getOrPut(f.path) { Journal(book, f) } }
        fun exists(book: Int) = File(folder(), "$book.json").exists()
        fun all(): List<Journal> = folder().listFiles().orEmpty().mapNotNull { it.name.removeSuffix(".json").toIntOrNull() }.map { of(it) }
        /** Gives what was read and marked in one book to another that holds the same file, unless that one has a record of its own. */
        fun move(from: Int, to: Int) {
            val f = File(folder(), "$from.json"); val t = File(folder(), "$to.json")
            open.remove(f.path)
            if (t.exists()) f.delete() else { open.remove(t.path); f.renameTo(t) }
        }
        fun now(): String = Instant.ofEpochMilli(System.currentTimeMillis() + Api.skew).toString()
    }
}

/** Sends what was read, marked and noted to BookOrbit, and brings back what was done elsewhere. */
object Sync {
    private val pool = Executors.newSingleThreadExecutor()
    @Volatile var busy = false
        private set
    /** Null until the first try. */
    @Volatile var worked: Boolean? = null
        private set
    private fun denied(e: ApiError) = e.code in 400..499 && e.code !in listOf(401, 408, 429)

    /** Syncs one book. [done] is told, off the main thread, whether it all went through. */
    fun book(id: Int, done: (Boolean) -> Unit = {}) = if (id > 0) go({ one(Journal.of(id)) }, done) else Unit
    /** Syncs every book with something left to send. */
    fun rest(done: (Boolean) -> Unit = {}) = go({ for (j in Journal.all()) if (j.waiting) one(j) }, done)

    private fun go(run: () -> Unit, done: (Boolean) -> Unit) {
        if (!Api.signedIn) return
        pool.execute {
            busy = true
            val ok = try { run(); true } catch (e: Exception) { android.util.Log.w("Inklination", "sync stopped: ${e.javaClass.simpleName} ${(e as? ApiError)?.code ?: ""}"); false }
            busy = false; worked = ok
            if (ok) Prefs.lastSync = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
            done(ok)
        }
    }

    private fun one(j: Journal) {
        val file = Local.book(j.book)?.fileId ?: 0
        times(j); marks(j, file); stars(j, file); place(j, file)
        j.stars5?.let { r -> attempt { Api.patch("/books/${j.book}/personal-rating", JSONObject().put("rating", r)) }; synchronized(j) { if (j.stars5 == r) j.stars5 = null } }
        j.status?.let { s -> attempt { Api.patch("/books/${j.book}/status", JSONObject().put("status", s)) }; synchronized(j) { if (j.status == s) j.status = null } }
        j.save()
    }

    /** Runs a request. One the server will never accept is given up, so that it does not hold up the rest. */
    private fun attempt(run: () -> Unit): Boolean = try { run(); true } catch (e: ApiError) { if (!denied(e)) throw e; android.util.Log.w("Inklination", "server refused: ${e.code}"); false }

    private fun times(j: Journal) {
        while (true) {
            val t = synchronized(j) { j.times.firstOrNull() } ?: return
            synchronized(Today.turn) { if (attempt { Api.post("/books/files/${t.getInt("file")}/sessions", t.getJSONObject("body")) }) Today.sent(t.getJSONObject("body")) }
            synchronized(j) { j.times.remove(t); j.save() }
        }
    }

    private fun place(j: Journal, file: Int) {
        if (file == 0) return
        val (p, at) = synchronized(j) { if (!j.moved) return; j.place!! to j.placed }
        val text = JSONObject().put("cfi", p.cfi ?: JSONObject.NULL).put("page", p.page?.plus(1) ?: JSONObject.NULL)
        var answer: JSONObject? = null
        attempt {
            answer = JSONObject(Api.put("/reading-progress", JSONObject().put("writes", JSONArray().put(JSONObject().put("fileId", file).put("kind", "text")
                .put("percentage", (p.part * 100).toDouble().coerceIn(0.0, 100.0)).put("editedAt", Instant.ofEpochMilli(at + Api.skew).toString()).put("text", text))))).getJSONArray("results").getJSONObject(0)
        }
        synchronized(j) {
            // A newer place from elsewhere is left for the reader to ask about, so it does not count as known.
            answer?.let { if (it.optString("status") == "saved") j.known = Place.time(it.getJSONObject("progress")) }
            if (j.placed == at) j.moved = false
            j.save()
        }
    }

    private fun same(a: Mark, b: Mark) = a.text == b.text && a.page == b.page && a.cfi == b.cfi && (a.pdf == null) == (b.pdf == null) && a.pdf?.optInt("page") == b.pdf?.optInt("page") &&
        (a.pdf == null || a.pdf.optJSONObject("rect")?.let { r -> val s = b.pdf!!.optJSONObject("rect"); s != null && Math.abs(r.optDouble("x") - s.optDouble("x")) < 1 && Math.abs(r.optDouble("y") - s.optDouble("y")) < 1 } != false)

    private fun marks(j: Journal, file: Int) {
        val path = "/books/${j.book}/annotations"
        val there = JSONArray(Api.get(path + if (file != 0) "?readerFileId=$file" else "")).objects().map { Mark.sent(it) }
        val here = synchronized(j) {
            // One whose answer was lost on the way was still saved there.
            for (m in j.marks) if (m.id == 0 && !m.gone) there.firstOrNull { t -> same(t, m) && j.marks.none { it.id == t.id } }?.let { t -> m.id = t.id; if (t.color != m.color || t.style != m.style || t.note != m.note) m.changed = true }
            j.marks.removeAll { it.gone && it.id == 0 }
            j.marks.toList()
        }
        val old = here.filter { it.id != 0 }.map { it.id }.toSet()
        for (m in here) {
            val turn = m.turn
            if (m.gone) { attempt { Api.delete("$path/${m.id}") }; synchronized(j) { j.marks.remove(m) } }
            else if (m.id == 0) {
                val o = JSONObject().put("text", m.text).put("color", m.color).put("style", m.style)
                if (m.note.isNotEmpty()) o.put("note", m.note)
                if (m.chapter.isNotEmpty()) o.put("chapterTitle", m.chapter.take(500))
                if (m.cfi != null) o.put("cfi", m.cfi) else { o.put("bookFileId", file); if (m.pdf != null) o.put("pdf", m.pdf) else o.put("page", JSONObject().put("page", m.page)) }
                attempt { m.id = JSONObject(Api.post(path, o)).getInt("id") }
                synchronized(j) { if (m.turn != turn && m.id != 0) m.changed = true; j.save() }
            } else if (m.changed) {
                val there404 = !attempt { Api.patch("$path/${m.id}", JSONObject().put("color", m.color).put("style", m.style).put("note", if (m.note.isEmpty()) JSONObject.NULL else m.note)) }
                synchronized(j) { if (m.turn == turn) m.changed = false; if (there404 && there.none { it.id == m.id }) j.marks.remove(m) }
            }
        }
        synchronized(j) {
            val ids = there.map { it.id }.toSet()
            j.marks.removeAll { it.id in old && it.id !in ids && !it.changed && !it.gone }
            val sent = here.filter { it.id in old && !it.gone }.map { it.id }.toSet()
            for (t in there) {
                val i = j.marks.indexOfFirst { it.id == t.id }
                if (i < 0) { if (here.none { it.id == t.id && it.gone }) j.marks.add(t) }
                else if (t.id in sent && here.first { it.id == t.id }.turn == 0 && !j.marks[i].changed && !j.marks[i].gone) { val m = j.marks[i]; m.color = t.color; m.style = t.style; m.note = t.note }
            }
            for (m in j.marks) if (!m.changed) m.turn = 0
            j.save()
        }
    }

    private fun stars(j: Journal, file: Int) {
        val path = "/books/${j.book}/bookmarks"
        val f = if (file != 0) "readerFileId=$file" else ""
        val there = (JSONArray(Api.get("$path?$f")).objects() + (if (Local.book(j.book)?.format == "pdf") JSONArray(Api.get("$path?kind=page&$f")).objects() else emptyList()))
            .filter { it.isNull("positionSeconds") }.map { Star.sent(it) }.distinctBy { it.id }
        val here = synchronized(j) {
            for (s in j.stars) if (s.id == 0 && !s.gone) there.firstOrNull { t -> t.cfi == s.cfi && t.page == s.page && j.stars.none { it.id == t.id } }?.let { s.id = it.id }
            j.stars.removeAll { it.gone && it.id == 0 }
            j.stars.toList()
        }
        val old = here.filter { it.id != 0 }.map { it.id }.toSet()
        val renamed = HashSet<Int>()
        for (s in here) {
            if (s.gone) { attempt { Api.delete("$path/${s.id}") }; synchronized(j) { j.stars.remove(s) } }
            else if (s.id == 0) {
                val o = JSONObject().put("title", s.title.take(500).ifBlank { "Bookmark" })
                if (s.cfi != null) o.put("cfi", s.cfi) else o.put("page", s.page).put("bookFileId", file)
                val sent = s.title
                attempt { s.id = JSONObject(Api.post(path, o)).getInt("id") }
                synchronized(j) { if (s.title == sent) s.changed = false }
            } else if (s.changed) {
                val sent = s.title
                attempt { Api.patch("$path/${s.id}", JSONObject().put("title", sent.take(500))) }
                synchronized(j) { if (s.title == sent) s.changed = false }
                renamed.add(s.id)
            }
        }
        synchronized(j) {
            val ids = there.map { it.id }.toSet()
            j.stars.removeAll { it.id in old && it.id !in ids && !it.gone }
            for (t in there) {
                val s = j.stars.firstOrNull { it.id == t.id }
                if (s == null) { if (here.none { it.id == t.id && it.gone }) j.stars.add(t) } else if (!s.changed && s.id !in renamed) s.title = t.title
            }
            j.save()
        }
    }
}

/** Counts reading time the way BookOrbit's own reader does: it stops after five quiet minutes, and leaves out anything under ten seconds. */
class Timer(private val j: Journal, private val file: Int, private val part: () -> Float) {
    private var id = ""
    private var from = 0L
    private var ran = 0L
    @Volatile private var since = 0L
    private var last = 0L
    private var first = 0f
    private val quiet = 5 * 60_000L

    /** Something was done in the book. */
    fun touch() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (since != 0L && now - last > quiet) stop()
        if (since == 0L) { id = UUID.randomUUID().toString(); from = System.currentTimeMillis(); ran = 0; since = now; first = part() }
        last = now
        running = this
    }

    /** Milliseconds read since the book was opened or taken up again. */
    fun session(): Long = if (since == 0L) 0 else min(android.os.SystemClock.elapsedRealtime(), last + quiet) - since
    private fun min(a: Long, b: Long) = if (a < b) a else b

    companion object {
        /** The one of the book that is being read, if any. */
        @Volatile var running: Timer? = null
            private set
    }

    fun stop() {
        if (since == 0L) return
        val ms = session()
        since = 0L
        if (running === this) running = null
        if (ms < 10_000 || !j.tracked) return
        val end = part()
        Today.add((ms / 1000).toInt())
        fun iso(t: Long) = Instant.ofEpochMilli(t + Api.skew).toString()
        val body = JSONObject().put("sessionId", id).put("startedAt", iso(from)).put("endedAt", iso(from + ms)).put("durationSeconds", ms / 1000)
            .put("progressDelta", Math.round((end - first) * 1e6) / 1e4).put("endProgress", (end * 100).toDouble().coerceIn(0.0, 100.0)).put("sessionType", "read")
        if (file != 0) synchronized(j) { j.times.add(JSONObject().put("file", file).put("body", body)); j.save() }
    }
}

/** Seconds read on this tablet today. */
object Today {
    /** Held while reading time is sent or the statistics are asked for, so that no time is counted twice. */
    val turn = Any()
    // Versions before 0.2.2 did not count what was sent: take it that all of it was.
    init { if (Prefs.todaySent == "") { val s = Prefs.today.ifBlank { "0 0" }; Prefs.todaySent = s; Prefs.todayKnown = s } }
    private fun of(s: String): Int = s.split(" ").let { if (it[0] == Days.key(Days.today())) it.getOrNull(1)?.toIntOrNull() ?: 0 else 0 }
    /** Keeps count of the part BookOrbit has been told about. */
    @Synchronized fun sent(body: JSONObject) {
        val end = try { Instant.parse(body.optString("endedAt")).toEpochMilli() - Api.skew } catch (e: java.time.DateTimeException) { return }
        if (java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(end)) == Days.key(Days.today())) Prefs.todaySent = "${Days.key(Days.today())} ${of(Prefs.todaySent) + body.optInt("durationSeconds")}"
    }
    /** To be called right before BookOrbit is asked for its statistics, which hold what it was told until then. */
    fun counting(): String = "${Days.key(Days.today())} ${of(Prefs.todaySent)}"
    /** What was read here that the statistics saved last do not have yet, with the book that is open now. */
    fun missing(): Int = (seconds() + ((Timer.running?.session() ?: 0L) / 1000).toInt() - of(Prefs.todayKnown)).coerceAtLeast(0)
    fun seconds(): Int = Prefs.today.split(" ").let { if (it[0] == Days.key(Days.today())) it.getOrNull(1)?.toIntOrNull() ?: 0 else 0 }
    fun add(s: Int) { Prefs.today = "${Days.key(Days.today())} ${seconds() + s}" }
}
