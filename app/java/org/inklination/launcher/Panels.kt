package org.inklination.launcher

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.*
import android.text.InputType
import android.view.*
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Something that opens over the page of a book. */
abstract class Panel(val r: ReaderActivity, val kind: Int = FULL) {
    var pager: Pager? = null
    /** Part of the screen's height to take up; 0 is as much as it needs. */
    open val high = 0f
    /** Whether a tap beside it closes it. */
    open val away = true
    abstract fun build(k: Kit): View
    open fun opened() {}
    open fun closed() {}
    fun redraw() { if (r.panels.lastOrNull() === this) r.overlayNow() }

    protected fun Kit.top(name: String, vararg v: View?): View = row(m.s(10), iconButton(R.drawable.ic_prev, "Back") { r.close(this@Panel) }, title(name, if (m.narrow) 24 else 30).weight(), *v).size(MATCH, m.tap)
    protected fun Kit.pages(at: () -> Int, turn: (Int) -> Unit, l: List<View>) = flow(at, turn, { pager = it }, l)
    /** Rows of one height, as many as fit on a page. [at] is the first row to show. */
    protected fun Kit.rows(n: Int, h: Int, at: () -> Int, turn: (Int) -> Unit, left: () -> View? = { null }, row: (Int) -> View): View = Fill(c) { _, room ->
        val all = room / h
        val per = max(1, if (n <= all) all else (room - m.tap - m.gap / 2) / h)
        val pages = max(1, (n + per - 1) / per)
        val p = (at() / per).coerceIn(0, pages - 1)
        val pg = object : Pager { override fun prev() { if (p > 0) turn((p - 1) * per) }; override fun next() { if (p < pages - 1) turn((p + 1) * per) } }
        pager = pg
        col(0, col(0, *(p * per until min(n, (p + 1) * per)).map { row(it).size(MATCH, h) }.toTypedArray()).fillH(), if (pages > 1) pager("${p + 1} of $pages", left(), pg, p > 0, p < pages - 1) else null)
    }
    protected fun Kit.choice(name: String, all: List<String>, on: Int, pick: (Int) -> Unit) = col(m.s(7), text(name, 16, bold = true), segments(all, on, if (m.narrow) 13 else 15, pick))
    protected fun Kit.switch(name: String, about: String, on: Boolean, set: (Boolean) -> Unit) = row(m.s(12), col(m.s(3), text(name, 16, bold = true, lines = 2), if (about.isEmpty()) null else text(about, 14, lines = 3)).weight(),
        segments(listOf("Off", "On"), if (on) 1 else 0, if (m.narrow) 13 else 15) { set(it == 1); redraw() }.size(m.s(116), m.tap).also { it.contentDescription = name })
    protected fun Kit.step(name: String, value: String, less: (() -> Unit)?, more: (() -> Unit)?) = row(m.s(8), text(name, 16, bold = true, lines = 2).weight(),
        button("−", filled = false, size = 24) { less?.invoke() }.apply { contentDescription = "Less: $name"; usable(less != null) }.size(m.tap, m.tap), text(value, 16).apply { gravity = Gravity.CENTER }.size(m.s(72), WRAP),
        button("+", filled = false, size = 24) { more?.invoke() }.apply { contentDescription = "More: $name"; usable(more != null) }.size(m.tap, m.tap))

    companion object { const val FULL = 0; const val LOW = 1; const val HIGH = 2; const val OVER = 3 }
}

/** What a tap in the middle of the page brings up. */
class BookMenu(r: ReaderActivity) : Panel(r, OVER) {
    private var seek = -1f
    override fun build(k: Kit): View = with(k) {
        val starred = r.starHere() != null
        val bar = row(m.s(8), iconButton(R.drawable.ic_prev, "Close the book") { r.finish() }, text(r.b.title, if (m.narrow) 17 else 20, lines = 2, font = Theme.display).weight(),
            iconButton(if (starred) R.drawable.ic_marked else R.drawable.ic_mark, if (starred) "Remove bookmark" else "Bookmark this page") { r.star() },
            if (r.comic) null else iconButton(R.drawable.ic_search, "Search in this book") { r.open(SearchPanel(r)) })
        val n = r.now
        val track = object : View(r) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(g: Canvas) {
                val e = m.s(10).toFloat(); val y = height / 2f; val w = width - 2 * e
                fun x(f: Float) = e + w * (if (r.rtl) 1 - f else f)
                p.color = BLACK
                g.drawRect(e, y - m.px(1), e + w, y + m.px(1), p)
                if (r.starts.size < 150) for (s in r.starts) g.drawRect(x(s) - m.px(1), y - m.px(7), x(s) + m.px(1), y + m.px(7), p)
                val f = if (seek >= 0) seek else n.part
                g.drawRect(min(x(0f), x(f)), y - m.px(3), max(x(0f), x(f)), y + m.px(3), p)
                g.drawCircle(x(f), y, m.s(10).toFloat(), p)
            }
            @Suppress("ClickableViewAccessibility")
            override fun onTouchEvent(e: MotionEvent): Boolean {
                val o = m.s(10).toFloat()
                val f = ((e.x - o) / (width - 2 * o)).coerceIn(0f, 1f).let { if (r.rtl) 1 - it else it }
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> { parent.requestDisallowInterceptTouchEvent(true); if (seek < 0 || Math.abs(seek - f) > .02f) { seek = f; invalidate() } }
                    MotionEvent.ACTION_UP -> { seek = -1f; r.jumpPart(f) }
                    MotionEvent.ACTION_CANCEL -> { seek = -1f; invalidate() }
                }
                return true
            }
        }.apply { contentDescription = "Place in the book, ${percent(n.part)}" }
        val where = row(m.s(8), iconButton(R.drawable.ic_prev, "Previous chapter") { r.chapter(-1) }.apply { usable(r.starts.isNotEmpty()) }, track.weight(1f, m.tap), iconButton(R.drawable.ic_next, "Next chapter") { r.chapter(1) }.apply { usable(r.starts.isNotEmpty()) })
        val said = row(m.s(8), text(n.chapter.ifEmpty { r.b.author }, 15, lines = 2).weight(), button("Page ${n.page} of ${n.pages}", filled = false, size = 14) { r.open(GoPanel(r)) })
        fun tool(name: String, icon: Int, on: () -> Unit) = col(m.s(4), icon(icon, size = 24).also { (it.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER }, text(name, 13).apply { gravity = Gravity.CENTER }).apply {
            gravity = Gravity.CENTER; background = tappable(box()); click { on() }; contentDescription = name }
        val h = m.s(62)
        val tools = listOfNotNull(tool("Contents", R.drawable.ic_all) { r.open(ContentsPanel(r, 0)) }, tool(if (r.comic) "Notes" else "Highlights", R.drawable.ic_note) { r.open(ContentsPanel(r, 2)) },
            if (r.web != null) tool("Text", R.drawable.ic_type) { r.open(TextPanel(r)) } else tool("Page", R.drawable.ic_type) { r.open(PagePanel(r)) }, tool("Bars", R.drawable.ic_bars) { r.open(BarsPanel(r)) }, tool("More", R.drawable.ic_gear) { r.open(MorePanel(r)) })
        fun strip(v: View) = FrameLayout(r).apply { setBackgroundColor(WHITE); isClickable = true; setPadding(m.pad, m.s(10), m.pad, m.s(10)); addView(v) }
        col(0, strip(bar), line(), View(r).apply { setOnClickListener { r.close(this@BookMenu) }; contentDescription = "Back to the page" }.fillH(), line(), strip(col(m.s(8), said, where, grid(tools.size, m.s(6), 0, tools, h))))
    }
}

