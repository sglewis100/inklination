package org.inklination.launcher

import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Space
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.max
import kotlin.math.min

internal fun size(bytes: Long) = if (bytes <= 0) "" else if (bytes < 100_000) "${bytes / 1000 + 1} KB" else String.format(Locale.getDefault(), "%.1f MB", bytes / 1e6)
internal fun percent(p: Float) = "${(p * 100).toInt()}%"
internal fun pages(total: Int, per: Int) = max(1, (total + per - 1) / max(1, per))

/**
 * Opens a saved book. One that is being read but is not on this tablet is downloaded and then opened, unless that is
 * switched off; any other shows its page first.
 */
internal fun Screen.tap(b: Book) {
    if (Local.file(b.id) != null) return Local.read(a, b)
    a.go(BookScreen(a, b, tab, get = Prefs.autoGet && !b.finished && (b.progress ?: 0f) > 0.005f))
}

internal fun Screen.note(b: Book): String {
    val here = Local.file(b.id) != null
    val p = Local.progress(b) ?: 0f
    return when { b.finished -> "Finished"; p > 0.005f -> "Reading, ${percent(p)}"; b.id < 0 -> "Not in BookOrbit"; here -> "On device"; else -> "On server" }
}

internal fun Screen.cover(b: Book, w: Int, caption: Boolean): View {
    val v = CoverView(a, b, w, m.px(2))
    val cell = if (!caption) v else k.col(m.s(2), v, k.gapH(m.s(2)), k.text(b.title, 14, bold = true), k.text(note(b), 13))
    with(k) { cell.click { tap(b) } }
    cell.contentDescription = "${b.title}, ${b.author}, ${note(b)}"
    cell.setOnLongClickListener { a.go(BookScreen(a, b, tab)); true }
    return cell
}

