package org.inklination.launcher

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/** A row that leads somewhere, with an optional second line. */
internal fun Screen.linkRow(name: String, about: String, h: Int, end: View?, lead: View? = null, on: () -> Unit): View = with(k) {
    FrameLayout(a).apply {
        addView(row(m.s(12), lead, col(m.s(2), text(name, if (m.narrow) 16 else 18, bold = true, lines = if (about.isEmpty()) 2 else 1), if (about.isEmpty()) null else text(about, 14)).weight(), end), FrameLayout.LayoutParams(MATCH, MATCH))
        addView(line(), FrameLayout.LayoutParams(MATCH, m.px(2), Gravity.BOTTOM))
        click { on() }
        contentDescription = listOf(name, about).filter { it.isNotEmpty() }.joinToString(", ")
        size(MATCH, h)
    }
}

/** Asks which of BookOrbit's libraries to use. With only one there is nothing to ask. */
internal fun Screen.pickLibrary(now: Int, fail: (String) -> Unit, use: (Library) -> Unit) = work({ Adding.libraries() }, fail) { l ->
    if (l.isEmpty()) fail("There is no library in BookOrbit that you can use.")
    else a.go(ChooseScreen(a, "Library", tab, l.map { it.name }, l.indexOfFirst { it.id == now }) { use(l[it]) })
}

/** One choice out of a list. */
class ChooseScreen(a: LauncherActivity, private val name: String, override val tab: String, private val all: List<String>, private val on: Int, private val pick: (Int) -> Unit) : Screen(a) {
    private var page = 0
    override fun build(): View = with(k) {
        col(m.gap, header(name), Fill(a) { _, h ->
            val rh = m.s(60); val per = max(1, (h - m.tap - m.gap) / rh); val n = pages(all.size, per)
            val p = object : Pager { override fun prev() { if (page > 0) { page--; redraw() } }; override fun next() { if (page < n - 1) { page++; redraw() } } }
            pager = p
            col(0, col(0, line(), *all.withIndex().drop(page * per).take(per).map { (i, s) -> linkRow(s, "", rh, if (i == on) icon(R.drawable.ic_check, desc = "chosen") else null) { a.back(); pick(i) } }.toTypedArray()).fillH(),
                if (n > 1) pager("${page + 1} of $n", null, p, page > 0, page < n - 1) else null)
        }.fillH())
    }
}

/** The Catalogs part of Add books. */
internal fun Screen.catalogs(page: () -> Int, turn: (Int) -> Unit): View = with(k) {
    if (!Api.signedIn) return@with message("Books from other catalogs go to your BookOrbit library first, so sign in to BookOrbit before you add one.", "Sign in") { a.go(ServerScreen(a)) }
    val busy = Adding.active()
    val list = Catalog.all()
    flow(page, turn, listOfNotNull(
        if (busy.isEmpty()) null else col(m.s(8), head("Adding now"), col(0, line(), *busy.take(4).map { j -> linkRow(j.title, if (j.running) said(j) else "Waiting for another book", m.s(64), icon(R.drawable.ic_next)) { a.go(AddingScreen(a, j.key)) } }.toTypedArray())),
        if (list.isEmpty()) text("A catalog is a list of books on another server that speaks OPDS, such as Project Gutenberg or your own Calibre.", 16, lines = 5) else null,
        button("Add a catalog", icon = R.drawable.ic_plus, filled = list.isEmpty(), h = m.s(56), size = 17) { a.go(CatalogForm(a, null)) }.size(MATCH, m.s(56)),
        text("Books you pick here go to your BookOrbit library first, then to this tablet, so your place and highlights are kept.", 14, lines = 4)).let { l ->
            // The catalogs come right before the button.
            val i = l.size - 2
            l.take(i) + list.map { c -> col(0, line(), linkRow(c.name, c.host + if (c.user.isEmpty()) "" else ", signed in", m.s(68), icon(R.drawable.ic_next)) { a.go(FeedScreen(a, c, c.name, c.url, true)) }) } + l.drop(i) })
}

private fun said(j: Adding.Job) = when (j.step) {
    Adding.Step.GET -> "Downloading from ${j.catalog?.name ?: "the catalog"}, ${percent(j.part)}"
    Adding.Step.SEND -> "Adding to BookOrbit, ${percent(j.part)}"
    else -> "Downloading BookOrbit\u2019s copy, ${percent(j.part)}"
}