class GoPanel(r: ReaderActivity) : Panel(r, HIGH) {
    override fun build(k: Kit): View = with(k) {
        val (e, v) = field("Page, from 1 to ${r.now.pages}", "", InputType.TYPE_CLASS_NUMBER)
        fun go() { val n = e.text.toString().toIntOrNull() ?: return; r.close(this@GoPanel); r.jumpPage(n.coerceIn(1, r.now.pages)) }
        e.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_GO or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        e.setOnEditorActionListener { _, _, _ -> go(); true }
        keys(e)
        col(m.s(12), v, row(m.s(10), button("Cancel", filled = false) { r.close(this@GoPanel) }.weight(1f, m.tap), button("Go") { go() }.weight(1f, m.tap)))
    }
}
private fun keys(e: EditText) { e.post { e.requestFocus(); e.setSelection(e.text.length); (e.context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(e, 0) } }

/** Contents, bookmarks and highlights. */
class ContentsPanel(r: ReaderActivity, private var tab: Int) : Panel(r) {
    private val at = intArrayOf(max(0, if (r.web != null) r.toc.indexOfFirst { it.id == r.now.toc } else r.now.toc), 0, 0)
    private fun go(run: () -> Unit) { r.closeAll(); run() }
    override fun build(k: Kit): View = with(k) {
        val h = m.s(52)
        fun item(a: String, b: String, inset: Int, on: Boolean, hold: (() -> Unit)? = null, tap: () -> Unit) = col(0, row(m.s(10), text(a, 16, bold = on, lines = 1).weight(), if (b.isEmpty()) null else text(b, 14)).apply { setPadding(inset, 0, 0, 0) }.fillH(), line(1f)).apply { click(tap); hold?.let { hold(it) }; contentDescription = "$a $b" }
        fun nothing(s: String) = col(0, text(s, 17, lines = 6)).fillH()
        val marks = r.j.shown().sortedWith(compareBy<Mark> { it.pdf?.optInt("page") ?: it.page ?: 0 }.thenComparing({ steps(it.cfi) }, ::inOrder).thenBy { it.made })
        val stars = r.j.starred()
        val list: View = when (tab) {
            0 -> if (r.toc.isEmpty()) nothing("This book has no table of contents.") else rows(r.toc.size, h, { at[0] }, { at[0] = it; redraw() }) { i -> val e = r.toc[i]
                item(e.label, if (r.paper != null) "${e.target.toInt() + 1}" else "", m.s(18) * min(e.level, 5), if (r.web != null) e.id == r.now.toc else i == r.now.toc) { go { r.jump(e.target) } } }
            1 -> if (stars.isEmpty()) nothing("Bookmarks you set while reading are listed here.") else rows(stars.size, h, { at[1] }, { at[1] = it; redraw() }) { i -> val s = stars[i]
                item(s.title, "", 0, false, { r.open(StarSheet(r, s)) }) { go { r.jump(s.cfi ?: "${s.page ?: 0}") } } }
            else -> if (marks.isEmpty()) nothing(if (r.comic) "Notes you write on pages are listed here." else "Hold a finger on a word, then drag to select more. What you highlight is listed here.") else rows(marks.size, m.s(104), { at[2] }, { at[2] = it; redraw() }) { i ->
                val x = marks[i]
                val placed = x.cfi != null || x.pdf != null || x.page != null
                val about = listOf(if (x.pdf != null || x.page != null) "Page ${(x.pdf?.optInt("page") ?: x.page!!) + 1}" else x.chapter, if (placed) "" else "BookOrbit could not place this one in the book").filter { it.isNotEmpty() }.joinToString(", ")
                val tint = View(r).apply { setBackgroundColor(Ink.paint(x.color)) }.size(m.s(6), m.s(72))
                col(0, row(m.s(10), tint, col(m.s(3), if (x.text.isEmpty()) null else text(x.text.replace('\n', ' '), 15, lines = if (x.note.isEmpty()) 2 else 1, font = Theme.reading), if (x.note.isEmpty()) null else text(x.note, 15, bold = true, lines = if (x.text.isEmpty()) 2 else 1),
                    if (about.isEmpty()) null else text(about, 13)).weight(), if (Ink.tag(x.color).isEmpty() || x.text.isEmpty()) null else text(Ink.of(x.color).name, 13)).fillH(), line(1f)).apply {
                    if (placed) click { go { r.jump(x.cfi ?: "${x.pdf?.optInt("page") ?: x.page}") } }; hold { r.open(MarkSheet(r, null, ReaderActivity.Over(listOf(x), null, true), false)) }; contentDescription = x.text + " " + x.note }
            }
        }
        col(m.gap, top(if (m.narrow) "Contents" else r.b.title), segments(listOf("Contents", "Bookmarks", if (r.comic) "Notes" else "Highlights"), tab, if (m.narrow) 13 else 15) { tab = it; redraw() },
            if (tab == 1 && stars.isNotEmpty() || tab == 2 && marks.isNotEmpty()) text("Hold a finger on one to edit or delete it.", 14) else null, list.fillH())
    }
}

class SearchPanel(r: ReaderActivity) : Panel(r) {
    private class Hit(val to: String, val text: CharSequence, val chapter: String)
    private var q = ""
    private var hits = ArrayList<Hit>()
    private var done = -1f
    private var at = 0
    private var run = 0
    private var last = 0L
    private var paperHits = ArrayList<Pair<Int, List<RectF>>>()

    private fun line(pre: String, hit: String, post: String) = android.text.SpannableStringBuilder().apply {
        append("…" + pre.takeLast(40).trimStart(' ', '.', ',', ';', ':', '!', '?')); val s = length; append(hit); setSpan(android.text.style.StyleSpan(Typeface.BOLD), s, length, 0); setSpan(android.text.style.UnderlineSpan(), s, length, 0); append(post.take(70)) }

    private fun start() {
        r.hideKeyboard(); hits = ArrayList(); at = 0; done = 0f; run++
        if (r.web != null) r.search(q) else paper(run)
        redraw()
    }
    /** Results arrive one chapter at a time; e-ink is only redrawn now and then. */
    private fun soon(end: Boolean) { val t = System.currentTimeMillis(); if (end || hits.isNotEmpty() && last == 0L || t - last > 2000) { last = t; redraw() } }
    fun heard(o: JSONObject) {
        if (o.optString("type") == "found") { for (x in o.getJSONArray("items").objects()) hits.add(Hit(x.getString("cfi"), line(x.optString("pre"), x.optString("match"), x.optString("post")), o.optString("label"))); soon(false) }
        else { done = o.optDouble("progress").toFloat(); if (o.optBoolean("done")) done = 1f; soon(done >= 1f && o.optBoolean("done")) }
    }
    private fun paper(me: Int, from: Int = 0) {
        val p = r.pdf ?: return; val v = r.paper ?: return
        if (from == 0) paperHits = ArrayList()
        // A few pages at a time, so that the page on the screen can still be drawn in between.
        v.work {
            val out = ArrayList<Pair<Int, List<RectF>>>(); val said = ArrayList<Hit>()
            val to = min(p.count, from + 8)
            for (i in from until to) for (h in p.search(i, q)) { out.add(i to h.rects); said.add(Hit("$i", line(h.pre, h.hit, h.post), "Page ${i + 1}")) }
            r.runOnUiThread { if (me == run && !r.isDestroyed) { hits.addAll(said); paperHits.addAll(out); v.found = paperHits.toList(); done = to.toFloat() / p.count; if (to >= p.count || hits.size > 500) { done = 1f; soon(true) } else { soon(false); paper(me, to) } } }
        }
    }
    override fun opened() { if (q.isEmpty()) redraw() }
    private fun clear() { run++; if (r.web != null) r.search("") else r.paper?.found = emptyList() }

    override fun build(k: Kit): View = with(k) {
        val (e, _) = field("Search in this book", q, InputType.TYPE_CLASS_TEXT, "Search in this book").also { (x, v) -> (v as LinearLayout).removeView(x) }
        e.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        fun go() { val t = e.text.toString().trim(); if (t.length < 2) return; q = t; start() }
        e.setOnEditorActionListener { _, _, _ -> go(); true }
        if (done < 0) keys(e)
        val said = when { done < 0 -> "Searches the whole book, whatever the capitals and accents."; done < 1 -> "${hits.size} found, ${percent(done)} searched"; hits.isEmpty() -> "\"$q\" is not in this book."; hits.size > 500 -> "The first ${hits.size} are shown."; hits.size == 1 -> "Found once"; else -> "Found ${hits.size} times" }
        val list = rows(hits.size, m.s(76), { at }, { at = it; redraw() }) { i -> val x = hits[i]
            col(0, col(m.s(3), text(x.text, 15, lines = 2, font = Theme.reading), if (x.chapter.isEmpty()) null else text(x.chapter, 13)).apply { gravity = Gravity.CENTER_VERTICAL }.fillH(), line(1f)).apply { click { r.closeAll(); r.jump(x.to) } } }
        col(m.gap, top("Search", if (done < 0) null else button("Clear", filled = false) { clear(); r.closeAll() }), row(m.s(8), e.weight(1f, m.s(52)), iconButton(R.drawable.ic_search, "Search", filled = true, size = m.s(52)) { go() }), text(said, 15, lines = 2), list.fillH())
    }
}

/** Colors, styles and everything else to do with selected words or with a highlight. */
class MarkSheet(r: ReaderActivity, var pick: ReaderActivity.Pick?, var over: ReaderActivity.Over, var low: Boolean) : Panel(r, OVER) {
    /** The mark whose looks are shown. There are more only where marks lie on top of each other. */
    private val mark get() = over.marks.firstOrNull()
    private val noted get() = over.marks.map { it.note }.filter { it.isNotEmpty() }.distinct().joinToString("\n\n")
    private var more = Ink.all.indexOf(Ink.of(mark?.color ?: Prefs.inkColor)) > 5
    private fun words() = pick?.text ?: mark?.text ?: ""
    private fun set(color: String, style: String) {
        Prefs.inkColor = color; Prefs.inkStyle = style
        put(color, style, noted)
        if (pick != null) r.close(this) else redraw()
    }
    /** Changes what is there, or marks what was selected. */
    private fun put(color: String, style: String, note: String) {
        val m = mark
        if (m == null) r.highlight(pick ?: return, color, style, note)
        else if (over.one || over.whole == null) r.change(m) { it.color = color; it.style = style; it.note = note }
        else r.join(over, color, style, note)?.let { over = ReaderActivity.Over(listOf(it), null, true) }
    }
    override fun closed() { if (pick != null) r.unselect() }
    override fun build(k: Kit): View = with(k) {
        val mark = mark; val noted = noted; val bare = mark != null && mark.text.isEmpty()
        val color = mark?.color ?: Prefs.inkColor; val style = mark?.style ?: Prefs.inkStyle
        fun sample(s: String) = object : View(r) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(g: Canvas) {
                val on = style == s; val ink = BLACK
                p.typeface = Theme.reading; p.textSize = m.text(20); p.textAlign = Paint.Align.CENTER; p.color = ink; p.style = Paint.Style.FILL
                val y = height / 2f - (p.ascent() + p.descent()) / 2; val w = p.measureText("Abc"); val l = (width - w) / 2; val rr = l + w
                p.color = Ink.paint(color)
                when (s) {
                    "highlight" -> { p.alpha = if (Theme.color) 150 else 80; g.drawRect(l - m.px(3), y + p.ascent(), rr + m.px(3), y + p.descent(), p) }
                    "underline" -> g.drawRect(l, y + m.px(4), rr, y + m.px(7), p)
                    "squiggly" -> { val q = Path(); q.moveTo(l, y + m.px(7)); for (i in 1..8) q.lineTo(l + w * i / 8, y + m.px(if (i % 2 == 0) 7 else 3)); p.style = Paint.Style.STROKE; p.strokeWidth = m.px(2).toFloat(); g.drawPath(q, p); p.style = Paint.Style.FILL }
                    else -> g.drawRect(l, y - m.px(7), rr, y - m.px(4), p)
                }
                p.color = ink; p.alpha = 255; g.drawText("Abc", width / 2f, y, p)
                if (on && mark != null) g.drawRect(m.s(8).toFloat(), height - m.px(6).toFloat(), width - m.s(8).toFloat(), height - m.px(3).toFloat(), p)
            }
        }.apply { background = tappable(box()); click { set(color, s) }; contentDescription = Ink.styles.first { it.first == s }.second; isSelected = style == s }
        val styles = row(m.s(6), *Ink.styles.map { sample(it.first).weight(1f, m.tap) }.toTypedArray())
        val tints = if (more) Ink.all.drop(6) else Ink.all.take(6)
        fun dot(t: Ink.Tint): View = FrameLayout(r).apply {
            val fill = if (Theme.color) Color.parseColor(t.hex) else WHITE
            background = tappable(box(fill, BLACK, if (Ink.of(color) === t) 5f else 2f))
            if (!Theme.color) addView(text(t.tag, 16, bold = true).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(MATCH, MATCH))
            else if (Ink.of(color) === t) addView(icon(R.drawable.ic_check, BLACK, 20), FrameLayout.LayoutParams(m.s(20), m.s(20), Gravity.CENTER))
            click { set(t.hex, style) }; contentDescription = t.name; isSelected = Ink.of(color) === t }
        val colors = row(m.s(6), *(tints.map { dot(it).weight(1f, m.tap) } + button(if (more) "Back" else "More", filled = false, size = 13) { more = !more; redraw() }.apply { setPadding(0, 0, 0, 0) }.weight(1.3f, m.tap)).toTypedArray())
        fun act(name: String, icon: Int, on: () -> Unit) = col(m.s(3), icon(icon, size = 22).also { (it.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER }, text(name, 13).apply { gravity = Gravity.CENTER }).apply { gravity = Gravity.CENTER; background = tappable(box()); click { on() }; contentDescription = name }
        fun write() { r.close(this@MarkSheet); r.open(NotePanel(r, over.whole?.text ?: mark?.text ?: words(), noted) { n -> if (bare && n.isEmpty()) r.remove(mark!!) else if (mark != null || n.isNotEmpty()) put(color, style, n) }) }
        val acts = listOfNotNull(if (bare) null else act("Look up", R.drawable.ic_dict) { val w = words(); r.close(this@MarkSheet); r.open(LookPanel(r, w)) },
            act(if (noted.isEmpty()) "Add note" else "Edit note", R.drawable.ic_note) { write() },
            if (bare) null else act("Copy", R.drawable.ic_copy) { r.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", words())); r.close(this@MarkSheet) },
            if (mark != null) act("Remove", R.drawable.ic_trash) { over.marks.forEach { r.remove(it) }; r.close(this@MarkSheet) } else null)
        val note = if (noted.isEmpty()) null else text(noted, 16, lines = if (m.small) 5 else 8).apply { click { write() }; contentDescription = "Your note: $noted" }
        val e = m.px(if (m.narrow) 6 else 16)
        val box = FrameLayout(r).apply { background = box(); isClickable = true; val i = m.s(10); setPadding(i, i, i, i); addView(col(m.s(8), note, if (bare) null else styles, if (bare) null else colors, grid(acts.size, m.s(6), 0, acts, m.s(56)))) }
        FrameLayout(r).apply {
            // While words are selected the page keeps its handles, so taps beside this go through to it.
            if (pick == null) { isClickable = true; setOnClickListener { r.close(this@MarkSheet) } }
            addView(box, FrameLayout.LayoutParams(min(m.wpx - 2 * e, m.px(560)), WRAP, (if (low) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL).apply { setMargins(e, e, e, e) })
        }
    }
}

class NotePanel(r: ReaderActivity, private val about: String, private var note: String, private val name: String = "Note", private val save: (String) -> Unit) : Panel(r) {
    private val had = note.isNotEmpty() && name == "Note"
    override fun build(k: Kit): View = with(k) {
        val e = EditText(r).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setText(note); gravity = Gravity.TOP; typeface = Theme.sans; setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, m.text(17)); setTextColor(BLACK); background = box(); val p = m.s(12); setPadding(p, p, p, p)
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI; contentDescription = if (name == "Note") "Your note" else name
            addTextChangedListener(object : android.text.TextWatcher { override fun afterTextChanged(s: android.text.Editable) { note = s.toString() }; override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}; override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {} })
        }
        keys(e)
        col(m.gap, top(name, if (had) iconButton(R.drawable.ic_trash, "Delete this note") { save(""); r.close(this@NotePanel) } else null, button("Save") { save(note.trim()); r.close(this@NotePanel) }), if (about.isEmpty()) null else text(about.replace('\n', ' '), 16, lines = 3, font = Theme.reading), e.size(MATCH, m.px(m.h * .32f)))
    }
}