internal fun Screen.bookRow(b: Book, h: Int, extra: String, action: View?): View {
    val th = h - m.s(18)
    val r = k.row(m.s(if (m.narrow) 10 else 14), CoverView(a, b, th * 2 / 3, m.px(2)),
        with(k) { col(m.s(2), text(b.title, if (m.narrow) 16 else 19, font = Theme.display), text(b.author, 15), if (m.small) null else text(extra, 14)).weight() }, action)
    return with(k) { FrameLayout(a).apply {
        addView(r, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(line(), FrameLayout.LayoutParams(MATCH, m.px(2), Gravity.BOTTOM))
        click { tap(b) }
        contentDescription = "${b.title}, ${b.author}, $extra"
        size(MATCH, h)
    } }
}

internal fun Screen.header(title: String, right: View? = null): View = with(k) {
    row(m.s(12), iconButton(R.drawable.ic_prev, "Back") { a.back() }, title(title).weight(), right).size(MATCH, m.tap)
}

internal fun Screen.message(s: String, action: String? = null, on: () -> Unit = {}): View = with(k) {
    col(m.gap, text(s, 17, lines = 6), action?.let { button(it, h = m.s(56), size = 17) { on() } })
}

internal fun Screen.getButton(b: Book, w: Int): View {
    val s = Downloads.state(b.id)
    return with(k) {
        when {
            Local.file(b.id) != null -> button("Read") { Local.read(a, b) }.size(w, m.tap)
            s != null && s.error == null -> col(m.s(6), text(if (s.running) "Getting ${percent(s.pct)}" else "Queued", 14, bold = true), progress(s.pct)).size(w, WRAP)
            b.fileId == 0 -> text("No readable file", 14, lines = 2).size(w, WRAP)
            else -> button(if (s?.error != null) "Try again" else "Download", filled = false) { Downloads.start(a, b) }.size(w, m.tap)
        }
    }
}

// Home ------------------------------------------------------------------------------------------

/** One part of the home screen after the current book. Its key is what settings remember. */
class Section(val key: String, val name: String, val path: String? = null, val body: JSONObject? = null, val shelf: Shelf? = null)

object Sections {
    /** Highlights are asked for in this number; the home screen shows as many as fit. */
    const val QUOTES = "/annotations?page=1&pageSize=6&sortBy=createdAt&sortDir=desc"
    const val ME = "/auth/me"
    private fun scroller(type: String, n: Int) = "/dashboard/scrollers/$type?limit=$n"
    private val fixed = listOf(
        Section("up", "Up next"),
        Section("stats", "Your reading"),
        Section("continue", "Continue reading", scroller("continue-reading", 12)),
        Section("added", "Recently added", scroller("recently-added", 12)),
        Section("want", "Want to read", scroller("want-to-read", 12)),
        Section("series", "Up next in series", scroller("up-next-in-series", 12)),
        Section("discover", "Discover unread", scroller("random", 12)),
        Section("quotes", "From your highlights", QUOTES))

    private fun pins(): List<Shelf> = JSONArray(Prefs.pins).objects().map { Shelf(it.getString("name"), it.getString("kind"), it.getInt("id"), it.getString("value")) }
    private fun same(x: Shelf, y: Shelf) = x.kind == y.kind && x.id == y.id && x.value == y.value
    fun pinned(s: Shelf) = pins().any { same(it, s) }
    fun pin(s: Shelf, on: Boolean) {
        val now = pins().filter { !same(it, s) } + if (on) listOf(s) else emptyList()
        Prefs.pins = JSONArray(now.map { JSONObject().put("name", it.name).put("kind", it.kind).put("id", it.id).put("value", it.value) }).toString()
    }

    /** Collections and SmartScopes shown on the person's home page in BookOrbit itself. */
    private fun fromServer(): List<Shelf> = try {
        val all = Api.cached(ME)?.let { JSONObject(it) }?.optJSONObject("settings")?.optJSONObject("dashboardShelfConfig")?.optJSONArray("scrollers")?.objects() ?: emptyList()
        all.filter { it.optBoolean("enabled") }.sortedBy { it.optInt("order") }.mapNotNull {
            when (it.optString("type")) {
                "collection" -> Shelf(it.optString("label", "Collection"), "collection", it.getInt("collectionId"))
                "smart-scope" -> Shelf(it.optString("label", "SmartScope"), "scope", it.getInt("smartScopeId"))
                else -> null
            }
        }
    } catch (e: org.json.JSONException) { emptyList() }

    /** Every section in the chosen order, and whether it is shown. New ones come last and are shown. */
    fun all(): List<Pair<Section, Boolean>> {
        val shelves = pins().let { p -> p + fromServer().filter { s -> p.none { same(it, s) } } }
        val every = fixed + shelves.map { val (path, q) = it.request(0, 12, null, 0); Section("${it.kind}:${it.id}:${it.value}", it.name, path, q, it) }
        val told = Prefs.home.split("\n").filter { it.isNotEmpty() }
        val known = told.mapNotNull { t -> every.firstOrNull { it.key == t.removePrefix("-") }?.let { it to !t.startsWith("-") } }
        return known + every.filter { s -> known.none { it.first.key == s.key } }.map { it to true }
    }
    fun save(l: List<Pair<Section, Boolean>>) { Prefs.home = l.joinToString("\n") { (s, on) -> if (on) s.key else "-" + s.key } }
}

/** A passage marked in a book, with the note written beside it. */
class Quote(private val o: JSONObject) {
    private fun JSONObject.str(k: String) = if (isNull(k)) "" else optString(k).trim()
    val id = o.optInt("id")
    val bookId = o.optInt("bookId")
    val text = o.str("text")
    val note = o.str("note")
    val book = o.str("bookTitle").ifEmpty { "Untitled" }
    val author = o.str("author")
    val chapter = o.str("chapterTitle")
    val day = Days.said(o.str("highlightedAt").ifEmpty { o.str("createdAt") })
    fun with(note: String) = Quote(JSONObject(o.toString()).put("note", note))
    companion object { fun list(s: String) = JSONObject(s).getJSONArray("items").objects().map { Quote(it) }.filter { it.text.isNotEmpty() || it.note.isNotEmpty() } }
}

/** [changed] is told when the passage's note was edited or the passage was deleted. */
internal fun Screen.quote(q: Quote, lines: Int, changed: () -> Unit = {}): View = with(k) {
    val words = col(m.s(4), if (q.text.isEmpty()) null else text("\u201C${q.text.trim('"', '\u201C', '\u201D')}\u201D", 17, lines = lines, font = Theme.reading),
        if (q.note.isEmpty()) null else text("Note: ${q.note}", 15, bold = true, lines = 2), text(listOf(q.book, q.author).filter { it.isNotEmpty() }.joinToString(", "), 14))
    row(m.s(12), View(a).apply { setBackgroundColor(Theme.booksDark); layoutParams = LinearLayout.LayoutParams(m.px(4), MATCH) }, words.weight()).apply {
        click { a.go(QuoteScreen(a, q, tab, false, changed)) }; if (q.id != 0 && q.bookId != 0) hold { a.go(QuoteScreen(a, q, tab, true, changed)) }; contentDescription = "${q.text} ${q.book}" }
}

class HomeScreen(a: LauncherActivity) : Screen(a) {
    private val shelves = HashMap<String, List<Book>>()
    private var quotes = emptyList<Quote>()
    private var stats: ReadingStats? = null
    private var year: Int? = null
    var offline = false
        private set
    private var page = 0
    private val reading get() = shelves["continue"] ?: emptyList()

    /** Fills the screen from the last answers. */
    private fun recall() {
        fun <T> saved(path: String, body: JSONObject? = null, use: (String) -> T) { try { Api.cached(path, body)?.let { use(it) } } catch (e: org.json.JSONException) { } }
        for ((s, _) in Sections.all()) if (s.path != null) saved(s.path, s.body) {
            if (s.key == "quotes") quotes = Quote.list(it) else shelves[s.key] = Book.cards(JSONObject(it).let { o -> o.optJSONArray("books") ?: o.getJSONArray("items") }) }
        saved(ReadingStats.PATH) { stats = ReadingStats(it) }
        saved(FinishedBooks.path()) { year = FinishedBooks(it).year.sum() }
    }

    override fun open() {
        Updates.daily(a)
        // Signed out, what was read here since still counts.
        if (!Api.signedIn) { stats = stats?.let { ReadingStats.cached() }; return }
        val lost = offline
        offline = false
        recall()
        // Everything is asked for first and drawn once, so that the panel does not flash for each answer.
        work({
            var changed = false
            fun ask(path: String, body: JSONObject? = null) {
                val old = Api.cached(path, body)
                try { if (Api.fetch(path, body) != old) changed = true }
                // An older server, or an account without a permission, only goes without that one section.
                catch (e: ApiError) { if (e.code !in listOf(400, 403, 404)) throw e }
            }
            ask(Sections.ME)
            for ((s, on) in Sections.all()) if (s.path != null && (on || s.key == "continue" || s.key == "series")) {
                if (s.key == "discover") { val day = Days.key(Days.today()); if (Prefs.dealt == day && Api.cached(s.path) != null) continue; Prefs.dealt = day }
                ask(s.path, s.body)
            }
            try { if (newer()) changed = true } catch (e: ApiError) { if (e.code !in listOf(400, 403, 404)) throw e }
            ask(ReadingStats.PATH)
            ask(FinishedBooks.path())
            Prefs.lastSync = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(Date())
            changed
        }, { offline = true; redraw() }) { if (it || lost) { recall(); redraw(); LockArt.update(a) } }
    }

    /**
     * Whether BookOrbit's current book was read elsewhere since a book was last open here. Its order alone does not tell:
     * the list may be older than what this tablet is just sending, and a book opened without turning a page is not in it.
     * Blocks. True when the answer is a new one.
     */
    private fun newer(): Boolean {
        val top = Api.cached(Sections.all().first { it.first.key == "continue" }.first.path!!)?.let { Book.cards(JSONObject(it).getJSONArray("books")).firstOrNull() }
        val opened = Prefs.openedAt
        val id = if (top == null || top.id == Prefs.lastOpened || top.fileId == 0) 0 else {
            val at = JSONObject(Api.get("/reading-progress?fileId=${top.fileId}")).getJSONArray("items").objects().firstOrNull()?.let { Place.time(it) } ?: ""
            val ms = try { java.time.Instant.parse(at).toEpochMilli() - Api.skew } catch (e: java.time.DateTimeException) { 0L }
            if (ms > opened) top.id else 0
        }
        // A book may have been opened while this was asked.
        if (id == Prefs.elsewhere || opened != Prefs.openedAt) return false
        Prefs.elsewhere = id
        return true
    }

    private fun up(now: Book): List<Book> =
        (reading.filter { it.id != now.id } + (shelves["series"] ?: emptyList()) + Local.all().filter { it.id != now.id && !it.finished }).distinctBy { it.id }

    /** What a section would show now, or null when there is nothing in it. */
    private fun fill(s: Section, now: Book?): ((Int, Int) -> View)? {
        if (s.key == "stats") return if (stats == null) null else { _, h -> yours(h) }
        if (s.key == "quotes") return if (quotes.isEmpty()) null else { _, h -> passages(h) }
        val list = if (s.key == "up") (if (now == null) emptyList() else up(now)) else (shelves[s.key] ?: emptyList()).filter { it.id != now?.id }
        return if (list.isEmpty()) null else { w, h -> covers(s, list, w, h) }
    }

    override fun build(): View = with(k) {
        val other = reading.firstOrNull { it.id == Prefs.elsewhere }
        val last = Local.book(Prefs.lastOpened)?.takeIf { b -> (!b.finished || Prefs.again == b.id) && !Local.ended(b) }
        val now = other ?: last ?: reading.firstOrNull() ?: Local.all().firstOrNull { !it.finished } ?: Local.all().firstOrNull()
        val find = iconButton(R.drawable.ic_search, "Search") { a.go(SearchScreen(a)) }
        if (!Api.signedIn && now == null) return@with col(m.gap, row(0, Space(a).weight(), find).size(MATCH, m.tap), title("Welcome to Inklination", lines = 2),
            message("Connect to your BookOrbit server to see your library here.", "Connect to a server") { a.go(ServerScreen(a)) })

        val parts = Sections.all().filter { it.second }.mapNotNull { (s, _) -> fill(s, now)?.let { s to it } }
        Fill(a) { w, h ->
            val room = h - m.tap - m.gap
            val head = m.s(16) * 3 / 2 + m.s(9)
            val sideways = m.wpx > m.hpx
            // The first page: the current book, today's figures, and as many sections as still fit, in the chosen order.
            val main: LinearLayout = when {
                now != null -> col(m.gap, hero(now), if (Api.signedIn) null else message("You are signed out of BookOrbit. Books on this device still open.", "Sign in") { a.go(ServerScreen(a)) }, figures())
                parts.isEmpty() -> col(m.gap, title("Nothing open yet"), message(if (offline) "The server could not be reached, and no books are saved on this device." else "Pick something from your library to start reading.",
                    "Open library") { a.go(LibraryScreen(a, Shelf("All Books")), clear = true) })
                else -> col(m.gap, title("Nothing open yet"))
            }
            val start = updateNotice()?.let { col(m.gap, it, main) } ?: main
            start.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val left = room - start.measuredHeight - m.gap
            val fits = when { left < head + m.px(96) -> 0; else -> max(1, (left + m.gap) / (head + m.px(150) + m.gap)) }
            fun share(n: Int) = (left - m.gap * (n - 1)) / n
            // Covers shrink to the room there is, but figures and passages need a certain height. With fewer sections each gets more.
            fun fit(p: Pair<Section, (Int, Int) -> View>, h: Int) = p.first.key != "stats" && p.first.key != "quotes" || p.second(w, h).let {
                it.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)); it.measuredHeight <= h }
            var most = min(fits, parts.size)
            while (most > 0 && !parts.take(most).all { fit(it, share(most)) }) most--
            val first = parts.take(most)
            val rest = parts.drop(most)
            // The pages after it: equal slots, tall enough for four covers across with their titles.
            val cover = ((w - 3 * m.s(12)) / 4).coerceAtMost(m.px(150)) * 3 / 2
            val slots = max(1, (room + m.gap) / (head + min(cover, m.px(210)) + m.gap))
            val n = 1 + (rest.size + slots - 1) / slots
            page = page.coerceIn(0, n - 1)
            val p = object : Pager { override fun prev() { if (page > 0) { page--; redraw() } }; override fun next() { if (page < n - 1) { page++; redraw() } } }
            pager = if (n > 1) p else null

            val date = SimpleDateFormat(if (m.narrow) "EEE, MMM d" else "EEEE, MMMM d", Locale.getDefault()).format(Date())
            val said = if (offline) "Offline" else if (!Api.signedIn || m.w < 600) null else Prefs.lastSync.takeIf { it.isNotEmpty() }?.let { "Synced $it" }
            fun turn(icon: Int, name: String, on: Boolean, go: () -> Unit) = iconButton(icon, name) { go() }.apply { usable(on) }
            val top = row(m.s(if (m.narrow) 8 else 12), text(date, bold = true).weight(), said?.let { text(it) }, if (n > 1) text("${page + 1} of $n") else null,
                if (n > 1) turn(R.drawable.ic_up, "Previous page", page > 0) { p.prev() } else null, if (n > 1) turn(R.drawable.ic_down, "Next page", page < n - 1) { p.next() } else null, find).size(MATCH, m.tap)
            val body = if (page == 0) {
                val each = if (first.isEmpty()) 0 else share(first.size)
                col(m.gap, start, *first.map { (_, make) -> make(w, each).size(MATCH, each) }.toTypedArray())
            } else {
                val each = (room - m.gap * (slots - 1)) / slots
                col(m.gap, *rest.drop((page - 1) * slots).take(slots).map { (_, make) -> make(w, each).size(MATCH, each) }.toTypedArray())
            }
            col(m.gap, top, body.fillH()).also { if (sideways) it.setPadding(0, 0, 0, 0) }
        }
    }

    /** A heading that opens the whole list when there is one. */
    private fun heading(s: Section, open: (() -> Unit)?): View = with(k) {
        if (open == null) head(s.name) else row(m.s(4), head(s.name), icon(R.drawable.ic_next, size = 16)).apply { click(open); contentDescription = "${s.name}, show all" }
    }

    private fun covers(s: Section, list: List<Book>, w: Int, h: Int): View = with(k) {
        val gap = m.s(12)
        val room = h - m.s(16) * 3 / 2 - m.s(9)
        val words = (m.text(14) + m.text(13)).toInt() * 14 / 10 + m.s(10)
        var n = 4
        var cw = min(room * 2 / 3, (w - (n - 1) * gap) / n)
        while (n < list.size && (n + 1) * cw + n * gap <= w) n++
        if (n * cw + (n - 1) * gap > w) cw = (w - (n - 1) * gap) / n
        val named = cw * 3 / 2 + words <= room && cw >= m.px(74)
        val shown = list.take(n)
        val spread = if (shown.size == n && n > 1) (w - n * cw) / (n - 1) else gap
        val open = when {
            s.shelf != null -> { -> a.go(LibraryScreen(a, s.shelf), clear = false) }
            s.key == "added" -> { -> a.go(LibraryScreen(a, Shelf("Recent Books", "recent"))) }
            else -> null
        }
        col(m.s(9), heading(s, open), row(spread, *shown.map { cover(it, cw, named).size(cw, WRAP) }.toTypedArray(), align = Gravity.TOP))
    }

    /** The last seven days beside the month's and year's figures. */
    private fun yours(h: Int): View = with(k) {
        val s = stats!!
        val today = Days.today().get(Calendar.DAY_OF_MONTH)
        val month = s.lastDays(today).map { it.second }
        val week = s.lastDays(7)
        fun fig(n: String, l: String) = col(m.s(2), text(n, if (m.small) 20 else 24, font = Theme.display), text(l, 14))
        val figs = grid(2, m.s(10), m.s(12), listOf(fig(Days.short(week.sumOf { it.second }), "this week"), fig(Days.short(month.sum()), "this month"),
            fig("${month.count { it > 0 }}", "days read"), fig(year?.toString() ?: "0", "finished")))
        val room = h - m.s(16) * 3 / 2 - m.s(9) - (m.text(13) * 2.7f).toInt()
        val chart = columns(week.map { (it.second + 30) / 60 }, week.map { it.first }, min(room, m.s(130)), Theme.time, Theme.timeDark, 6)
        col(m.s(9), heading(Section("stats", "Your reading")) { a.go(StatsScreen(a), clear = true) }, row(m.s(20), chart.weight(1.15f, chart.layoutParams.height), figs.weight(), align = Gravity.TOP))
    }

    private fun passages(h: Int): View = with(k) {
        val room = h - m.s(16) * 3 / 2 - m.s(9)
        val lines = if (m.narrow) 3 else 2
        val each = (m.text(17) * 1.4f * lines + m.text(14) * 1.5f).toInt() + m.s(16)
        col(m.s(9), heading(Section("quotes", "From your highlights")) { a.go(NotebookScreen(a)) }, *quotes.take(max(1, room / each)).map { quote(it, lines) { open(); redraw() } }.toTypedArray())
    }

    private fun hero(b: Book): View = with(k) {
        val sideways = m.wpx > m.hpx
        val w = m.px(when { sideways -> m.h * .22f; m.small -> 100f; m.narrow -> 150f; m.big -> m.w * .3f; else -> m.w * .3f })
        val p = Local.progress(b) ?: 0f
        val size = when { m.small -> 24; m.narrow -> 27; m.big -> 42; else -> 34 } * (if (b.title.length > 28) .8f else 1f)
        val here = Local.file(b.id) != null
        val s = Downloads.state(b.id)
        val go = when {
            here -> button(if (p > 0.005f) "Resume reading" else "Start reading", h = m.s(56), size = 18) { Local.read(a, b) }
            s != null && s.error == null -> button("Downloading", filled = false, h = m.s(56), size = 18) { a.go(AddScreen(a)) }
            else -> button(if (!Prefs.autoGet) "Download to read" else if (p > 0.005f) "Resume reading" else "Start reading", h = m.s(56), size = 18) { a.go(BookScreen(a, b, "Home", get = Prefs.autoGet)) }
        }.size(MATCH, m.s(56))
        val info = col(m.s(4), text(b.title, size, lines = if (m.small) 2 else 3, font = Theme.display), text(b.author, 17), b.series?.let { text(it, 15) }, spring(),
            text(percent(p) + " read", 15, bold = true), k.gapH(m.s(3)), progress(p), if (m.narrow) null else k.gapH(m.s(10)), if (m.narrow) null else go)
        val cover = CoverView(a, b, w, m.px(2)).apply { click { a.go(BookScreen(a, b, "Home")) } }
        info.minimumHeight = w * 3 / 2 // as tall as the cover, or taller when the title needs it
        val r = row(m.s(if (m.narrow) 14 else 22), cover, info.weight(1f, WRAP), align = Gravity.TOP)
        if (m.narrow) col(m.s(12), r, go) else r
    }

    private fun figures(): View? = with(k) {
        val s = stats ?: return@with null
        val f = if (m.small) 22 else if (m.narrow) 24 else 26
        fun fig(n: String, l: String) = col(m.s(2), text(n, f, font = Theme.display), text(l, 14))
        val week = s.lastDays(7)
        val chart = if (m.narrow) null else bars(week.map { it.second }, m.s(44), m.s(3)).size(m.s(140), m.s(44))
        val r = row(m.s(10), fig(Days.time(s.today), "read today").weight(), fig(if (s.streak == 1) "1 day" else "${s.streak} days", "in a row").weight(),
            year?.let { fig("$it", "this year").weight(.8f) }, chart)
        r.setPadding(0, m.s(12), 0, m.s(12))
        with(k) { r.click { a.go(StatsScreen(a), clear = true) } }
        r.contentDescription = "Reading statistics"
        col(0, line(), r, line())
    }
}