/** Adding a catalog, or changing one. */
class CatalogForm(a: LauncherActivity, private val old: Catalog?) : Screen(a) {
    override val tab = "Library"
    private var url = old?.url ?: ""
    private var name = old?.name ?: ""
    private var user = old?.user ?: ""
    private var pass = old?.pass ?: ""
    private var library = old?.let { Library(it.library, it.libraryName) }
    private var said: String? = null
    private var busy = false
    private var sure = false
    private var page = 0

    override fun open() { if (library == null) work({ Adding.libraries() }, { said = it; redraw() }) { if (library == null) { library = it.firstOrNull(); if (it.isEmpty()) said = "There is no library in BookOrbit that you can use."; label?.invoke() } } }
    /** Puts the library's name in place without drawing the form again, which would close the keyboard. */
    private var label: (() -> Unit)? = null

    private fun save() {
        if (busy) return
        a.hideKeyboard()
        val l = library ?: run { said = "Choose the library that its books go to."; return redraw() }
        busy = true; said = null; redraw()
        work({
            val at = Opds.normalize(url)
            val c = Catalog(old?.id ?: UUID.randomUUID().toString(), name.trim(), at, user.trim(), pass, l.id, l.name)
            val f = Opds.feed(c, at)
            Catalog.put(if (c.name.isEmpty()) c.copy(name = f.title.ifEmpty { c.host }.take(60)) else c)
        }, { busy = false; said = it; redraw() }) { busy = false; a.back(); if (old != null) a.back() }
    }

    private fun watch(e: EditText, set: (String) -> Unit) = e.addTextChangedListener(object : android.text.TextWatcher {
        override fun afterTextChanged(s: android.text.Editable) = set(s.toString())
        override fun beforeTextChanged(s: CharSequence, b: Int, c: Int, n: Int) {}
        override fun onTextChanged(s: CharSequence, b: Int, c: Int, n: Int) {}
    })

    override fun build(): View = with(k) {
        val plain = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        val (ue, uv) = field("Address", url, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, "https://www.gutenberg.org/ebooks.opds/"); watch(ue) { url = it }
        val (ne, nv) = field("Name", name, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, "The catalog\u2019s own name"); watch(ne) { name = it }
        val (we, wv) = field("Username", user, plain, "If it needs one"); watch(we) { user = it }
        val (pe, pv) = field("Password", pass, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, "If it needs one"); watch(pe) { pass = it }
        pe.imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        pe.setOnEditorActionListener { _, _, _ -> save(); true }
        val lib = button(library?.name ?: "Choose", filled = false, trailing = R.drawable.ic_next, spread = true) { a.hideKeyboard(); pickLibrary(library?.id ?: 0, { said = it; redraw() }) { library = it; redraw() } }.size(MATCH, m.s(52))
        label = { val n = library?.name ?: "Choose"; (lib.getChildAt(0) as? android.widget.TextView)?.text = n; lib.contentDescription = n }
        val open = if (url.trim().startsWith("http://") && user.isNotEmpty()) text("This address is not encrypted. Use a password with it only on your own network.", 14, lines = 3) else null
        val go = col(m.s(12), if (busy) text("Looking at the catalog", 15, bold = true) else said?.let { text(it, 15, bold = true, lines = 4) }, open,
            button("Test and save", h = m.s(56), size = 18) { save() }.size(MATCH, m.s(56)))
        val drop = old?.let { o -> button(if (sure) "Tap again to remove it" else "Remove this catalog", filled = false) { if (sure) { Catalog.remove(o.id); a.back(); a.back() } else { sure = true; redraw() } }.size(MATCH, m.tap) }
        col(m.gap, header(if (old == null) "Add a catalog" else "Change catalog"), flow({ page }, { page = it; redraw() }, listOfNotNull(uv, nv, if (m.narrow) wv else row(m.s(12), wv.weight(), pv.weight()), if (m.narrow) pv else null,
            col(m.s(6), text("Add its books to", bold = true), lib), go, drop)).fillH())
    }
}

/** One list of a catalog: books, or ways to more lists. */
class FeedScreen(a: LauncherActivity, private val cat: Catalog, private val name: String, private val url: String, private val first: Boolean = false) : Screen(a) {
    override val tab = "Library"
    private var feed: Feed? = null
    private val items = ArrayList<Any>()
    private var next: String? = null
    private var error: String? = null
    private var busy = false
    private var page = 0
    private var q = ""
    private var checking = false
    private var unknown = false

    override fun open() { if (feed == null) load(url) }

