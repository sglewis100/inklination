package org.inklination.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.Html
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.*
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.URL
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** A place other than BookOrbit that books can be added from, spoken to in OPDS. Its books go to one of BookOrbit's libraries. */
data class Catalog(val id: String, val name: String, val url: String, val user: String, val pass: String, val library: Int, val libraryName: String) {
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("url", url).put("user", user).put("pass", pass).put("library", library).put("libraryName", libraryName)
    val host: String get() = try { URL(url).host } catch (e: MalformedURLException) { url }

    companion object {
        fun all(): List<Catalog> = JSONArray(Prefs.catalogs).objects().map { Catalog(it.getString("id"), it.getString("name"), it.getString("url"), it.getString("user"), it.getString("pass"), it.getInt("library"), it.getString("libraryName")) }
        private fun save(l: List<Catalog>) { Prefs.catalogs = JSONArray(l.map { it.json() }).toString() }
        fun put(c: Catalog) { val l = all(); save(if (l.any { it.id == c.id }) l.map { if (it.id == c.id) c else it } else l + c) }
        fun remove(id: String) = save(all().filter { it.id != id })
    }
}

class CatFile(val format: String, val url: String, val name: String, val size: Long) {
    val said get() = listOf(name.ifEmpty { format.uppercase() }, size(size)).filter { it.isNotEmpty() }.joinToString(", ")
}
class CatBook(val id: String, val title: String, val authors: List<String>, val year: String, val language: String, val about: String, val cover: String?, val files: List<CatFile>, val more: List<CatNav>) {
    val author get() = authors.joinToString(", ")
    /** For the views that draw books. The number only picks a color and names the cover's file. */
    val face get() = Book(id.hashCode(), title, authors.ifEmpty { listOf("") }, null, null, 0, "", 0, cover?.let { "cat:$it" }, null)
}
class CatNav(val title: String, val about: String, val url: String)
/** One answer of a catalog. [items] holds books and links to more lists, in the catalog's own order. */
class Feed(val title: String, val items: List<Any>, val next: String?, val search: String?, val describes: String?) {
    /** The book this list is about, when it has only that one. */
    val only: CatBook? get() = if (next == null) items.singleOrNull() as? CatBook else null
}

/** Reads OPDS catalogs. Every call blocks. */
object Opds {
    private const val ATOM = "http://www.w3.org/2005/Atom"
    private const val MAX = 8 shl 20
    private val types = mapOf("application/epub+zip" to "epub", "application/kepub+zip" to "kepub", "application/x-kobo-epub+zip" to "kepub", "application/x-mobipocket-ebook" to "mobi",
        "application/vnd.amazon.ebook" to "azw3", "application/vnd.amazon.mobi8-ebook" to "azw3", "application/x-mobi8-ebook" to "azw3", "application/x-fictionbook+xml" to "fb2", "application/fb2" to "fb2",
        "application/x-fictionbook" to "fb2", "text/fb2+xml" to "fb2", "application/pdf" to "pdf", "application/vnd.comicbook+zip" to "cbz", "application/x-cbz" to "cbz", "text/plain" to "txt")
    private val order = listOf("epub", "kepub", "azw3", "mobi", "azw", "fb2", "cbz", "pdf", "txt")

    /** Accepts an address the way people type it. */
    fun normalize(raw: String): String {
        val s = raw.trim().let { if (it.isEmpty()) throw ApiError(0, "Enter the catalog's address first.") else if (it.startsWith("opds://")) "https://" + it.drop(7) else if ("://" in it) it else "https://$it" }
        val u = try { URL(s) } catch (e: MalformedURLException) { throw ApiError(0, "That is not a web address.") }
        if (u.protocol !in listOf("http", "https") || u.host.isNullOrEmpty()) throw ApiError(0, "That is not a web address.")
        return s
    }