/** Finished books by month, from the server. */
class FinishedBooks(json: String) {
    val year = IntArray(12)
    init { val y = Days.today().get(Calendar.YEAR); for (o in JSONObject(json).getJSONArray("months").objects()) if (o.getInt("year") == y) year[o.getInt("month") - 1] = o.getInt("count") }
    companion object { fun path() = "/user-statistics/finished-books?period=${Days.today().get(Calendar.YEAR)}" }
}

private fun Kit.bars(v: List<Int>, h: Int, gap: Int, color: Int = Theme.time, last: Int = Theme.timeDark): View = object : View(c) {
    val p = android.graphics.Paint()
    override fun onDraw(g: android.graphics.Canvas) {
        val top = max(1, v.maxOrNull() ?: 1)
        val s = (width + gap).toFloat() / v.size
        v.forEachIndexed { i, x -> p.color = if (i == v.size - 1) last else color
            g.drawRect(i * s, height - max(if (x > 0) m.px(3).toFloat() else m.px(1).toFloat(), height.toFloat() * x / top), (i + 1) * s - gap, height.toFloat(), p) }
    }
}.apply { layoutParams = LinearLayout.LayoutParams(MATCH, h); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }

// Library ---------------------------------------------------------------------------------------

class LibraryScreen(a: LauncherActivity, val shelf: Shelf, private var filter: Int = 0) : Screen(a) {
    override val tab = "Library"
    private var page = 0
    private var per = 0
    private var total = 0
    private var books: List<Book>? = null
    private var error: String? = null
    private var asked = ""
    private val seed = Random().nextInt(1 shl 30)

