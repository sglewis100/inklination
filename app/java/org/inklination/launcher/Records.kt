package org.inklination.launcher

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import java.util.*
import kotlin.math.max

/** A list the server sends a page at a time, with a heading, a filter above it and page buttons below. */
abstract class ListScreen<T>(a: LauncherActivity) : Screen(a) {
    override val tab = "Library"
    protected var filter = 0
    protected var total = 0
    private var page = 0
    private var asked = ""
    private var error: String? = null
    private var items: List<T>? = null

    abstract val name: String
    abstract val filters: List<String>
    abstract val nothing: String
    abstract fun path(page: Int, size: Int): String
    /** Reads an answer into rows and sets [total]. */
    abstract fun read(o: JSONObject): List<T>
    abstract fun row(x: T, h: Int): View
    abstract fun height(): Int
    open fun top(): View? = null
    open fun side(): View? = null
    fun again() { asked = ""; redraw() }

    override fun build(): View = with(k) {
        val list = Fill(a) { _, h ->
            val room = h - m.tap - m.gap - m.px(2)
            val per = max(1, room / height())
            val p = path(page, per)
            if (p != asked) {
                asked = p; items = null; error = null
                live(p, null, { if (p == asked && items == null) { error = it; redraw() } }) { if (p == asked) items = read(JSONObject(it)) }
            }
            val n = pages(total, per)
            val turn = object : Pager { override fun prev() { if (page > 0) { page--; redraw() } }; override fun next() { if (page < n - 1) { page++; redraw() } } }
            pager = turn
            val now = items
            val body: View = when {
                now == null && error != null -> message(error!!, "Try again") { again() }
                now == null -> text("Loading", 17)
                now.isEmpty() -> message(nothing)
                else -> col(0, line(), *now.map { x -> FrameLayout(a).apply {
                    addView(row(x, height()), FrameLayout.LayoutParams(MATCH, MATCH))
                    addView(line(), FrameLayout.LayoutParams(MATCH, m.px(2), Gravity.BOTTOM))
                    size(MATCH, height())
                } }.toTypedArray())
            }
            col(0, body.fillH(), if (n > 1) pager(if (m.narrow) "${page + 1} of $n" else "Page ${page + 1} of $n", text(if (now == null) "" else "$total in all"), turn, page > 0, page < n - 1) else null)
        }
        col(m.gap, header(name, side()), segments(filters, filter, if (m.narrow) 13 else 15) { filter = it; page = 0; total = 0; asked = ""; redraw() }, top(), list.fillH())
    }
}

private fun JSONObject.str(key: String) = if (isNull(key)) "" else optString(key).trim()

// Reading history ---------------------------------------------------------------------------------

class HistoryScreen(a: LauncherActivity) : ListScreen<JSONObject>(a) {
    override val name = "History"
    override val filters = listOf("Finished", "Skimmed", "Stopped")
    override val nothing get() = listOf("No finished books yet.", "No skimmed books.", "No books you stopped reading.")[filter]
    private var sum: JSONObject? = null

    override fun open() { if (Api.signedIn) live("/reading-history/summary", null, {}) { sum = JSONObject(it) } }
    override fun path(page: Int, size: Int) = "/reading-history?sort=newest&outcomes=${listOf("completed", "skimmed", "abandoned")[filter]}&offset=${page * size}&limit=$size"
    override fun read(o: JSONObject): List<JSONObject> { total = o.optInt("total"); return o.getJSONArray("items").objects() }
    override fun height() = m.s(if (m.small) 74 else 84)

    override fun top(): View? = with(k) {
        val s = sum ?: return@with null
        fun fig(n: Int, l: String) = col(m.s(2), text(String.format(Locale.getDefault(), "%,d", n), if (m.small) 20 else 24, font = Theme.display), text(l, 14)).weight()
        row(m.s(8), fig(s.optInt("books"), "books"), fig(s.optInt("pages"), "pages"), fig(s.optInt("seconds") / 3600, "hours"), if (m.narrow) null else fig(s.optInt("daysRead"), "days"))
    }

