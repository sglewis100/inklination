package org.inklination.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.Matrix as PdfMatrix
import com.artifex.mupdf.fitz.Outline
import com.artifex.mupdf.fitz.Point as PdfPoint
import com.artifex.mupdf.fitz.StructuredText
import com.artifex.mupdf.fitz.android.AndroidDrawDevice
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class Locked : IOException("This PDF needs a password.")

/** One line of a table of contents. */
class Entry(val label: String, val target: String, val level: Int, val id: Int)

/** A book that is a row of pages. Used from one thread only, except for [count]. */
abstract class Sheets : Closeable {
    abstract val count: Int
    abstract fun size(i: Int): PointF
    /** Draws page [i], scaled by [scale] and moved by [dx] and [dy], onto [to] inside [clip]. */
    abstract fun draw(i: Int, to: Bitmap, scale: Float, dx: Float, dy: Float, clip: Rect)
    open val rtl = false
    open val contents: List<Entry> = emptyList()
    open fun label(i: Int): String = ""

    private val bounds = HashMap<Int, RectF>()
    /** The part of a page that is not empty margin. */
    fun inked(i: Int): RectF = bounds.getOrPut(i) {
        val s = size(i)
        val k = 260f / max(s.x, s.y)
        val w = max(1, (s.x * k).toInt()); val h = max(1, (s.y * k).toInt())
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(WHITE) }
        draw(i, b, k, 0f, 0f, Rect(0, 0, w, h))
        val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h); b.recycle()
        // A margin is whatever is nearly the color of the corner. A speck does not count as something printed.
        val ground = Theme.luma(px[0])
        fun row(y: Int) = (0 until w).count { abs(Theme.luma(px[y * w + it]) - ground) > 40 } > 1
        fun col(x: Int) = (0 until h).count { abs(Theme.luma(px[it * w + x]) - ground) > 40 } > 1
        val t = (0 until h).firstOrNull { row(it) } ?: return@getOrPut RectF(0f, 0f, s.x, s.y)
        val e = (h - 1 downTo 0).first { row(it) }
        val l = (0 until w).firstOrNull { col(it) } ?: 0
        val r = (w - 1 downTo 0).firstOrNull { col(it) } ?: (w - 1)
        val pad = 3
        RectF(max(0, l - pad) / k, max(0, t - pad) / k, min(w, r + 1 + pad) / k, min(h, e + 1 + pad) / k).also { if (it.width() < s.x * .2f || it.height() < s.y * .1f) it.set(0f, 0f, s.x, s.y) }
    }

    companion object {
        /** Blocks. */
        fun open(f: File, format: String, password: String?): Sheets = if (format == "pdf") Pdf(f, password) else Comic(f)
    }
}

class Pdf(f: File, password: String?) : Sheets() {
    private val doc: Document = Document.openDocument(f.path)
    init { if (doc.needsPassword() && (password == null || !doc.authenticatePassword(password))) { doc.destroy(); throw Locked() } }
    override val count = doc.countPages()
    private var at = -1
    private var page: com.artifex.mupdf.fitz.Page? = null
    private var words: StructuredText? = null
    private val sizes = HashMap<Int, PointF>()
    private val MARKS = Regex("\\p{M}+")

    private fun page(i: Int): com.artifex.mupdf.fitz.Page {
        if (at != i) { words?.destroy(); words = null; page?.destroy(); page = doc.loadPage(i); at = i }
        return page!!
    }
    fun words(i: Int): StructuredText { val p = page(i); return words ?: p.toStructuredText("preserve-whitespace").also { words = it } }
    override fun size(i: Int): PointF = sizes.getOrPut(i) { page(i).bounds.let { PointF(max(1f, it.x1 - it.x0), max(1f, it.y1 - it.y0)) } }
    override fun draw(i: Int, to: Bitmap, scale: Float, dx: Float, dy: Float, clip: Rect) {
        val p = page(i)
        val b = p.bounds
        val d = AndroidDrawDevice(to, 0, 0, clip.left, clip.top, clip.right, clip.bottom, false)
        try { p.run(d, PdfMatrix(scale, 0f, 0f, scale, dx - b.x0 * scale, dy - b.y0 * scale)); d.close() } finally { d.destroy() }
    }
    override fun label(i: Int): String = try { page(i).label ?: "" } catch (e: RuntimeException) { "" }

