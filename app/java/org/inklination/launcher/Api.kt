package org.inklination.launcher

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.*

class ApiError(val code: Int, message: String) : IOException(message)

/** Client for a BookOrbit server. Every call blocks, so use it off the main thread. */
object Api {
    private const val JSON = "application/json"
    private val sp get() = Prefs.sp
    val server: String get() = sp.getString("server", "") ?: ""
    val user: String get() = sp.getString("user", "") ?: ""
    val signedIn: Boolean get() = server.isNotEmpty() && (sp.contains("refresh") || sp.contains("apiKey"))

    /** Accepts what people type: no scheme, a trailing slash, or the API path itself. */
    fun normalize(raw: String): String {
        var s = raw.trim().trimEnd('/')
        if (s.isEmpty()) throw ApiError(0, "Enter the server address first.")
        if (!s.contains("://")) s = "https://$s"
        s = s.removeSuffix("/api/v1")
        val u = try { URL(s) } catch (e: Exception) { throw ApiError(0, "That is not a web address.") }
        if (u.protocol !in listOf("http", "https") || u.host.isNullOrEmpty()) throw ApiError(0, "That is not a web address.")
        return s
    }

    private fun open(base: String, path: String, method: String, headers: Map<String, String>): HttpURLConnection {
        val c = URL("$base/api/v1$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 15000
        c.readTimeout = 45000
        // A redirect could carry the sign-in to another host, so it is reported instead of followed.
        c.instanceFollowRedirects = false
        c.setRequestProperty("Accept", JSON)
        for ((k, v) in headers) c.setRequestProperty(k, v)
        return c
    }

    private fun check(c: HttpURLConnection): HttpURLConnection {
        val code = try { c.responseCode } catch (e: javax.net.ssl.SSLException) {
            throw ApiError(0, "The server's security certificate was not accepted.")
        } catch (e: IOException) { throw ApiError(0, "Could not reach the server.") }
        if (code in 200..299) return c
        val body = c.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        val said = try { JSONObject(body).let { o -> o.optJSONArray("message")?.optString(0) ?: o.optString("message") } } catch (e: JSONException) { "" }
        c.disconnect()
        throw ApiError(code, when {
            code in 300..399 -> "The server redirects to ${c.getHeaderField("Location") ?: "another address"}. Enter that address instead."
            code == 403 && c.url.path.contains("/book-requests") -> "Your BookOrbit account may not request books. Whoever runs the server can allow it."
            said == "Password change required" -> "Change your password in BookOrbit on the web first."
            code == 429 -> "Too many tries. Wait a minute and try again."
            code >= 500 -> "The server had a problem (error $code)."
            said.isNotEmpty() -> said
            else -> "The server answered with error $code."
        })
    }

    private fun raw(base: String, method: String, path: String, body: String?, headers: Map<String, String> = emptyMap()): String {
        val c = open(base, path, method, headers)
        try {
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", JSON)
                try { c.outputStream.use { it.write(body.toByteArray()) } }
                catch (e: javax.net.ssl.SSLException) { throw ApiError(0, "The server's security certificate was not accepted.") }
                catch (e: IOException) { throw ApiError(0, "Could not reach the server.") }
            }
            return check(c).inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally { c.disconnect() }
    }

    // Sign-in ---------------------------------------------------------------------------------

    /** Checks that a BookOrbit server answers at [address] and returns the address to keep. */
    fun test(address: String): String {
        val base = normalize(address)
        val o = try { JSONObject(raw(base, "GET", "/auth/login-options", null)) } catch (e: JSONException) { null }
        if (o == null || !o.has("passwordLoginEnabled")) throw ApiError(0, "That address is not a BookOrbit server.")
        return base
    }

    fun signIn(address: String, name: String, password: String) {
        val base = test(address)
        val o = try {
            JSONObject(raw(base, "POST", "/auth/login", JSONObject().put("username", name).put("password", password)
                .put("clientKind", "native").put("deviceLabel", android.os.Build.MODEL.take(80) + " Inklination").toString()))
        } catch (e: ApiError) {
            throw if (e.code == 401) ApiError(401, "That username and password were not accepted.") else e
        }
        forgetAccount()
        sp.edit().putString("server", base).putString("user", o.optJSONObject("user")?.optString("username", name) ?: name)
            .putString("access", o.getString("accessToken")).putString("refresh", o.getString("refreshToken")).commit()
    }

    fun signInWithKey(address: String, key: String) {
        val base = test(address)
        val me = try { JSONObject(raw(base, "GET", "/auth/me", null, mapOf("X-Api-Key" to key.trim()))) } catch (e: ApiError) {
            throw if (e.code == 401) ApiError(401, "That API key was not accepted.") else e
        }
        forgetAccount()
        sp.edit().putString("server", base).putString("user", me.optString("username")).putString("apiKey", key.trim()).commit()
    }

    fun signOut() {
        val refresh = sp.getString("refresh", null)
        val base = server
        forgetAccount()
        if (refresh != null) try { raw(base, "POST", "/auth/logout", JSONObject().put("refreshToken", refresh).toString()) } catch (e: IOException) { }
    }

    private fun forgetAccount() {
        sp.edit().remove("access").remove("refresh").remove("apiKey").remove("user").remove("koUser").remove("koPass").remove("koKey").commit()
        Prefs.dir("responses").listFiles()?.forEach { it.delete() }
        accountFile.delete()
    }

    private val lock = Any()

    private fun authHeaders(): Map<String, String> {
        sp.getString("apiKey", null)?.let { return mapOf("X-Api-Key" to it) }
        return mapOf("Authorization" to "Bearer " + (sp.getString("access", "") ?: ""))
    }

    /** Swaps an expired session for a new one. Refresh tokens work once, so only one thread may do it. */
    private fun renew(used: String?) = synchronized(lock) {
        if (sp.getString("access", null) != used) return@synchronized
        val refresh = sp.getString("refresh", null) ?: throw ApiError(401, "Sign in to BookOrbit again.")
        try {
            val o = JSONObject(raw(server, "POST", "/auth/refresh", JSONObject().put("refreshToken", refresh).toString()))
            sp.edit().putString("access", o.getString("accessToken")).putString("refresh", o.getString("refreshToken")).commit()
        } catch (e: ApiError) {
            if (e.code == 401) { sp.edit().remove("access").remove("refresh").commit(); throw ApiError(401, "Sign in to BookOrbit again.") }
            throw e
        }
    }

    private fun <T> authed(run: (Map<String, String>) -> T): T {
        if (!signedIn) throw ApiError(401, "Sign in to your BookOrbit server first.")
        val used = sp.getString("access", null)
        return try { run(authHeaders()) } catch (e: ApiError) {
            if (e.code != 401 || sp.contains("apiKey")) throw e
            renew(used)
            run(authHeaders())
        }
    }

    // Requests --------------------------------------------------------------------------------

    fun get(path: String): String = authed { raw(server, "GET", path, null, it) }
    fun post(path: String, body: JSONObject): String = authed { raw(server, "POST", path, body.toString(), it) }

    private fun cacheFile(path: String, body: JSONObject?) = File(Prefs.dir("responses"), sha(path + (body ?: "")))
    /** The last answer to the same request, for drawing at once and for reading offline. */
    fun cached(path: String, body: JSONObject? = null): String? = cacheFile(path, body).takeIf { it.exists() }?.readText()
    fun fetch(path: String, body: JSONObject? = null): String {
        val r = if (body == null) get(path) else post(path, body)
        cacheFile(path, body).writeText(r)
        return r
    }

    /** Reads a stream of results as they arrive, until it ends or [use] has had enough. Named events are only progress. */
    fun events(path: String, use: (JSONObject) -> Boolean) = authed { h ->
        val c = open(server, path, "GET", h + ("Accept" to "text/event-stream"))
        try {
            val end = System.currentTimeMillis() + 60_000
            check(c).inputStream.bufferedReader().use { r ->
                var named = false
                val data = StringBuilder()
                while (System.currentTimeMillis() < end) {
                    val l = r.readLine() ?: break
                    if (l.startsWith("event:")) named = l.substring(6).trim() != "message"
                    else if (l.startsWith("data:")) data.append(l.substring(5).trim())
                    else if (l.isEmpty()) {
                        val more = if (named || data.isEmpty()) true else use(JSONObject(data.toString()))
                        named = false; data.clear()
                        if (!more) break
                    }
                }
            }
        } finally { c.disconnect() }
    }

    fun download(path: String, to: File, progress: (Float) -> Unit = {}) = authed { h ->
        val c = open(server, path, "GET", h)
        val part = File(to.path + ".part")
        try {
            check(c)
            val total = c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
            var got = 0L
            c.inputStream.use { i -> FileOutputStream(part).use { o ->
                val b = ByteArray(65536)
                while (true) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n); got += n; if (total > 0) progress(got.toFloat() / total) }
            } }
            if (total in 0..Long.MAX_VALUE && got != total) throw ApiError(0, "The download stopped early.")
            if (to.exists()) to.delete()
            if (!part.renameTo(to)) throw ApiError(0, "Could not save the file.")
        } finally { part.delete(); c.disconnect() }
    }

    fun upload(name: String, type: String, open: () -> InputStream) = authed { h ->
        val edge = "bookorbit" + UUID.randomUUID().toString().replace("-", "")
        val c = open(server, "/book-dock/upload", "POST", h)
        try {
            c.doOutput = true
            c.setChunkedStreamingMode(65536)
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$edge")
            val safe = name.replace("\"", "'").replace("\r", " ").replace("\n", " ")
            c.outputStream.use { o ->
                o.write("--$edge\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$safe\"\r\nContent-Type: $type\r\n\r\n".toByteArray())
                open().use { it.copyTo(o, 65536) }
                o.write("\r\n--$edge--\r\n".toByteArray())
            }
            check(c)
            Unit
        } finally { c.disconnect() }
    }

    // KOReader sync ---------------------------------------------------------------------------

    /** Read by the bundled KOReader plugin at startup, so signing in here also signs KOReader in. */
    val accountFile: File get() = File(Prefs.shared("koreader"), "bookorbit_provision.lua")
    val koreaderReady: Boolean get() = accountFile.exists()

    enum class Sync { READY, NEEDS_PASSWORD, OFF, NOT_ALLOWED }

    /**
     * Signs KOReader in with what the person has already signed in with. BookOrbit gives a signed-in account the key of
     * its own KOReader login, inside the plugin download it offers. Only when it cannot is a password asked for.
     */
    fun setUpSync(): Sync {
        val key = sp.getString("koKey", null) ?: sp.getString("koPass", null)?.let { md5(it) }
        val name = sp.getString("koUser", null)
        if (koreaderReady && key != null && name != null) {
            // The password may have been replaced elsewhere since.
            try { tryKey(name, key); saveSync(name, key); return Sync.READY } catch (e: ApiError) { if (e.code != 401 && e.code != 403) throw e }
        }
        return try {
            val now = get("/koreader/credentials").trim()
            if (now.startsWith("{")) {
                val o = JSONObject(now)
                val login = o.getString("username")
                sp.edit().putString("koUser", login).commit()
                if (!o.optBoolean("syncEnabled", true)) return Sync.OFF
                val given = givenKey() ?: return Sync.NEEDS_PASSWORD
                try { tryKey(login, given) } catch (e: ApiError) { if (e.code == 401) return Sync.NEEDS_PASSWORD else throw e }
                saveSync(login, given)
                return Sync.READY
            }
            val password = newPassword()
            val base = user.ifEmpty { "reader" }.padEnd(3, '_').take(80)
            var login = base
            try { post("/koreader/credentials", JSONObject().put("username", login).put("password", password)) } catch (e: ApiError) {
                if (e.code != 409) throw e
                login = base + "-" + password.take(6)
                post("/koreader/credentials", JSONObject().put("username", login).put("password", password))
            }
            saveSync(login, md5(password), password)
            Sync.READY
        } catch (e: ApiError) { if (e.code == 403) Sync.NOT_ALLOWED else throw e }
    }

    /** The key in BookOrbit's ready-made plugin download, or null when this server or account has none to give. */
    private fun givenKey(): String? = try {
        authed { h ->
            val c = open(server, "/koreader/plugin-package?origin=" + enc(server), "GET", h)
            try {
                java.util.zip.ZipInputStream(check(c).inputStream.buffered()).use { z ->
                    generateSequence { z.nextEntry }.firstOrNull { it.name.endsWith("/bookorbit_provision.lua") }
                        ?.let { Regex("userkey\\s*=\\s*[\"']([0-9a-fA-F]{32})[\"']").find(z.readBytes().toString(Charsets.UTF_8))?.groupValues?.get(1) }
                }
            } finally { c.disconnect() }
        }
    } catch (e: ApiError) { if (e.code == 0) throw e else null }

    private fun tryKey(name: String, key: String) { raw(server, "GET", "/koreader/users/auth", null, mapOf("x-auth-user" to name, "x-auth-key" to key)) }

    fun connectSync(password: String) {
        if (password.isEmpty()) throw ApiError(0, "Enter the KOReader password first.")
        val name = sp.getString("koUser", null) ?: throw ApiError(0, "Sign in again first.")
        try { tryKey(name, md5(password)) } catch (e: ApiError) {
            throw when (e.code) {
                401 -> ApiError(401, "That KOReader password was not accepted.")
                429 -> ApiError(429, "Too many tries. Wait a few minutes, then try again.")
                else -> e
            }
        }
        saveSync(name, md5(password), password)
    }

    /** For when nobody knows the KOReader password any more. Other readers using it must be given the new one. */
    fun replaceSyncPassword() {
        val name = sp.getString("koUser", null) ?: throw ApiError(0, "Sign in again first.")
        val password = newPassword()
        authed { raw(server, "PATCH", "/koreader/credentials", JSONObject().put("password", password).toString(), it) }
        saveSync(name, md5(password), password)
    }

    /** Short enough to type on another tablet; without letters and digits that look alike. */
    private fun newPassword(): String {
        val from = "abcdefghjkmnpqrstuvwxyz23456789"
        val r = SecureRandom()
        return (1..3).joinToString("-") { (1..4).map { from[r.nextInt(from.length)] }.joinToString("") }
    }

    /** The [password] is kept only when it is known, to show it for use in KOReader elsewhere. */
    private fun saveSync(name: String, key: String, password: String? = null) {
        val same = koreaderReady && sp.getString("koUser", null) == name && sp.getString("koKey", null) == key
        val shown = password ?: sp.getString("koPass", null)?.takeIf { md5(it) == key }
        sp.edit().putString("koUser", name).putString("koKey", key).putString("koPass", shown).commit()
        if (same) return
        accountFile.writeText("return { server_url = ${lua(server)}, username = ${lua(name)}, userkey = ${lua(key)}, generated_at = ${System.currentTimeMillis()} }\n")
    }

    /** A Lua string holding exactly [s]: anything but plain letters and digits is written as its byte. */
    private fun lua(s: String) = "\"" + s.toByteArray().joinToString("") { b ->
        val c = b.toInt() and 0xFF
        if (c.toChar().let { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }) c.toChar().toString() else "\\%03d".format(c)
    } + "\""

    private fun hex(algorithm: String, s: String) = MessageDigest.getInstance(algorithm).digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    fun md5(s: String) = hex("MD5", s)
    fun sha(s: String) = hex("SHA-256", s)
    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}