    override fun row(x: JSONObject, h: Int): View = with(k) {
        val id = if (x.isNull("bookId")) 0 else x.optInt("bookId")
        val authors = x.optJSONArray("authors")?.strings() ?: emptyList()
        val b = Book(id, x.str("title").ifEmpty { "Untitled" }, authors, null, null, 0, "", 0, if (id == 0) null else x.str("coverVersion").ifEmpty { null }, null)
        val ended = Days.said(x.str("endedOn"))
        val far = x.optInt("progressPercent")
        val said = listOf(when (filter) { 0 -> if (ended.isEmpty()) "Finished" else "Finished $ended"; else -> ended + if (far > 0) " at $far%" else "" },
            x.optInt("seconds").let { if (it >= 60) Days.time(it) else "" }, if (x.optInt("readNumber") > 1) "read ${x.optInt("readNumber")} times" else "").filter { it.isNotBlank() }.joinToString(", ")
        val stars = if (x.isNull("rating")) null else text(String.format(Locale.getDefault(), "%.1f", x.optDouble("rating")).removeSuffix(".0") + " of 5", 15, bold = true)
        row(m.s(if (m.narrow) 10 else 14), CoverView(a, b, (h - m.s(18)) * 2 / 3, m.px(2)),
            col(m.s(2), text(b.title, if (m.narrow) 16 else 19, font = Theme.display), text(b.author, 15), text(said, 14)).weight(), stars).apply {
            if (id != 0) click { a.go(FindScreen(a, id, tab)) }
            contentDescription = "${b.title}, ${b.author}, $said"
        }
    }
}

/** Looks a book up by its number, for places that only know that, and then shows its page. */
class FindScreen(a: LauncherActivity, private val id: Int, override val tab: String) : Screen(a) {
    private var said = "Loading"
    override fun open() {
        Local.book(id)?.let { return show(it) }
        work({ Api.fetch("/books/$id") }, { e -> val old = Api.cached("/books/$id"); if (old != null) show(Book.detail(JSONObject(old))) else { said = e; redraw() } }) { show(Book.detail(JSONObject(it))) }
    }
    private fun show(b: Book) = a.swap(this, BookScreen(a, b, tab))
    override fun build(): View = with(k) { col(m.gap, header("Book"), text(said, 17, lines = 4)) }
}

// Notebook ------------------------------------------------------------------------------------------

/** Highlights and the notes beside them, from every device that syncs with the server. */
class NotebookScreen(a: LauncherActivity, private val bookId: Int = 0, private val book: String = "") : ListScreen<Quote>(a) {
    override val name = book.ifEmpty { "Notebook" }
    override val filters = listOf("Newest", "By book", "With notes")
    override val nothing get() = if (filter == 2) "None of your highlights have a note yet." else "Passages you highlight while reading are collected here once they have synced."
    override fun path(page: Int, size: Int) = "/annotations?page=${page + 1}&pageSize=$size&sortBy=${if (filter == 1) "book" else "createdAt"}&sortDir=${if (filter == 1) "asc" else "desc"}" +
        (if (filter == 2) "&hasNote=true" else "") + if (bookId != 0) "&bookId=$bookId" else ""
    override fun read(o: JSONObject): List<Quote> { total = o.optInt("total"); return Quote.list(o.toString()) }
    private val lines get() = if (m.narrow) 3 else 2
    override fun top(): View? = k.text("Hold a finger on one to edit or delete it.", 14)
    override fun height() = (m.text(17) * 1.4f * lines + m.text(15) * 1.4f + m.text(14) * 1.4f).toInt() + m.s(26)
    override fun row(x: Quote, h: Int): View = quote(x, if (x.note.isEmpty()) lines + 1 else lines) { again() }.apply { setPadding(0, m.s(8), 0, m.s(10)) }
}

class QuoteScreen(a: LauncherActivity, private var q: Quote, override val tab: String, private var editing: Boolean = false, private val changed: () -> Unit = {}) : Screen(a) {
    private var page = 0
    private var note = q.note
    private var sure = false
    private var busy = false
    private var error: String? = null