    private fun load(at: String) {
        if (busy) return
        busy = true; error = null
        work({ Opds.feed(cat, at) }, { busy = false; error = it; redraw() }) { f ->
            busy = false
            val b = if (feed == null && !first) f.only else null
            if (feed == null) feed = f
            items.addAll(f.items); next = f.next?.takeIf { it != at && f.items.isNotEmpty() }
            // A list that is about one book, as Project Gutenberg has for each, shows the book itself.
            if (b != null) a.swap(this, CatBookScreen(a, cat, b)) else redraw()
        }
    }

    private fun search(s: String) {
        val f = feed ?: return
        q = s.trim(); a.hideKeyboard()
        if (q.isEmpty() || busy) return
        busy = true
        val words = q
        work({ Opds.search(cat, f, words) ?: throw ApiError(0, "This catalog says it can be searched, but its search does not work.") }, { busy = false; a.toast(it) }) { busy = false; a.go(FeedScreen(a, cat, words, it)) }
    }

    private fun title(x: Any) = if (x is CatBook) x.title else (x as CatNav).title
    /** A link whose second line is a name may be a book as well, which only shows once it is opened. */
    private fun people(x: Any) = if (x is CatBook) x.authors else listOf((x as CatNav).about).filter { it.length in 3..80 }

    /** Looks up which of the books on this page BookOrbit already has. */
    private fun check(l: List<Any>) {
        val open = l.filter { people(it).isNotEmpty() && !Owned.asked(title(it), people(it)) }
        if (checking || unknown || open.isEmpty() || !Api.signedIn) return
        checking = true
        work({ open.count { Owned.find(title(it), people(it)) != null } }, { checking = false; unknown = true }) { checking = false; if (it > 0) redraw() }
    }

    override fun build(): View = with(k) {
        val f = feed
        val find = if (f == null || f.search == null && f.describes == null) null else EditText(a).let { e ->
            e.setText(q); e.hint = "Search this catalog"; e.contentDescription = "Search this catalog"; e.background = null; e.setPadding(0, 0, 0, 0); e.isSingleLine = true
            e.typeface = Theme.sans; e.setTextColor(BLACK); e.setHintTextColor(0xFF595959.toInt()); e.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, m.text(16))
            e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; e.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            e.setOnEditorActionListener { v, _, _ -> search(v.text.toString()); true }
            row(m.s(10), icon(R.drawable.ic_search), e.weight(1f, MATCH)).apply { background = box(); setPadding(m.s(12), 0, m.s(12), 0); size(MATCH, m.tap) } }
        val edit = if (first) iconButton(R.drawable.ic_gear, "Change catalog") { a.go(CatalogForm(a, cat)) } else null
        col(m.gap, header(name, edit), find, Fill(a) { _, h ->
            if (items.isEmpty()) return@Fill if (error != null) message(error!!, "Try again") { load(url); redraw() } else if (f == null) text("Loading", 17) else message("This list is empty.")
            val books = items.any { it is CatBook }
            val rh = m.s(if (!books) 68 else if (m.small) 76 else 92)
            val per = max(1, (h - m.tap - m.px(2)) / rh)
            val n = pages(items.size, per)
            page = min(page, n - 1)
            // The last page is only complete when what follows is here as well.
            if (next != null && (page + 1) * per >= items.size && error == null) next?.let { load(it) }
            val more = next != null
            val p = object : Pager { override fun prev() { if (page > 0) { page--; redraw() } }; override fun next() { if (page < n - 1) { page++; redraw() } else if (more && error != null) { error = null; redraw() } } }
            pager = p
            val now = items.drop(page * per).take(per)
            check(now)
            val list = now.map { x ->
                val own = people(x).takeIf { it.isNotEmpty() }?.let { Owned.seen(title(x), it) }
                val end = if (own != null) text("In library", 14, bold = true) else if (x is CatBook) button("Add", filled = false) { a.go(CatBookScreen(a, cat, x)) } else icon(R.drawable.ic_next)
                if (x is CatBook) linkRow(x.title, x.author, rh, end, CoverView(a, x.face, (rh - m.s(16)) * 2 / 3, m.px(2))) { a.go(CatBookScreen(a, cat, x)) }
                else linkRow((x as CatNav).title, x.about, rh, end) { a.go(FeedScreen(a, cat, x.title, x.url)) }
            }
            col(0, col(0, line(), *list.toTypedArray()).fillH(), if (n > 1 || more) pager(if (more) "Page ${page + 1}" else if (m.narrow) "${page + 1} of $n" else "Page ${page + 1} of $n", text(if (error != null && more) error!! else if (busy && more) "Loading more" else "", 14), p, page > 0, page < n - 1 || more && error != null) else null)
        }.fillH())
    }
}