/** Whether the tablet is on a phone network now. Holds behind a VPN too, which reports what it runs over. */
object Net {
    fun mobile(c: android.content.Context): Boolean {
        val m = c.getSystemService(android.net.ConnectivityManager::class.java)
        val n = m.getNetworkCapabilities(m.activeNetwork) ?: return false
        return n.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
    }
}

// Books ---------------------------------------------------------------------------------------

data class Book(val id: Int, val title: String, val authors: List<String>, val progress: Float?, val status: String?, val fileId: Int,
                val format: String, val size: Long, val cover: String?, val series: String?) {
    val author get() = authors.firstOrNull() ?: "Unknown author"
    val finished get() = status == "read" || status == "skimmed"

    fun json(): JSONObject = JSONObject().put("id", id).put("title", title).put("authors", JSONArray(authors)).put("progress", progress ?: JSONObject.NULL)
        .put("status", status ?: JSONObject.NULL).put("fileId", fileId).put("format", format).put("size", size)
        .put("cover", cover ?: JSONObject.NULL).put("series", series ?: JSONObject.NULL)

    companion object {
        /** Formats KOReader opens, most comfortable first. */
        private val FORMATS = listOf("epub", "kepub", "azw3", "mobi", "azw", "fb2", "cbz", "cbr", "pdf", "djvu", "docx", "rtf", "txt", "html")

        private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k).ifEmpty { null }

        fun saved(o: JSONObject) = Book(o.getInt("id"), o.getString("title"), o.getJSONArray("authors").strings(),
            if (o.isNull("progress")) null else o.getDouble("progress").toFloat(), o.str("status"), o.getInt("fileId"), o.getString("format"),
            o.getLong("size"), o.str("cover"), o.str("series"))

        fun card(o: JSONObject): Book {
            val files = o.optJSONArray("files") ?: JSONArray()
            val all = List(files.length()) { files.getJSONObject(it) }.filter { it.optString("format").lowercase() in FORMATS }
            val f = all.firstOrNull { it.optString("role") == "primary" } ?: all.minByOrNull { FORMATS.indexOf(it.optString("format").lowercase()) }
            return Book(o.getInt("id"), o.str("title") ?: "Untitled", o.optJSONArray("authors")?.strings() ?: emptyList(),
                if (o.isNull("readingProgress")) null else (o.getDouble("readingProgress") / 100).toFloat(),
                o.optJSONObject("readStatus")?.str("status"), f?.optInt("id") ?: 0, f?.optString("format")?.lowercase() ?: "",
                f?.optLong("sizeBytes") ?: 0L, if (o.optBoolean("hasCover")) o.str("coverVersion") ?: "1" else null, o.str("seriesName"))
        }

        /** From a book's own page, which names some things differently from a list. */
        fun detail(o: JSONObject): Book = card(JSONObject(o.toString()).put("authors", JSONArray((o.optJSONArray("authors")?.objects() ?: emptyList()).map { it.getString("name") }))
            .put("hasCover", !o.isNull("coverSource")).put("readingProgress", JSONObject.NULL))

        fun cards(a: JSONArray?) = if (a == null) emptyList() else List(a.length()) { card(a.getJSONObject(it)) }
    }
}