/** What can be done with a bookmark in the list. */
class StarSheet(r: ReaderActivity, private val s: Star) : Panel(r, LOW) {
    override fun build(k: Kit): View = with(k) {
        col(m.s(12), text(s.title, 17, bold = true, lines = 3), row(m.s(8),
            button("Delete", filled = false, icon = R.drawable.ic_trash) { r.drop(s); r.close(this@StarSheet) }.weight(1f, m.tap),
            button("Rename", filled = false) { r.close(this@StarSheet); r.open(NotePanel(r, "", s.title, "Bookmark") { r.rename(s, it.replace(Regex("\\s+"), " ")) }) }.weight(1f, m.tap)),
            button("Close") { r.close(this@StarSheet) }.size(MATCH, m.tap))
    }
}

/** A piece of text over the page: a footnote, or a question. */
class TextSheet(r: ReaderActivity, private val name: String, private val body: String, private val label: String, private val act: () -> Unit) : Panel(r, LOW) {
    private var page = 0
    override val high get() = if (body.length > 420) .55f else 0f
    override fun build(k: Kit): View = with(k) {
        val end = row(m.s(10), button(label, filled = false) { r.close(this@TextSheet); act() }.weight(1f, m.tap), button("Close") { r.close(this@TextSheet) }.weight(1f, m.tap))
        val parts = pieces(body).map { text(it, 17, lines = 0, font = Theme.reading).apply { setLineSpacing(0f, 1.2f) } }
        if (high > 0) col(m.s(12), head(name), pages({ page }, { page = it; redraw() }, parts).fillH(), end) else col(m.s(12), head(name), *parts.toTypedArray(), end)
    }
}
/** Cut so that each piece fits on a small page. */
private fun pieces(s: String): List<String> = s.split("\n\n").flatMap { p -> val out = ArrayList<String>(); var l = p.trim(); while (l.length > 380) { val at = l.lastIndexOf(' ', 380).let { if (it < 200) 380 else it }; out.add(l.take(at)); l = l.drop(at).trim() }; out.add(l); out }.filter { it.isNotEmpty() }

