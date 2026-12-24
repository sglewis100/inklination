package org.inklination.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.graphics.drawable.*
import android.text.TextUtils
import android.view.*
import android.widget.*
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
const val BLACK = Color.BLACK
const val WHITE = Color.WHITE

/** Colors and fonts, read from settings. Interface text always stays black on white. */
object Theme {
    lateinit var display: Typeface
    lateinit var sans: Typeface
    lateinit var sansBold: Typeface
    /** For passages from books. */
    lateinit var reading: Typeface
    var color = false
    var accent = BLACK
    val swatches = intArrayOf(0xFF000000.toInt(), 0xFF24506E.toInt(), 0xFF8A4636.toInt(), 0xFF3C5C3A.toInt(), 0xFF5E3A5C.toInt(), 0xFF80601C.toInt())
    val grays = intArrayOf(0xFF000000.toInt(), 0xFF333333.toInt(), 0xFF4D4D4D.toInt(), 0xFF666666.toInt())

    fun load(c: Context) {
        val a = c.assets
        sans = Typeface.createFromAsset(a, "fonts/NotoSans-Regular.ttf")
        sansBold = Typeface.createFromAsset(a, "fonts/NotoSans-Bold.ttf")
        reading = Typeface.create("serif", Typeface.NORMAL)
        display = fontFor(c, Prefs.font)
        color = Prefs.color
        accent = if (color) Prefs.accent else gray(Prefs.accent)
    }

    fun fontFor(c: Context, name: String): Typeface = when (name) {
        "serif" -> Typeface.createFromAsset(c.assets, "fonts/NotoSerif-Bold.ttf")
        "sans" -> Typeface.createFromAsset(c.assets, "fonts/NotoSans-Bold.ttf")
        else -> try { Typeface.createFromFile(File(Prefs.dir("fonts"), name)) } catch (e: RuntimeException) {
            Typeface.createFromAsset(c.assets, "fonts/NotoSerif-Bold.ttf")
        }
    }

    fun luma(c: Int) = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
    fun gray(c: Int): Int { val l = luma(c); return Color.rgb(l, l, l) }
    fun tone(c: Int) = if (color) c else gray(c)
    private fun lin(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4) }
    /** Black or white, whichever is easier to read on [c]. */
    fun ink(c: Int): Int {
        val l = 0.2126 * lin(Color.red(c)) + 0.7152 * lin(Color.green(c)) + 0.0722 * lin(Color.blue(c))
        return if (1.05 / (l + 0.05) >= (l + 0.05) / 0.05) WHITE else BLACK
    }
    val time get() = tone(0xFF7FA6BD.toInt())
    val timeDark get() = if (color) 0xFF24506E.toInt() else BLACK
    val books get() = tone(0xFFD3B36A.toInt())
    val booksDark get() = if (color) 0xFF80601C.toInt() else BLACK
}

/**
 * Screen measurements in the mockups' units (150 to the inch), so one set of numbers works on every
 * panel: a 6" screen is about 536 x 724 of them whatever its resolution.
 */
class Metrics(val wpx: Int, val hpx: Int, density: Float) {
    private val unit = density * 160f / 150f
    val w = wpx / unit
    val h = hpx / unit
    val small = min(w, h) < 400 && max(w, h) < 720
    val narrow = w < 480
    val big = min(w, h) >= 860
    /** A side rail suits large panels and anything held sideways. */
    val rail = big || (w > h && !narrow)
    val k = when {
        small -> 0.88f
        min(w, h) >= 1100 -> 1.42f
        big -> 1.22f
        min(w, h) >= 670 -> 1.08f
        else -> 1f
    }
    fun px(v: Number) = (v.toFloat() * unit).roundToInt()
    fun s(v: Number) = (v.toFloat() * unit * k).roundToInt()
    fun text(v: Number) = max(13f, v.toFloat() * k) * unit
    val tap = px(max(44f, 48 * k))
    val pad = px(when { small -> 16; narrow -> 18; big -> 44; w < 600 -> 22; else -> 32 })
    val top = px(when { small -> 12; big -> 38; w < 600 -> 18; else -> 26 })
    val gap = px(if (small) 10f else 16 * max(1f, k))
    /** The space between a page and the bottom bar. */
    val foot get() = top - if (rail) 0 else px(4)
    val navH = px(if (small) 56 else 64)
    val railW = px(92 * max(1f, k))
}