    override val contents: List<Entry> by lazy {
        val out = ArrayList<Entry>()
        fun add(l: Array<Outline>?, level: Int) { for (o in l.orEmpty()) {
            val p = try { doc.pageNumberFromLocation(doc.resolveLink(o)) } catch (e: RuntimeException) { -1 }
            if (p >= 0 && !o.title.isNullOrBlank()) out.add(Entry(o.title.trim(), "$p", level, out.size))
            if (out.size < 3000) add(o.down, level + 1)
        } }
        try { add(doc.loadOutline(), 0) } catch (e: RuntimeException) { }
        out
    }

    /** A page's text positions start at its box, those that are saved at its top left corner. */
    /** The marks that share words with [p], the stretch they cover together, and whether a single mark holds all of it. */
    class Around(val over: List<Mark>, val whole: Picked?, val one: Boolean)
    fun around(i: Int, p: Picked?, first: Mark?, marks: List<Mark>): Around {
        fun near(a: List<RectF>, b: List<RectF>) = a.any { x -> b.any { y -> min(x.right, y.right) - max(x.left, y.left) > 1f && min(x.bottom, y.bottom) - max(x.top, y.top) > .4f * min(x.height(), y.height()) } }
        fun ends(l: List<RectF>) = PointF(l.first().left + .5f, l.first().centerY()) to PointF(l.last().right - .5f, l.last().centerY())
        val here = marks.filter { it.pdf?.optInt("page") == i && it.rects().isNotEmpty() }
        val hits = ArrayList<Mark>(); first?.let { hits.add(it) }
        var all = p?.rects ?: first?.rects() ?: return Around(emptyList(), null, false)
        var whole = p
        while (true) {
            val more = here.filter { it !in hits && near(all, it.rects()) }
            if (more.isEmpty() && whole != null) break
            hits.addAll(more)
            // Of all stretches from one start to one end, the longest is the one that holds them all.
            val l = (hits.map { it.rects() } + listOfNotNull(p?.rects)).map { ends(it) }
            val w = l.flatMap { a -> l.mapNotNull { b -> pick(i, a.first, b.second) } }.maxByOrNull { it.text.length } ?: break
            whole = w; all = w.rects
            if (more.isEmpty()) break
        }
        val only = hits.singleOrNull()
        return Around(hits, whole, only != null && (whole == null || ends(only.rects()).let { pick(i, it.first, it.second) }.let { it == null || it.text.length >= whole.text.length }))
    }
    private fun PdfPoint.out(i: Int) = page(i).bounds.let { PdfPoint(x + it.x0, y + it.y0) }
    class Picked(val page: Int, val text: String, val rects: List<RectF>)
    fun pick(i: Int, a: PointF, b: PointF): Picked? {
        val t = words(i); val o = page(i).bounds
        // One word: a finger between two lines means the nearest letter, not a stretch from one line to the other.
        val one = if (a == b) letter(t, PdfPoint(a.x, a.y).out(i)) ?: return null else null
        val p = one ?: PdfPoint(a.x, a.y).out(i); val q = one?.let { PdfPoint(it.x + .1f, it.y) } ?: PdfPoint(b.x, b.y).out(i)
        if (t.snapSelection(p, q, StructuredText.SELECT_WORDS)?.isValid != true) return null
        val rects = t.highlight(p, q).map { it.toRect() }.map { RectF(it.x0 - o.x0, it.y0 - o.y0, it.x1 - o.x0, it.y1 - o.y0) }.filter { it.width() > .5f && it.height() > .5f }
        val text = t.copy(p, q)?.trim() ?: ""
        return if (rects.isEmpty() || text.isEmpty()) null else Picked(i, text, rects)
    }
    /** The middle of the letter nearest to a point, if there is one close by. */
    private fun letter(t: StructuredText, p: PdfPoint): PdfPoint? {
        var best: PdfPoint? = null; var far = 40f * 40f
        for (b in t.blocks.orEmpty()) for (l in b?.lines.orEmpty()) for (c in l?.chars.orEmpty()) {
            if (c.isWhitespace) continue
            val r = c.quad.toRect()
            val dx = max(0f, max(r.x0 - p.x, p.x - r.x1)); val dy = max(0f, max(r.y0 - p.y, p.y - r.y1)); val m = PdfPoint((r.x0 + r.x1) / 2, (r.y0 + r.y1) / 2)
            // Boxes of neighboring lines overlap, so among those hit the one with the nearest middle counts.
            val d = dx * dx + dy * dy + (m.y - p.y) * (m.y - p.y) * .01f + (m.x - p.x) * (m.x - p.x) * .001f
            if (d < far) { far = d; best = m }
        }
        return best
    }
    fun link(i: Int, at: PointF): String? {
        val p = PdfPoint(at.x, at.y).out(i)
        val l = page(i).links?.firstOrNull { it.bounds.contains(p.x, p.y) } ?: return null
        if (l.isExternal) return l.uri
        return try { doc.pageNumberFromLocation(doc.resolveLink(l)).takeIf { it >= 0 }?.toString() } catch (e: RuntimeException) { null }
    }
    /** Where words were found, with what stands around them. */
    class Hit(val rects: List<RectF>, val pre: String, val hit: String, val post: String)
    /** Searched here because MuPDF's own search crashes on some Android versions. Capitals, accents and line ends make no difference. */
    fun search(i: Int, q: String): List<Hit> {
        val want = plain(q).trim().replace(Regex("\\s+"), " ")
        val t = words(i)
        // Most pages do not have the words, and this look is much quicker than going through every letter.
        if (want.isEmpty() || !plain(t.asText() ?: "").replace(Regex("-?\\s+"), "").contains(want.replace(Regex("-?\\s+"), ""))) return emptyList()
        val o = page(i).bounds
        val said = StringBuilder(); val low = StringBuilder(); val at = ArrayList<Int>(); val boxes = ArrayList<RectF?>()
        fun add(c: String, r: RectF?) { for (x in plain(c)) { low.append(x); at.add(said.length) }; for (n in c.indices) boxes.add(r); said.append(c) }
        for (b in t.blocks.orEmpty()) for (l in b?.lines.orEmpty()) {
            // A word parted at the end of a line is put together again.
            val parted = said.length > 1 && said.last() == '-' && said[said.length - 2].isLetter()
            if (parted) { said.setLength(said.length - 1); boxes.removeAt(boxes.size - 1); low.setLength(low.length - 1); at.removeAt(at.size - 1) }
            else if (said.isNotEmpty() && !said.last().isWhitespace()) add(" ", null)
            for (c in l?.chars.orEmpty()) {
                if (c.c <= 0) continue
                if (c.isWhitespace) { if (said.isNotEmpty() && !said.last().isWhitespace()) add(" ", null); continue }
                val r = c.quad.toRect(); add(String(Character.toChars(c.c)), RectF(r.x0 - o.x0, r.y0 - o.y0, r.x1 - o.x0, r.y1 - o.y0))
            }
        }
        val out = ArrayList<Hit>()
        var k = low.indexOf(want)
        while (k >= 0 && out.size < 200) {
            val from = at[k]; val to = at[k + want.length - 1] + 1
            val rects = ArrayList<RectF>()
            for (r in boxes.subList(from, to)) { if (r == null) continue; val l = rects.lastOrNull(); if (l != null && min(l.bottom, r.bottom) - max(l.top, r.top) > r.height() * .4f && r.left >= l.left) l.union(r) else rects.add(RectF(r)) }
            out.add(Hit(rects, said.substring(max(0, from - 40), from), said.substring(from, to), said.substring(to, min(said.length, to + 80))))
            k = low.indexOf(want, k + want.length)
        }
        return out
    }
    private fun plain(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKD).replace(MARKS, "").lowercase()
    override fun close() { words?.destroy(); page?.destroy(); page = null; at = -1; doc.destroy() }
}