/** A word in the dictionaries. */
class LookPanel(r: ReaderActivity, private val word: String) : Panel(r, LOW) {
    private var page = 0
    private var found: List<Triple<String, String, String>>? = null
    private var said = ""
    private val none = Dict.all().isEmpty()
    override val high = .55f
    override fun opened() {
        if (word.length > 80) { found = emptyList(); said = "Select one word, or a few, to look them up."; return }
        r.work({ Dict.find(word) }, { found = emptyList(); said = it; redraw() }) { f -> found = f; if (f.isEmpty()) { said = if (none) "There is no dictionary on this tablet yet." else "Your dictionaries do not have this word."; if (Prefs.online) online() }; redraw() }
    }
    private fun online() {
        found = null; redraw()
        r.work({ Dict.online(word) }, { found = emptyList(); said = "The online dictionary could not be reached."; redraw() }) { found = it; if (it.isEmpty()) said = "The online dictionary does not have this word."; redraw() }
    }
    override fun build(k: Kit): View = with(k) {
        val f = found
        val many = f != null && f.map { it.first }.distinct().size > 1
        val body = when { f == null -> listOf(text("Looking it up", 16)); f.isEmpty() -> listOf(text(said, 16, lines = 4))
            else -> f.flatMap { (d, w, t) -> listOf(text(if (many) "$w, in $d" else w, 17, bold = true, lines = 2)) + pieces(t).map { text(it, 16, lines = 0, font = Theme.reading).apply { setLineSpacing(0f, 1.15f) } } } }
        val end = row(m.s(8), if (none) button("Add", filled = false) { r.close(this@LookPanel); r.open(DictPanel(r)) } else null, if (f != null && f.isEmpty() && word.length <= 80 && !Prefs.online) button("Look online", filled = false) { online() } else null,
            spring(), button("Close") { r.close(this@LookPanel) })
        col(m.s(12), text(word.trim().replace('\n', ' '), 22, lines = 2, font = Theme.display), pages({ page }, { page = it; redraw() }, body).fillH(), end)
    }
}