    /** Tells BookOrbit first, then the record of the book on this tablet, if there is one. */
    private fun send(run: () -> Unit, here: (Journal, Mark) -> Unit, done: () -> Unit) {
        if (busy) return
        busy = true; error = null; a.hideKeyboard(); redraw()
        work({
            try { run() } catch (e: ApiError) { if (e.code != 404) throw e }
            if (Journal.exists(q.bookId)) Journal.of(q.bookId).let { j -> synchronized(j) { j.marks.firstOrNull { it.id == q.id }?.let { here(j, it) }; j.save() } }
        }, { busy = false; error = it; redraw() }) { busy = false; changed(); done() }
    }
    private fun save() { val n = note.trim(); send({ Api.patch("/books/${q.bookId}/annotations/${q.id}", JSONObject().put("note", if (n.isEmpty()) JSONObject.NULL else n)) }, { _, m -> m.note = n }) { q = q.with(n); editing = false; redraw() } }
    private fun delete() { if (!sure) { sure = true; return redraw() }; send({ Api.delete("/books/${q.bookId}/annotations/${q.id}") }, { j, m -> j.marks.remove(m) }) { if (a.current === this) a.back() } }

    private fun edit(): View = with(k) {
        val e = android.widget.EditText(a).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setText(note); gravity = Gravity.TOP; typeface = Theme.sans; setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, m.text(17)); setTextColor(BLACK); background = box(); val p = m.s(12); setPadding(p, p, p, p)
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI; contentDescription = "Your note"
            addTextChangedListener(object : android.text.TextWatcher { override fun afterTextChanged(s: android.text.Editable) { note = s.toString() }; override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}; override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {} })
        }
        col(m.gap, header("Highlight", button(if (busy) "Saving" else "Save") { save() }), text(q.text, 17, lines = if (m.small) 2 else 4, font = Theme.reading), head("Your note"), e.size(MATCH, m.px(m.h * .24f)),
            button(if (sure) "Tap again to delete it" else "Delete highlight", filled = false, icon = R.drawable.ic_trash) { delete() }.size(MATCH, m.tap), error?.let { text(it, 16, bold = true, lines = 3) })
    }

    override fun build(): View = if (editing) edit() else with(k) {
        // Long passages are cut into pieces, so that each piece fits on a page.
        val size = if (m.small) 420 else 700
        val parts = ArrayList<String>()
        var left = q.text
        while (left.length > size) { val at = left.lastIndexOf(' ', size).let { if (it < size / 2) size else it }; parts.add(left.take(at)); left = left.drop(at).trim() }
        if (left.isNotEmpty()) parts.add(left)
        val from = col(m.s(4), text(q.book, 20, lines = 3, font = Theme.display), if (q.author.isEmpty()) null else text(q.author, 16),
            listOf(q.chapter, q.day).filter { it.isNotEmpty() }.joinToString(", ").let { if (it.isEmpty()) null else text(it, 15, lines = 2) })
        val note = if (q.note.isEmpty()) null else col(m.s(8), head("Your note"), text(q.note, 17, lines = 16))
        val change = if (q.id == 0 || q.bookId == 0) null else row(m.s(10), button(if (q.note.isEmpty()) "Add note" else "Edit note", filled = false) { this@QuoteScreen.note = q.note; sure = false; editing = true; redraw() }.weight(1f, m.tap),
            button(if (sure) "Tap again" else "Delete", filled = false, icon = R.drawable.ic_trash) { delete() }.weight(1f, m.tap))
        val open = if (q.bookId == 0) null else button("Go to this book", filled = false) { a.go(FindScreen(a, q.bookId, tab)) }.size(MATCH, m.tap)
        col(m.gap, header("Highlight"), flow({ page }, { page = it; redraw() }, parts.map { text(it, 19, lines = 0, font = Theme.reading).apply { setLineSpacing(0f, 1.25f) } } + listOfNotNull(note, from, change, error?.let { text(it, 16, bold = true, lines = 3) }, open)).fillH())
    }
}

// Requests --------------------------------------------------------------------------------------------

private val STATUS = mapOf("pending" to "Waiting for approval", "approved" to "Approved", "rejected" to "Declined", "cancelled" to "Cancelled", "searching" to "Searching", "grabbed" to "Found",
    "downloading" to "Downloading", "importing" to "Adding to the library", "needs_review" to "Being checked", "available" to "In the library", "failed" to "Did not work")
private fun said(status: String) = STATUS[status] ?: status.replace('_', ' ').replaceFirstChar { it.uppercase() }