@SuppressLint("ViewConstructor")
class Fill(c: Context, val build: (Int, Int) -> View) : FrameLayout(c) {
    private var lastW = 0
    private var lastH = 0
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w > 0 && h > 0 && (w != lastW || h != lastH)) { lastW = w; lastH = h; post { if (isAttachedToWindow) rebuild() } }
    }
    fun rebuild() {
        if (lastW == 0) return
        removeAllViews()
        addView(build(lastW, lastH), LayoutParams(MATCH, MATCH))
    }
}

/** What the page keys, volume keys and swipes turn on the current screen. */
interface Pager { fun prev(); fun next() }

/** Small view builders. Everything is flat, square and still, which is what e-ink draws best. */
class Kit(val c: Context, val m: Metrics) {
    fun box(fill: Int = WHITE, stroke: Int = BLACK, width: Float = 2f, dash: Boolean = false): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            if (dash) setStroke(m.px(width), stroke, m.px(6).toFloat(), m.px(4).toFloat()) else setStroke(max(1, m.px(width)), stroke)
        }

    /** Adds a visible state for keyboards and page-button navigation. */
    fun tappable(normal: Drawable, onFill: Boolean = false): Drawable = StateListDrawable().apply {
        val ring = LayerDrawable(arrayOf(normal, GradientDrawable().apply {
            setColor(Color.TRANSPARENT); setStroke(m.px(5), if (onFill) 0xFF8C8C8C.toInt() else BLACK)
        }))
        addState(intArrayOf(android.R.attr.state_focused), ring)
        addState(intArrayOf(), normal)
    }

    fun text(s: CharSequence, size: Number = 15, bold: Boolean = false, color: Int = BLACK, lines: Int = 1, font: Typeface? = null): TextView =
        object : TextView(c) {
            override fun onDraw(g: Canvas) {
                val l = layout
                if (l != null && Backdrop.behind(this)) {
                    val spare = height - compoundPaddingTop - compoundPaddingBottom - l.height
                    val y = compoundPaddingTop + when (gravity and Gravity.VERTICAL_GRAVITY_MASK) { Gravity.CENTER_VERTICAL -> spare / 2; Gravity.BOTTOM -> spare; else -> 0 }
                    g.save(); g.translate(compoundPaddingLeft.toFloat(), y.toFloat())
                    Backdrop.outline(paint, m) { l.draw(g) }
                    g.restore()
                }
                super.onDraw(g)
            }
        }.apply {
            text = s
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, m.text(size))
            typeface = font ?: if (bold) Theme.sansBold else Theme.sans
            setTextColor(color)
            includeFontPadding = false
            if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
        }

    fun title(s: CharSequence, size: Number = 34, lines: Int = 1) =
        text(s, if (m.small) size.toFloat() * .9f else size, lines = lines, font = Theme.display).also { heading(it) }
    fun head(s: CharSequence) = text(s, 16, bold = true).also { heading(it) }
    private fun heading(v: View) { v.isAccessibilityHeading = true }

    fun icon(res: Int, tint: Int = BLACK, size: Number = 22, desc: String? = null): ImageView = ImageView(c).apply {
        setImageDrawable(c.resources.getDrawable(res, c.theme).mutate().also { it.setTint(tint) })
        layoutParams = LinearLayout.LayoutParams(m.s(size), m.s(size))
        contentDescription = desc
        if (desc == null) importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun iconButton(res: Int, desc: String, filled: Boolean = false, size: Int = m.tap, on: () -> Unit): View = FrameLayout(c).apply {
        background = tappable(if (filled) box(Theme.accent, Theme.accent) else box(), filled)
        addView(icon(res, if (filled) Theme.ink(Theme.accent) else BLACK), FrameLayout.LayoutParams(m.s(22), m.s(22), Gravity.CENTER))
        layoutParams = LinearLayout.LayoutParams(size, size)
        contentDescription = desc
        click { on() }
    }

    fun button(label: String, filled: Boolean = true, h: Int = m.tap, size: Number = 15, icon: Int? = null, trailing: Int? = null,
               spread: Boolean = false, dash: Boolean = false, on: () -> Unit): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        val ink = if (filled) Theme.ink(Theme.accent) else BLACK
        background = tappable(if (filled) box(Theme.accent, Theme.accent) else box(dash = dash), filled)
        setPadding(m.s(if (m.narrow) 10 else 14), 0, m.s(if (m.narrow) 10 else 14), 0)
        icon?.let { addView(icon(it, ink, 20)); addView(gapW(8)) }
        addView(text(label, size, bold = true, color = ink), if (spread) LinearLayout.LayoutParams(0, WRAP, 1f) else LinearLayout.LayoutParams(WRAP, WRAP))
        trailing?.let { addView(gapW(8)); addView(icon(it, ink, 18)) }
        layoutParams = LinearLayout.LayoutParams(WRAP, h)
        contentDescription = label
        click { on() }
    }

    /** Greys out an icon button. Its box stays solid, so that a backdrop does not show through. */
    fun View.usable(on: Boolean) {
        isEnabled = on
        if (!on) { background = box(stroke = 0xFFA6A6A6.toInt()); (this as ViewGroup).getChildAt(0).alpha = .35f }
    }

    fun View.click(on: () -> Unit) { isClickable = true; isFocusable = true; setOnClickListener { on() } }

    fun View.hold(on: () -> Unit) { setOnLongClickListener { on(); true } }

    fun gapW(v: Number) = Space(c).apply { layoutParams = LinearLayout.LayoutParams(m.s(v), 1) }
    fun gapH(px: Int) = Space(c).apply { layoutParams = LinearLayout.LayoutParams(1, px) }
    fun line(w: Float = 2f) = View(c).apply { setBackgroundColor(BLACK); layoutParams = LinearLayout.LayoutParams(MATCH, max(1, m.px(w))) }
    fun spring() = Space(c).apply { layoutParams = LinearLayout.LayoutParams(0, 0, 1f) }

    fun col(gap: Int = 0, vararg v: View?): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        v.filterNotNull().forEachIndexed { i, x ->
            if (i > 0 && gap > 0) addView(gapH(gap))
            (x.parent as? ViewGroup)?.removeView(x) // still in the last layout when the screen changes size
            val lp = x.layoutParams as? LinearLayout.LayoutParams
            addView(x, lp ?: LinearLayout.LayoutParams(MATCH, WRAP))
        }
    }

    fun row(gap: Int = 0, vararg v: View?, align: Int = Gravity.CENTER_VERTICAL): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = align
        isBaselineAligned = false
        v.filterNotNull().forEachIndexed { i, x ->
            if (i > 0 && gap > 0) addView(Space(c), LinearLayout.LayoutParams(gap, 1))
            (x.parent as? ViewGroup)?.removeView(x) // still in the last layout when the screen changes size
            val lp = x.layoutParams as? LinearLayout.LayoutParams
            addView(x, lp ?: LinearLayout.LayoutParams(WRAP, WRAP))
        }
    }

    fun <V : View> V.weight(w: Float = 1f, h: Int = WRAP): V { layoutParams = LinearLayout.LayoutParams(0, h, w); return this }
    fun <V : View> V.fillH(): V { layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f); return this }
    fun <V : View> V.size(w: Int, h: Int): V { layoutParams = LinearLayout.LayoutParams(w, h); return this }

    fun between(a: View, b: View?) = row(m.s(10), a.weight(), b)

    /** Fixed-column grid of equal cells. */
    fun grid(cols: Int, gapX: Int, gapY: Int, items: List<View>, h: Int = WRAP): LinearLayout =
        col(gapY, *items.chunked(cols).map { r ->
            row(gapX, *(r.map { it.weight(1f, h) } + List(cols - r.size) { Space(c).weight(1f, 1) }).toTypedArray(), align = Gravity.TOP)
                .size(MATCH, h)
        }.toTypedArray())

    fun segments(labels: List<String>, on: Int, size: Number = 15, pick: (Int) -> Unit): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        labels.forEachIndexed { i, l ->
            val sel = i == on
            addView(text(l, size, bold = true, color = if (sel) Theme.ink(Theme.accent) else BLACK).apply {
                gravity = Gravity.CENTER
                background = tappable(if (sel) box(Theme.accent, BLACK) else box(), sel)
                isSelected = sel
                click { if (!sel) pick(i) }
            }, LinearLayout.LayoutParams(0, m.tap, 1f).apply { if (i > 0) leftMargin = -m.px(2) })
        }
        layoutParams = LinearLayout.LayoutParams(MATCH, m.tap)
    }

    fun pager(label: String, left: View?, p: Pager, canPrev: Boolean, canNext: Boolean, h: Int = m.tap): View = row(m.s(10),
        (left ?: Space(c)).weight(), text(label),
        iconButton(R.drawable.ic_prev, "Previous page", size = h) { p.prev() }.apply { usable(canPrev) },
        iconButton(R.drawable.ic_next, "Next page", size = h) { p.next() }.apply { usable(canNext) })
        .size(MATCH, h)

    fun progress(pct: Float, h: Number = 12): View = object : View(c) {
        val p = Paint()
        override fun onDraw(g: Canvas) {
            val b = m.px(2).toFloat()
            p.color = BLACK; g.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
            p.color = WHITE; g.drawRect(b, b, width - b, height - b, p)
            p.color = Theme.timeDark; g.drawRect(b, b, b + (width - 2 * b) * pct.coerceIn(0f, 1f), height - b, p)
        }
    }.apply { contentDescription = "${(pct * 100).toInt()} percent"; size(MATCH, m.s(h)) }

    fun field(label: String, value: String, type: Int, hint: String = ""): Pair<EditText, View> {
        val e = EditText(c).apply {
            isSingleLine = true // before inputType: setting it later would show passwords in plain text
            inputType = type
            setText(value)
            typeface = Theme.sans
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, m.text(17))
            setTextColor(BLACK)
            setHintTextColor(0xFF595959.toInt())
            this.hint = hint
            background = box()
            setPadding(m.s(12), 0, m.s(12), 0)
            contentDescription = label
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_NEXT or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            layoutParams = LinearLayout.LayoutParams(MATCH, m.s(52))
        }
        return e to col(m.s(6), text(label, bold = true), e)
    }
}