/** A ZIP of pictures. */
class Comic(f: File) : Sheets() {
    private val zip = ZipFile(f)
    private val names: List<String> = zip.entries().asSequence().filter { !it.isDirectory && it.name.substringAfterLast('.').lowercase() in listOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif", "heic") && !it.name.startsWith("__MACOSX") && !File(it.name).name.startsWith(".") }
        .map { it.name }.sortedWith(NATURAL).toList()
    init { if (names.isEmpty()) { zip.close(); throw IOException("There are no pages in this file.") } }
    override val count = names.size
    override val rtl: Boolean = zip.entries().asSequence().firstOrNull { it.name.substringAfterLast('/').equals("ComicInfo.xml", true) }
        ?.let { e -> zip.getInputStream(e).use { String(it.readBytes()) }.contains(Regex("<Manga>\\s*YesAndRightToLeft\\s*</Manga>", RegexOption.IGNORE_CASE)) } ?: false
    private val sizes = HashMap<Int, PointF>()
    private var kept: Triple<Int, Int, Bitmap>? = null
    private fun <T> read(i: Int, use: (java.io.InputStream) -> T): T = zip.getInputStream(zip.getEntry(names[i])).buffered(65536).use(use)
    override fun size(i: Int): PointF = sizes.getOrPut(i) {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        read(i) { BitmapFactory.decodeStream(it, null, o) }
        if (o.outWidth > 0) PointF(o.outWidth.toFloat(), o.outHeight.toFloat()) else PointF(700f, 1000f)
    }
    override fun draw(i: Int, to: Bitmap, scale: Float, dx: Float, dy: Float, clip: Rect) {
        var n = 1
        while (scale * n * 2 <= 1f) n *= 2
        val b = kept?.takeIf { it.first == i && it.second <= n }?.third ?: read(i) { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = n }) }?.also { kept = Triple(i, n, it) }
        val s = size(i)
        val g = Canvas(to)
        g.clipRect(clip)
        val at = RectF(dx, dy, dx + s.x * scale, dy + s.y * scale)
        if (b == null) { val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 28f; textAlign = Paint.Align.CENTER }; g.drawText("This page could not be read.", at.centerX(), at.centerY(), p) }
        else g.drawBitmap(b, null, at, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
    }
    override fun close() { kept = null; zip.close() }

    companion object {
        /** page2 before page10. */
        val NATURAL = Comparator<String> { a, b ->
            val cut = Regex("\\d+|\\D+")
            val x = cut.findAll(a.lowercase()).map { it.value }.toList(); val y = cut.findAll(b.lowercase()).map { it.value }.toList()
            for (i in 0 until min(x.size, y.size)) {
                val c = if (x[i][0].isDigit() && y[i][0].isDigit()) x[i].toBigInteger().compareTo(y[i].toBigInteger()) else x[i].compareTo(y[i])
                if (c != 0) return@Comparator c
            }
            x.size - y.size
        }
    }
}