class RequestsScreen(a: LauncherActivity) : ListScreen<JSONObject>(a) {
    override val name = "Requests"
    override val filters = listOf("All", "In progress", "Finished")
    override val nothing get() = if (filter == 0) "You have not asked for any books yet." else "Nothing here."
    override fun path(page: Int, size: Int) = "/book-requests?page=${page + 1}&limit=$size&mediaKind=ebook" + listOf("", "&view=in_progress", "&view=finished")[filter]
    override fun read(o: JSONObject): List<JSONObject> { total = o.optInt("total"); return o.getJSONArray("items").objects() }
    override fun height() = m.s(if (m.small) 72 else 84)
    override fun side(): View = with(k) { if (m.narrow) iconButton(R.drawable.ic_plus, "Request a book", filled = true) { a.go(AskScreen(a)) } else button("Request a book", icon = R.drawable.ic_plus) { a.go(AskScreen(a)) } }
    override fun row(x: JSONObject, h: Int): View = with(k) {
        val by = x.optJSONArray("authors")?.strings()?.joinToString(", ") ?: ""
        row(m.s(12), col(m.s(3), text(x.str("title"), if (m.narrow) 16 else 19, font = Theme.display), text(by, 15), text(said(x.str("status")), 14, bold = true)).weight(), icon(R.drawable.ic_next)).apply {
            click { a.go(RequestScreen(a, x) { again() }) }; contentDescription = "${x.str("title")}, $by, ${said(x.str("status"))}" }
    }
}

class RequestScreen(a: LauncherActivity, private var r: JSONObject, private val changed: () -> Unit) : Screen(a) {
    override val tab = "Library"
    private var sure = false
    private var busy = false
    private var error: String? = null

    private fun cancel() {
        if (!sure) { sure = true; return redraw() }
        if (busy) return
        busy = true; redraw()
        work({ Api.post("/book-requests/${r.getInt("id")}/cancel", JSONObject()) }, { busy = false; sure = false; error = it; redraw() }) {
            busy = false; sure = false; r.put("status", "cancelled"); changed(); redraw() }
    }

    override fun build(): View = with(k) {
        val status = r.str("status")
        val facts = listOf("Status" to said(status), "Asked" to Days.said(r.str("createdAt")), "By" to r.str("requesterName"), "Year" to r.str("publishedYear")).filter { it.second.isNotEmpty() }
        val book = if (r.isNull("matchedBookId")) 0 else r.optInt("matchedBookId")
        col(m.gap, header("Request"), text(r.str("title"), if (m.narrow) 24 else 30, lines = 4, font = Theme.display), text(r.optJSONArray("authors")?.strings()?.joinToString(", ") ?: "", 17, lines = 2),
            col(0, line(), *facts.map { (l, v) -> col(0, row(m.s(12), text(l, 16), text(v, 16, bold = true).weight().apply { gravity = Gravity.END }).size(MATCH, m.s(46)), line(1f)) }.toTypedArray()),
            listOf(r.str("decisionNote"), r.str("statusReason")).firstOrNull { it.isNotEmpty() }?.let { text(it, 16, lines = 6) }, error?.let { text(it, 16, bold = true, lines = 3) },
            if (status == "available" && book != 0) button("Go to the book", h = m.s(56), size = 17) { a.go(FindScreen(a, book, tab)) }.size(MATCH, m.s(56)) else null,
            if (status in listOf("available", "cancelled", "rejected")) null
            else button(if (busy) "Cancelling" else if (sure) "Yes, cancel it" else "Cancel this request", filled = sure) { cancel() }.size(MATCH, m.tap))
    }
}

/** Finds a book through the server's own book information sources and asks for it. */
class AskScreen(a: LauncherActivity) : Screen(a) {
    override val tab = "Library"
    private var title = ""
    private var author = ""
    private var busy = false
    private var asked = false
    private var error: String? = null
    private var found = emptyList<JSONObject>()
    private var page = 0

    private fun search() {
        a.hideKeyboard()
        if (title.isBlank() || busy) return
        busy = true; asked = true; error = null; found = emptyList(); page = 0
        redraw()
        val q = "/metadata-fetch/stream?mediaKind=ebook&title=${Api.enc(title.trim())}" + if (author.isBlank()) "" else "&author=${Api.enc(author.trim())}"
        work({
            // The same book often comes from several sources; the first one of each is kept.
            val seen = LinkedHashMap<String, JSONObject>()
            Api.events(q) { o ->
                val t = o.str("title")
                if (t.isNotEmpty()) seen.putIfAbsent((t + "|" + (o.optJSONArray("authors")?.optString(0) ?: "")).lowercase().filter { it.isLetterOrDigit() || it == '|' }, o)
                seen.size < 40
            }
            seen.values.toList()
        }, { busy = false; error = it; redraw() }) { busy = false; found = it; redraw() }
    }