    /** Servers without encryption that asked for the password in the open. */
    private val open = ConcurrentHashMap.newKeySet<String>()
    private fun port(u: URL) = if (u.port < 0) u.defaultPort else u.port
    /** The sign-in only goes to the catalog's own server, also when a link or a redirect leads elsewhere. */
    private fun home(c: Catalog, u: URL): Boolean {
        val own = URL(c.url)
        return u.host.equals(own.host, true) && (u.protocol == own.protocol && port(u) == port(own) || own.protocol == "http" && u.protocol == "https" && own.port < 0 && u.port < 0)
    }

    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    /** The answer to a server that asks for a digest sign-in, as Calibre's does on a home network. */
    private fun digest(ask: String, c: Catalog, u: URL): String? {
        val v = Regex("(\\w+)=(?:\"([^\"]*)\"|([^\\s,]+))").findAll(ask).associate { it.groupValues[1].lowercase() to it.groupValues[2].ifEmpty { it.groupValues[3] } }
        val realm = v["realm"] ?: return null; val nonce = v["nonce"] ?: return null
        if (v["algorithm"]?.equals("MD5", true) == false) return null
        val uri = u.file.ifEmpty { "/" }
        val one = md5("${c.user}:$realm:${c.pass}"); val two = md5("GET:$uri")
        val auth = v["qop"]?.split(',')?.any { it.trim() == "auth" } == true
        val mine = java.util.UUID.randomUUID().toString().take(8)
        val answer = if (auth) md5("$one:$nonce:00000001:$mine:auth:$two") else md5("$one:$nonce:$two")
        return "Digest username=\"${c.user}\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$uri\", response=\"$answer\"" + (if (auth) ", qop=auth, nc=00000001, cnonce=\"$mine\"" else "") + (v["opaque"]?.let { ", opaque=\"$it\"" } ?: "")
    }

    /** Opens [address] with the catalog's sign-in, following redirects itself. [line] is told of every connection, so that it can be cut. */
    fun open(c: Catalog, address: String, line: (HttpURLConnection) -> Unit = {}): HttpURLConnection {
        var u = try { URL(address) } catch (e: MalformedURLException) { throw ApiError(0, "The catalog sent an address that does not work.") }
        var auth: String? = null
        var moves = 0
        while (true) {
            if (u.protocol !in listOf("http", "https")) throw ApiError(0, "The catalog sent an address that does not work.")
            val own = c.user.isNotEmpty() && home(c, u)
            val h = u.openConnection() as HttpURLConnection
            h.connectTimeout = 15000; h.readTimeout = 45000; h.instanceFollowRedirects = false
            h.setRequestProperty("User-Agent", "Inklination")
            h.setRequestProperty("Accept", "application/atom+xml, application/xml;q=0.9, */*;q=0.8")
            // Without encryption a password is only sent in the open to a server that asked for it that way.
            val basic = "Basic " + Base64.encodeToString("${c.user}:${c.pass}".toByteArray(), Base64.NO_WRAP)
            if (own && auth == null && (u.protocol == "https" || u.authority in open)) auth = basic
            if (own) auth?.let { h.setRequestProperty("Authorization", it) }
            line(h)
            val code = try { h.responseCode } catch (e: javax.net.ssl.SSLException) { throw ApiError(0, "The catalog's security certificate was not accepted.") } catch (e: IOException) { throw ApiError(0, "Could not reach the catalog.") }
            if (code in 200..299) return h
            val ask = h.headerFields.entries.firstOrNull { it.key.equals("WWW-Authenticate", true) }?.value
            val to = h.getHeaderField("Location")
            h.disconnect()
            when {
                code in listOf(301, 302, 303, 307, 308) && to != null -> { if (++moves > 6) throw ApiError(code, "The catalog keeps sending this app elsewhere."); u = URL(u, to); auth = null }
                code == 401 && own && (auth == null || auth == basic) && ask?.any { it.startsWith("Digest", true) } == true -> auth = digest(ask.first { it.startsWith("Digest", true) }, c, u) ?: throw ApiError(401, "This app does not know the way this catalog signs people in.")
                code == 401 && own && auth == null -> { open.add(u.authority); auth = basic }
                code == 401 -> throw ApiError(401, if (c.user.isEmpty()) "This catalog needs a username and password." else "The catalog did not accept that username and password.")
                code == 403 -> throw ApiError(403, "The catalog does not allow this.")
                code == 404 -> throw ApiError(404, "The catalog has nothing at that address.")
                code == 429 -> throw ApiError(429, "The catalog asks for a pause. Wait a minute and try again.")
                else -> throw ApiError(code, "The catalog answered with error $code.")
            }
        }
    }