private fun Mark.rects(): List<RectF> = pdf?.optJSONArray("rects")?.objects()?.map { val l = it.optDouble("x").toFloat(); val t = it.optDouble("y").toFloat(); RectF(l, t, l + it.optDouble("width").toFloat(), t + it.optDouble("height").toFloat()) } ?: emptyList()

/** Shows [Sheets]: one or two at a time, whole or by the screenful, and larger when pinched. */
@SuppressLint("ViewConstructor")
class PaperView(c: Context, private val book: Sheets, private var look: Look, private val on: Listener) : View(c) {
    interface Listener {
        fun tap(x: Float, y: Float)
        fun swipe(left: Boolean)
        fun moved(index: Int, last: Int, end: Boolean)
        fun link(to: String)
        fun mark(a: Pdf.Around, top: Float, bottom: Float)
        fun picked(p: Pdf.Picked, a: Pdf.Around, top: Float, bottom: Float)
        fun unpicked()
        fun ends()
    }
    /** What is on the screen: the first page, how much it is enlarged, and how far it is moved. */
    private data class Shot(val at: Int, val zoom: Float, val x: Float, val y: Float)
    private class Sheet(val i: Int, val part: RectF, val x: Float, val y: Float, val scale: Float)

    private val pool = Executors.newSingleThreadExecutor()
    private var shot = Shot(0, 1f, 0f, 0f)
    private var bitmap: Bitmap? = null
    private var sheets: List<Sheet> = emptyList()
    private var extent = PointF(0f, 0f)
    private class Drawn(val key: String, val b: Bitmap, val sheets: List<Sheet>, val extent: PointF, val shot: Shot)
    private val ready = ArrayDeque<Drawn>()
    @Volatile private var asked = 0
    var marks: List<Mark> = emptyList(); set(v) { field = v; invalidate() }
    var found: List<Pair<Int, List<RectF>>> = emptyList(); set(v) { field = v; invalidate() }
    private var picked: Pdf.Picked? = null
    val index get() = shot.at
    val zoomed get() = shot.zoom != 1f
    private val rtl get() = when (look.order) { 1 -> false; 2 -> true; else -> book.rtl }
    private val px = c.resources.displayMetrics.density