    private fun load(n: Int) {
        if (filter == 1) {
            val all = Local.all()
            total = all.size
            page = page.coerceIn(0, pages(total, n) - 1)
            books = all.drop(page * n).take(n)
            return
        }
        val (path, q) = shelf.request(page, n, listOf(null, null, "unread", "finished")[filter], seed)
        if (path + q == asked) return
        asked = path + q
        books = null
        error = null
        val mine = asked
        live(path, q, { if (mine == asked) { error = it; redraw() } }) { if (mine == asked) { val o = JSONObject(it); total = o.getInt("total"); books = Book.cards(o.getJSONArray("items")) } }
    }

    private fun turn(d: Int) { val p = page + d; if (per > 0 && p in 0 until pages(total, per)) { page = p; redraw() } }

    override fun build(): View = with(k) {
        val canPin = shelf.kind !in listOf("all", "recent", "random")
        val pinned = canPin && Sections.pinned(shelf)
        val name = row(m.s(8), title(shelf.name, if (shelf.name.length > 10) 27 else 34).apply { layoutParams = LinearLayout.LayoutParams(WRAP, WRAP) }, icon(R.drawable.ic_down, size = 24)).apply {
            click { a.go(BrowseScreen(a, false)) }; contentDescription = "${shelf.name}. Browse by something else" }
        val top = row(m.s(8), name.weight(), iconButton(R.drawable.ic_search, "Search") { a.go(SearchScreen(a)) },
            if (canPin) iconButton(R.drawable.ic_pin, if (pinned) "Remove from home" else "Pin to home", filled = pinned) {
                Sections.pin(shelf, !pinned); a.toast(if (pinned) "No longer pinned to home." else "Pinned to home."); redraw() }
            else if (m.narrow) iconButton(R.drawable.ic_plus, "Add books", filled = true) { a.go(AddScreen(a)) } else button("Add books", icon = R.drawable.ic_plus) { a.go(AddScreen(a)) }).size(MATCH, m.tap)
        // The title may be long; it gives way before the buttons do.
        (name.getChildAt(0) as android.widget.TextView).maxWidth = m.wpx - 2 * m.pad - (if (m.rail) m.railW else 0) - 2 * m.tap - m.s(if (m.narrow || canPin) 60 else 170)
        col(m.gap, top, segments(listOf("All", "On device", "Unread", "Finished"), filter, if (m.narrow) 13 else 15) { filter = it; page = 0; asked = ""; redraw() },
            Fill(a) { w, h -> grid(w, h) }.fillH())
    }

    private fun grid(w: Int, h: Int): View = with(k) {
        val room = h - m.tap - m.gap
        val gx = m.s(if (m.narrow) 14 else 18)
        val gy = m.s(if (m.small) 8 else 14)
        val words = (m.text(14) + m.text(13)).toInt() * 14 / 10 + m.s(10)
        // Try every sensible grid and keep the one that fills the panel best.
        var cols = 1; var rows = 1; var cw = 1; var best = 0L
        val least = if (m.small) 74 else if (m.narrow) 78 else 94
        for (c in (if (m.narrow) 3 else 3)..8) for (r in 1..6) {
            val x = min((w - (c - 1) * gx) / c, ((room - (r - 1) * gy) / r - words) * 2 / 3)
            if (x < m.px(least)) continue
            val seen = min(x, m.px(170)).toLong() // past this size, more books beat bigger covers
            val area = c * r * seen * seen
            if (area > best) { best = area; cols = c; rows = r; cw = x }
        }
        if (best == 0L) { cols = max(1, w / m.px(110)); cw = min((w - (cols - 1) * gx) / cols, max(1, room - words) * 2 / 3) }
        per = cols * rows
        load(per)
        val p = object : Pager { override fun prev() = turn(-1); override fun next() = turn(1) }
        pager = p
        val slot = (w - (cols - 1) * gx) / cols
        val list = books
        val body: View = when {
            list == null && error != null -> message(error!!, "Try again") { asked = ""; redraw() }
            list == null -> text("Loading", 17)
            list.isEmpty() -> message(when (filter) { 1 -> "No books are saved on this device yet."; 2 -> "No unread books here."; 3 -> "No finished books here."; else -> "This list is empty." })
            else -> col(gy, *list.chunked(cols).map { r -> row(gx, *r.map { cover(it, cw, true).size(slot, WRAP) }.toTypedArray(), align = Gravity.TOP) }.toTypedArray())
        }
        val by = if (filter == 1) "Newest first" else if (!shelf.sortable) (if (shelf.kind == "random") "Shuffled" else "Newest first") else null
        val label = SORTS.firstOrNull { it.second == Prefs.sort }?.first ?: "Title"
        val left = if (by != null) text(by) else row(0, button(if (m.narrow) label else "Sort: $label", filled = false, trailing = R.drawable.ic_down) { a.go(SortScreen(a) { page = 0; asked = "" }) })
        val n = pages(total, per)
        col(0, body.fillH(), pager(if (m.narrow) "${page + 1} of $n" else "Page ${page + 1} of $n", left, p, page > 0, page < n - 1))
    }
}

