package org.inklination.launcher

import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.json.JSONObject
import java.io.File
import java.util.*
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal fun Screen.flow(at: () -> Int, turn: (Int) -> Unit, sections: List<View>): View = k.flow(at, turn, { pager = it }, sections)

// Statistics ------------------------------------------------------------------------------------

class StatsScreen(a: LauncherActivity) : Screen(a) {
    override val tab = "Stats"
    private var stats: ReadingStats? = null
    private var done: FinishedBooks? = null
    private var hours: IntArray? = null
    private var genres: List<Pair<String, Int>>? = null
    private var error: String? = null
    private var month = 0
    private var page = 0

    override fun open() {
        if (!Api.signedIn) return
        val y = Days.today().get(Calendar.YEAR)
        val bad = { s: String -> if (stats == null) { error = s; redraw() } }
        live(ReadingStats.PATH, null, bad) { stats = ReadingStats(it) }
        live(FinishedBooks.path(), null, {}) { done = FinishedBooks(it) }
        live("/user-statistics/reading-rhythm?period=$y", null, {}) { s ->
            hours = IntArray(24).also { h -> for (o in JSONObject(s).getJSONArray("cells").objects()) h[o.getInt("hour")] += o.optInt("readingSeconds") } }
        live("/user-statistics/genre-hours?period=$y", null, {}) { s ->
            genres = JSONObject(s).getJSONArray("genres").objects().map { (if (it.isNull("name")) "No genre" else it.getString("name")) to it.getInt("seconds") } }
    }

    override fun build(): View = with(k) {
        val cal = Days.today().apply { set(Calendar.DAY_OF_MONTH, 1); add(Calendar.MONTH, month) }
        val name = cal.getDisplayName(Calendar.MONTH, if (m.narrow) Calendar.SHORT else Calendar.LONG, Locale.getDefault()) + " " + cal.get(Calendar.YEAR)
        val top = row(m.s(8), title(name).weight(), iconButton(R.drawable.ic_prev, "Previous month") { if (month > -11) { month--; page = 0; redraw() } },
            iconButton(R.drawable.ic_next, "Next month") { if (month < 0) { month++; page = 0; redraw() } }).size(MATCH, m.tap)
        val s = stats
        if (!Api.signedIn) return@with col(m.gap, top, text("Sign in to your BookOrbit server to see reading statistics.", 17, lines = 4), button("Connect to a server", h = m.s(56)) { a.go(ServerScreen(a)) })
        if (s == null) return@with col(m.gap, top, text(error ?: "Loading", 17, lines = 4))

        val days = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val so = if (month == 0) Days.today().get(Calendar.DAY_OF_MONTH) else days
        val secs = IntArray(days) { d -> s.days[Days.key((cal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, d + 1) })] ?: 0 }
        val sum = secs.sum()
        fun fig(n: String, l: String) = col(m.s(2), text(n, if (m.small) 20 else if (m.narrow) 22 else 28, font = Theme.display), text(l, 14))
        val figs = col(0, line(), row(m.s(8), fig(Days.time(sum), if (month == 0) "this month" else "in the month").weight(1.25f), fig("${secs.count { it > 0 }} of $so", "days reading").weight(), fig(Days.time(sum / so), "a day").weight(.8f))
            .apply { setPadding(0, m.s(12), 0, m.s(12)) }, line())

        val first = (cal.get(Calendar.DAY_OF_WEEK) - cal.firstDayOfWeek + 7) % 7
        val names = java.text.DateFormatSymbols.getInstance().shortWeekdays.drop(1)
        val cell = m.s(if (m.narrow) 36 else 38)
        val gap = m.s(4)
        val calendar = col(m.s(8), between(head("Reading days"), text("Darker is more", 13)),
            row(gap, *List(7) { i -> text(names[(i + cal.firstDayOfWeek - 1) % 7].take(2), 13).apply { gravity = Gravity.CENTER }.weight() }.toTypedArray()),
            grid(7, gap, gap, List(first) { View(a) } + List(days) { d ->
                val min = secs[d] / 60
                val f = if (d >= so) WHITE else Theme.tone(when { min == 0 -> 0xFFFFFFFF; min < 20 -> 0xFFD3E2EA; min < 45 -> 0xFF98BBCE; min < 75 -> 0xFF47758F; else -> 0xFF173C56 }.toInt())
                text("${d + 1}", 14, bold = d < so, color = if (d >= so) 0xFF595959.toInt() else Theme.ink(f)).apply { gravity = Gravity.CENTER
                    background = if (d < so) box(f, BLACK, 1f) else null; contentDescription = "Day ${d + 1}, ${Days.time(secs[d])}" }
            }, cell))