    private fun two() = if (look.spread == 2) true else look.spread == 0 && width > height
    /** Pages shown together with [i]. The cover stands alone, and so does a page that is already a double one. Runs on the drawing thread. */
    private fun group(i: Int): IntRange {
        if (!two() || i == 0) return i..i
        fun wide(n: Int) = book.size(n).let { it.x > it.y }
        if (wide(i)) return i..i
        // Counted from the last page that had to stand alone.
        var from = i
        while (from > 1 && i - from < 60 && !wide(from - 1)) from--
        val first = from + (i - from) / 2 * 2
        return if (first + 1 < book.count && !wide(first + 1)) first..first + 1 else first..first
    }

    /** Works out where everything goes. Runs on the drawing thread. */
    private fun plan(s: Shot, w: Int, h: Int): Pair<List<Sheet>, PointF> {
        val g = group(s.at).toList().let { if (rtl) it.reversed() else it }
        val parts = g.map { i -> i to if (look.crop) RectF(book.inked(i)) else book.size(i).let { RectF(0f, 0f, it.x, it.y) } }
        // Two pages that face each other are drawn equally high.
        val high = parts.maxOf { it.second.height() }
        val wide = parts.sumOf { (it.second.width() * high / it.second.height()).toDouble() }.toFloat()
        val base = if (look.fit == "width") w / wide else min(w / wide, h / high)
        val k = base * s.zoom
        val full = PointF(wide * k, high * k)
        var x = if (full.x <= w) (w - full.x) / 2 else -s.x.coerceIn(0f, full.x - w)
        val y = if (full.y <= h) (h - full.y) / 2 else -s.y.coerceIn(0f, full.y - h)
        return parts.map { (i, r) -> val scale = high / r.height() * k; Sheet(i, r, x, y, scale).also { x += r.width() * scale } } to full
    }
    private fun key(s: Shot, w: Int, h: Int) = "$s $w $h ${look.fit} ${look.crop} ${look.spread} ${look.order}"

