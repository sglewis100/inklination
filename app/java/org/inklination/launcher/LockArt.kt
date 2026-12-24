package org.inklination.launcher

import android.app.Activity
import android.app.WallpaperManager
import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.os.Build
import android.provider.MediaStore
import android.text.TextPaint
import org.json.JSONObject
import java.io.File
import kotlin.math.max
import java.io.IOException

/**
 * Pictures for the lock screen. [AsleepActivity] shows them. They are also handed to Android, which some
 * tablets use for the lock screen of their own and others ignore.
 */
object LockArt {
    fun scene(g: Canvas, w: Float, h: Float) {
        g.save(); g.scale(w / 100, h / 126)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = .6f; color = BLACK }
        fun shape(c: Long, path: Path) { p.color = Theme.tone(c.toInt()); g.drawPath(path, p); g.drawPath(path, ink) }
        fun hill(c: Long, y: Float, up: Float) = shape(c, Path().apply { moveTo(-2f, y); cubicTo(25f, y - up, 45f, y + up * .6f, 70f, y + up * .3f); quadTo(90f, y, 102f, y - up * .4f); lineTo(102f, 130f); lineTo(-2f, 130f); close() })
        g.drawColor(Theme.tone(0xFFCFDCD8.toInt()))
        shape(0xFFC5694C, Path().apply { addCircle(76f, 34f, 11f, Path.Direction.CW) })
        shape(0xFF7FA6BD, Path().apply { moveTo(-2f, 58f); lineTo(8f, 48f); lineTo(20f, 62f); lineTo(38f, 38f); lineTo(60f, 62f); lineTo(77f, 50f); lineTo(102f, 72f); lineTo(102f, 130f); lineTo(-2f, 130f); close() })
        hill(0xFFA9B98A, 74f, 10f); hill(0xFF7D9A78, 92f, 8f); hill(0xFFE3CF97, 112f, 7f)
        g.restore()
    }

    /** Android 12 and later enlarge the lock screen's picture by this much, which cuts off its edges. */
    private const val ZOOM = 1.1f

    /**
     * Null when there is nothing to show yet, such as statistics before the first sync. With [clock], the
     * middle stays empty for the large clock Android 12 and later draw there.
     */
    fun draw(kind: String, w: Int, h: Int, clock: Boolean, day: String = "read today"): Bitmap? {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val g = Canvas(bmp)
        g.drawColor(WHITE)
        val split = clock && Build.VERSION.SDK_INT >= 31
        val fw = w.toFloat()
        val fh = h.toFloat()
        when (kind) {
            "wallpaper" -> Backdrop.decode(File(Prefs.dir("pictures"), "lock"), w)?.let { Covers.crop(g, it, fw, fh) } ?: scene(g, fw, fh)
            "cover" -> {
                val b = Local.book(Prefs.lastOpened) ?: return null
                val c = Covers.bitmap(b, w) ?: Covers.small(b, w)
                if (c != null) Covers.whole(g, c, fw, fh, if (split) ZOOM else 1f) else Covers.drawPlain(g, b, fw, fh)
            }
            "stats" -> {
                val s = ReadingStats.cached() ?: return null
                val pad = w * if (split) .11f else .08f
                val t = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = BLACK }
                fun put(str: String, x: Float, y: Float, size: Float, f: Typeface, center: Boolean = false) { t.typeface = f; t.textSize = size; t.textAlign = if (center) Paint.Align.CENTER else Paint.Align.LEFT; g.drawText(str, x, y, t) }
                val days = if (s.streak == 1) "1 day" else "${s.streak} days"
                if (split) {
                    // Both figures share one line, so long ones make the type smaller.
                    val time = Days.time(s.today)
                    t.typeface = Theme.display; t.textSize = w * .09f
                    val size = t.textSize * minOf(1f, (w - 2 * pad - w * .06f) / (t.measureText(time) + t.measureText(days)))
                    t.textSize = size
                    val right = minOf(w * .56f, w - pad - t.measureText(days))
                    put(time, pad, h * .24f, size, Theme.display)
                    put("read today", pad, h * .24f + w * .06f, w * .042f, Theme.sans)
                    put(days, right, h * .24f, size, Theme.display)
                    put("in a row", right, h * .24f + w * .06f, w * .042f, Theme.sans)
                } else {
                    // Older lock screens put their clock near the top, so the figures start below it.
                    put(Days.time(s.today), pad, h * .37f, w * .15f, Theme.display)
                    put(day, pad, h * .37f + w * .06f, w * .042f, Theme.sans)
                    put("$days in a row", pad, h * .9f, w * .05f, Theme.display)
                }
                val week = s.lastDays(7)
                val top = (week.maxOfOrNull { it.second } ?: 0).coerceAtLeast(60)
                val base = h * if (split) .83f else .76f
                val slot = (w - 2 * pad) / 7
                week.forEachIndexed { i, (day, sec) ->
                    val x = pad + i * slot
                    val bar = h * (if (split) .08f else .22f) * sec / top
                    val p = Paint().apply { color = if (i == 6) Theme.timeDark else Theme.time }
                    g.drawRect(x + slot * .1f, base - bar, x + slot * .9f, base, p)
                    put("${(sec + 30) / 60}", x + slot / 2, base - bar - w * .015f, w * .034f, Theme.sansBold, true)
                    put(day, x + slot / 2, base + w * .045f, w * .034f, Theme.sans, true)
                }
            }
            else -> return null
        }
        return bmp
    }

    /** Says what the picture shows; as long as it stays the same, so does the picture. */
    fun stamp(): String = "5|" + Prefs.lock + "|" + Prefs.color + "|" + when (Prefs.lock) {
        "wallpaper" -> File(Prefs.dir("pictures"), "lock").lastModified().toString()
        "cover" -> "${Prefs.lastOpened}/${Local.book(Prefs.lastOpened)?.let { Covers.have(it) }}"
        "stats" -> ReadingStats.cached()?.let { "${(it.today + 30) / 60}/${it.streak}/${Days.key(Days.today())}" } ?: ""
        else -> ""
    }

    /** Renews the picture file and hands the picture to Android, for lock screens that show one. Only when it would look different. */
    fun update(a: Context, told: (Boolean) -> Unit = {}) {
        if (Prefs.lock == "off") return
        val c = a.applicationContext
        pool.execute {
            val ok = try { hand(c) } catch (e: Exception) { android.util.Log.w("Inklination", "lock picture failed: ${e.javaClass.simpleName}"); false }
            main.post { told(ok) }
        }
    }
    /** The same with BookOrbit's newest statistics, which have what was read on other devices too. */
    fun refresh(a: Context) {
        if (Prefs.lock != "stats" || !Api.signedIn) return
        val c = a.applicationContext
        pool.execute { try { Api.fetch(ReadingStats.PATH); hand(c) } catch (e: Exception) { android.util.Log.w("Inklination", "statistics not refreshed: ${e.javaClass.simpleName}") } }
    }
    private val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private fun hand(a: Context): Boolean {
        val d = a.resources.displayMetrics
        // A cover that could not be had earlier is asked for again.
        if (Prefs.lock == "cover") Local.book(Prefs.lastOpened)?.let { if (!Covers.have(it)) Covers.bitmap(it, max(421, d.widthPixels)) }
        val s = stamp()
        if (s == Prefs.lockShown && kept(a)) return true
        keep(a)
        val b = draw(Prefs.lock, d.widthPixels, d.heightPixels, true) ?: return false
        try { WallpaperManager.getInstance(a).setBitmap(b, null, false, WallpaperManager.FLAG_LOCK) } catch (e: Exception) { android.util.Log.w("Inklination", "lock picture not taken: ${e.javaClass.simpleName}") }
        Prefs.lockShown = s
        return true
    }

    /** The picture as it fills a whole screen that is not used for anything else. */
    fun whole(kind: String, w: Int, h: Int, day: String = "read today"): Bitmap? {
        // The statistics leave their top empty for a clock.
        val lift = if (kind == "stats") h / 4 else 0
        val b = draw(kind, w, h + lift, false, day) ?: return null
        return if (lift == 0) b else Bitmap.createBitmap(b, 0, lift, w, h)
    }

    /**
     * Most e-ink tablets draw a picture of their own while they sleep, and no app can be on the screen then. Their settings
     * can be given a picture file though, and this one always keeps its place and name, so that it has to be chosen only once.
     */
    const val FILE = "sleep.png"
    const val ALBUM = "Inklination"
    private fun keep(a: Context) {
        val size = android.graphics.Point()
        @Suppress("DEPRECATION")
        a.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY).getRealSize(size)
        val w = minOf(size.x, size.y); val h = max(size.x, size.y)
        // It is looked at for hours, maybe past midnight, so it names the day.
        val day = "read " + java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(java.util.Locale.getDefault(), "EEEEMMMMd"), java.util.Locale.getDefault()).format(java.util.Date())
        val b = whole(Prefs.lock, w, h, day) ?: return
        // Written in one go, so that the tablet does not find half a picture.
        val png = java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        fun write(u: android.net.Uri) = (a.contentResolver.openOutputStream(u, "wt") ?: throw IOException("no store")).use { it.write(png) }
        if (Prefs.sleepFile != "") try { return write(android.net.Uri.parse(Prefs.sleepFile)) } catch (e: Exception) { Prefs.sleepFile = "" }
        val u = a.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, FILE)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$ALBUM")
        }) ?: throw IOException("no store")
        write(u)
        Prefs.sleepFile = u.toString()
    }
    private fun kept(a: Context) = Prefs.sleepFile != "" && try { a.contentResolver.openFileDescriptor(android.net.Uri.parse(Prefs.sleepFile), "r")?.use { it.statSize > 0 } == true } catch (e: Exception) { false }
}