        val parts = hours?.let { h -> listOf("Morning" to 5..11, "Afternoon" to 12..16, "Evening" to 17..21, "Late night" to -2..4).map { (n, r) -> n to r.sumOf { h[(it + 24) % 24] } } }
        val all = parts?.sumOf { it.second } ?: 0
        val rhythm = if (parts == null || all == 0) null else col(m.s(if (m.narrow) 9 else 12), head("When you read"), *parts.map { (n, v) ->
            col(m.s(5), between(text(n), text("${(v * 100f / all).roundToInt()}%", bold = true)), bar(v.toFloat() / parts.maxOf { it.second }, Theme.timeDark)) }.toTypedArray())

        val f = done
        val books = if (f == null) null else col(m.s(10), head("${f.year.sum()} books finished in ${Days.today().get(Calendar.YEAR)}"), columns(f.year.toList(), listOf("J", "F", "M", "A", "M", "J", "J", "A", "S", "O", "N", "D"),
            m.s(if (m.small) 70 else 90), Theme.books, Theme.booksDark, Days.today().get(Calendar.MONTH)))
        val g = genres
        val tints = longArrayOf(0xFF24506E, 0xFFC98468, 0xFFD3B36A, 0xFF7D9A78, 0xFF5E3A5C, 0xFFCFDCD8)
        val kinds = if (g.isNullOrEmpty()) null else col(m.s(4), head("Hours by genre"), *g.take(6).mapIndexed { i, (n, v) ->
            col(0, row(m.s(8), View(a).apply { background = box(Theme.tone(tints[i].toInt()), BLACK, 1f); size(m.s(15), m.s(15)) }, text(n).weight(), text(Days.time(v), bold = true)).size(MATCH, m.s(36)), line(1f)) }.toTypedArray())
        val week = s.lastDays(7)
        val seven = col(m.s(10), between(head("Last seven days"), text("Minutes a day", 14)), columns(week.map { (it.second + 30) / 60 }, week.map { it.first }, m.s(90), Theme.time, Theme.timeDark, 6))

        fun pair(x: View?, y: View?): View? = if (x == null) y else if (y == null) x else row(m.s(30), x.weight(1.2f), y.weight(), align = Gravity.TOP)
        val list = if (m.narrow) listOfNotNull(calendar, rhythm, seven, books, kinds) else listOfNotNull(pair(calendar, rhythm), pair(books, kinds), seven)
        col(m.gap, top, figs, flow({ page }, { page = it; redraw() }, list).fillH())
    }

    private fun bar(f: Float, color: Int): View = object : View(a) {
        val p = Paint().apply { this.color = color }
        override fun onDraw(g: Canvas) = g.drawRect(0f, 0f, width * f, height.toFloat(), p)
    }.apply { layoutParams = LinearLayout.LayoutParams(MATCH, m.s(12)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
}

/** Labelled columns, one of them picked out. */
internal fun Kit.columns(v: List<Int>, names: List<String>, h: Int, color: Int, strong: Int, now: Int): View = object : View(c) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = m.text(13) }
    override fun onDraw(g: Canvas) {
        val bare = Backdrop.behind(this)
        fun word(t: String, x: Float, y: Float) { if (bare) Backdrop.outline(p, m) { g.drawText(t, x, y, p) }; g.drawText(t, x, y, p) }
        val line = m.text(13) * 1.35f
        val s = (width + m.s(5)).toFloat() / v.size
        val room = height - 2 * line
        val top = max(1, v.maxOrNull() ?: 1)
        v.forEachIndexed { i, x ->
            val l = i * s
            val r = l + s - m.s(5)
            val y = line + room - room * x / top
            p.color = if (i == now) strong else color; g.drawRect(l, y, r, line + room, p)
            p.color = BLACK
            p.typeface = Theme.sansBold; if (x > 0) word("$x", (l + r) / 2, y - m.s(3))
            p.typeface = Theme.sans; word(names[i], (l + r) / 2, height - m.s(3).toFloat())
        }
    }
}.apply { layoutParams = LinearLayout.LayoutParams(MATCH, h + (m.text(13) * 2.7f).toInt()); contentDescription = names.zip(v).joinToString { "${it.first} ${it.second}" } }