    private fun draw(s: Shot, w: Int, h: Int): Drawn {
        val key = key(s, w, h)
        synchronized(ready) { ready.firstOrNull { it.key == key } }?.let { return it }
        val at = s.copy(at = group(s.at).first)
        val (list, full) = plan(at, w, h)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(WHITE) }
        for (p in list) {
            val clip = Rect(max(0, p.x.toInt()), max(0, p.y.toInt()), min(w, (p.x + p.part.width() * p.scale + .5f).toInt()), min(h, (p.y + p.part.height() * p.scale + .5f).toInt()))
            if (!clip.isEmpty) try { book.draw(p.i, b, p.scale, p.x - p.part.left * p.scale, p.y - p.part.top * p.scale, clip) } catch (e: RuntimeException) { android.util.Log.w("Inklination", "page not drawn") }
        }
        val kept = Shot(at.at, at.zoom, max(0f, min(at.x, full.x - w)), max(0f, min(at.y, full.y - h)))
        return Drawn(key, b, list, full, kept).also { synchronized(ready) { ready.addLast(it); while (ready.size > 4) ready.removeFirst() } }
    }

    private fun show(s: Shot, tell: Boolean = true) {
        val w = width; val h = height
        if (w == 0 || h == 0) { shot = s; return }
        val me = ++asked
        run { d(me, s, w, h, tell) }
    }
    private fun d(me: Int, s: Shot, w: Int, h: Int, tell: Boolean) = work {
        if (me != asked) return@work
        val d = draw(s, w, h)
        val last = d.sheets.maxOf { it.i }
        post {
            if (me != asked) return@post
            shot = d.shot; bitmap = d.b; sheets = d.sheets; extent = d.extent
            invalidate()
            if (tell) on.moved(d.shot.at, last, last >= book.count - 1 && d.shot.y + h >= d.extent.y - 1)
        }
        // The next page is drawn ahead, so that turning to it is quick.
        if (me == asked) after(d.shot, d.extent, w, h, last)?.let { draw(it, w, h) }
    }
    fun work(run: () -> Unit) { if (!pool.isShutdown) pool.execute { try { run() } catch (e: RuntimeException) { android.util.Log.w("Inklination", "page work failed: ${e.javaClass.simpleName}") } } }

    private fun after(s: Shot, full: PointF, w: Int, h: Int, last: Int): Shot? = when {
        s.y + h < full.y - h * .02f -> s.copy(y = min(s.y + h * .92f, full.y - h))
        s.zoom != 1f && (if (rtl) s.x > w * .02f else s.x + w < full.x - w * .02f) -> s.copy(y = 0f, x = if (rtl) max(0f, s.x - w * .92f) else min(s.x + w * .92f, full.x - w))
        last + 1 < book.count -> Shot(last + 1, s.zoom, if (rtl && s.zoom != 1f) 1e6f else 0f, 0f)
        else -> null
    }
    fun next() { unpick(); after(shot, extent, width, height, sheets.maxOfOrNull { it.i } ?: shot.at)?.let { show(it) } ?: on.ends() }
    fun prev() {
        unpick()
        val s = shot; val w = width; val h = height
        show(when {
            s.y > h * .02f -> s.copy(y = max(0f, s.y - h * .92f))
            s.zoom != 1f && (if (rtl) s.x + w < extent.x - w * .02f else s.x > w * .02f) -> s.copy(y = 1e6f, x = if (rtl) min(s.x + w * .92f, extent.x - w) else max(0f, s.x - w * .92f))
            s.at == 0 -> return
            else -> Shot(s.at - 1, s.zoom, if (rtl || s.zoom == 1f) 0f else 1e6f, 1e6f)
        })
    }
    fun goTo(i: Int) { unpick(); show(Shot(i.coerceIn(0, book.count - 1), shot.zoom, 0f, 0f)) }
    fun zoom(by: Float) { val z = (shot.zoom * by).let { if (it in .93f..1.07f) 1f else it.coerceIn(1f, 6f) }; val r = z / shot.zoom; show(shot.copy(zoom = z, x = (shot.x + width / 2f) * r - width / 2f, y = (shot.y + height / 2f) * r - height / 2f)) }
    fun apply(l: Look) { look = l; synchronized(ready) { ready.clear() }; show(shot.copy(x = 0f, y = 0f)) }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); show(shot.copy(x = 0f, y = 0f)) }

    // Drawing ----------------------------------------------------------------------------------------

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var pinch = 1f
    private var drag = PointF(0f, 0f)
    private var focus = PointF(0f, 0f)

    private fun Sheet.onScreen(r: RectF) = RectF(x + (r.left - part.left) * scale, y + (r.top - part.top) * scale, x + (r.right - part.left) * scale, y + (r.bottom - part.top) * scale)

    override fun onDraw(g: Canvas) {
        g.drawColor(WHITE)
        g.save()
        g.translate(drag.x, drag.y); g.scale(pinch, pinch, focus.x, focus.y)
        bitmap?.let { g.drawBitmap(it, 0f, 0f, null) }
        for (s in sheets) {
            for (m in marks) if (m.pdf?.optInt("page") == s.i) stroke(g, m, m.rects().map { s.onScreen(it) })
            paint.style = Paint.Style.STROKE; paint.color = BLACK; paint.strokeWidth = 2 * px; paint.alpha = 255
            for ((i, l) in found) if (i == s.i) for (r in l) g.drawRect(s.onScreen(r).apply { inset(-2 * px, -2 * px) }, paint)
            picked?.takeIf { it.page == s.i }?.let { p ->
                paint.style = Paint.Style.FILL; paint.color = BLACK; paint.alpha = 56
                for (r in p.rects) g.drawRect(s.onScreen(r), paint)
                paint.alpha = 255
                for ((k, r) in listOf(p.rects.first(), p.rects.last()).withIndex()) { val o = s.onScreen(r); val hx = if (k == 0) o.left else o.right
                    g.drawRect(hx - px, o.top, hx + px, o.bottom + 6 * px, paint); g.drawCircle(hx, o.bottom + 12 * px, 8 * px, paint) }
            }
        }
        g.restore()
    }

    private fun stroke(g: Canvas, m: Mark, l: List<RectF>) {
        val c = Ink.paint(m.color)
        val w = 2.5f * px
        paint.color = c; paint.alpha = 255; paint.style = Paint.Style.FILL
        for (r in l) when (m.style) {
            "underline" -> g.drawRect(r.left, r.bottom - w / 2, r.right, r.bottom + w / 2, paint)
            "strikethrough" -> g.drawRect(r.left, r.centerY() - w / 2, r.right, r.centerY() + w / 2, paint)
            "squiggly" -> { val p = Path(); val n = max(2, (r.width() / (5 * px)).toInt()); p.moveTo(r.left, r.bottom); for (i in 1..n) p.lineTo(r.left + r.width() * i / n, r.bottom + if (i % 2 == 0) 0f else -3.5f * px)
                paint.style = Paint.Style.STROKE; paint.strokeWidth = 2 * px; g.drawPath(p, paint); paint.style = Paint.Style.FILL }
            else -> { paint.blendMode = BlendMode.MULTIPLY; paint.alpha = if (Theme.color) 140 else 80; g.drawRect(r, paint); paint.blendMode = null; paint.alpha = 255 }
        }
        val label = label(m)
        val b = flag(m, l) ?: return
        paint.color = WHITE; g.drawRect(b, paint); paint.color = BLACK; paint.style = Paint.Style.STROKE; paint.strokeWidth = px; g.drawRect(b, paint); paint.style = Paint.Style.FILL
        paint.textSize = 10 * px; paint.textAlign = Paint.Align.CENTER; paint.typeface = Theme.sansBold; g.drawText(label, b.centerX(), b.bottom - 3 * px, paint)
    }

    private fun label(m: Mark) = Ink.tag(m.color) + if (m.note.isEmpty()) "" else "✎"
    /** Where the small label of a mark is, if it has one. */
    private fun flag(m: Mark, l: List<RectF>): RectF? { val n = label(m).length; val end = l.lastOrNull() ?: return null; return if (n == 0) null else RectF(end.right - px, end.top - 5 * px, end.right + (7 * n + 5) * px, end.top + 9 * px) }

    // Fingers ------------------------------------------------------------------------------------------

    private var from: PointF? = null
    private var to: PointF? = null
    private var sheet: Sheet? = null
    /** 0 nothing, 1 the start of the selection is being dragged, 2 its end. */
    private var holding = 0
    private var scaling = false
    /** Where the finger came down that selected a word and has not moved on yet or been lifted. */
    private var held: PointF? = null
    private var strayed = false

    private fun sheetAt(x: Float, y: Float) = sheets.firstOrNull { val r = it.onScreen(it.part); r.contains(x, y) }
    private fun Sheet.inside(x: Float, y: Float) = PointF((x - this.x) / scale + part.left, (y - this.y) / scale + part.top)
    fun unpick() { if (picked != null || from != null) { picked = null; from = null; to = null; invalidate(); on.unpicked() } }

    private fun select() {
        val s = sheet ?: return; val a = from ?: return; val b = to ?: return
        work { val p = (book as Pdf).pick(s.i, a, b); post { if (from == null) return@post; if (p != null) { picked = p; invalidate(); if (holding == 0) tell() } else if (picked == null) unpick() } }
    }
    private fun tell() { val p = picked ?: return; val s = sheet ?: return; val r = p.rects.map { s.onScreen(it) }; val all = marks
        work { val a = (book as Pdf).around(p.page, p, null, all); post { if (picked === p) on.picked(p, a, r.minOf { it.top }, r.maxOf { it.bottom }) } } }

    private val pinches = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { scaling = true; unpick(); focus.set(d.focusX, d.focusY); return true }
        override fun onScale(d: ScaleGestureDetector): Boolean { pinch *= d.scaleFactor; invalidate(); return true }
        override fun onScaleEnd(d: ScaleGestureDetector) {
            val z = (shot.zoom * pinch).let { if (it < 1.07f) 1f else min(it, 6f) }
            val r = z / shot.zoom
            show(shot.copy(zoom = z, x = (shot.x + focus.x) * r - focus.x, y = (shot.y + focus.y) * r - focus.y))
            pinch = 1f
        }
    }).apply { isQuickScaleEnabled = false }

    private val taps = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (scaling) return true
            if (picked != null) { unpick(); return true }
            val s = sheetAt(e.x, e.y) ?: run { on.tap(e.x / width, e.y / height); return true }
            fun far(r: RectF) = Math.hypot(max(0f, max(r.left - e.x, e.x - r.right)).toDouble(), max(0f, max(r.top - e.y, e.y - r.bottom)).toDouble()) / px
            // Thin lines and the small label are easy to miss, so a tap close to them counts.
            val hit = marks.reversed().filter { it.pdf?.optInt("page") == s.i }.mapNotNull { m -> val r = m.rects().map { s.onScreen(it) }
                val f = min(r.minOfOrNull { far(it) }?.takeIf { it <= 7 } ?: 99.0, flag(m, r)?.let { far(it) }?.takeIf { it <= 14 } ?: 99.0); if (f < 99) Triple(m, r, f) else null }.minByOrNull { it.third }
            if (hit != null) { val (m, r) = hit; val all = marks
                work { val a = (book as Pdf).around(s.i, null, m, all); post { on.mark(a, r.minOf { it.top }, r.maxOf { it.bottom }) } }; return true }
            val x = e.x; val y = e.y
            if (book is Pdf) work { val l = book.link(s.i, s.inside(x, y)); post { if (l != null) on.link(l) else on.tap(x / width, y / height) } } else on.tap(x / width, y / height)
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            if (scaling || book !is Pdf) return
            sheet = sheetAt(e.x, e.y) ?: return
            picked = null
            from = sheet!!.inside(e.x, e.y); to = PointF(from!!.x, from!!.y); holding = 2; held = PointF(e.x, e.y); strayed = false
            select()
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scaling || holding != 0 || !(zoomed || extent.y > height + 2)) return false
            if (zoomed && extent.x > width) drag.x -= dx
            if (extent.y > height) drag.y -= dy
            invalidate()
            return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (scaling || holding != 0 || zoomed || e1 == null) return false
            val dx = e2.x - e1.x; val dy = e2.y - e1.y
            if (abs(dx) > 40 * px && abs(dx) > 1.7f * abs(dy)) { drag.set(0f, 0f); on.swipe(dx < 0) }
            return true
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val p = picked
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            scaling = false
            if (p != null) sheet?.let { s ->
                val a = s.onScreen(p.rects.first()); val b = s.onScreen(p.rects.last())
                fun near(x: Float, y: Float) = abs(e.x - x) < 26 * px && abs(e.y - y) < 30 * px
                holding = if (near(b.right, b.bottom + 12 * px)) 2 else if (near(a.left, a.bottom + 12 * px)) 1 else 0
                if (holding != 0) { from = p.rects.first().let { PointF(it.left + .5f, it.centerY()) }; to = p.rects.last().let { PointF(it.right - .5f, it.centerY()) }; return true }
            }
        }
        if (holding != 0) {
            val s = sheet
            when (e.actionMasked) {
                // The finger covers the handle, which hangs below the words it moves.
                MotionEvent.ACTION_MOVE -> { held?.let { if (abs(e.x - it.x) + abs(e.y - it.y) > 14 * px) strayed = true }; if (s != null && p != null && (held == null || strayed)) { val at = s.inside(e.x, e.y - if (held == null) 14 * px else 0f); if (holding == 1) from = at else to = at; select() } }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { holding = 0; held = null; taps.onTouchEvent(MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }); if (picked != null) tell() }
            }
            return true
        }
        pinches.onTouchEvent(e)
        taps.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) if (drag.x != 0f || drag.y != 0f) {
            show(shot.copy(x = (shot.x - drag.x).coerceIn(0f, max(0f, extent.x - width)), y = (shot.y - drag.y).coerceIn(0f, max(0f, extent.y - height))))
            drag.set(0f, 0f)
        }
        return true
    }

    fun close() { asked++; pool.execute { book.close() }; pool.shutdown() }

    companion object {
        /** A selection in the form BookOrbit keeps it. */
        fun position(p: Pdf.Picked): JSONObject {
            fun o(r: RectF) = JSONObject().put("x", r.left.toDouble()).put("y", r.top.toDouble()).put("width", r.width().toDouble()).put("height", r.height().toDouble())
            val all = RectF(p.rects.first()).apply { p.rects.forEach { union(it) } }
            return JSONObject().put("page", p.page).put("rect", o(all)).put("rects", JSONArray(p.rects.map { o(it) }))
        }
    }
}