/** Dictionaries on the tablet. */
class DictPanel(r: ReaderActivity) : Panel(r) {
    private var page = 0
    private var busy: String? = null
    private fun add() = r.pick { u ->
        busy = "Adding the dictionary. A large one takes a minute."; redraw()
        r.work({ Dict.add(u.map { x -> r.nameOf(x) to { r.contentResolver.openInputStream(x) ?: throw IOException("That file could not be opened.") } }) }, { busy = it; redraw() }) { busy = null; redraw() }
    }
    override fun build(k: Kit): View = with(k) {
        val l = Dict.all().map { d -> row(m.s(10), col(m.s(3), text(d.name, 17, bold = true, lines = 2), text(String.format("%,d words", d.words), 14)).weight(), iconButton(R.drawable.ic_trash, "Remove ${d.name}") {
            r.open(TextSheet(r, "Remove this dictionary?", d.name, "Remove") { Dict.remove(d); redraw() }) }) }
        col(m.gap, top("Dictionaries"), pages({ page }, { page = it; redraw() }, listOfNotNull(
            text("Words are looked up in dictionaries in the StarDict format, which work without a connection. Pick the .ifo, .idx and .dict files together, or a ZIP or TAR.GZ that holds them.", 15, lines = 8),
            busy?.let { text(it, 16, bold = true, lines = 4) }, button("Add a dictionary", icon = R.drawable.ic_plus) { add() }.size(MATCH, m.tap)) + l +
            switch("Look online as well", "When no dictionary here has the word, it is sent to dictionaryapi.dev. English only.", Prefs.online) { Prefs.online = it }).fillH())
    }
}