private class Kind(val name: String, val icon: Int, val about: String, val open: (LauncherActivity, Boolean) -> Screen)

private fun list(a: LauncherActivity, add: Boolean, s: Shelf): Screen = if (add) AddListScreen(a, s) else LibraryScreen(a, s)

private val KINDS = listOf(
    Kind("All Books", R.drawable.ic_all, "Everything") { a, add -> list(a, add, Shelf("All Books")) },
    Kind("Recent Books", R.drawable.ic_recent, "Newest first") { a, add -> list(a, add, Shelf("Recent Books", "recent")) },
    Kind("Series", R.drawable.ic_series, "In reading order") { a, add -> GroupScreen(a, "Series", add) },
    Kind("Authors", R.drawable.ic_authors, "A to Z") { a, add -> GroupScreen(a, "Authors", add) },
    Kind("Random Books", R.drawable.ic_random, "Surprise me") { a, add -> list(a, add, Shelf("Random Books", "random")) },
    Kind("Libraries", R.drawable.ic_libs, "Your shelves") { a, add -> GroupScreen(a, "Libraries", add) },
    Kind("Collections", R.drawable.ic_coll, "Hand picked") { a, add -> GroupScreen(a, "Collections", add) },
    Kind("SmartScopes", R.drawable.ic_scope, "Saved filters") { a, add -> GroupScreen(a, "SmartScopes", add) })

/** Places in the library that are not lists of books to download. */
private val MORE = listOf(
    Kind("History", R.drawable.ic_history, "What you have read") { a, _ -> HistoryScreen(a) },
    Kind("Notebook", R.drawable.ic_note, "Highlights and notes") { a, _ -> NotebookScreen(a) },
    Kind("Requests", R.drawable.ic_request, "Ask for a book") { a, _ -> RequestsScreen(a) })

private fun Screen.kinds(h: Int, add: Boolean): View = with(k) {
    val all = if (add) KINDS else KINDS + MORE
    val rows = (all.size + 1) / 2
    val g = if (add) m.gap else m.gap * 3 / 4
    val cell = min((h - (rows - 1) * g) / rows, m.s(150))
    grid(2, g, g, all.map { x ->
        row(m.s(if (m.narrow) 9 else 14), icon(x.icon, size = if (m.narrow) 24 else 32),
            col(m.s(3), text(x.name, if (m.narrow) 15 else 18, bold = true, lines = if (m.small) 2 else 1), if (cell > m.px(58)) text(x.about, 14) else null).weight()).apply {
            background = tappable(box()); setPadding(m.s(if (m.narrow) 10 else 16), 0, m.s(8), 0)
            click { a.go(x.open(a, add)) }; contentDescription = x.name
        }
    }, cell)
}

class BrowseScreen(a: LauncherActivity, private val add: Boolean) : Screen(a) {
    override val tab = "Library"
    override fun build(): View = with(k) { col(m.gap, header("Browse by"), Fill(a) { _, h -> kinds(h, add) }.fillH()) }
}

class SortScreen(a: LauncherActivity, private val changed: () -> Unit) : Screen(a) {
    override val tab = "Library"
    private var page = 0
    override fun build(): View = with(k) {
        col(m.gap, header("Sort by", button(if (m.narrow) "Show" else "Show books") { a.back() }),
            segments(listOf("Ascending", "Descending"), if (Prefs.sortDesc) 1 else 0) { Prefs.sortDesc = it == 1; changed(); redraw() },
            Fill(a) { _, h ->
                val least = max(m.tap, m.px(44))
                val whole = (h / least) >= 11
                val rows = if (whole) 11 else max(1, (h - m.tap - m.gap) / least)
                val rh = min((if (whole) h else h - m.tap - m.gap) / rows, m.s(64))
                val n = pages(SORTS.size, rows * 2)
                page = page.coerceIn(0, n - 1)
                val now = SORTS.drop(page * rows * 2).take(rows * 2)
                fun column(l: List<Pair<String, String>>) = col(0, line(), *l.map { (name, key) ->
                    val on = Prefs.sort == key
                    FrameLayout(a).apply {
                        setBackgroundColor(if (on) Theme.accent else WHITE)
                        addView(row(m.s(6), text(name, 16, bold = true, color = if (on) Theme.ink(Theme.accent) else BLACK).weight(), if (on) icon(R.drawable.ic_check, Theme.ink(Theme.accent), 20) else null)
                            .apply { setPadding(m.s(10), 0, m.s(8), 0) }, FrameLayout.LayoutParams(MATCH, MATCH))
                        addView(line(1f), FrameLayout.LayoutParams(MATCH, max(1, m.px(1)), Gravity.BOTTOM))
                        click { Prefs.sort = key; changed(); redraw() }
                        contentDescription = name; isSelected = on
                        size(MATCH, rh)
                    }
                }.toTypedArray())
                val p = object : Pager { override fun prev() { if (page > 0) { page--; redraw() } }; override fun next() { if (page < n - 1) { page++; redraw() } } }
                pager = p
                col(0, row(m.s(if (m.narrow) 10 else 18), column(now.take(rows)).weight(), column(now.drop(rows)).weight(), align = Gravity.TOP).fillH(),
                    if (whole) null else pager("${page + 1} of $n", text("22 ways to sort"), p, page > 0, page < n - 1))
            }.fillH())
    }
}

/** Series, authors, libraries, collections and SmartScopes, one page at a time. */
class GroupScreen(a: LauncherActivity, private val kind: String, private val add: Boolean) : Screen(a) {
    override val tab = "Library"
    private class Entry(val name: String, val about: String, val covers: List<Pair<Int, String>>, val shelf: Shelf)
    private var page = 0
    private var total = 0
    private var asked = ""
    private var error: String? = null
    private var entries: List<Entry>? = null
    private val paged = kind == "Series" || kind == "Authors"

    private fun count(n: Int) = if (n == 1) "1 book" else "$n books"