// Settings --------------------------------------------------------------------------------------

class SettingsScreen(a: LauncherActivity) : Screen(a) {
    override val tab = "Settings"
    private var page = 0

    private fun apply() { Theme.load(a); LockArt.update(a); redraw() }

    override fun build(): View = with(k) {
        val small = if (m.narrow) 13 else 14
        val top = row(m.s(12), title("Settings").weight(), segments(if (m.narrow) listOf("B&W", "Color") else listOf("Black and white", "Color"), if (Prefs.color) 1 else 0, small) { Prefs.color = it == 1; apply() }
            .size(m.s(if (m.narrow) 140 else 250), m.tap)).size(MATCH, m.tap)
        fun option(on: Boolean, h: Int, name: String, pick: () -> Unit, vararg v: View) = col(m.s(5), *v).apply {
            gravity = Gravity.CENTER; background = tappable(box(width = if (on) 5f else 2f)); val e = m.px(8); setPadding(e, e, e, e)
            click(pick); isSelected = on; contentDescription = name; size(MATCH, h)
        }
        val fh = m.s(if (m.small) 76 else 88)
        val fonts = listOf("serif" to "Serif", "sans" to "Sans") + if (Prefs.customFont.isEmpty()) emptyList() else listOf(Prefs.customFont to Prefs.customFontName)
        val gx = m.s(if (m.narrow) 7 else 10)
        val font = col(m.s(9), head("Display font"), grid(4, gx, gx, fonts.map { (key, n) ->
            option(Prefs.font == key, fh, n, { Prefs.font = key; apply() }, text("Aa", 28, font = Theme.fontFor(a, key)).apply { gravity = Gravity.CENTER }, text(n, small).apply { gravity = Gravity.CENTER }) } +
            col(m.s(5), icon(R.drawable.ic_plus, size = 24).apply { (layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER }, text(if (m.narrow) "Add TTF" else "Add TTF file", small).apply { gravity = Gravity.CENTER }).apply {
                gravity = Gravity.CENTER; background = tappable(box(dash = true)); click { addFont() }; contentDescription = "Add a TTF font file" }, fh))

        val set = if (Theme.color) Theme.swatches else Theme.grays
        val names = if (Theme.color) listOf("Black", "Blue", "Brick", "Forest", "Plum", "Ochre") else listOf("Black", "Darkest gray", "Dark gray", "Gray")
        val sw = row(m.s(6), *set.mapIndexed { i, c -> FrameLayout(a).apply {
            background = tappable(box(c, BLACK), true)
            if (Prefs.accent == c) addView(icon(R.drawable.ic_check, Theme.ink(c), 26), FrameLayout.LayoutParams(m.s(26), m.s(26), Gravity.CENTER))
            click { Prefs.accent = c; apply() }; contentDescription = names[i]; isSelected = Prefs.accent == c; size(m.tap, m.tap)
        } }.toTypedArray())
        val more = row(m.s(8), if (Theme.color) button("Custom", filled = false, dash = true) { a.go(ColorScreen(a)) } else null, button("Preview") {}.apply { isClickable = false; isFocusable = false })
        val color = col(m.s(9), head("Button color"), if (m.w < 600) col(m.s(8), sw, more) else between(sw, more))

        val bh = m.s(if (m.small) 88 else 100)
        val back = col(m.s(9), head("Background"), grid(4, gx, gx, listOf("none" to "None", "dots" to "Dots", "stripes" to "Stripes", "image" to if (m.narrow) "Image" else "Your image").map { (key, n) ->
            option(Prefs.background == key, bh, n, { if (key == "image") a.pick("image/*") { save(it[0], "background"); Prefs.background = key; redraw() } else { Prefs.background = key; redraw() } },
                View(a).apply { background = Backdrop.drawable(a, m, key); fillH() }, text(n, small).apply { gravity = Gravity.CENTER }) }, bh))

        val tw = m.s(if (m.small) 58 else 76)
        val th = tw * 4 / 3
        val lh = th + m.s(if (m.small) 40 else 48)
        fun mini(kind: String) = object : View(a) {
            override fun onDraw(g: Canvas) {
                val w = width.toFloat(); val h = height.toFloat()
                when (kind) {
                    "wallpaper" -> LockArt.scene(g, w, h)
                    "stats" -> { g.drawColor(WHITE); val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Theme.display; textSize = w * .2f; textAlign = Paint.Align.CENTER }; g.drawText("42 min", w / 2, h * .32f, p)
                        listOf(.5f, .3f, .9f, .6f, .4f).forEachIndexed { i, v -> p.color = if (i == 4) Theme.timeDark else Theme.time; g.drawRect(w * (.18f + i * .13f), h * (.85f - v * .4f), w * (.27f + i * .13f), h * .85f, p) } }
                    "cover" -> Covers.drawPlain(g, Local.book(Prefs.lastOpened) ?: Book(0, "Your book", emptyList(), null, null, 0, "", 0, null, null), w, h)
                    else -> { g.drawColor(WHITE); val p = Paint().apply { strokeWidth = m.px(2).toFloat() }; g.drawLine(0f, h, w, 0f, p) }
                }
                g.drawRect(m.px(1).toFloat(), m.px(1).toFloat(), w - m.px(1), h - m.px(1), Paint().apply { style = Paint.Style.STROKE; strokeWidth = m.px(2).toFloat() })
            }
        }.apply { layoutParams = LinearLayout.LayoutParams(tw, th).apply { gravity = Gravity.CENTER } }
        val lock = col(m.s(9), between(head("Sleep screen"), if (Prefs.lock == "off") null else button("Set up", size = if (m.narrow) 13 else 14) { a.go(SleepScreen(a)) }),
            grid(4, gx, gx, listOf("off" to "System", "wallpaper" to if (m.narrow) "Picture" else "Wallpaper", "stats" to "Stats", "cover" to "Cover").map { (key, n) ->
                option(Prefs.lock == key, lh, n, { if (key == "wallpaper") a.pick("image/*") { save(it[0], "lock"); lock(key) } else lock(key) }, mini(key), text(n, small, bold = true).apply { gravity = Gravity.CENTER }) }, lh),
            text(if (Prefs.lock == "off") "Show a picture, your statistics or the current book's cover while the tablet sleeps." else "Your tablet has to be told once to show this while it sleeps: tap Set up.", 14, lines = 4))

        fun link(n: String, icon: Int, on: () -> Unit) = button(n, filled = false, trailing = icon, spread = true, size = if (m.narrow) 14 else 16) { on() }
        val links = grid(2, gx, gx, listOf(link(if (m.narrow) "Server" else "BookOrbit server", R.drawable.ic_next) { a.go(ServerScreen(a)) }, link("Android settings", R.drawable.ic_out) { a.launch(Intent(Settings.ACTION_SETTINGS)) },
            link("Home screen", R.drawable.ic_next) { a.go(HomePartsScreen(a)) }, link(if (m.narrow) "Screen, files" else "Screen and downloads", R.drawable.ic_next) { a.go(OptionsScreen(a)) },
            link("Home app", R.drawable.ic_out) { a.launch(Intent(Settings.ACTION_HOME_SETTINGS)) }, link("About", R.drawable.ic_next) { a.go(AboutScreen(a)) }), m.tap)
        col(m.gap, top, flow({ page }, { page = it; redraw() }, listOf(links, font, color, back, lock)).fillH())
    }