    override fun build(): View = with(k) {
        fun box(value: String, hint: String, last: Boolean, set: (String) -> Unit) = EditText(a).apply {
            setText(value); this.hint = hint; contentDescription = hint; background = box(); isSingleLine = true; typeface = Theme.sans; setTextColor(BLACK); setHintTextColor(0xFF595959.toInt())
            setPadding(m.s(12), 0, m.s(12), 0); setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, m.text(17))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { _, _, _ -> search(); true }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable) = set(s.toString())
                override fun beforeTextChanged(s: CharSequence, b: Int, c: Int, n: Int) {}
                override fun onTextChanged(s: CharSequence, b: Int, c: Int, n: Int) {}
            })
        }
        val t = box(title, "Title", false) { title = it }
        val w = box(author, "Author, if you know it", true) { author = it }
        val go = button("Search", h = m.s(52)) { search() }
        val form = if (m.narrow) col(m.s(8), t.size(MATCH, m.s(52)), row(m.s(8), w.weight(1f, m.s(52)), go)) else row(m.s(8), t.weight(1.2f, m.s(52)), w.weight(1f, m.s(52)), go)
        val results = Fill(a) { _, h ->
            val rh = m.s(if (m.small) 72 else 82)
            val per = max(1, (h - m.tap - m.gap - m.px(2)) / rh)
            val n = pages(found.size, per)
            page = page.coerceIn(0, n - 1)
            val p = object : Pager { override fun prev() { if (page > 0) { page--; redraw() } }; override fun next() { if (page < n - 1) { page++; redraw() } } }
            pager = p
            val own = button("Ask for \"${title.trim()}\" as typed", filled = false) { ask(JSONObject().put("title", title.trim()).put("authors", JSONArray(listOf(author.trim()).filter { it.isNotEmpty() }))) }.size(MATCH, m.tap)
            when {
                !asked -> text("Search for a book that is not in your library yet, then ask for it. The search goes through your BookOrbit server.", 16, lines = 5)
                busy -> text("Searching. This can take half a minute.", 17, lines = 2)
                error != null -> col(m.gap, message(error!!, "Try again") { search() })
                found.isEmpty() -> col(m.gap, text("No book information was found for that title.", 17, lines = 3), own)
                else -> col(0, col(0, line(), *found.drop(page * per).take(per).map { x ->
                    val by = listOf(x.optJSONArray("authors")?.strings()?.joinToString(", ") ?: "", x.str("publishedYear")).filter { it.isNotEmpty() }.joinToString(", ")
                    FrameLayout(a).apply {
                        addView(row(m.s(12), col(m.s(3), text(x.str("title"), if (m.narrow) 16 else 19, lines = 2, font = Theme.display), text(by, 15)).weight(), icon(R.drawable.ic_next)), FrameLayout.LayoutParams(MATCH, MATCH))
                        addView(line(), FrameLayout.LayoutParams(MATCH, m.px(2), Gravity.BOTTOM))
                        click { ask(x) }; contentDescription = "${x.str("title")}, $by"; size(MATCH, rh)
                    }
                }.toTypedArray()).fillH(), pager("${page + 1} of $n", if (page == n - 1) null else text("${found.size} found"), p, page > 0, page < n - 1))
            }
        }
        if (!asked) t.post { if (t.isAttachedToWindow && title.isEmpty()) t.requestFocus() }
        col(m.gap, header("Request a book"), form, results.fillH())
    }

    private fun ask(x: JSONObject) = a.go(ConfirmScreen(a, x))
}

class ConfirmScreen(a: LauncherActivity, private val x: JSONObject) : Screen(a) {
    override val tab = "Library"
    private var owned = 0
    private var state = ""
    private var error: String? = null
    private var checking = true
    private var busy = false
    private var done: String? = null
    private var page = 0
    private val authors = x.optJSONArray("authors")?.strings()?.filter { it.isNotBlank() } ?: emptyList()