/** Lays sections down the page and starts a new page whenever the next one would not fit. */
internal fun Kit.flow(at: () -> Int, turn: (Int) -> Unit, use: (Pager) -> Unit, sections: List<View>): View {
    return Fill(c) { w, h ->
        val hs = sections.map { it.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)); it.layoutParams?.height?.takeIf { x -> x > 0 } ?: it.measuredHeight }
        val gap = (m.gap * 1.25f).toInt()
        val out = ArrayList<MutableList<View>>()
        fun pack(room: Int) { out.clear(); var used = 0; for ((i, s) in sections.withIndex()) { if (out.isEmpty() || used + gap + hs[i] > room) { out.add(ArrayList()); used = hs[i] } else used += gap + hs[i]; out.last().add(s) } }
        pack(h)
        if (out.size > 1) pack(h - m.tap - m.gap)
        val n = out.size
        val page = at().coerceIn(0, n - 1)
        for (s in sections) (s.parent as? android.view.ViewGroup)?.removeView(s)
        val p = object : Pager { override fun prev() { if (page > 0) turn(page - 1) }; override fun next() { if (page < n - 1) turn(page + 1) } }
        use(p)
        col(0, col(gap, *out[page].toTypedArray()).fillH(), if (n > 1) pager("Page ${page + 1} of $n", null, p, page > 0, page < n - 1) else null)
    }
}

/**
 * Holds the focus while nothing else does. Without one, Android takes the first press of a page button after a touch for itself,
 * to choose something to focus, and the page does not turn.
 */
@SuppressLint("ViewConstructor")
class Rest(root: FrameLayout) : View(root.context) {
    init {
        isFocusable = true; isFocusableInTouchMode = true; defaultFocusHighlightEnabled = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        root.addView(this, 0, FrameLayout.LayoutParams(1, 1))
        root.viewTreeObserver.addOnGlobalFocusChangeListener { _, new -> if (new == null) take() }
        take()
    }
    private fun take() { post { if (rootView.findFocus() == null) requestFocus() } }
}