    private fun lock(key: String) {
        Prefs.lock = key
        Prefs.lockShown = ""
        redraw()
        if (key != "off") LockArt.update(a) { ok -> a.toast(if (ok) "Saved. Set up shows how your tablet can use it." else if (key == "cover") "Open a book first, then its cover can be shown." else if (key == "stats") "There are no reading statistics to show yet." else "This device did not accept the picture.") }
    }

    private fun save(u: android.net.Uri, name: String) = try { a.copy(u, File(Prefs.dir("pictures"), name)) } catch (e: Exception) { a.toast("That picture could not be opened.") }

    private fun addFont() = a.pick("*/*") { u ->
        val f = File(Prefs.dir("fonts"), "font-${System.currentTimeMillis()}")
        try {
            a.copy(u[0], f)
            // createFromFile falls back silently on some versions, so the file's own signature is checked too.
            val sig = f.inputStream().use { i -> ByteArray(4).also { b -> i.read(b) } }.joinToString("") { "%02x".format(it) }
            if (sig !in listOf("00010000", "4f54544f", "74727565", "74746366")) throw java.io.IOException("not a font")
            Typeface.createFromFile(f)
            Prefs.customFont.takeIf { it.isNotEmpty() }?.let { File(Prefs.dir("fonts"), it).delete() }
            Prefs.customFont = f.name
            Prefs.customFontName = a.nameOf(u[0]).substringBeforeLast('.').take(24)
            Prefs.font = f.name
            apply()
        } catch (e: Exception) { f.delete(); a.toast("That file is not a TTF or OTF font.") }
    }
}