/** A book in a catalog, before it is added. */
class CatBookScreen(a: LauncherActivity, private val cat: Catalog, private val b: CatBook) : Screen(a) {
    override val tab = "Library"
    private var file = b.files.firstOrNull()
    private var library = Library(cat.library, cat.libraryName)
    private var page = 0
    /** The person wants this copy although BookOrbit has the book. */
    private var both = false
    private var said: String? = null

    override fun open() { if (Api.signedIn && !Owned.asked(b.title, b.authors)) work({ Owned.find(b.title, b.authors) }, {}) { if (it != null) redraw() } }

    private fun add() { val f = file ?: return; Adding.start(a, cat, b, f, library, both); both = false; a.go(AddingScreen(a, b.id)) }

    override fun build(): View = with(k) {
        val own = Owned.seen(b.title, b.authors)
        val job = Adding.of(b.id)
        fun big(s: String, on: () -> Unit) = button(s, h = m.s(56), size = 18) { on() }.size(MATCH, m.s(56))
        if (own != null && !both && (job == null || job.step == Adding.Step.DONE)) return@with col(m.gap, header("Book"), head("You already have this one"),
            row(m.s(14), CoverView(a, own, m.px(min(m.w, m.h) * .2f), m.px(2)), text("Your BookOrbit library has \u201c${own.title}\u201d by ${own.author}." + if (Local.file(own.id) != null) " It is on this tablet." else "", 17, lines = 6).weight(), align = Gravity.TOP), spring(),
            big(if (Local.file(own.id) != null) "Open the one you have" else "Download the one you have") { a.go(BookScreen(a, own, tab, get = Local.file(own.id) == null)) },
            if (file == null) null else button("Add this copy as well", filled = false) { both = true; redraw() }.size(MATCH, m.tap))
        val w = min(m.px(min(m.w, m.h) * .32f), m.px(m.h * .2f))
        val facts = listOf(b.year, b.language).filter { it.isNotEmpty() }.joinToString(" \u00b7 ")
        val top = row(m.s(if (m.narrow) 14 else 22), CoverView(a, b.face, w, m.px(2)), col(m.s(6), text(b.title, if (m.narrow) 22 else 29, lines = 4, font = Theme.display), if (b.author.isEmpty()) null else text(b.author, 17, lines = 2),
            if (facts.isEmpty()) null else text(facts, 15), text("From ${cat.name}", 15)).weight(), align = Gravity.TOP)
        val f = file
        val main: View = when {
            job != null && job.step != Adding.Step.DONE -> big(if (job.error == null) "See how far it is" else "See what went wrong") { a.go(AddingScreen(a, b.id)) }
            f == null -> text("This catalog offers no file that this app can open and that can be downloaded freely.", 16, lines = 4)
            !Api.signedIn -> message("Sign in to BookOrbit first. The book goes to your library there.", "Sign in") { a.go(ServerScreen(a)) }
            else -> big("Add and download") { add() }
        }
        val rows = if (f == null) null else col(0, line(),
            linkRow("Format", f.said, m.s(64), if (b.files.size > 1) icon(R.drawable.ic_next) else null) { if (b.files.size > 1) a.go(ChooseScreen(a, "Format", tab, b.files.map { x -> x.format.uppercase() + if (x.said == x.format.uppercase()) "" else ": " + x.said.removePrefix("${x.format.uppercase()}, ") }, b.files.indexOf(f)) { file = b.files[it]; redraw() }) },
            linkRow("Library", library.name, m.s(64), icon(R.drawable.ic_next)) { said = null; pickLibrary(library.id, { said = it; redraw() }) { library = it; redraw() } })
        val more = if (b.more.isEmpty()) null else col(0, head("More like this"), *b.more.take(6).map { n -> linkRow(n.title, "", m.s(56), icon(R.drawable.ic_next)) { a.go(FeedScreen(a, cat, n.title, n.url)) } }.toTypedArray())
        col(m.gap, header("Book"), flow({ page }, { page = it; redraw() }, listOfNotNull(col(m.gap, top, said?.let { text(it, 15, bold = true, lines = 3) }, main), rows,
            if (b.about.isEmpty()) null else text(b.about, 16, lines = if (m.small) 12 else 16, font = Theme.reading), more)).fillH())
    }
}