/** Reading time by day, from the server's calendar. */
class ReadingStats(json: String) {
    val days = HashMap<String, Int>()
    init {
        for (o in JSONObject(json).getJSONArray("days").objects()) days[o.getString("day")] = o.optInt("readingSeconds")
        // Reading that has not been sent yet, or was sent since the last answer, counts at once.
        val more = Today.missing()
        if (more > 0) Days.key(Days.today()).let { days[it] = (days[it] ?: 0) + more }
    }
    val today get() = days[Days.key(Days.today())] ?: 0
    /** Days in a row with reading. Today only counts against it once the day is over. */
    val streak: Int get() {
        var n = 0
        var back = if (today > 0) 0 else 1
        while ((days[Days.key(Days.ago(back))] ?: 0) > 0) { n++; back++ }
        return n
    }
    fun lastDays(n: Int): List<Pair<String, Int>> = (n - 1 downTo 0).map { val c = Days.ago(it)
        java.text.SimpleDateFormat("EEE", java.util.Locale.getDefault()).format(c.time) to (days[Days.key(c)] ?: 0) }

    companion object {
        const val PATH = "/user-statistics/reading-calendar?period=last-12-months"
        fun cached(): ReadingStats? = try { Api.cached(PATH)?.let { ReadingStats(it) } } catch (e: org.json.JSONException) { null }
    }
}