class AboutScreen(a: LauncherActivity) : Screen(a) {
    override val tab = "Settings"
    private var page = 0
    override fun build(): View = with(k) {
        fun web(n: String, url: String) = button(n, filled = false, trailing = R.drawable.ic_out, spread = true, size = if (m.narrow) 14 else 16) { a.launch(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }.size(MATCH, m.tap)
        val app = col(m.gap, text("Inklination is a home screen for e-ink tablets that opens your BookOrbit library, with a reader of its own.", 17, lines = 9),
            text("Version ${a.packageManager.getPackageInfo(a.packageName, 0).versionName}", 16, bold = true),
            text("Free software under the GNU Affero General Public License, version 3, without warranty. You may use, study, share and change it.", 15, lines = 8),
            web("Inklination source code", "https://github.com/sglewis100/inklination"))
        // The wording here is set by BookOrbit's ADDITIONAL_TERMS.md, in app/assets/reader. Keep it, and keep the date current.
        val orbit = col(m.gap, web("Powered by BookOrbit", "https://github.com/bookorbit/bookorbit"),
            text("Copyright (C) 2025-2026 neon.\nAdditional copyright is held by the respective BookOrbit contributors.\nOriginal project: https://github.com/bookorbit/bookorbit", 15, lines = 8))
        val terms = col(m.gap, text("Licensed under the GNU Affero General Public License, version 3 only, with additional terms. This software is provided without warranty. You may redistribute and modify it under those terms.", 15, lines = 10),
            text("This is a modified version of BookOrbit and is not an official BookOrbit release. Modified 24 December 2026.", 15, bold = true, lines = 6))
        val others = col(m.gap, head("Also inside"),
            text("foliate-js by John Factotum, which lays out books. MIT License. Changed by BookOrbit and for Inklination.", 15, lines = 5),
            text("MuPDF by Artifex Software, which shows PDF files. GNU Affero General Public License, version 3.", 15, lines = 5),
            text("zip.js by Gildas Lormeau (BSD License) and fflate by Arjun Barrett (MIT License), which unpack books. noble-hashes by Paul Miller (MIT License).", 15, lines = 5),
            text("Text is set in Noto Serif and Noto Sans, under the SIL Open Font License.", 15, lines = 4))
        col(m.gap, header(), flow({ page }, { page = it; redraw() }, listOf(app, orbit, terms, others)).fillH())
    }
    private fun header() = with(k) { row(m.s(12), iconButton(R.drawable.ic_prev, "Back") { a.back() }, title("About").weight()).size(MATCH, m.tap) }
}

class ColorScreen(a: LauncherActivity) : Screen(a) {
    override val tab = "Settings"
    private val hsl = FloatArray(3).also { toHsl(Prefs.accent, it); if (Prefs.accent == BLACK) { it[0] = 180f; it[1] = .45f; it[2] = .3f } }
    private val now get() = hslColor(hsl[0], hsl[1], hsl[2])