/** A book on its way from a catalog through BookOrbit to this tablet. */
class AddingScreen(a: LauncherActivity, private val key: String) : Screen(a) {
    override val tab = "Library"
    private var said: String? = null
    private var leaving = false

    /** Called when something about the adding changed. */
    fun arrived() { val b = Adding.of(key)?.book; if (b != null) a.swap(this, BookScreen(a, b, tab)) else redraw() }
    override fun open() { Adding.of(key)?.book?.let { b -> a.window.decorView.post { a.swap(this, BookScreen(a, b, tab)) } } }

    override fun build(): View = with(k) {
        val j = Adding.of(key) ?: return@with col(m.gap, header("Adding"), text(if (leaving) "Canceled." else "This book is not being added any more.", 17, lines = 3))
        val size = size(j.file.size.takeIf { it > 0 } ?: j.here?.length() ?: 0)
        /** One of the three steps, with how it stands. */
        fun step(s: Adding.Step, n: String, about: String): View {
            val done = j.step > s; val on = j.step == s; val bad = on && j.error != null
            val mark = FrameLayout(a).apply {
                background = box(if (done || bad) BLACK else WHITE, dash = !done && !on)
                addView(if (done) icon(R.drawable.ic_check, WHITE, 20) else text(if (bad) "!" else "${s.ordinal + 1}", 17, bold = true, color = if (bad) WHITE else BLACK), FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
                size(m.s(34), m.s(34)) }
            val sub = if (bad) j.error!! else about
            return row(m.s(14), mark, col(m.s(6), text(n, 17, bold = on || done, lines = 2), if (sub.isEmpty()) null else text(sub, 15, lines = 5), if (on && !bad && j.running) progress(j.part) else null).weight(), align = Gravity.TOP)
        }
        val from = j.catalog?.name ?: ""
        val steps = col(m.s(20),
            if (j.catalog == null) null else step(Adding.Step.GET, if (j.step > Adding.Step.GET) "Downloaded from $from" else if (j.error != null) "Not downloaded from $from" else if (j.running) "Downloading from $from" else "Waiting for another book", size),
            step(Adding.Step.SEND, if (j.step > Adding.Step.SEND) "Added to BookOrbit" else if (j.refused) "Not added to BookOrbit" else if (j.step == Adding.Step.SEND) "Adding to BookOrbit" else "Add to BookOrbit", if (j.step >= Adding.Step.SEND) "In ${j.library.name}" else ""),
            step(Adding.Step.FETCH, if (j.step == Adding.Step.FETCH && j.error == null) "Downloading BookOrbit\u2019s copy" else if (j.step == Adding.Step.FETCH) "BookOrbit\u2019s copy was not downloaded" else "Download BookOrbit\u2019s copy", ""))
        fun again(l: Library = j.library) { said = null; Adding.retry(a, j, l); redraw() }
        fun wide(s: String, on: () -> Unit) = button(s, filled = false, size = if (m.narrow) 13 else 15) { on() }.weight(1f, m.tap)
        fun big(s: String, on: () -> Unit) = button(s, h = m.s(56), size = 17) { on() }.size(MATCH, m.s(56))
        val foot = when {
            j.error == null -> if (j.step < Adding.Step.FETCH) button("Cancel", filled = false) { leaving = true; Adding.cancel(j); a.back() }.size(MATCH, m.tap) else null
            j.refused -> col(m.s(12), text(if (j.untracked != 0) "The book stays on this tablet. Until it is in BookOrbit, your place and highlights are only kept here." else "The file is still on this tablet. Pick another library, or ask whoever runs your server to allow uploads.", 15, lines = 5), said?.let { text(it, 15, bold = true, lines = 3) },
                big("Pick another library") { pickLibrary(j.library.id, { said = it; redraw() }) { again(it) } },
                row(m.s(12), wide("Try again") { again() }, wide(if (m.narrow) "Read untracked" else "Read without tracking") { val b = Adding.untracked(j); if (b != null) { redraw(); Local.read(a, b) } else { said = "The file could not be opened."; redraw() } }).size(MATCH, m.tap))
            else -> big("Try again") { again() }
        }
        col(m.s(24), header(j.title), steps, spring(), if (j.error == null) text("You can leave this screen. It goes on without you.", 15, lines = 2) else null, foot)
    }
}
