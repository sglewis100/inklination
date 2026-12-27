package org.inklination.launcher

import android.content.Context
import android.graphics.fonts.SystemFonts
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.reflect.KProperty

/** How pages look. One set holds for all books, and a book may have a set of its own. */
class Look(val o: JSONObject) {
    private class Of<T : Any>(val d: T) {
        @Suppress("UNCHECKED_CAST")
        operator fun getValue(l: Look, p: KProperty<*>): T = (when (d) { is Int -> l.o.optInt(p.name, d); is Float -> l.o.optDouble(p.name, d.toDouble()).toFloat(); is Boolean -> l.o.optBoolean(p.name, d); else -> l.o.optString(p.name, d as String) }) as T
        operator fun setValue(l: Look, p: KProperty<*>, v: T) { l.o.put(p.name, if (v is Float) v.toDouble() else v) }
    }
    /** "book", or a family from [Faces]. */
    var font: String by Of("book")
    var size: Int by Of(18)
    /** 0 leaves the weight to the book. */
    var weight: Int by Of(0)
    var line: Float by Of(1.5f)
    var para: Float by Of(0f)
    var justify: Boolean by Of(true)
    var hyphens: Boolean by Of(true)
    /** 0 is one column upright and two sideways. */
    var columns: Int by Of(0)
    /** Margins, 150 to the inch. */
    var top: Int by Of(20)
    var bottom: Int by Of(20)
    var left: Int by Of(30)
    var right: Int by Of(30)
    // Books made of pages
    /** "page" or "width". */
    var fit: String by Of("page")
    var crop: Boolean by Of(false)
    /** 0 is two pages when held sideways, 1 always one, 2 always two. */
    var spread: Int by Of(0)
    /** 0 follows the book, 1 left to right, 2 right to left. */
    var order: Int by Of(0)

    fun copy() = Look(JSONObject(o.toString()))

    /** The style sheet that goes on top of the book's own. */
    fun css(): String = buildString {
        append(Faces.css(font))
        val mine = Faces.family(font)
        if (mine != null) append("html body, body *:not(pre):not(code):not(kbd):not(samp):not(tt) { font-family: $mine !important; }\n")
        append("html { font-size: 16px; }\n")
        if (weight != 0) append("body, p, li, div, span, blockquote, dd, dt, td { font-weight: $weight; }\nb, strong, th, h1, h2, h3 { font-weight: ${(weight + 300).coerceAtMost(900)} !important; }\n")
        append("body { line-height: $line !important; }\np, li, blockquote, dd, div { line-height: $line !important; ${if (hyphens) "-webkit-hyphens: auto; hyphens: auto;" else "-webkit-hyphens: manual; hyphens: manual;"} orphans: 2; widows: 2; }\n")
        // What the book sets to the center or to the right stays there.
        append("body { text-align: ${if (justify) "justify" else "start"}; }\np:not([align]):not([style*='text-align']):not(.center):not(.centered):not(.right) { ${if (justify) "text-align: justify;" else "text-align: start !important;"} }\n")
        append("h1, h2, h3, h4, h5, h6, pre, code { -webkit-hyphens: none; hyphens: none; }\n")
        if (para > 0) append("p { margin-top: 0 !important; margin-bottom: ${para}em !important; }\n")
        append("pre { white-space: pre-wrap !important; }\n::selection { background: rgba(0,0,0,.22); }\na { color: inherit; }\nhtml, body { background: #fff !important; }\n")
        // For steady() in reader.js: two characters without any width, so nothing moves.
        append("[data-ink-lead]::before { content: '\\200B\\200B'; letter-spacing: 0; }\n")
        if (!Theme.color) append("body, body * { color: #000 !important; }\n")
    }

    companion object {
        fun all() = Look(try { JSONObject(Prefs.look) } catch (e: Exception) { JSONObject() })
        fun of(j: Journal): Look = j.look?.let { Look(it) } ?: all()
        fun save(l: Look, j: Journal?) { if (j == null) Prefs.look = l.o.toString() else synchronized(j) { j.look = l.o; j.save() } }
    }
}