fun JSONArray.strings() = List(length()) { getString(it) }
fun JSONArray.objects() = List(length()) { getJSONObject(it) }

/** One kind of book list. Everything but collections and SmartScopes is a filter on the same query. */
data class Shelf(val name: String, val kind: String = "all", val id: Int = 0, val value: String = "") {
    val sortable get() = kind != "recent" && kind != "random"

    fun request(page: Int, size: Int, filter: String?, seed: Int): Pair<String, JSONObject> {
        val rules = JSONArray()
        fun rule(field: String, op: String, value: Any?) { rules.put(JSONObject().put("type", "rule").put("field", field).put("operator", op).apply { value?.let { put("value", it) } }) }
        when (kind) {
            "series" -> rule("series", "eq", value)
            "author" -> rule("author", "includesAny", JSONArray(listOf(value)))
        }
        when (filter) {
            "unread" -> rule("readStatus", "excludesAll", JSONArray(listOf("read", "skimmed", "abandoned", "reading", "rereading")))
            "finished" -> rule("readStatus", "includesAny", JSONArray(listOf("read", "skimmed")))
        }
        val (field, desc) = when (kind) {
            "recent" -> "addedAt" to true
            "random" -> "random" to false
            else -> Prefs.sort to Prefs.sortDesc
        }
        val q = JSONObject().put("sort", JSONArray().put(JSONObject().put("field", field).put("dir", if (desc) "desc" else "asc")))
            .put("pagination", JSONObject().put("page", page).put("size", size))
        if (rules.length() > 0) q.put("filter", JSONObject().put("type", "group").put("join", "AND").put("rules", rules))
        if (field == "random") q.put("randomSeed", seed)
        if (kind == "search") q.put("q", value).put("sort", JSONArray().put(JSONObject().put("field", "relevance").put("dir", "desc")))
        val path = when (kind) {
            "library" -> "/libraries/$id/books"
            "collection" -> "/collections/$id/books/query"
            "scope" -> "/smart-scopes/$id/books/query"
            else -> "/books/query"
        }
        return path to q
    }
}