    private fun load(n: Int) {
        val path = when (kind) {
            "Series" -> "/series?page=$page&size=$n"
            "Authors" -> "/authors?page=$page&size=$n&sort=sortName"
            "Libraries" -> "/libraries"
            "Collections" -> "/collections"
            else -> "/smart-scopes"
        }
        if (path == asked) return
        asked = path
        entries = null
        error = null
        live(path, null, { if (path == asked) { error = it; redraw() } }) { s ->
            if (path != asked) return@live
            val items = if (paged) JSONObject(s).let { total = it.getInt("total"); it.getJSONArray("items") } else JSONArray(s).also { total = it.length() }
            entries = items.objects().map { o ->
                val name = o.getString("name")
                val id = o.getInt("id")
                when (kind) {
                    "Series" -> { val v = o.optJSONObject("coverVersionByBookId"); val ids = o.optJSONArray("coverBookIds")
                        val read = o.optInt("readCount"); val of = o.optInt("bookCount")
                        Entry(name, listOfNotNull(o.optJSONArray("authors")?.strings()?.firstOrNull(), count(of) + if (read > 0) ", $read finished" else "").joinToString("\n"),
                            if (ids == null) emptyList() else List(min(3, ids.length())) { ids.getInt(it) to (v?.optString("${ids.getInt(it)}") ?: "1") }, Shelf(name, "series", id, name)) }
                    "Authors" -> Entry(name, count(o.optInt("bookCount")), if (o.isNull("coverBookId")) emptyList() else listOf(o.optInt("coverBookId") to o.optString("coverVersion", "1")), Shelf(name, "author", id, name))
                    "Libraries" -> Entry(name, "", emptyList(), Shelf(name, "library", id))
                    "Collections" -> Entry(name, count(o.optInt("bookCount")), emptyList(), Shelf(name, "collection", id))
                    else -> Entry(name, if (o.isNull("bookCount")) "" else count(o.optInt("bookCount")), emptyList(), Shelf(name, "scope", id))
                }
            }
        }
    }

    override fun build(): View = with(k) {
        col(m.gap, header(kind), Fill(a) { _, h ->
            val art = kind == "Series" || kind == "Authors"
            val rh = m.s(if (!art) 68 else if (m.small) 80 else 100)
            val room = h - m.tap - m.gap - m.px(2)
            val per = max(1, room / rh)
            load(per)
            val n = pages(total, per)
            page = page.coerceIn(0, n - 1)
            val p = object : Pager { override fun prev() { if (page > 0) { page--; redraw() } }; override fun next() { if (page < n - 1) { page++; redraw() } } }
            pager = p
            val list = entries?.let { if (paged) it else it.drop(page * per).take(per) }
            val th = rh - m.s(20)
            val body: View = when {
                list == null && error != null -> message(error!!, "Try again") { asked = ""; redraw() }
                list == null -> text("Loading", 17)
                list.isEmpty() -> message("There are no ${kind.lowercase()} on your server yet.".replace("smartscopes", "SmartScopes"))
                else -> col(0, line(), *list.map { e ->
                    val stack = if (!art) null else FrameLayout(a).apply {
                        val tw = th * 2 / 3
                        e.covers.forEachIndexed { i, (id, v) -> addView(CoverView(a, Book(id, e.name, emptyList(), null, null, 0, "", 0, v, null), tw, m.px(2)).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
                            FrameLayout.LayoutParams(tw, th).apply { leftMargin = i * tw * 46 / 100 }) }
                        size(if (kind == "Series") tw + tw * 92 / 100 else tw, th)
                    }
                    val lines = e.about.split("\n").filter { it.isNotEmpty() && !(m.small && e.about.contains("\n") && it == e.about.substringBefore("\n")) }
                    FrameLayout(a).apply {
                        addView(row(m.s(if (m.narrow) 12 else 16), stack, col(m.s(3), text(e.name, if (m.narrow) 16 else 20, lines = 2, font = Theme.display), *lines.map { text(it, 15) }.toTypedArray()).weight(), icon(R.drawable.ic_next)),
                            FrameLayout.LayoutParams(MATCH, MATCH))
                        addView(line(), FrameLayout.LayoutParams(MATCH, m.px(2), Gravity.BOTTOM))
                        click { a.go(list(a, add, e.shelf)) }
                        contentDescription = "${e.name}, ${lines.joinToString()}"
                        size(MATCH, rh)
                    }
                }.toTypedArray())
            }
            col(0, body.fillH(), pager(if (m.narrow) "${page + 1} of $n" else "Page ${page + 1} of $n", text(if (list == null) "" else "$total in all"), p, page > 0, page < n - 1))
        }.fillH())
    }
}

/** One book. With [get] it is downloaded at once; it then opens by itself if this page is still showing. */
class BookScreen(a: LauncherActivity, private val b: Book, override val tab: String, private val get: Boolean = false) : Screen(a) {
    private class Rating(val from: String, val stars: Double, val count: Int)
    private var ratings = emptyList<Rating>()
    private var about = ""
    private var extra = emptyList<Pair<String, String>>()
    private var page = 0
    private var opening = false
    private var said: String? = null

    override fun open() {
        if (get && b.fileId != 0 && Local.file(b.id) == null) fetch()
        if (Api.signedIn && b.id > 0) live("/books/${b.id}") { s ->
            val o = JSONObject(s)
            fun str(k: String) = if (o.isNull(k)) "" else o.optString(k)
            ratings = (o.optJSONArray("communityRatings")?.objects() ?: emptyList()).filter { it.optDouble("rating", 0.0) > 0 }
                .map { Rating(source(it.optString("provider")), it.getDouble("rating"), it.optInt("ratingCount")) }.sortedByDescending { it.count }
            about = android.text.Html.fromHtml(str("description"), android.text.Html.FROM_HTML_MODE_COMPACT).toString().trim()
            extra = listOf("Pages" to str("pageCount"), "Published" to str("publishedYear")).filter { it.second.isNotEmpty() && it.second != "0" }
        }
    }

    private fun source(key: String) = mapOf("goodreads" to "Goodreads", "google" to "Google Books", "amazon" to "Amazon", "hardcover" to "Hardcover", "openLibrary" to "Open Library",
        "itunes" to "Apple Books", "audible" to "Audible", "kobo" to "Kobo", "ranobedb" to "RanobeDB")[key] ?: key.replaceFirstChar { it.uppercase() }

    private fun fetch() { opening = Prefs.autoGet; Downloads.start(a, b) }
    /** Called when a download changes. */
    fun arrived() { if (opening && Local.file(b.id) != null) { opening = false; Local.read(a, b) } }