/** Colors and styles of highlights: the ones BookOrbit has, under its names. */
object Ink {
    class Tint(val hex: String, val name: String, val tag: String)
    val all = listOf(Tint("#FACC15", "Yellow", "Y"), Tint("#4ADE80", "Green", "G"), Tint("#38BDF8", "Blue", "B"), Tint("#F472B6", "Pink", "P"), Tint("#FB923C", "Orange", "O"), Tint("#F87171", "Red", "R"),
        Tint("#84CC16", "Olive", "L"), Tint("#22D3EE", "Cyan", "C"), Tint("#C084FC", "Purple", "V"), Tint("#9CA3AF", "Gray", "A"))
    val styles = listOf("highlight" to "Highlight", "underline" to "Underline", "squiggly" to "Squiggly", "strikethrough" to "Strike out")
    fun of(c: String): Tint = all.firstOrNull { it.hex.equals(c, true) || it.name.equals(c, true) } ?: all.first()
    /** The color itself. Marks made elsewhere may have one that is not in the list. */
    fun paint(c: String): Int { val v = try { android.graphics.Color.parseColor(if (c.startsWith("#")) c else of(c).hex) } catch (e: IllegalArgumentException) { 0xFFFACC15.toInt() }; return if (Theme.color) v else 0xFF000000.toInt() }
    fun tag(c: String) = if (!Theme.color && Prefs.tags) of(c).tag else ""
}

/** Fonts for books: from BookOrbit, installed on the tablet, or added as a file. */
object Faces {
    /** [key] starts with where it comes from: u and s for BookOrbit's own and shared fonts, i for installed ones, f for files. */
    class Face(val key: String, val name: String, val files: List<JSONObject>)
    private val dir get() = Prefs.dir("readfonts")
    private val index get() = File(dir, "server.json")
    private val variant = Regex("[-_ ]?(Thin|ExtraLight|UltraLight|Light|Regular|Roman|Book|Medium|SemiBold|DemiBold|Bold|ExtraBold|UltraBold|Black|Heavy|Italic|Oblique|VF|Variable.*|\\[.*])", RegexOption.IGNORE_CASE)
    private fun stem(name: String): String = name.substringBeforeLast('.').replace(variant, "").replace(Regex("(?<=[a-z])(?=[A-Z])"), " ").trim(' ', '-', '_').ifEmpty { name.substringBeforeLast('.') }
    private fun weight(n: String): Int = listOf("thin" to 100, "extralight" to 200, "ultralight" to 200, "semibold" to 600, "demibold" to 600, "extrabold" to 800, "ultrabold" to 800, "light" to 300, "medium" to 500, "bold" to 700, "black" to 900, "heavy" to 900)
        .firstOrNull { n.lowercase().replace(" ", "").contains(it.first) }?.second ?: 400

    /** Asks BookOrbit which fonts it has. Blocks. */
    fun refresh() {
        val o = JSONObject()
        for ((k, path) in listOf("u" to "/fonts", "s" to "/server-fonts")) o.put(k, try { JSONArray(Api.get(path)) } catch (e: ApiError) { if (e.code in 400..499) JSONArray() else throw e })
        index.writeText(o.toString())
    }