    private fun bytes(c: Catalog, address: String): Pair<ByteArray, URL> {
        val h = open(c, address)
        try {
            val o = ByteArrayOutputStream()
            h.inputStream.use { i -> val b = ByteArray(16384); while (true) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n); if (o.size() > MAX) throw ApiError(0, "That list is too large.") } }
            return o.toByteArray() to h.url
        } catch (e: ApiError) { throw e } catch (e: IOException) { throw ApiError(0, "The connection to the catalog was lost.") } finally { h.disconnect() }
    }

    fun feed(c: Catalog, address: String): Feed {
        val (b, u) = bytes(c, address)
        val start = String(b, 0, minOf(b.size, 400), Charsets.UTF_8).trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        if (start.startsWith("{")) throw ApiError(0, "This catalog uses OPDS 2, which this app cannot read. Many servers also offer an OPDS 1 address.")
        return try { parse(b, u) } catch (e: XmlPullParserException) { null } ?: throw ApiError(0, "That address is not an OPDS catalog. Such addresses often end in /opds.")
    }

    private fun parser(b: ByteArray): XmlPullParser = android.util.Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        // Lets names such as &nbsp; pass, which some catalogs use without declaring them.
        try { setFeature("http://xmlpull.org/v1/doc/features.html#relaxed", true) } catch (e: XmlPullParserException) { }
        setInput(ByteArrayInputStream(b), null)
    }

    /** All text inside the current element, with its paragraphs on lines of their own. */
    private fun XmlPullParser.words(): String {
        val s = StringBuilder(); val d = depth
        while (true) when (next()) {
            XmlPullParser.TEXT -> s.append(text)
            XmlPullParser.START_TAG -> if (name in BLOCKS) s.append("\u0001")
            XmlPullParser.END_TAG -> { if (depth == d) return s.toString(); if (name in BLOCKS) s.append("\u0001") }
            XmlPullParser.END_DOCUMENT -> return s.toString()
        }
    }
    private val BLOCKS = setOf("p", "div", "br", "li", "h1", "h2", "h3", "h4")
    private fun tidy(s: String): String {
        val t = if (Regex("<[a-zA-Z/][^>]*>").containsMatchIn(s)) Html.fromHtml(s, Html.FROM_HTML_MODE_COMPACT).toString().replace("\n", "\u0001") else s
        return t.split('\u0001').map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    }

    private class Link(val rel: String, val type: String, val href: String, val title: String, val size: Long)
    private fun XmlPullParser.link(u: URL): Link? {
        val href = getAttributeValue(null, "href") ?: return null
        val at = if (href.startsWith("data:")) return null else try { URL(u, href).toString() } catch (e: MalformedURLException) { return null }
        return Link(getAttributeValue(null, "rel") ?: "", (getAttributeValue(null, "type") ?: "").lowercase(), at, getAttributeValue(null, "title") ?: "", getAttributeValue(null, "length")?.toLongOrNull() ?: 0L)
    }

    private fun parse(b: ByteArray, u: URL): Feed? {
        val p = parser(b)
        var title = ""; var next: String? = null; var search: String? = null; var describes: String? = null
        val items = ArrayList<Any>()
        var root = false
        while (true) {
            val e = p.next()
            if (e == XmlPullParser.END_DOCUMENT) break
            if (e != XmlPullParser.START_TAG) continue
            if (!root) { if (p.namespace != ATOM || p.name != "feed" && p.name != "entry") return null; root = true; if (p.name == "feed") continue }
            if (p.namespace == ATOM && p.name == "entry") entry(p, u)?.let { items.add(it) }
            else if (p.namespace == ATOM && p.name == "title" && p.depth == 2) title = tidy(p.words())
            else if (p.namespace == ATOM && p.name == "link") p.link(u)?.let { l ->
                if (l.rel == "next") next = l.href
                if (l.rel == "search") { if ("opensearchdescription" in l.type) describes = l.href else if ("atom+xml" in l.type || l.type.isEmpty()) search = l.href }
            } else if (p.depth > 1) p.skip()
        }
        return Feed(title, joined(items), next, search, describes)
    }
    private fun XmlPullParser.skip() { val d = depth; while (true) { val e = next(); if (e == XmlPullParser.END_TAG && depth == d || e == XmlPullParser.END_DOCUMENT) return } }

    private fun entry(p: XmlPullParser, u: URL): Any? {
        val d = p.depth
        var id = ""; var title = ""; var text = ""; var year = ""; var language = ""
        val authors = ArrayList<String>(); val links = ArrayList<Link>()
        while (true) {
            val e = p.next()
            if (e == XmlPullParser.END_TAG && p.depth == d || e == XmlPullParser.END_DOCUMENT) break
            if (e != XmlPullParser.START_TAG) continue
            when (p.name) {
                "id" -> id = p.words().trim()
                "title" -> title = tidy(p.words())
                "content", "summary" -> { val t = tidy(p.words()); if (t.length > text.length) text = t }
                "author" -> { }
                "name" -> authors.add(tidy(p.words()))
                "language" -> language = p.words().trim()
                "issued", "date" -> Regex("\\b\\d{4}\\b").find(p.words())?.let { year = it.value }
                "link" -> p.link(u)?.let { links.add(it) }
                "contributor", "source" -> p.skip()
            }
        }
        if (title.isEmpty()) title = "Untitled"
        val files = links.filter { it.rel == "http://opds-spec.org/acquisition" || it.rel == "http://opds-spec.org/acquisition/open-access" }.mapNotNull { l ->
            val f = types[l.type.substringBefore(';').trim()] ?: l.href.substringBefore('?').substringAfterLast('.').lowercase().takeIf { it in order } ?: return@mapNotNull null
            CatFile(f, l.href, l.title, l.size) }
        val lists = links.filter { "atom+xml" in it.type && "type=entry" !in it.type && it.rel !in listOf("self", "alternate") }
        if (links.any { it.rel.startsWith("http://opds-spec.org/acquisition") }) {
            val about = text.split('\n').firstOrNull { it.startsWith("Summary:") }?.removePrefix("Summary:")?.trim() ?: text
            val cover = (links.firstOrNull { it.rel == "http://opds-spec.org/image/thumbnail" || it.rel == "http://opds-spec.org/thumbnail" } ?: links.firstOrNull { it.rel == "http://opds-spec.org/image" || it.rel == "http://opds-spec.org/cover" })?.href
            val said = if (language.isEmpty() || language == "und") "" else Locale.forLanguageTag(language.replace('_', '-')).getDisplayLanguage(Locale.ENGLISH)
            return CatBook(id.ifEmpty { files.firstOrNull()?.url ?: title }, title, authors.filter { it.isNotEmpty() }.map(::straight), year, said, about, cover, sorted(files), lists.filter { it.title.isNotEmpty() }.map { CatNav(it.title.trimEnd('…', ' '), "", it.href) })
        }
        val to = lists.firstOrNull() ?: links.firstOrNull { it.type.isEmpty() && it.rel in listOf("", "subsection") } ?: return null
        return CatNav(title, text.lines().first(), to.href)
    }

    /** "Austen, Jane" the way it is said. */
    private fun straight(s: String): String { val p = s.split(", "); return if (p.size == 2 && ' ' !in p[0].trim() || p.size == 2 && p[1].length in 2..30 && !p[1].contains(Regex("\\b(Jr|Sr|Inc|Ltd)\\b"))) "${p[1]} ${p[0]}".trim() else s }
    private fun sorted(l: List<CatFile>) = l.distinctBy { it.url }.sortedWith(compareBy({ order.indexOf(it.format) }, { "no images" in it.name.lowercase() }))
    /** Some catalogs list one book once for every edition of its files, right after each other. */
    private fun joined(l: List<Any>): List<Any> {
        val out = ArrayList<Any>()
        for (x in l) {
            val y = out.lastOrNull()
            if (x is CatBook && y is CatBook && x.title == y.title && x.authors == y.authors && x.files.none { f -> y.files.any { it.url == f.url } })
                out[out.size - 1] = CatBook(y.id, y.title, y.authors, y.year.ifEmpty { x.year }, y.language, if (x.about.length > y.about.length) x.about else y.about, y.cover ?: x.cover, sorted(y.files + x.files), (y.more + x.more).distinctBy { it.url })
            else out.add(x)
        }
        return out
    }

    /** The address that searches for [q], or null when the catalog's own directions for it do not work. */
    fun search(c: Catalog, f: Feed, q: String): String? {
        val plan = f.search ?: f.describes?.let { d ->
            try {
                val (b, u) = bytes(c, d)
                val p = parser(b); var best: String? = null
                while (true) {
                    val e = p.next(); if (e == XmlPullParser.END_DOCUMENT) break
                    if (e == XmlPullParser.START_TAG && p.name == "Url" && "atom+xml" in (p.getAttributeValue(null, "type") ?: "")) {
                        val t = p.getAttributeValue(null, "template") ?: continue
                        // The marks for the words are not allowed in an address, so they are kept out of its way.
                        best = URL(u, t.replace("{", "%7B").replace("}", "%7D")).toString().replace("%7B", "{").replace("%7D", "}")
                        if ("acquisition" in p.getAttributeValue(null, "type")) break
                    }
                }
                best
            } catch (e: XmlPullParserException) { null } catch (e: IOException) { null }
        }
        if (plan != null && "{searchTerms}" in plan) return plan.replace("{searchTerms}", Api.enc(q)).replace(Regex("\\{[^}]*\\}"), "")
        // Project Gutenberg's directions lead nowhere, but its search does work.
        if (URL(c.url).host.removePrefix("www.").equals("gutenberg.org", true)) return "https://www.gutenberg.org/ebooks/search.opds/?query=" + Api.enc(q)
        return null
    }

    /** A cover, with the sign-in of the catalog it belongs to. */
    fun image(address: String, to: File) {
        val u = URL(address)
        val c = Catalog.all().firstOrNull { home(it, u) } ?: Catalog("", "", address, "", "", 0, "")
        val h = open(c, address)
        val part = File(to.path + ".part")
        try {
            h.inputStream.use { i -> part.outputStream().use { o -> val b = ByteArray(16384); var n = 0; while (true) { val k = i.read(b); if (k < 0) break; n += k; if (n > MAX) throw IOException("too large"); o.write(b, 0, k) } } }
            if (!part.renameTo(to)) throw IOException("cannot save")
        } finally { part.delete(); h.disconnect() }
    }
}