    override fun open() {
        val q = JSONObject().put("title", x.str("title").take(500)).put("mediaKind", "ebook")
        authors.firstOrNull()?.let { q.put("author", it.take(255)) }
        x.str("isbn13").let { if (it.isNotEmpty()) q.put("isbn13", it) }
        if (x.str("providerId").isNotEmpty()) q.put("providerKey", x.str("provider")).put("providerId", x.str("providerId"))
        work({ JSONArray(Api.post("/book-requests/availability", JSONObject().put("items", JSONArray().put(q)))).optJSONObject(0) }, { checking = false; error = it; redraw() }) { o ->
            checking = false
            if (o != null) { owned = if (o.isNull("ownedBookId")) 0 else o.optInt("ownedBookId"); if (o.optBoolean("alreadySubscribed")) state = o.str("existingRequestStatus") }
            redraw()
        }
    }

    private fun send() {
        if (busy) return
        busy = true; error = null; redraw()
        // Only what the server knows how to take; it turns away anything else.
        val r = JSONObject().put("title", x.str("title").take(500)).put("mediaKind", "ebook").put("authors", JSONArray(authors.take(50).map { it.take(255) }))
        for ((key, most) in listOf("subtitle" to 500, "seriesName" to 500, "isbn10" to 20, "isbn13" to 20, "language" to 20)) x.str(key).let { if (it.isNotEmpty() && it.length <= most) r.put(key, it) }
        x.str("coverUrl").let { if (it.startsWith("http") && it.length <= 2048) r.put("coverUrl", it) }
        x.str("publishedYear").toIntOrNull()?.let { if (it in 0..9999) r.put("publishedYear", it) }
        x.str("seriesIndex").toDoubleOrNull()?.let { if (it >= 0 && it == Math.floor(it)) r.put("seriesIndex", it.toInt()) }
        if (x.str("providerId").isNotEmpty()) r.put("providerKey", x.str("provider")).put("providerId", x.str("providerId"))
        work({ JSONObject(Api.post("/book-requests", r)) }, { busy = false; error = it; redraw() }) { o ->
            busy = false
            val status = said(o.optJSONObject("request")?.str("status") ?: "pending")
            done = if (o.optBoolean("subscribed")) "Someone had already asked for this book. You are on that request now. $status." else "Your request was sent. $status."
            redraw()
        }
    }

    override fun build(): View = with(k) {
        val by = listOf(authors.joinToString(", "), x.str("publishedYear")).filter { it.isNotEmpty() }.joinToString(", ")
        val stars = if (x.optDouble("communityRating", 0.0) > 0) text(String.format(Locale.getDefault(), "Rated %.2f of 5 by %,d readers", x.optDouble("communityRating"), x.optInt("communityRatingCount")), 15) else null
        val act: View = when {
            done != null -> col(m.gap, text(done!!, 17, bold = true, lines = 4), button("See your requests", h = m.s(56), size = 17) { a.go(RequestsScreen(a), clear = true) }.size(MATCH, m.s(56)))
            checking -> text("Checking your library", 16)
            owned != 0 -> col(m.gap, text("This book is already in your library.", 17, bold = true, lines = 2), button("Go to the book", h = m.s(56), size = 17) { a.go(FindScreen(a, owned, tab)) }.size(MATCH, m.s(56)))
            state.isNotEmpty() && state !in listOf("cancelled", "rejected", "failed") -> text("You have already asked for this book. ${said(state)}.", 17, bold = true, lines = 3)
            else -> button(if (busy) "Sending" else "Request this book", h = m.s(56), size = 17) { send() }.size(MATCH, m.s(56))
        }
        val about = android.text.Html.fromHtml(x.str("description"), android.text.Html.FROM_HTML_MODE_COMPACT).toString().trim()
        val top = col(m.gap, text(x.str("title"), if (m.narrow) 24 else 30, lines = 4, font = Theme.display), if (by.isEmpty()) null else text(by, 17, lines = 2), stars, error?.let { text(it, 16, bold = true, lines = 4) }, act)
        col(m.gap, header("Request a book"), flow({ page }, { page = it; redraw() }, listOfNotNull(top, if (about.isEmpty()) null else text(about, 16, lines = 14, font = Theme.reading))).fillH())
    }
}