    fun server(): List<Face> {
        val o = try { JSONObject(index.readText()) } catch (e: Exception) { return emptyList() }
        return listOf("u", "s").flatMap { k -> (o.optJSONArray(k)?.objects() ?: emptyList()).groupBy { it.optString("familyName") }.map { (n, l) -> Face("$k:$n", n, l) } }.sortedBy { it.name.lowercase() }
    }
    fun added(): List<Face> = dir.listFiles().orEmpty().filter { it.name.startsWith("f_") }.groupBy { stem(it.name.drop(2)) }.map { (n, l) -> Face("f:$n", n, l.map { file(it, it.name) }) }.sortedBy { it.name.lowercase() }
    private val found: List<Face> by lazy {
        SystemFonts.getAvailableFonts().mapNotNull { f -> f.file?.takeIf { f.ttcIndex == 0 && it.extension.lowercase() in listOf("ttf", "otf") } }.distinct()
            // Fonts for one script each, for symbols and for clocks are no use for a whole book.
            .filter { !Regex("^Noto(Sans|Serif|Naskh|Color|Nasta)[A-Z].*|.*(Emoji|Clock|Symbol|Icon|CJK|Coming|Cutive|DancingScript|CarroisGothic).*").matches(it.name) }
            .groupBy { stem(it.name) }.map { (n, l) -> Face("i:$n", n, l.map { file(it, it.path) }) }.sortedBy { it.name.lowercase() }
    }
    fun installed(): List<Face> = listOf(Face("i:serif", "Serif", emptyList()), Face("i:sans-serif", "Sans serif", emptyList())) + found
    private fun file(f: File, at: String) = JSONObject().put("at", at).put("weight", weight(f.name)).put("style", if (Regex("italic|oblique", RegexOption.IGNORE_CASE).containsMatchIn(f.name)) "italic" else "normal")

    fun find(key: String): Face? = when (key.substringBefore(':')) { "u", "s" -> server(); "f" -> added(); "i" -> installed(); else -> emptyList() }.firstOrNull { it.key == key }
    fun name(key: String) = if (key == "book") "The book's own" else key.substringAfter(':').let { n -> if (n == "serif") "Serif" else if (n == "sans-serif") "Sans serif" else n }
    fun family(key: String): String? = when { key == "book" -> null; key == "i:serif" || key == "i:sans-serif" -> key.drop(2); else -> "\"ink ${key.filter { it.isLetterOrDigit() || it == ' ' }}\", serif" }

    private fun saved(key: String, o: JSONObject) = File(dir, "${key.take(1)}${o.getInt("id")}.${o.optString("format", "ttf")}")
    fun ready(f: Face) = f.key[0] !in "us" || f.files.all { saved(f.key, it).exists() }
    /** Brings a font over from BookOrbit, so that it is there offline as well. Blocks. */
    fun fetch(f: Face) { for (o in f.files) { val t = saved(f.key, o); if (!t.exists()) Api.download((if (f.key[0] == 'u') "/fonts/" else "/server-fonts/") + "${o.getInt("id")}/file", t) } }
    fun add(name: String): File = File(dir, "f_" + name.replace(Regex("[^\\p{L}\\p{N}._ \\[\\]-]"), "_").takeLast(90))
    fun remove(f: Face) { if (f.key[0] == 'f') for (o in f.files) File(dir, o.getString("at")).delete() }

    fun css(key: String): String {
        val f = find(key) ?: return ""
        val name = family(key)!!.substringBefore(",")
        if (f.files.isEmpty() || !name.startsWith("\"")) return ""
        return f.files.mapNotNull { o ->
            val at = if (key[0] in "us") saved(key, o).takeIf { it.exists() }?.name ?: return@mapNotNull null else o.getString("at")
            val w = if (!o.isNull("weightMin") && !o.isNull("weightMax")) "${o.getInt("weightMin")} ${o.getInt("weightMax")}" else o.optInt("weight", 400).toString()
            "@font-face { font-family: $name; src: url(\"https://$HOST/font?at=${android.net.Uri.encode(at)}\"); font-weight: $w; font-style: ${o.optString("style", "normal")}; }\n"
        }.joinToString("")
    }
    /** The file the reader's page asks for: one of ours by name, or an installed one by path. */
    fun open(at: String): File? = if (at.startsWith("/")) found.flatMap { it.files }.firstOrNull { it.getString("at") == at }?.let { File(at) } else File(dir, File(at).name).takeIf { it.exists() }

    const val HOST = "inklination.local"
}