/** How text looks. The page stays in view above it. */
class TextPanel(r: ReaderActivity) : Panel(r, LOW) {
    private var page = 0
    private var all = r.j.look == null
    override val high = .56f
    private fun set(run: Look.() -> Unit) { r.look.run(); r.looked(all); redraw() }
    override fun build(k: Kit): View = with(k) {
        val l = r.look
        val whose = choice("These settings are for", listOf("All books", "This book"), if (all) 0 else 1) { i ->
            all = i == 0
            if (all) { synchronized(r.j) { r.j.look = null; r.j.save() }; r.look = Look.all(); r.looked(true) } else { r.look = r.look.copy(); r.looked(false) }
            redraw() }
        fun num(name: String, v: Int, lo: Int, hi: Int, by: Int, said: String = "$v", put: Look.(Int) -> Unit) = step(name, said, if (v > lo) ({ set { put(max(lo, v - by)) } }) else null, if (v < hi) ({ set { put(min(hi, v + by)) } }) else null)
        fun dec(name: String, v: Float, lo: Float, hi: Float, put: Look.(Float) -> Unit) = num(name, (v * 10).roundToInt(), (lo * 10).toInt(), (hi * 10).toInt(), 1, String.format("%.1f", v)) { put(it / 10f) }
        val weights = listOf(0, 300, 400, 500, 600, 700)
        val wi = weights.indexOf(l.weight).coerceAtLeast(0)
        val parts = listOf(
            row(m.s(8), text("Font", 16, bold = true), button(Faces.name(l.font), filled = false, trailing = R.drawable.ic_next, spread = true) { r.open(FontPanel(r) { f -> set { font = f } }) }.weight(1f, m.tap)),
            num("Size", l.size, 8, 48, 1) { size = it },
            step("Weight", if (wi == 0) "Book" else "${weights[wi]}", if (wi > 0) ({ set { weight = weights[wi - 1] } }) else null, if (wi < weights.size - 1) ({ set { weight = weights[wi + 1] } }) else null),
            dec("Line spacing", l.line, 1f, 2.6f) { line = it },
            dec("Paragraph spacing", l.para, 0f, 2f) { para = it },
            num("Top margin", l.top, 0, 160, 5) { top = it }, num("Bottom margin", l.bottom, 0, 160, 5) { bottom = it }, num("Left margin", l.left, 0, 200, 5) { left = it }, num("Right margin", l.right, 0, 200, 5) { right = it },
            switch("Even edges", "Lines reach both margins.", l.justify) { set { justify = it } },
            switch("Hyphenation", "Long words are split between lines.", l.hyphens) { set { hyphens = it } },
            choice("Columns", listOf("Automatic", "One", "Two"), l.columns) { set { columns = it } }, whose)
        col(m.s(10), row(m.s(10), head("Text").weight(), iconButton(R.drawable.ic_check, "Done", filled = true) { r.close(this@TextPanel) }), pages({ page }, { page = it; redraw() }, parts).fillH())
    }
}

/** How the pages of a PDF or a comic look. */
class PagePanel(r: ReaderActivity) : Panel(r, LOW) {
    private var page = 0
    private var all = r.j.look == null
    override val high = .56f
    private fun set(run: Look.() -> Unit) { r.look.run(); r.looked(all); redraw() }
    override fun build(k: Kit): View = with(k) {
        val l = r.look
        val v = r.paper
        val parts = listOf(
            row(m.s(8), text("Zoom", 16, bold = true).weight(), button("−", filled = false, size = 24) { v?.zoom(1 / 1.25f) }.apply { contentDescription = "Smaller" }.size(m.tap, m.tap), button("+", filled = false, size = 24) { v?.zoom(1.25f) }.apply { contentDescription = "Larger" }.size(m.tap, m.tap)),
            choice("Fit", listOf("Whole page", "Width"), if (l.fit == "width") 1 else 0) { set { fit = if (it == 1) "width" else "page" } },
            switch("Trim margins", "Leaves out the empty edges of each page.", l.crop) { set { crop = it } },
            choice("Two pages", listOf("Sideways", "Never", "Always"), l.spread) { set { spread = it } },
            choice("Page order", listOf("As the book", "Left to right", "Right to left").let { if (m.narrow) listOf("Book", "Left to right", "Right to left") else it }, l.order) { set { order = it } },
            choice("These settings are for", listOf("All books", "This book"), if (all) 0 else 1) { i -> all = i == 0
                if (all) { synchronized(r.j) { r.j.look = null; r.j.save() }; r.look = Look.all(); r.looked(true) } else { r.look = r.look.copy(); r.looked(false) }; redraw() })
        col(m.s(10), row(m.s(10), head("Page").weight(), iconButton(R.drawable.ic_check, "Done", filled = true) { r.close(this@PagePanel) }), pages({ page }, { page = it; redraw() }, parts).fillH())
    }
}

class FontPanel(r: ReaderActivity, private val use: (String) -> Unit) : Panel(r) {
    private var tab = 0
    private var at = 0
    private var said = ""
    private var getting: String? = null
    override fun opened() { if (Api.signedIn) r.work({ val old = Faces.server().map { it.key to it.files.size }; Faces.refresh(); old != Faces.server().map { it.key to it.files.size } }, { said = "BookOrbit's fonts could not be checked now."; redraw() }) { if (it) redraw() } }
    private fun pick(f: Faces.Face?) {
        if (f == null) { use("book"); r.close(this); return }
        if (Faces.ready(f)) { use(f.key); r.close(this); return }
        if (getting != null) return
        getting = f.key; redraw()
        r.work({ Faces.fetch(f) }, { getting = null; said = it; redraw() }) { getting = null; use(f.key); r.close(this) }
    }
    private fun add() = r.pick { l ->
        r.work({ for (u in l) { val n = r.nameOf(u)
            if (n.substringAfterLast('.').lowercase() !in listOf("ttf", "otf", "woff", "woff2")) throw IOException("Pick TTF, OTF, WOFF or WOFF2 files.")
            val f = Faces.add(n); (r.contentResolver.openInputStream(u) ?: throw IOException("That file could not be opened.")).use { i -> f.outputStream().use { i.copyTo(it) } } } }, { said = it; redraw() }) { tab = 2; at = 0; said = ""; redraw() }
    }
    override fun build(k: Kit): View = with(k) {
        val l: List<Faces.Face?> = when (tab) { 0 -> listOf(null) + Faces.server(); 1 -> Faces.installed(); else -> Faces.added() }
        val now = r.look.font
        val list = rows(l.size, m.s(56), { at }, { at = it; redraw() }) { i -> val f = l[i]; val on = (f?.key ?: "book") == now
            // Shown in itself when its file is here.
            val face = try { when { f == null -> null; f.files.isEmpty() -> Typeface.create(f.name.let { if (it == "Serif") "serif" else "sans-serif" }, Typeface.NORMAL); else -> f.files.minByOrNull { Math.abs(it.optInt("weight", 400) - 400) + if (it.optString("style") == "italic") 1000 else 0 }
                ?.let { o -> if (f.key[0] in "us") null else Faces.open(o.getString("at"))?.let { Typeface.createFromFile(it) } } } } catch (e: RuntimeException) { null }
            col(0, row(m.s(10), if (on) icon(R.drawable.ic_check) else gapW(22), text(f?.name ?: "The book's own", 18, font = face).weight(), if (f != null && getting == f.key) text("Getting it", 14) else if (f != null && !Faces.ready(f)) text("On server", 14) else null,
                if (tab == 2 && f != null) iconButton(R.drawable.ic_trash, "Remove ${f.name}") { Faces.remove(f); if (on) use("book"); redraw() } else null).fillH(), line(1f)).apply { click { pick(f) }; contentDescription = f?.name ?: "The book's own" } }
        val none = when { tab == 0 && l.size == 1 -> if (Api.signedIn) "There are no fonts on your BookOrbit server. You can add them there, under Settings." else "Sign in to BookOrbit to use the fonts on your server."; tab == 2 && l.isEmpty() -> "Fonts you add from files are listed here."; else -> said }
        col(m.gap, top("Font", button("Add file", filled = false) { add() }), segments(listOf("BookOrbit", "Installed", "Added"), tab, if (m.narrow) 13 else 15) { tab = it; at = 0; redraw() }, if (none.isEmpty()) null else text(none, 15, lines = 3), list.fillH())
    }
}

