package org.inklination.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import android.view.View
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.max

object Covers {
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private val memory = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private const val DISK_LIMIT = 150L * 1024 * 1024

    private fun file(b: Book) = File(Prefs.dir("covers"), "${b.id}-${Api.sha(Api.server + b.cover).take(16)}")

    private fun decode(f: File, w: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (o.outWidth / (s * 2) >= w) s *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
    }

    /** Blocks. Large sizes use the full cover, small ones the server's thumbnail. */
    fun bitmap(b: Book, w: Int): Bitmap? {
        if (b.cover == null) return null
        val large = w > 420
        val f = File(file(b).path + if (large) "-l" else "")
        if (!f.exists()) try {
            Api.download("/books/${b.id}/" + if (large) "cover" else "thumbnail", f)
            trim()
        } catch (e: IOException) { return null }
        f.setLastModified(System.currentTimeMillis())
        return decode(f, w) ?: run { f.delete(); null }
    }

    private fun trim() {
        val all = Prefs.dir("covers").listFiles()?.sortedByDescending { it.lastModified() } ?: return
        var sum = 0L
        for (f in all) { sum += f.length(); if (sum > DISK_LIMIT) f.delete() }
    }

    fun load(b: Book, w: Int, done: (Bitmap) -> Unit) {
        if (b.cover == null) return
        val key = "${b.id}/${b.cover}/$w"
        memory.get(key)?.let { done(it); return }
        pool.execute { bitmap(b, w)?.let { bmp -> memory.put(key, bmp); main.post { done(bmp) } } }
    }

    private val palette = intArrayOf(0xFFE3CF97.toInt(), 0xFF2A4660.toInt(), 0xFFCFDCD8.toInt(), 0xFFA9C0A0.toInt(), 0xFF8A4636.toInt(),
        0xFF98BBCE.toInt(), 0xFF5E3A5C.toInt(), 0xFFD3B36A.toInt(), 0xFF3C5C3A.toInt(), 0xFFC98468.toInt())
    fun paper(b: Book) = Theme.tone(palette[(b.id % palette.size + palette.size) % palette.size])

    /** The cover drawn when a book has none, or before it has loaded. */
    fun drawPlain(g: Canvas, b: Book, w: Float, h: Float) {
        val bg = paper(b)
        g.drawColor(bg)
        val pad = w * .09f
        val t = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Theme.ink(bg); typeface = Theme.display; textSize = w * .125f }
        val width = max(1, (w - 2 * pad).toInt())
        @Suppress("DEPRECATION")
        fun lay(s: String) = StaticLayout(s, t, width, Layout.Alignment.ALIGN_NORMAL, 1f, 0f, false)
        while (b.title.split(' ').any { t.measureText(it) > width } && t.textSize > w * .07f) t.textSize *= .93f
        g.save(); g.translate(pad, pad); g.clipRect(0f, 0f, width.toFloat(), h * .62f); lay(b.title).draw(g); g.restore()
        t.typeface = Theme.sans; t.textSize = w * .08f
        val a = lay(b.author)
        if (a.lineCount <= 3) { g.save(); g.translate(pad, h - pad - a.height); a.draw(g); g.restore() }
    }
    val grayPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }) }
    val plainPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun crop(g: Canvas, bmp: Bitmap, w: Float, h: Float) {
        val s = max(w / bmp.width, h / bmp.height)
        val dx = (w - bmp.width * s) / 2
        val dy = (h - bmp.height * s) / 2
        g.drawBitmap(bmp, null, RectF(dx, dy, dx + bmp.width * s, dy + bmp.height * s), if (Theme.color) plainPaint else grayPaint)
    }
}

@SuppressLint("ViewConstructor")
class CoverView(c: Context, val book: Book, val w: Int, private val edge: Int) : View(c) {
    private var bmp: Bitmap? = null
    private val line = Paint().apply { color = BLACK; style = Paint.Style.STROKE; strokeWidth = edge.toFloat() }
    init {
        contentDescription = "${book.title}, ${book.author}"
        Covers.load(book, w) { bmp = it; invalidate() }
    }
    override fun onMeasure(ws: Int, hs: Int) = setMeasuredDimension(w, w * 3 / 2)
    override fun onDraw(g: Canvas) {
        bmp?.let { Covers.crop(g, it, width.toFloat(), height.toFloat()) } ?: Covers.drawPlain(g, book, width.toFloat(), height.toFloat())
        val e = edge / 2f
        g.drawRect(e, e, width - e, height - e, line)
    }
}