val SORTS = listOf("Title" to "title", "Author" to "author", "Series" to "series", "Date Added" to "addedAt", "Last Read" to "lastReadAt",
    "Rating" to "rating", "Read Status" to "readStatus", "Read Progress" to "readProgress", "Date Started" to "startedAt",
    "Date Finished" to "finishedAt", "Series #" to "seriesIndex", "Published Date" to "publishedDate", "Published Year" to "publishedYear",
    "First Published" to "originalPublishedYear", "Publisher" to "publisher", "Language" to "language", "Page Count" to "pageCount",
    "File Format" to "format", "File Size" to "fileSize", "Date Updated" to "updatedAt", "Metadata Score" to "metadataScore", "Random" to "random")

object Days {
    private fun f() = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    fun key(c: Calendar): String = f().format(c.time)
    fun today(): Calendar = Calendar.getInstance()
    fun ago(n: Int): Calendar = today().apply { add(Calendar.DAY_OF_MONTH, -n) }
    /** A date the server sent, in the tablet's own style. */
    fun said(s: String): String = try { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(f().parse(s.take(10))!!) } catch (e: java.text.ParseException) { "" }
    /** For narrow places. */
    fun short(seconds: Int): String = if (seconds < 3570) time(seconds) else if (seconds < 36000) String.format(Locale.getDefault(), "%.1f h", seconds / 3600f) else "${(seconds + 1800) / 3600} h"
    fun time(seconds: Int): String { val m = (seconds + 30) / 60; return if (m < 60) "$m min" else "${m / 60} h ${m % 60} min" }
}