/** The status bars and what is on them. */
class BarsPanel(r: ReaderActivity) : Panel(r) {
    private var page = 0
    private fun name(k: String) = FIELDS.flatMap { it.second }.firstOrNull { it.first == k }?.second ?: "Nothing"
    override fun build(k: Kit): View = with(k) {
        fun slots(now: String, put: (String) -> Unit) = col(m.s(7), *listOf("Left", "Center", "Right").mapIndexed { i, side -> val l = List(3) { now.split(",").getOrNull(it) ?: "" }
            row(m.s(10), text(side, 16).size(m.s(64), WRAP), button(name(l[i]), filled = false, trailing = R.drawable.ic_next, spread = true) { r.open(FieldPanel(r, "$side field", l[i]) { v -> put(List(3) { j -> if (j == i) v else l[j] }.joinToString(",")); r.bars() }) }.weight(1f, m.tap)) }.toTypedArray())
        val lines = listOf("top", "bottom", "none")
        col(m.gap, top("Status bars"), pages({ page }, { page = it; redraw() }, listOfNotNull(
            switch("Top bar", "", Prefs.topBar) { Prefs.topBar = it; r.bars() }, if (Prefs.topBar) slots(Prefs.topFields) { Prefs.topFields = it } else null,
            switch("Bottom bar", "", Prefs.bottomBar) { Prefs.bottomBar = it; r.bars() }, if (Prefs.bottomBar) slots(Prefs.bottomFields) { Prefs.bottomFields = it } else null,
            choice("Progress line with chapter marks", listOf("Top", "Bottom", "Off"), lines.indexOf(Prefs.barLine)) { Prefs.barLine = lines[it]; r.bars(); redraw() },
            step("Daily goal, minutes", "${Prefs.goal}", if (Prefs.goal > 5) ({ Prefs.goal -= 5; r.bars(); redraw() }) else null, if (Prefs.goal < 600) ({ Prefs.goal += 5; r.bars(); redraw() }) else null))).fillH())
    }
}
class FieldPanel(r: ReaderActivity, private val name: String, private val now: String, private val put: (String) -> Unit) : Panel(r) {
    private var page = 0
    override fun build(k: Kit): View = with(k) {
        fun cell(key: String, label: String) = button(label, filled = key == now, size = if (m.narrow) 13 else 15) { put(key); r.close(this@FieldPanel) }
        col(m.gap, top(name), pages({ page }, { page = it; redraw() }, listOf<View>(cell("", "Nothing").size(MATCH, m.tap)) + FIELDS.map { (g, l) -> col(m.s(7), head(g), grid(2, m.s(8), m.s(8), l.map { cell(it.first, it.second) }, m.tap)) }).fillH())
    }
}

/** How the reader is worked, and what is rarely needed. */
class MorePanel(r: ReaderActivity) : Panel(r) {
    private var page = 0
    override fun build(k: Kit): View = with(k) {
        val taps = listOf("sides", "right", "left", "none")
        val every = listOf(0, 1, 5, 10, 20)
        fun link(n: String, on: () -> Unit) = button(n, filled = false, trailing = R.drawable.ic_next, spread = true) { on() }.size(MATCH, m.tap)
        val note = if (!r.comic) null else r.j.shown().firstOrNull { it.page == r.now.page - 1 }.let { old -> link(if (old == null) "Write a note on this page" else "The note on this page") { r.open(NotePanel(r, "", old?.note ?: "") { r.pageNote(old, it) }) } }
        col(m.gap, top("Reading"), pages({ page }, { page = it; redraw() }, listOfNotNull(note,
            link("How far you are, rate and finish") { r.open(EndPanel(r)) }, link("Dictionaries") { r.open(DictPanel(r)) },
            choice("A tap goes to the next page", listOf("On its side", "Right hand", "Left hand", "Never").let { if (m.narrow) listOf("Its side", "Right", "Left", "Never") else it }, taps.indexOf(Prefs.taps)) { Prefs.taps = taps[it]; redraw() },
            text(when (Prefs.taps) { "right" -> "Everywhere but the left edge goes on, for holding the tablet in the right hand."; "left" -> "Everywhere but the right edge goes on, for holding the tablet in the left hand."; "none" -> "A tap only opens the menu. Turn pages by swiping or with buttons."; else -> "The right side goes on and the left side goes back." } + " The middle opens the menu.", 14, lines = 3),
            switch("Swipe to turn pages", "", Prefs.swipe) { Prefs.swipe = it }, switch("Volume buttons turn pages", "", Prefs.volume) { Prefs.volume = it }, switch("Swap the page buttons", "For a tablet held the other way up.", Prefs.flip) { Prefs.flip = it },
            choice("Clear the screen", every.map { if (it == 0) "Never" else if (it == 1) "Always" else "$it pages" }.let { l -> if (m.narrow) l.map { it.removeSuffix(" pages") } else l }, every.indexOf(Prefs.flash)) { Prefs.flash = every[it]; redraw() },
            text("Turns the page black for a moment, which removes the traces that earlier pages leave on e-ink.", 14, lines = 3),
            if (Theme.color || r.comic) null else switch("Letters for colors", "A small letter shows which color a highlight has.", Prefs.tags) { Prefs.tags = it; r.sendMarks(); r.paper?.invalidate() })).fillH())
    }
}