    private fun hslColor(h: Float, s: Float, l: Float): Int {
        val c = (1 - Math.abs(2 * l - 1)) * s; val x = c * (1 - Math.abs((h / 60) % 2 - 1)); val m = l - c / 2
        val (r, g, b) = when ((h / 60).toInt() % 6) { 0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x); 3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x) }
        return Color.rgb(((r + m) * 255).roundToInt(), ((g + m) * 255).roundToInt(), ((b + m) * 255).roundToInt())
    }
    private fun toHsl(c: Int, o: FloatArray) {
        val r = Color.red(c) / 255f; val g = Color.green(c) / 255f; val b = Color.blue(c) / 255f
        val hi = max(r, max(g, b)); val lo = min(r, min(g, b)); val d = hi - lo
        o[2] = (hi + lo) / 2
        o[1] = if (d == 0f) 0f else d / (1 - Math.abs(2 * o[2] - 1))
        o[0] = if (d == 0f) 0f else 60 * when (hi) { r -> ((g - b) / d + 6) % 6; g -> (b - r) / d + 2; else -> (r - g) / d + 4 }
    }

    override fun build(): View = with(k) {
        val hues = if (m.small) 8 else 12
        val rows = if (m.small) listOf(.75f, .58f, .42f, .28f) else listOf(.82f, .68f, .54f, .42f, .3f, .2f)
        val steps = listOf("Hue", "Strength", "Brightness")
        fun step(i: Int, d: Int) { if (i == 0) hsl[0] = (hsl[0] + d * 10 + 360) % 360 else hsl[i] = (hsl[i] + d * .05f).coerceIn(if (i == 1) 0f else .1f, if (i == 1) 1f else .85f); redraw() }
        fun track(i: Int) = object : View(a) {
            override fun onDraw(g: Canvas) {
                val p = Paint(); val n = 24
                for (j in 0 until n) { val f = j / (n - 1f)
                    p.color = when (i) { 0 -> hslColor(f * 359, .55f, .5f); 1 -> hslColor(hsl[0], f, hsl[2]); else -> hslColor(hsl[0], hsl[1], .1f + f * .75f) }
                    g.drawRect(width * j / n.toFloat(), 0f, width * (j + 1f) / n, height.toFloat(), p) }
                p.color = BLACK; p.style = Paint.Style.STROKE; p.strokeWidth = m.px(2).toFloat(); g.drawRect(1f, 1f, width - 1f, height - 1f, p)
                val at = when (i) { 0 -> hsl[0] / 359; 1 -> hsl[1]; else -> (hsl[2] - .1f) / .75f } * (width - m.px(12))
                p.style = Paint.Style.FILL; p.color = WHITE; g.drawRect(at - m.px(2), 0f, at + m.px(14), height.toFloat(), p); p.color = BLACK; g.drawRect(at, 0f, at + m.px(12), height.toFloat(), p)
            }
        }.weight(1f, m.s(30))
        val sliders = col(m.s(8), *steps.mapIndexed { i, n -> row(m.s(if (m.small) 8 else 11), text(n, if (m.small) 14 else 16, bold = true).size(m.s(if (m.small) 80 else 94), WRAP),
            button("−", filled = false, size = 24) { step(i, -1) }.apply { contentDescription = "Less ${n.lowercase()}" }.size(m.tap, m.tap), track(i), button("+", filled = false, size = 24) { step(i, 1) }.apply { contentDescription = "More ${n.lowercase()}" }.size(m.tap, m.tap)) }.toTypedArray())
        val hex = EditText(a).apply {
            setText(String.format("#%06x", now and 0xFFFFFF)); background = box(); typeface = Theme.sansBold; setTextColor(BLACK); isSingleLine = true; setPadding(m.s(10), 0, m.s(10), 0)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, m.text(17)); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; contentDescription = "Hex color"
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { v, _, _ -> val t = v.text.toString().trim().removePrefix("#")
                if (t.matches(Regex("[0-9a-fA-F]{6}"))) { toHsl(Color.parseColor("#$t"), hsl); a.hideKeyboard(); redraw() } else a.toast("Use six digits, like #24506e."); true }
        }
        col(m.gap, row(m.s(12), iconButton(R.drawable.ic_prev, "Back") { a.back() }, title("Custom color").weight()).size(MATCH, m.tap),
            Fill(a) { _, h -> val ch = h / rows.size
                col(0, *rows.map { l -> row(0, *List(hues) { i -> val c = hslColor(i * 360f / hues, .45f, l); View(a).apply { setBackgroundColor(c)
                    if (c == now) background = LayerDrawable(arrayOf(android.graphics.drawable.ColorDrawable(c), GradientDrawable().apply { setColor(Color.TRANSPARENT); setStroke(m.px(4), Theme.ink(c)) }))
                    contentDescription = String.format("#%06x", c and 0xFFFFFF); click { hsl[0] = i * 360f / hues; hsl[1] = .45f; hsl[2] = l; redraw() }; weight(1f, ch) } }.toTypedArray()) }.toTypedArray()) }.fillH(),
            sliders, if (m.small) null else row(m.s(12), text("Hex", 16, bold = true), hex.size(m.s(130), m.tap)),
            row(m.s(12), button("Cancel", filled = false, h = m.s(54)) { a.back() }.weight(1f, m.s(54)), text(if (m.small) "Use color" else "Use this color", 17, bold = true, color = Theme.ink(now)).apply {
                gravity = Gravity.CENTER; background = tappable(box(now, now), true); click { Prefs.accent = now; Theme.load(a); a.back() } }.weight(1f, m.s(54))))
    }
}