    override fun build(): View = with(k) {
        val here = Local.file(b.id) != null
        val p = Local.progress(b) ?: 0f
        val s = Downloads.state(b.id)
        val w = min(m.px(min(m.w, m.h) * .36f), m.px(m.h * .22f))
        val read = if (p > 0.005f) "Resume reading" else "Start reading"
        val main: View = when {
            here -> button(read, h = m.s(56), size = 18) { Local.read(a, b) }.size(MATCH, m.s(56))
            s != null && s.error == null -> col(m.s(8), text(if (s.running) "Downloading, ${percent(s.pct)}" else "Waiting for another download", 16, bold = true), progress(s.pct),
                if (opening) text("It opens when it is ready.", 14) else null)
            b.fileId == 0 -> text("This book has no file this app can open. It reads EPUB, Kindle, FB2, PDF, CBZ and TXT.", 16, lines = 3)
            else -> button(if (s?.error != null) "Try the download again" else if (Prefs.autoGet) read else "Download", h = m.s(56), size = 18) { fetch(); redraw() }.size(MATCH, m.s(56))
        }
        val facts = listOfNotNull(b.series?.let { "Series" to it }, "Status" to note(b), if (b.fileId != 0) "File" to listOf(b.format.uppercase(), size(b.size)).filter { it.isNotEmpty() }.joinToString(", ") else null) + extra
        val top = col(m.gap, row(m.s(if (m.narrow) 14 else 22), CoverView(a, b, w, m.px(2)), col(m.s(6), text(b.title, if (m.narrow) 24 else 32, lines = 4, font = Theme.display), text(b.authors.joinToString(", ").ifEmpty { b.author }, 17, lines = 2)).weight(), align = Gravity.TOP),
            s?.error?.let { text(it, 15, bold = true, lines = 3) }, main)
        // A copy that was read without BookOrbit can still go there, with the place and highlights in it.
        val send = if (b.id > 0 || !here) null else col(m.s(8), text("This copy is not in BookOrbit, so your place and highlights are only kept on this tablet.", 15, lines = 4), said?.let { text(it, 15, bold = true, lines = 3) },
            button("Add to BookOrbit", filled = false) { said = null; pickLibrary(0, { said = it; redraw() }) { l -> val j = Adding.send(a, b, l); a.swap(this@BookScreen, AddingScreen(a, j.key)) } }.size(MATCH, m.tap))
        val stars = if (ratings.isEmpty()) null else col(m.s(10), head("Community ratings"), grid(if (m.narrow) 2 else 3, m.s(10), m.s(10), ratings.take(if (m.narrow) 4 else 6).map { r ->
            col(m.s(5), text(r.from, 14, bold = true), row(m.s(8), text(String.format(Locale.getDefault(), "%.2f", r.stars), 24, font = Theme.display), stars(r.stars)),
                text(if (r.count == 1) "1 rating" else if (r.count > 0) String.format(Locale.getDefault(), "%,d ratings", r.count) else "out of 5", 13)).apply {
                background = box(); val e = m.s(10); setPadding(e, e, e, e); contentDescription = "${r.from}: ${r.stars} out of 5, ${r.count} ratings" } }))
        val list = col(0, line(), *facts.map { (l, v) -> col(0, row(m.s(12), text(l, 16), text(v, 16, bold = true).weight().apply { gravity = Gravity.END }).size(MATCH, m.s(44)), line(1f)) }.toTypedArray())
        val words = if (about.isEmpty()) null else col(m.s(8), head("About this book"), text(about, 16, lines = if (m.small) 14 else 18, font = Theme.reading))
        val drop = if (here) button("Remove from device", filled = false) { Local.remove(b.id); redraw() }.size(MATCH, m.tap) else null
        col(m.gap, header("Book"), flow({ page }, { page = it; redraw() }, listOfNotNull(top, send, stars, list, drop, words)).fillH())
    }

    /** Five stars, filled as far as the rating goes. */
    private fun stars(v: Double): View = object : View(a) {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(g: android.graphics.Canvas) {
            val d = min(height.toFloat(), width / 5f)
            val y = height / 2f
            val path = android.graphics.Path()
            for (i in 0 until 5) for (j in 0 until 10) {
                val r = d * if (j % 2 == 0) .47f else .2f
                val t = Math.PI * (j / 5.0 - .5)
                val px = d * (i + .5f) + r * Math.cos(t).toFloat(); val py = y + r * Math.sin(t).toFloat()
                if (j == 0) path.moveTo(px, py) else path.lineTo(px, py)
                if (j == 9) path.close()
            }
            p.style = android.graphics.Paint.Style.FILL; p.color = Theme.booksDark
            g.save(); g.clipRect(0f, 0f, (d * v).toFloat(), height.toFloat()); g.drawPath(path, p); g.restore()
            p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = m.px(1.2f).toFloat(); p.color = BLACK; g.drawPath(path, p)
        }
    }.apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; layoutParams = LinearLayout.LayoutParams(0, m.s(16), 1f) }
}

// Search ----------------------------------------------------------------------------------------

class SearchScreen(a: LauncherActivity, private val add: Boolean = false, private var q: String = "") : Screen(a) {
    override val tab = if (add) "Library" else "Home"
    override val low = true
    private var books: List<Book>? = null
    private var total = 0
    private var page = 0
    private var error: String? = null
    private var asked = ""
    private var fresh = true

    override fun open() { if (q.isNotBlank()) search(q) }

    private fun search(s: String) {
        q = s.trim()
        a.hideKeyboard()
        if (q.isEmpty()) return
        fresh = false
        Prefs.recent = (listOf(q) + Prefs.recent.filter { !it.equals(q, true) }).take(3)
        page = 0; books = null; error = null; asked = ""
        redraw()
    }

    private fun load(n: Int) {
        if (q.isEmpty()) return
        val (path, body) = Shelf("Search", "search", value = q).request(page, n, null, 0)
        if (path + body == asked) return
        asked = path + body
        books = null
        val mine = asked
        live(path, body, { if (mine == asked) { // Offline, the saved books can still be searched.
            val found = Local.all().filter { b -> (b.title + " " + b.authors.joinToString(" ") + " " + (b.series ?: "")).contains(q, true) }
            if (found.isEmpty()) error = it else { books = found.take(n); total = min(n, found.size) }
            redraw() } }) { if (mine == asked) { val o = JSONObject(it); total = o.getInt("total"); books = Book.cards(o.getJSONArray("items")) } }
    }

    override fun build(): View = with(k) {
        val h = m.s(56)
        val e = EditText(a).apply {
            setText(q); hint = if (m.narrow) "Title or author" else "Title, author or series"; contentDescription = "Search your books"
            background = null; setPadding(0, 0, 0, 0); isSingleLine = true
            typeface = Theme.sansBold; setTextColor(BLACK); setHintTextColor(0xFF595959.toInt())
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, m.text(if (m.narrow) 18 else 21))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { v, _, _ -> search(v.text.toString()); true }
        }
        if (fresh) e.post { e.requestFocus(); (a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(e, 0) }
        val bar = row(m.s(10), iconButton(R.drawable.ic_prev, "Back", size = h) { a.back() },
            row(m.s(12), icon(R.drawable.ic_search, size = 24), e.weight(1f, MATCH)).apply { background = box(width = 3f); setPadding(m.s(14), 0, m.s(10), 0) }.weight(1f, h))
        val recents = Prefs.recent
        val chips = if (recents.isEmpty()) null else col(m.s(9), head("Recent searches"), row(m.s(9), *recents.map { r -> button(r, filled = false) { search(r) } }.toTypedArray()))
        if (q.isEmpty()) return@with col(m.gap, bar, chips)
        col(m.gap, bar, Fill(a) { _, fh ->
            // At least four results, with a lower page bar and shorter rows if that is what it takes.
            val bar = m.tap * 5 / 6
            val top = (m.text(16) * 1.4f).toInt()
            val room = fh - bar - m.foot - top - m.s(8) - m.px(2)
            val per = max(min(4, max(1, room / m.px(54))), room / m.s(if (m.small) 84 else 106))
            val rh = min(room / per, m.s(118))
            load(per)
            val n = pages(total, per)
            val p = object : Pager { override fun prev() { if (page > 0) { page--; redraw() } }; override fun next() { if (page < n - 1) { page++; redraw() } } }
            pager = p
            val list = books
            val body: View = when {
                list == null && error != null -> message(error!!, "Try again") { asked = ""; error = null; redraw() }
                list == null -> text("Searching", 17)
                list.isEmpty() -> message("Nothing matches \"$q\".")
                else -> col(m.s(8), head(if (total == 1) "1 book" else "$total books").size(MATCH, top), col(0, line(), *list.map { b ->
                    bookRow(b, rh, listOf(note(b), b.format.uppercase()).filter { it.isNotEmpty() }.joinToString(", "), getButton(b, m.s(if (m.narrow) 104 else 128))) }.toTypedArray()))
            }
            // The page buttons are centered between the line under the last row and the bottom bar.
            if (n > 1) col(0, body.size(MATCH, top + m.s(8) + m.px(2) + per * rh),
                row(0, pager("${page + 1} of $n", null, p, page > 0, page < n - 1, bar)).fillH())
            else col(0, body.fillH())
        }.fillH())
    }
}

// Adding books ----------------------------------------------------------------------------------

