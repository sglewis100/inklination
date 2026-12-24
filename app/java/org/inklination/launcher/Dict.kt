package org.inklination.launcher

import org.json.JSONArray
import java.io.*
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/**
 * Dictionaries in the StarDict format, looked up on the tablet. Each is one folder with its files unpacked:
 * book.ifo, book.idx, book.dict, perhaps book.syn, and an index of where each word starts.
 */
class Dict(private val dir: File) {
    private val info: Map<String, String> = File(dir, "book.ifo").readLines().mapNotNull { l -> l.split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
    val name: String = info["bookname"] ?: dir.name
    val words: Int = info["wordcount"]?.toIntOrNull() ?: 0
    private val type = info["sametypesequence"]
    private val wide = if (info["idxoffsetbits"] == "64") 8 else 4

    /** Entries of a sorted word list, each followed by [tail] bytes. */
    private class List_(f: File, private val tail: Int) : Closeable {
        val r = RandomAccessFile(f, "r")
        private val at = RandomAccessFile(File(f.path + ".at"), "r")
        val size = (at.length() / 4).toInt()
        fun word(i: Int): Pair<String, ByteArray> {
            at.seek(i * 4L); r.seek(at.readInt().toLong() and 0xFFFFFFFFL)
            val b = ByteArray(300 + tail); val n = r.read(b)
            val z = b.indexOf(0).coerceIn(0, n)
            return String(b, 0, z, Charsets.UTF_8) to b.copyOfRange(z + 1, z + 1 + tail)
        }
        /** Every entry for [w], whatever its capitals. */
        fun find(w: String): kotlin.collections.List<Pair<String, ByteArray>> {
            var lo = 0; var hi = size
            while (lo < hi) { val m = (lo + hi) ushr 1; if (order(word(m).first, w) < 0) lo = m + 1 else hi = m }
            val out = ArrayList<Pair<String, ByteArray>>()
            while (lo < size && out.size < 12) { val e = word(lo++); if (order(e.first, w) != 0) break; out.add(e) }
            return out
        }
        fun at(i: Int) = word(i)
        override fun close() { r.close(); at.close() }
    }

    fun look(w: String): List<Pair<String, String>> {
        List_(File(dir, "book.idx"), wide + 4).use { idx ->
            val hits = ArrayList(idx.find(w))
            val syn = File(dir, "book.syn")
            if (syn.exists()) List_(syn, 4).use { s -> for ((_, b) in s.find(w)) { val i = DataInputStream(b.inputStream()).readInt(); if (i in 0 until idx.size) hits.add(idx.at(i)) } }
            return hits.distinctBy { it.second.toList() }.take(8).map { (word, b) ->
                val d = DataInputStream(b.inputStream())
                val at = if (wide == 8) d.readLong() else d.readInt().toLong() and 0xFFFFFFFFL
                val n = d.readInt().coerceIn(0, 400_000)
                val raw = ByteArray(n)
                RandomAccessFile(File(dir, "book.dict"), "r").use { it.seek(at); it.readFully(raw) }
                word to text(raw)
            }.filter { it.second.isNotBlank() }
        }
    }

    /** An entry holds one or more pieces, each of a kind given by a letter: small letters for text, capitals for the rest. */
    private fun text(b: ByteArray): String {
        val out = StringBuilder()
        var i = 0; var k = 0
        while (i < b.size) {
            val kind = if (type != null) type.getOrNull(k++) ?: break else (b[i++].toInt() and 0xFF).toChar()
            val last = type != null && k == type.length
            if (kind.isUpperCase()) {
                val n = if (last) b.size - i else { if (i + 4 > b.size) break; val v = DataInputStream(ByteArrayInputStream(b, i, 4)).readInt(); i += 4; v }
                i += n.coerceAtLeast(0)
            } else {
                var e = if (last) b.size else i
                if (!last) while (e < b.size && b[e] != 0.toByte()) e++
                val s = String(b, i, e - i, Charsets.UTF_8).trimEnd('\u0000')
                i = e + 1
                if (kind == 'r') continue
                if (out.isNotEmpty()) out.append("\n")
                out.append(if (kind in "hxg" || s.contains(Regex("</?(b|i|br|div|span|p|k|c|font)\\b"))) plain(s) else if (kind == 't') "[$s]" else s)
            }
        }
        return out.toString().trim()
    }
    private fun plain(s: String) = android.text.Html.fromHtml(s.replace(Regex("<k>.*?</k>", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("<(style|script)\\b.*?</\\1>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
        .replace(Regex("<tr>|<dtrn>|\n"), "<br>"), android.text.Html.FROM_HTML_MODE_COMPACT).toString().replace('\uFFFC', ' ').replace(Regex("\n{3,}"), "\n\n")

    companion object {
        private val root get() = Prefs.dir("dictionaries")
        private fun fold(c: Int) = if (c in 'A'.code..'Z'.code) c + 32 else c
        /** StarDict sorts by bytes, taking A to Z as small letters. */
        fun order(a: String, b: String): Int {
            val x = a.toByteArray(); val y = b.toByteArray()
            for (i in 0 until minOf(x.size, y.size)) { val d = fold(x[i].toInt() and 0xFF) - fold(y[i].toInt() and 0xFF); if (d != 0) return d }
            return x.size - y.size
        }
        fun all(): List<Dict> = root.listFiles().orEmpty().filter { File(it, "book.idx.at").exists() }.sortedBy { it.name }.mapNotNull { try { Dict(it) } catch (e: Exception) { null } }
        fun remove(d: Dict) { d.dir.deleteRecursively() }

        /** The word as it stands and then in simpler forms, as dictionaries list "walk" and not "walked". */
        fun forms(raw: String): List<String> {
            val w = raw.trim().trim { !it.isLetterOrDigit() }.replace('’', '\'').replace("\u00AD", "")
            val l = w.lowercase()
            val out = linkedSetOf(w, l, l.removeSuffix("'s"))
            fun cut(end: String, vararg to: String) { if (l.length > end.length + 2 && l.endsWith(end)) for (t in to) out.add(l.dropLast(end.length) + t) }
            cut("ies", "y"); cut("es", "", "e"); cut("s", ""); cut("ied", "y"); cut("ed", "", "e"); cut("ing", "", "e"); cut("er", "", "e"); cut("est", "", "e"); cut("iest", "y"); cut("ier", "y"); cut("ly", ""); cut("ily", "y")
            Regex("^(.*([bdfglmnprt]))\\2(ed|ing|er|est)$").find(l)?.let { out.add(it.groupValues[1]) }
            return out.filter { it.isNotEmpty() }
        }
        /** Answers from the first form that any dictionary knows. */
        fun find(raw: String): List<Triple<String, String, String>> {
            val ds = all()
            for (f in forms(raw)) { val r = ds.flatMap { d -> try { d.look(f).map { Triple(d.name, it.first, it.second) } } catch (e: IOException) { emptyList() } }; if (r.isNotEmpty()) return r }
            return emptyList()
        }

        /** Only the word is sent, and only when asked to. Blocks. */
        fun online(raw: String): List<Triple<String, String, String>> {
            for (f in forms(raw).drop(1).take(4)) {
                val c = java.net.URL("https://api.dictionaryapi.dev/api/v2/entries/en/" + android.net.Uri.encode(f)).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 15000; c.readTimeout = 20000
                try {
                    if (c.responseCode == 404) continue
                    if (c.responseCode != 200) throw IOException("dictionary ${c.responseCode}")
                    return JSONArray(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }).objects().map { e ->
                        Triple("dictionaryapi.dev", e.optString("word"), (e.optJSONArray("meanings")?.objects() ?: emptyList()).joinToString("\n\n") { m ->
                            m.optString("partOfSpeech") + "\n" + (m.optJSONArray("definitions")?.objects() ?: emptyList()).take(5).mapIndexed { i, d -> "${i + 1}. ${d.optString("definition")}" }.joinToString("\n") })
                    }
                } finally { c.disconnect() }
            }
            return emptyList()
        }

        /** Adds the dictionary in [files], which are its loose files, a ZIP or a TAR.GZ of them. Blocks. */
        fun add(files: List<Pair<String, () -> InputStream>>) {
            val t = File(root, "new-${System.currentTimeMillis()}").apply { mkdirs() }
            try {
                fun take(name: String, i: InputStream) {
                    val n = name.lowercase()
                    val to = when { n.endsWith(".ifo") -> "book.ifo"; n.endsWith(".idx") || n.endsWith(".idx.gz") -> "book.idx"; n.endsWith(".dict") || n.endsWith(".dict.dz") -> "book.dict"; n.endsWith(".syn") || n.endsWith(".syn.dz") -> "book.syn"; else -> return }
                    val f = File(t, to)
                    if (f.exists()) throw IOException("Add one dictionary at a time.")
                    // The parts of a .dz file are an ordinary GZIP file, unpacked once so that any place in it can be read.
                    val s = if (n.endsWith(".gz") || n.endsWith(".dz")) GZIPInputStream(i, 65536) else i
                    f.outputStream().use { o -> s.copyTo(o, 65536) }
                }
                for ((name, open) in files) open().use { i ->
                    val n = name.lowercase()
                    if (n.endsWith(".zip")) ZipInputStream(i.buffered()).let { z -> while (true) { val e = z.nextEntry ?: break; if (!e.isDirectory && !File(e.name).name.startsWith(".")) take(File(e.name).name, z) } }
                    else if (n.endsWith(".tar.gz") || n.endsWith(".tgz")) tar(GZIPInputStream(i, 65536)) { a, b -> take(a, b) }
                    else take(name, i)
                }
                if (listOf("book.ifo", "book.idx", "book.dict").any { !File(t, it).exists() }) throw IOException("A StarDict dictionary has an .ifo, an .idx and a .dict file. Pick all of them, or a ZIP that holds them.")
                val d = Dict(t)
                offsets(File(t, "book.syn"), 4)
                offsets(File(t, "book.idx"), d.wide + 4)
            } catch (e: Exception) { t.deleteRecursively(); throw if (e is IOException) e else IOException("That dictionary could not be read.") }
        }

        private fun offsets(f: File, tail: Int) {
            if (!f.exists()) return
            DataOutputStream(File(f.path + ".at").outputStream().buffered(65536)).use { o ->
                val b = ByteArray(65536); var at = 0L; var start = true; var skip = 0
                f.inputStream().use { i -> while (true) { val n = i.read(b); if (n < 0) break
                    for (k in 0 until n) { if (skip > 0) { skip--; if (skip == 0) start = true } else { if (start) { o.writeInt((at + k).toInt()); start = false }; if (b[k] == 0.toByte()) skip = tail } }
                    at += n } }
            }
        }
        private fun tar(i: InputStream, take: (String, InputStream) -> Unit) {
            val d = DataInputStream(i.buffered(65536)); val h = ByteArray(512)
            while (true) {
                try { d.readFully(h) } catch (e: EOFException) { return }
                if (h[0] == 0.toByte()) return
                val name = String(h, 0, 100).substringBefore('\u0000'); val size = String(h, 124, 12).trim(' ', '\u0000').toLong(8)
                var left = size
                val part = object : InputStream() {
                    override fun read(): Int = if (left <= 0) -1 else { left--; d.read() }
                    override fun read(b: ByteArray, off: Int, len: Int): Int { if (left <= 0) return -1; val n = d.read(b, off, minOf(len.toLong(), left).toInt()); if (n > 0) left -= n; return n }
                }
                if (h[156] == '0'.code.toByte() || h[156] == 0.toByte()) take(File(name).name, part)
                while (left > 0) { val n = d.skip(left); if (n <= 0) { if (d.read() < 0) return; left-- } else left -= n }
                var pad = (512 - size % 512) % 512
                while (pad > 0) { val n = d.skip(pad); if (n <= 0) return; pad -= n }
            }
        }
    }
}