/** Connecting to a BookOrbit server, and what is connected afterwards. */
class ServerScreen(a: LauncherActivity) : Screen(a) {
    override val tab = "Settings"
    private var address = Api.server
    private var name = ""
    private var secret = ""
    private var how = 0
    private var busy: String? = null
    private var said: String? = null
    private var found = false
    private fun fail(s: String) { busy = null; found = false; said = s; redraw() }

    private fun test() {
        a.hideKeyboard(); busy = "Looking for BookOrbit"; said = null; found = false; redraw()
        work({ Api.test(address) }, ::fail) { address = it; busy = null; found = true; redraw() }
    }

    private fun enter() {
        a.hideKeyboard()
        if (how == 0 && (name.isBlank() || secret.isEmpty())) return fail("Enter your username and password.")
        if (how == 1 && secret.isBlank()) return fail("Enter an API key.")
        busy = "Signing in"; said = null; redraw()
        work({ if (how == 0) Api.signIn(address, name.trim(), secret) else Api.signInWithKey(address, secret) }, ::fail) {
            secret = ""; busy = null; redraw()
        }
    }

    private fun watch(e: EditText, last: Boolean, set: (String) -> Unit) {
        e.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable) = set(s.toString())
            override fun beforeTextChanged(s: CharSequence, b: Int, c: Int, n: Int) {}
            override fun onTextChanged(s: CharSequence, b: Int, c: Int, n: Int) {}
        })
        if (last) { e.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_GO or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            e.setOnEditorActionListener { _, _, _ -> enter(); true } }
    }

    override fun build(): View = with(k) {
        val top = row(m.s(12), iconButton(R.drawable.ic_prev, "Back") { a.back() }, title(if (m.narrow) "Server" else "BookOrbit server").weight()).size(MATCH, m.tap)
        val plain = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        val hidden = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        if (Api.signedIn) {
            fun fact(l: String, v: String) = col(0, row(m.s(12), text(l, 16), text(v, 16, bold = true).weight().apply { gravity = Gravity.END }).size(MATCH, m.s(50)), line(1f))
            val left = Journal.all().count { it.waiting }
            return@with col(m.gap, top, col(0, line(), fact("Server", Api.server.substringAfter("://")), fact("Signed in as", Api.user), fact("Last sync", Prefs.lastSync.ifEmpty { "Not yet" }),
                fact("Reading and notes", if (Sync.busy) "Syncing" else if (left == 0) "Synced" else if (left == 1) "1 book to send" else "$left books to send")),
                button("Sync now") { Sync.rest { a.runOnUiThread { redraw() } }; redraw() }.size(MATCH, m.tap),
                button("Sign out", filled = false) { work({ Api.signOut() }) { address = Prefs.sp.getString("server", "") ?: ""; redraw() } }.size(MATCH, m.tap),
                text("Downloaded books stay on this device.", 15, lines = 2))
        }
        val (ae, av) = field("Server address", address, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, "https://books.example.com")
        watch(ae, false) { address = it; found = false }
        val at = col(m.s(6), text("Server address", bold = true), row(m.s(8), ae.also { (av as LinearLayout).removeView(it) }.weight(1f, m.s(52)), button("Test", filled = false, h = m.s(52)) { test() }))
        val state = when {
            busy != null -> text(busy!!, 15, bold = true)
            said != null -> text(said!!, 15, bold = true, lines = 3)
            found -> row(m.s(8), icon(R.drawable.ic_check, size = 20), text("BookOrbit found", 15))
            else -> null
        }
        val open = if (address.trim().startsWith("http://")) text("This address is not encrypted. Use it only on your own network.", 14, lines = 2) else null
        val fields = if (how == 0) {
            val (ne, nv) = field("Username", name, plain); watch(ne, false) { name = it }
            val (pe, pv) = field("Password", secret, hidden); watch(pe, true) { secret = it }
            col(m.gap, nv, pv)
        } else {
            val (e, v) = field("API key", secret, hidden); watch(e, true) { secret = it }
            col(m.s(8), v, text("Make a read and write key in BookOrbit on the web: Settings, You, API keys.", 14, lines = 3))
        }
        col(m.gap, top, at, open, state, segments(listOf("Password", "API key"), how) { how = it; secret = ""; said = null; redraw() }, fields,
            button("Sign in", h = m.s(56), size = 18) { if (busy == null) enter() }.size(MATCH, m.s(56)))
    }
}