/** Tells whether a book is already in BookOrbit, by its title and author. */
object Owned {
    private val known = ConcurrentHashMap<String, List<Book>>()
    private fun plain(s: String) = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace(Regex("['\u2019]"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().replace(Regex("^(the|a|an) "), "")
    private fun short(s: String) = s.split(':', ';', '(').first().trim().ifEmpty { s }
    private fun titles(a: String, b: String) = plain(a).isNotEmpty() && (plain(a) == plain(b) || plain(short(a)) == plain(b) || plain(a) == plain(short(b)))
    private fun people(a: List<String>, b: List<String>): Boolean {
        fun words(l: List<String>) = l.flatMap { plain(it).split(' ') }.filter { it.length > 2 && it.toIntOrNull() == null }.toSet()
        val x = words(a); val y = words(b)
        return x.any { it in y }
    }
    private fun key(t: String, a: List<String>) = Api.server + "\n" + plain(t) + "\n" + plain(a.joinToString(" "))
    /** The book if that is known already; [asked] tells whether it was looked for. */
    fun seen(title: String, authors: List<String>): Book? = known[key(title, authors)]?.firstOrNull()
    fun asked(title: String, authors: List<String>) = known.containsKey(key(title, authors))
    fun note(title: String, authors: List<String>, b: Book) { known[key(title, authors)] = listOf(b) }
    /** Blocks. */
    fun find(title: String, authors: List<String>): Book? {
        seen(title, authors)?.let { return it }
        val (path, q) = Shelf("Search", "search", value = short(title)).request(0, 12, null, 0)
        val b = Book.cards(JSONObject(Api.post(path, q)).getJSONArray("items")).firstOrNull { titles(it.title, title) && people(it.authors, authors) }
        known[key(title, authors)] = listOfNotNull(b)
        return b
    }
    /** Books that were not there may have been added since. */
    fun forget() { known.entries.removeAll { it.value.isEmpty() } }
}

class Library(val id: Int, val name: String)

/**
 * Brings a catalog's book to this tablet by way of BookOrbit: it is downloaded, added to a library there, and then BookOrbit's own
 * copy is fetched, so that reading it is tracked like any other book. One at a time, also while other screens are open.
 */
object Adding {
    enum class Step { GET, SEND, FETCH, DONE }
    class Job(val catalog: Catalog?, val title: String, val authors: List<String>, val key: String, val file: CatFile, val library: Library, val again: Boolean) {
        @Volatile var step = Step.GET
        @Volatile var part = 0f
        @Volatile var error: String? = null
        @Volatile var running = false
        @Volatile var stop = false
        @Volatile var line: HttpURLConnection? = null
        /** The catalog's file, while it is on this tablet. */
        @Volatile var here: File? = null
        /** The number BookOrbit gave the book. */
        @Volatile var made = 0
        @Volatile var book: Book? = null
        /** The number of the copy that was read without BookOrbit, or 0. */
        var untracked = 0
        /** A failure that another library or format may get around. */
        val refused get() = error != null && step == Step.SEND
    }

    private val pool = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val jobs = ConcurrentHashMap<String, Job>()
    var changed: (() -> Unit)? = null
    private fun tell() { main.post { changed?.invoke() } }

    fun of(key: String): Job? = jobs[key]
    fun active(): List<Job> = jobs.values.filter { it.error == null && it.step != Step.DONE }
    /** Files of books that were being added when the app last stopped. */
    fun tidy() { if (jobs.isEmpty()) Prefs.dir("adding").listFiles()?.forEach { it.delete() } }

    fun libraries(): List<Library> = JSONArray(Api.fetch("/libraries")).objects().map { Library(it.getInt("id"), it.getString("name")) }

    private fun name(j: Job): String {
        fun clean(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().trim('.').take(90)
        return listOf(clean(j.title), clean(j.authors.firstOrNull() ?: "")).filter { it.isNotEmpty() }.joinToString(" - ").ifEmpty { "Book" } + (if (j.again) " (2)" else "") + "." + j.file.format
    }

    fun start(c: Context, catalog: Catalog, b: CatBook, f: CatFile, l: Library, again: Boolean): Job {
        jobs[b.id]?.let { if (it.error == null && it.step != Step.DONE) return it }
        return go(c, Job(catalog, b.title, b.authors, b.id, f, l, again))
    }
    /** Goes on from the step that failed. [to] is another library to try. */
    fun retry(c: Context, j: Job, to: Library = j.library): Job = go(c, Job(j.catalog, j.title, j.authors, j.key, j.file, to, j.again).also { n ->
        n.untracked = j.untracked; n.made = j.made; n.here = j.here?.takeIf { it.exists() }
        n.step = if (n.made != 0) Step.FETCH else if (n.here != null) Step.SEND else Step.GET })
    /** Sends a book that was read without BookOrbit there after all. */
    fun send(c: Context, b: Book, l: Library): Job {
        val f = Local.file(b.id)!!
        return go(c, Job(null, b.title, b.authors, "own:${b.id}", CatFile(b.format, "", "", f.length()), l, false).also { it.here = f; it.untracked = b.id; it.step = Step.SEND })
    }

    fun cancel(j: Job) { j.stop = true; val h = j.line; Thread { h?.disconnect() }.start() }

    private fun go(c: Context, j: Job): Job {
        val app = c.applicationContext
        jobs[j.key] = j
        tell()
        pool.execute {
            j.running = true
            tell()
            try {
                if (j.stop) throw IOException("stopped")
                if (j.step == Step.GET) { get(app, j); j.step = Step.SEND; j.part = 0f; tell() }
                if (j.step == Step.SEND) { send(app, j); j.step = Step.FETCH; j.part = 0f; tell() }
                if (j.step == Step.FETCH) { fetch(app, j); j.step = Step.DONE }
            } catch (e: Exception) {
                android.util.Log.w("Inklination", "not added at ${j.step}: ${e.javaClass.simpleName}")
                if (j.stop) { jobs.remove(j.key, j); if (j.untracked == 0) j.here?.delete() }
                else j.error = if (e is ApiError) e.message else if (e is IOException) "The connection was lost." else "The server sent an answer this app does not understand."
            }
            j.running = false; j.line = null
            tell()
        }
        return j
    }

    private fun step(j: Job): (Float) -> Unit { var shown = 0f; return { p -> if (j.stop) throw IOException("stopped"); j.part = p; if (p - shown >= .2f) { shown = p; tell() } } }

    private fun get(c: Context, j: Job) {
        if (!Prefs.mobileDown && Net.mobile(c)) throw ApiError(0, Downloads.NO_MOBILE)
        val f = File(Prefs.dir("adding"), Api.sha(j.key).take(24) + "." + j.file.format)
        val part = File(f.path + ".part")
        val at = step(j)
        val h = Opds.open(j.catalog!!, j.file.url) { j.line = it; if (j.stop) throw IOException("stopped") }
        try {
            val total = h.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
            val all = if (total > 0) total else j.file.size
            var got = 0L
            h.inputStream.use { i -> part.outputStream().use { o -> val b = ByteArray(65536); while (true) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n); got += n; at(if (all > 0) (got.toFloat() / all).coerceAtMost(1f) else 0f) } } }
            if (total >= 0 && h.contentEncoding == null && got != total) throw ApiError(0, "The download stopped early.")
            if (!right(part, j.file.format)) throw ApiError(0, "The catalog sent something else instead of the book.")
            f.delete()
            if (!part.renameTo(f)) throw ApiError(0, "The file could not be saved.")
            j.here = f
        } finally { part.delete(); h.disconnect() }
    }

    /** Whether a file looks like what it should be, and not like a web page that asks for a sign-in. */
    private fun right(f: File, format: String): Boolean {
        val b = ByteArray(512); val n = f.inputStream().use { it.read(b) }
        if (n <= 0) return false
        val s = String(b, 0, n, Charsets.ISO_8859_1)
        return when (format) {
            "epub", "kepub", "cbz" -> s.startsWith("PK")
            "pdf" -> "%PDF" in s
            "mobi", "azw3", "azw" -> n > 68 && s.substring(60, 68).let { it == "BOOKMOBI" || it == "TEXtREAd" }
            else -> !s.trimStart().startsWith("<!DOCTYPE html", true) && !s.trimStart().startsWith("<html", true)
        }
    }

    private fun send(c: Context, j: Job) {
        if (!Prefs.mobileUp && Net.mobile(c)) throw ApiError(0, "Not on Wi-Fi. Uploads over mobile data are off in Settings.")
        val f = j.here ?: throw ApiError(0, "The file is not on this tablet any more.")
        // An expired session is renewed before the file is on its way.
        if (libraries().none { it.id == j.library.id }) throw ApiError(0, "BookOrbit has no library \u201c${j.library.name}\u201d that you can use.")
        val o = try { Api.add(j.library.id, name(j), f, { j.line = it; if (j.stop) throw IOException("stopped") }, step(j)) } catch (e: ApiError) {
            throw if (e.code == 403) ApiError(403, "Your account may not add books to ${j.library.name}.") else e }
        j.made = o.getInt("bookId")
    }

    private fun fetch(c: Context, j: Job) {
        if (!Prefs.mobileDown && Net.mobile(c)) throw ApiError(0, Downloads.NO_MOBILE)
        // BookOrbit reads the title and cover from the file after it has taken it, which takes a moment.
        var o = JSONObject(Api.get("/books/${j.made}"))
        for (i in 0 until 8) { if (!o.isNull("title") && !o.isNull("coverSource")) break; Thread.sleep(1500); o = JSONObject(Api.get("/books/${j.made}")) }
        if (o.isNull("title") || o.optString("title").isBlank()) o.put("title", j.title)
        if ((o.optJSONArray("authors")?.length() ?: 0) == 0) o.put("authors", JSONArray(j.authors.map { JSONObject().put("name", it) }))
        val b = Book.detail(o)
        if (b.fileId == 0) throw ApiError(0, "BookOrbit has the book, but no file of it that this app can open.")
        val to = Local.place(b)
        Api.download("/books/files/${b.fileId}/download", to, step(j))
        Local.add(b, to)
        j.book = b
        Owned.note(j.title, j.authors, b)
        // The reader has that copy open: its record is moved once the book is closed.
        while (j.untracked != 0 && ReaderActivity.reading == j.untracked) Thread.sleep(1000)
        if (j.untracked != 0) { Journal.move(j.untracked, b.id); if (Prefs.lastOpened == j.untracked) Prefs.lastOpened = b.id; Local.remove(j.untracked); Sync.book(b.id) } else j.here?.delete()
        j.here = null
    }

    /** Keeps the catalog's file as a book that BookOrbit knows nothing about. Such books have numbers below zero. */
    fun untracked(j: Job): Book? {
        Local.book(j.untracked)?.let { return it }
        val from = j.here?.takeIf { it.exists() } ?: return null
        val b = Book((Local.all().minOfOrNull { it.id } ?: 0).coerceAtMost(0) - 1, j.title, j.authors, null, null, 0, j.file.format, from.length(), null, null)
        val to = Local.place(b)
        try { from.copyTo(to, true) } catch (e: IOException) { to.delete(); return null }
        from.delete()
        Local.add(b, to)
        j.untracked = b.id; j.here = to
        return b
    }
}