// Settings that go with the above ------------------------------------------------------------------------

/** How the screen behaves, and when files may be sent and fetched. */
class OptionsScreen(a: LauncherActivity) : Screen(a) {
    override val tab = "Settings"
    private var page = 0
    override fun build(): View = with(k) {
        val small = if (m.narrow) 13 else 15
        fun choice(name: String, about: String, all: List<Pair<String, String>>, now: String, set: (String) -> Unit) = col(m.s(9), head(name),
            segments(all.map { it.second }, all.indexOfFirst { it.first == now }, small) { set(all[it].first); a.applyScreen(); redraw() }, text(about, 14, lines = 3))
        fun switch(name: String, about: String, on: Boolean, set: (Boolean) -> Unit) = row(m.s(12), col(m.s(3), text(name, 16, bold = true, lines = 2), text(about, 14, lines = 3)).weight(),
            segments(listOf("Off", "On"), if (on) 1 else 0, small) { set(it == 1); redraw() }.size(m.s(116), m.tap).also { it.contentDescription = name })
        val parts = listOf(
            choice("Screen orientation", "Applies to books too. Automatic follows the tablet.",
                listOf("auto" to "Automatic", "portrait" to "Portrait", "landscape" to "Landscape"), Prefs.turn) { Prefs.turn = it },
            choice("Keep screen on", "Always includes this home screen and uses more battery.",
                listOf("off" to "Off", "reading" to if (m.narrow) "Reading" else "While reading", "always" to "Always"), Prefs.awake) { Prefs.awake = it },
            col(m.s(12), head("Downloads"), switch("Download when opening a book", "A book that is not on this device is downloaded, then opens.", Prefs.autoGet) { Prefs.autoGet = it }),
            switch("Download over mobile data", "Off means Wi-Fi only.", Prefs.mobileDown) { Prefs.mobileDown = it },
            switch("Upload over mobile data", "For books you send to BookOrbit.", Prefs.mobileUp) { Prefs.mobileUp = it },
            switch("Remove when finished", "Takes a book off this device once BookOrbit has it as finished. Books finished before now stay.", Prefs.tidy) { on -> if (on) Local.keepFinished(); Prefs.tidy = on })
        col(m.gap, header(if (m.narrow) "Screen, downloads" else "Screen and downloads"), flow({ page }, { page = it; redraw() }, parts).fillH())
    }
}

/** Which sections the home screen shows, and in which order. */
class HomePartsScreen(a: LauncherActivity) : Screen(a) {
    override val tab = "Settings"
    private var page = 0
    override fun build(): View = with(k) {
        val all = Sections.all()
        fun move(i: Int, d: Int) { val l = all.toMutableList(); if (i + d !in l.indices) return; val x = l.removeAt(i); l.add(i + d, x); Sections.save(l); redraw() }
        val rows = all.mapIndexed { i, (s, on) ->
            val mark = FrameLayout(a).apply { background = box(if (on) Theme.accent else WHITE); if (on) addView(icon(R.drawable.ic_check, Theme.ink(Theme.accent), 20), FrameLayout.LayoutParams(m.s(20), m.s(20), Gravity.CENTER)); size(m.s(30), m.s(30)) }
            val name = row(m.s(12), mark, text(s.name, 17, bold = on, lines = 2).weight()).apply {
                click { Sections.save(all.mapIndexed { j, p -> if (j == i) s to !on else p }); redraw() }; contentDescription = s.name + if (on) ", shown" else ", hidden"; weight(1f, m.tap) }
            row(m.s(8), name, if (s.shelf != null && Sections.pinned(s.shelf)) button("Unpin", filled = false, size = 14) { Sections.pin(s.shelf, false); redraw() } else null,
                iconButton(R.drawable.ic_up, "Move ${s.name} up") { move(i, -1) }.apply { usable(i > 0) },
                iconButton(R.drawable.ic_down, "Move ${s.name} down") { move(i, 1) }.apply { usable(i < all.size - 1) })
        }
        col(m.gap, header(if (m.narrow) "Home" else "Home screen"), text("Sections with nothing in them are left out. To add a series, author, library or collection, open it in the library and tap the pin.", 15, lines = 4),
            flow({ page }, { page = it; redraw() }, rows).fillH())
    }
}