class AddScreen(a: LauncherActivity) : Screen(a) {
    override val tab = "Library"
    private var side = 0
    private class Up(val name: String, val uri: Uri, var state: String)
    private val ups = ArrayList<Up>()
    private var page = 0

    override fun build(): View = with(k) {
        col(m.gap, header("Add books"), segments(if (m.narrow) listOf("BookOrbit", "Catalogs", "Tablet") else listOf("BookOrbit", "Catalogs", "This tablet"), side) { side = it; redraw() },
            (if (side == 0) get() else if (side == 1) catalogs({ page }, { page = it; redraw() }) else put()).fillH())
    }

    private fun get(): View = with(k) {
        val find = row(m.s(10), icon(R.drawable.ic_search), text(if (m.small) "Search BookOrbit" else "Search your BookOrbit server", 16)).apply {
            background = tappable(box()); setPadding(m.s(12), 0, m.s(12), 0); click { a.go(SearchScreen(a, true)) }; contentDescription = "Search your BookOrbit server"; size(MATCH, m.tap) }
        val busy = Downloads.active()
        Fill(a) { _, h ->
            val rh = m.s(if (m.small) 66 else 88)
            var room = h - m.tap - m.gap
            val min4 = 4 * m.px(48) + 3 * m.gap
            val n = if (busy.isEmpty()) 0 else min(busy.size, max(0, (room - min4 - m.gap - m.s(30)) / rh))
            val list = if (n == 0) null else col(m.s(8), head("Downloading now"), col(0, line(), *busy.take(n).map { bookRow(it.book, rh, it.book.format.uppercase(), getButton(it.book, m.s(if (m.narrow) 104 else 128))) }.toTypedArray()))
            if (n > 0) room -= n * rh + m.s(32) + m.gap
            col(m.gap, find, kinds(room, true), list)
        }
    }

    private fun put(): View = with(k) {
        Fill(a) { _, h ->
            val rh = m.s(72)
            val shown = ups.takeLast(max(1, (h - m.s(170)) / rh))
            col(m.gap, text("Send book files from this device to your BookOrbit server.", 16, lines = 3),
                button("Choose files", icon = R.drawable.ic_plus, h = m.s(56), size = 17) { a.pick("*/*", many = true) { send(it) } }.size(MATCH, m.s(56)),
                if (shown.isEmpty()) null else col(0, line(), *shown.map { u -> col(0, row(m.s(12), icon(R.drawable.ic_file, size = 30), col(m.s(2), text(u.name, 16, bold = true), text(u.state, 14, lines = 2)).weight()).size(MATCH, rh - m.px(2)), line()) }.toTypedArray()),
                text("Uploads wait in Book Dock until they are approved.", 14, lines = 2))
        }
    }

    private fun send(uris: List<Uri>) {
        for (u in uris) {
            val x = Up(a.nameOf(u), u, "Sending")
            ups.add(x)
            if (!Prefs.mobileUp && Net.mobile(a)) { x.state = "Not sent: this is mobile data. Use Wi-Fi, or allow uploads in Settings."; continue }
            work({ Api.upload(x.name, a.contentResolver.getType(u) ?: "application/octet-stream") { a.contentResolver.openInputStream(u) ?: throw java.io.IOException("cannot open") } },
                { x.state = it; redraw() }) { x.state = "Uploaded"; redraw() }
        }
        side = 2
        redraw()
    }
}

/** A list from the server with a download button on every row. */
class AddListScreen(a: LauncherActivity, private val shelf: Shelf) : Screen(a) {
    override val tab = "Library"
    private var page = 0
    private var total = 0
    private var asked = ""
    private var error: String? = null
    private var books: List<Book>? = null
    private val seed = Random().nextInt(1 shl 30)

    override fun build(): View = with(k) {
        col(m.gap, header(shelf.name), Fill(a) { _, h ->
            val rh = m.s(if (m.small) 72 else 96)
            val per = max(1, (h - m.tap - m.gap - m.px(2)) / rh)
            val (path, q) = shelf.request(page, per, null, seed)
            if (path + q != asked) {
                asked = path + q; books = null; error = null
                val mine = asked
                live(path, q, { if (mine == asked) { error = it; redraw() } }) { if (mine == asked) { val o = JSONObject(it); total = o.getInt("total"); books = Book.cards(o.getJSONArray("items")) } }
            }
            val n = pages(total, per)
            val p = object : Pager { override fun prev() { if (page > 0) { page--; redraw() } }; override fun next() { if (page < n - 1) { page++; redraw() } } }
            pager = p
            val list = books
            val body: View = when {
                list == null && error != null -> message(error!!, "Try again") { asked = ""; redraw() }
                list == null -> text("Loading", 17)
                list.isEmpty() -> message("This list is empty.")
                else -> col(0, line(), *list.map { b -> bookRow(b, rh, listOf(b.format.uppercase(), size(b.size)).filter { it.isNotEmpty() }.joinToString(", "), getButton(b, m.s(if (m.narrow) 104 else 128))) }.toTypedArray())
            }
            val free = Prefs.shared("books").usableSpace / 1e9
            col(0, body.fillH(), pager(if (m.narrow) "${page + 1} of $n" else "Page ${page + 1} of $n", text(String.format(Locale.getDefault(), "%.0f GB free", free)), p, page > 0, page < n - 1))
        }.fillH())
    }
}

// Apps ------------------------------------------------------------------------------------------

class AppsScreen(a: LauncherActivity) : Screen(a) {
    override val tab = "Apps"
    private class App(val name: String, val icon: android.graphics.drawable.Drawable, val pkg: String, val cls: String)
    private var apps: List<App>? = null
    private var page = 0

    override fun open() = work({
        val pm = a.packageManager
        @Suppress("DEPRECATION")
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != a.packageName }
            .map { App(it.loadLabel(pm).toString(), it.loadIcon(pm), it.activityInfo.packageName, it.activityInfo.name) }
            .sortedBy { it.name.lowercase() }
    }) { apps = it; redraw() }

    override fun build(): View = with(k) {
        col(m.gap, title("Apps").size(MATCH, m.tap).apply { (this as android.widget.TextView).gravity = Gravity.CENTER_VERTICAL }, Fill(a) { w, h ->
            val list = apps ?: return@Fill text("Loading", 17)
            val cols = max(3, w / m.s(118))
            val rh = m.s(112)
            val rows = max(1, (h - m.tap - m.gap) / rh)
            val n = pages(list.size, cols * rows)
            page = page.coerceIn(0, n - 1)
            val p = object : Pager { override fun prev() { if (page > 0) { page--; redraw() } }; override fun next() { if (page < n - 1) { page++; redraw() } } }
            pager = p
            col(0, grid(cols, 0, 0, list.drop(page * cols * rows).take(cols * rows).map { x ->
                col(m.s(8), android.widget.ImageView(a).apply { setImageDrawable(x.icon); if (!Theme.color) colorFilter = Covers.grayPaint.colorFilter
                    layoutParams = LinearLayout.LayoutParams(m.s(54), m.s(54)).apply { gravity = Gravity.CENTER } },
                    text(x.name, 14, lines = 2).apply { gravity = Gravity.CENTER }).apply {
                    gravity = Gravity.CENTER
                    click { a.launch(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(x.pkg, x.cls)) }
                    setOnLongClickListener { a.launch(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${x.pkg}"))); true }
                    contentDescription = x.name
                }
            }, rh).fillH(), if (n > 1) pager("${page + 1} of $n", null, p, page > 0, page < n - 1) else null)
        }.fillH())
    }
}