/** How the tablet's own sleep screen is made to show the chosen picture. */
class SleepScreen(a: LauncherActivity) : Screen(a) {
    override val tab = "Settings"
    private var page = 0
    private val bigme = a.packageManager.getLaunchIntentForPackage("com.xrz.standby")
    private val isBigme = bigme != null || a.packageManager.resolveContentProvider("com.xrz.LogoProvider", 0) != null
    override fun open() = LockArt.update(a)

    override fun build(): View = with(k) {
        val file = "\u201c${LockArt.ALBUM}\u201d"
        val steps = if (isBigme) listOf("Open Bigme\u2019s ScreenSaver app" + if (bigme != null) " with the button below." else ". It is among the tablet\u2019s apps or settings.", "Choose Picture, then Single image.", "Add an image, open the album $file and pick the picture in it.", "Press the power button to check.")
            else listOf("Open the tablet\u2019s settings and find its sleep, standby or screensaver picture.", "Choose a picture of your own: the one in the album $file, under Pictures.", "Press the power button to check.")
        val list = col(m.s(12), text("The tablet draws its own picture while it sleeps. Do this once and it shows yours. Inklination then keeps that picture up to date.", 16, lines = 6),
            *steps.mapIndexed { i, s -> row(m.s(12), text("${i + 1}", 22, bold = true, font = Theme.display).apply { minWidth = m.s(20) }, text(s, 16, lines = 4).weight()) }.toTypedArray(),
            button(if (bigme != null) "Open ScreenSaver" else "Android settings", trailing = R.drawable.ic_out) { a.launch(bigme ?: Intent(Settings.ACTION_SETTINGS)) })
        val home = a.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == a.packageName
        val greet = row(m.s(12), col(m.s(3), text("Also when it wakes", 16, bold = true, lines = 2),
            text("Shows it with the time and battery until you tap." + if (home) "" else " Only works when Inklination is the home app.", 14, lines = 4)).weight(),
            segments(listOf("Off", "On"), if (Prefs.greet) 1 else 0, if (m.narrow) 13 else 15) { Prefs.greet = it == 1; redraw() }.size(m.s(116), m.tap).also { it.contentDescription = "Also when it wakes" })
        col(m.gap, row(m.s(12), iconButton(R.drawable.ic_prev, "Back") { a.back() }, title("Sleep screen").weight()).size(MATCH, m.tap), flow({ page }, { page = it; redraw() }, listOfNotNull(list, if (Asleep.works) greet else null)).fillH())
    }
}