/** BookOrbit has another place for this book than this tablet does. */
class OtherPlace(r: ReaderActivity, private val p: Place) : Panel(r, LOW) {
    override fun build(k: Kit): View = with(k) {
        col(m.s(12), head(if (p.part > r.now.part) "You read further on another device" else "You read elsewhere since"), text("BookOrbit has you at ${percent(p.part)}. This tablet is at ${percent(r.now.part)}.", 16, lines = 4),
            button("Go to ${percent(p.part)}") { r.close(this@OtherPlace); r.jumpPlace(p) }.size(MATCH, m.tap), button("Stay here", filled = false) { r.close(this@OtherPlace) }.size(MATCH, m.tap))
    }
}

class PasswordPanel(r: ReaderActivity, private val wrong: Boolean) : Panel(r) {
    override fun build(k: Kit): View = with(k) {
        val (e, v) = field("Password", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        keys(e)
        col(m.gap, title(r.b.title, 28, lines = 3), text(if (wrong) "That password did not open it. Try again." else "This PDF is locked with a password.", 16, lines = 3), v,
            button("Open") { val t = e.text.toString(); r.close(this@PasswordPanel); r.begin(t) }.size(MATCH, m.tap), button("Close", filled = false) { r.finish() }.size(MATCH, m.tap))
    }
}

/** The end of the book: rate it, finish it, go on with the series. */
class EndPanel(r: ReaderActivity) : Panel(r) {
    private var next: Pair<Int, String>? = null
    private var asked = false
    override fun opened() {
        if (!Api.signedIn || !r.j.tracked) return
        r.work({
            val o = JSONObject(Api.fetch("/books/${r.b.id}"))
            val s = o.optInt("seriesId")
            Triple(if (o.isNull("personalRating")) null else o.optDouble("personalRating"), if (s == 0) null else JSONObject(Api.get("/series/$s/books/${r.b.id}/next")).optJSONObject("next"), 0)
        }, { asked = true; redraw() }) { (rate, n, _) -> asked = true; if (rate != null && stars == 0.0) stars = rate; next = n?.let { it.getInt("bookId") to it.optString("title", "The next book") }; redraw() }
    }
    private var stars = r.j.stars5 ?: 0.0
    override fun build(k: Kit): View = with(k) {
        val end = r.now.end
        val five = row(m.s(4), *(1..5).map { i -> object : View(r) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(g: Canvas) {
                val q = Path(); val c = width / 2f; val d = min(width, height) * .42f
                for (j in 0 until 10) { val t = Math.PI * (j / 5.0 - .5); val a = d * if (j % 2 == 0) 1f else .42f; val x = c + a * Math.cos(t).toFloat(); val y = height / 2f + a * Math.sin(t).toFloat(); if (j == 0) q.moveTo(x, y) else q.lineTo(x, y) }
                q.close()
                val full = (stars - i + 1).coerceIn(0.0, 1.0)
                p.style = Paint.Style.FILL; p.color = Theme.booksDark; g.save(); g.clipRect(0f, 0f, c - d + 2 * d * full.toFloat(), height.toFloat()); g.drawPath(q, p); g.restore()
                p.style = Paint.Style.STROKE; p.strokeWidth = m.px(2).toFloat(); p.color = BLACK; g.drawPath(q, p)
            }
        }.apply { click { stars = i.toDouble(); synchronized(r.j) { r.j.stars5 = stars; r.j.save() }; Sync.book(r.b.id); redraw() }; contentDescription = if (i == 1) "1 star" else "$i stars"; isSelected = stars >= i }.size(m.s(54), m.s(54)) }.toTypedArray())
        val done = r.j.finished
        col(m.gap, top(if (end) "The end" else "This book"), col(m.s(5), text(r.b.title, 24, lines = 3, font = Theme.display), text(r.b.author, 16)),
            text(if (end) "You have reached the last page." else "You are at ${percent(r.now.part)}, ${r.field("bookTime").replace(" left in book", "")} from the end.", 16, lines = 2),
            col(m.s(6), head("Your rating"), five),
            if (done) row(m.s(8), icon(R.drawable.ic_check), text("Finished", 16, bold = true)) else button("Mark as finished") { synchronized(r.j) { r.j.finished = true; r.j.status = "read"; r.j.save() }; Sync.book(r.b.id); redraw() }.size(MATCH, m.tap),
            next?.let { (id, t) -> col(m.s(8), head("Next in the series"), button(t, filled = done, trailing = R.drawable.ic_next, spread = true) { r.other(id) }.size(MATCH, m.tap)) },
            button("Back to the home screen", filled = false) { r.finish() }.size(MATCH, m.tap))
    }
}

/** The numbers in the start of a CFI, which put places in the order of the book. */
private fun steps(cfi: String?): List<Int> {
    val c = (cfi ?: return emptyList()).removePrefix("epubcfi(").replace(Regex("\\[[^\\]]*]"), "").split(",")
    return Regex("\\d+").findAll(c[0] + (c.getOrNull(1) ?: "")).map { it.value.toIntOrNull() ?: 0 }.toList()
}
private fun inOrder(a: List<Int>, b: List<Int>): Int { for (i in 0 until min(a.size, b.size)) if (a[i] != b[i]) return a[i].compareTo(b[i]); return a.size.compareTo(b.size) }
