package com.kongeskog.still.bridge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.w3c.dom.Element
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory

/** One task as read from a calendar: what the chat shows of it, and the text to send back. */
data class RemoteTask(
    /** The task's address on the server, absolute path. */
    val href: String,
    val etag: String?,
    val uid: String,
    val title: String,
    val notes: String,
    /** When it is due, in milliseconds; null when it has no date. */
    val due: Long?,
    /** True when [due] is a day without a time. */
    val allDay: Boolean,
    /** Done or cancelled. */
    val closed: Boolean,
    /** The calendar object as the server sent it. */
    val ics: String,
    /** When it was done, if it is and the server says when. */
    val completed: Long? = null,
)

/** A list of tasks on the server. [href] is an absolute path. */
data class RemoteList(val href: String, val name: String)

/**
 * Reads the few parts of iCalendar (RFC 5545) a task list needs, and marks a task done. Lines
 * are unfolded first and folded again when written; everything not touched stays as it was.
 */
object ICal {
    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

    /** One content line: its name, its parameters (names upper case) and its value. */
    data class Line(val name: String, val params: Map<String, String>, val value: String)

    fun unfold(text: String): List<String> {
        val out = ArrayList<String>()
        for (raw in text.split("\r\n", "\n")) {
            if ((raw.startsWith(" ") || raw.startsWith("\t")) && out.isNotEmpty()) {
                out[out.lastIndex] = out.last() + raw.substring(1)
            } else if (raw.isNotEmpty()) {
                out += raw
            }
        }
        return out
    }

    fun parse(line: String): Line {
        // The value starts at the first colon outside a quoted parameter value.
        var quoted = false
        var colon = -1
        for ((i, c) in line.withIndex()) {
            if (c == '"') quoted = !quoted
            if (c == ':' && !quoted) { colon = i; break }
        }
        val head = if (colon < 0) line else line.substring(0, colon)
        val value = if (colon < 0) "" else line.substring(colon + 1)
        val parts = head.split(';')
        val params = parts.drop(1).mapNotNull { p ->
            val eq = p.indexOf('=')
            if (eq < 0) null else p.substring(0, eq).uppercase() to p.substring(eq + 1).trim('"')
        }.toMap()
        return Line(parts[0].uppercase(), params, value)
    }

    fun unescape(value: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '\\' && i + 1 < value.length) {
                when (val n = value[i + 1]) {
                    'n', 'N' -> out.append('\n')
                    else -> out.append(n)
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    /** A DATE or DATE-TIME as milliseconds and whether it is a whole day. Floating times are local. */
    fun time(line: Line, zone: ZoneId = ZoneId.systemDefault()): Pair<Long, Boolean>? = runCatching {
        val v = line.value.trim()
        if (line.params["VALUE"] == "DATE" || v.length == 8) {
            val day = LocalDate.parse(v, DateTimeFormatter.BASIC_ISO_DATE)
            return@runCatching day.atStartOfDay(zone).toInstant().toEpochMilli() to true
        }
        val local = LocalDateTime.parse(v.removeSuffix("Z"), DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
        val at = when {
            v.endsWith("Z") -> local.atOffset(ZoneOffset.UTC).toInstant()
            line.params["TZID"] != null -> local.atZone(runCatching { ZoneId.of(line.params["TZID"]) }.getOrDefault(zone)).toInstant()
            else -> local.atZone(zone).toInstant()
        }
        at.toEpochMilli() to false
    }.getOrNull()

    /** The tasks (VTODO) in a calendar object; a recurring task's overrides are left out. */
    fun tasks(ics: String, href: String, etag: String?, zone: ZoneId = ZoneId.systemDefault()): List<RemoteTask> {
        val found = ArrayList<RemoteTask>()
        var depth = 0
        var fields: MutableMap<String, Line>? = null
        for (raw in unfold(ics)) {
            val line = parse(raw)
            when {
                line.name == "BEGIN" && line.value.equals("VTODO", true) -> { fields = HashMap(); depth = 0 }
                line.name == "BEGIN" && fields != null -> depth++
                line.name == "END" && line.value.equals("VTODO", true) && fields != null -> {
                    val f = fields
                    fields = null
                    if (f.containsKey("RECURRENCE-ID")) continue
                    val status = f["STATUS"]?.value?.trim()?.uppercase()
                    val closed = status == "COMPLETED" || status == "CANCELLED" ||
                        (status == null && (f.containsKey("COMPLETED") || f["PERCENT-COMPLETE"]?.value?.trim() == "100"))
                    val due = f["DUE"]?.let { time(it, zone) }
                    found += RemoteTask(
                        href = href, etag = etag,
                        uid = f["UID"]?.value?.trim().orEmpty(),
                        title = f["SUMMARY"]?.let { unescape(it.value).trim() }.orEmpty(),
                        notes = f["DESCRIPTION"]?.let { unescape(it.value).trim() }.orEmpty(),
                        due = due?.first, allDay = due?.second == true, closed = closed, ics = ics,
                        completed = if (closed) f["COMPLETED"]?.let { time(it, zone)?.first } else null,
                    )
                }
                line.name == "END" && fields != null -> depth--
                fields != null && depth == 0 && !fields.containsKey(line.name) -> fields[line.name] = line
            }
        }
        return found
    }

    /**
     * [ics] with the task [uid] marked done at [now]: STATUS, COMPLETED and PERCENT-COMPLETE are
     * set, LAST-MODIFIED and DTSTAMP brought up to date. Alarms inside the task stay.
     */
    fun complete(ics: String, uid: String, now: Instant): String {
        val time = stamp.format(now)
        val out = ArrayList<String>()
        val lines = unfold(ics)
        var inTask = false
        var depth = 0
        var block = ArrayList<String>()
        for (raw in lines) {
            val line = parse(raw)
            if (!inTask) {
                if (line.name == "BEGIN" && line.value.equals("VTODO", true)) {
                    inTask = true; depth = 0; block = arrayListOf(raw)
                } else {
                    out += raw
                }
                continue
            }
            if (line.name == "BEGIN") depth++
            if (line.name == "END" && depth > 0) { depth--; block += raw; continue }
            if (line.name == "END" && depth == 0) {
                inTask = false
                val mine = block.any { parse(it).let { l -> l.name == "UID" && l.value.trim() == uid } } &&
                    block.none { parse(it).name == "RECURRENCE-ID" }
                if (mine) {
                    // The task's own properties come before its alarms: insert before the first BEGIN.
                    val kept = ArrayList<String>()
                    var nested = 0
                    for (b in block) {
                        val l = parse(b)
                        if (l.name == "BEGIN") nested++
                        val top = nested == 1
                        if (top && l.name in setOf("STATUS", "COMPLETED", "PERCENT-COMPLETE", "LAST-MODIFIED", "DTSTAMP")) continue
                        if (l.name == "END") nested--
                        kept += b
                    }
                    var at = kept.size
                    for (k in 1 until kept.size) if (parse(kept[k]).name == "BEGIN") { at = k; break }
                    kept.addAll(at, listOf("DTSTAMP:$time", "LAST-MODIFIED:$time", "STATUS:COMPLETED", "COMPLETED:$time", "PERCENT-COMPLETE:100"))
                    out += kept
                } else {
                    out += block
                }
                out += raw
                continue
            }
            block += raw
        }
        return out.joinToString("\r\n", postfix = "\r\n") { fold(it) }
    }

    fun escape(text: String): String = text
        .replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,")
        .replace("\r\n", "\\n").replace("\n", "\\n")

    /**
     * A calendar object holding one new open task: [title], due at [due] or, for [allDay], on
     * that day. Floating local times are avoided: a time is written in UTC.
     */
    fun create(uid: String, title: String, due: Long?, allDay: Boolean, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
        val time = stamp.format(now)
        val lines = arrayListOf(
            "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Sotto//Tasks//EN",
            "BEGIN:VTODO", "UID:$uid", "DTSTAMP:$time", "CREATED:$time", "LAST-MODIFIED:$time",
            "SUMMARY:" + escape(title), "STATUS:NEEDS-ACTION",
        )
        if (due != null) {
            lines += if (allDay) {
                "DUE;VALUE=DATE:" + DateTimeFormatter.BASIC_ISO_DATE.format(Instant.ofEpochMilli(due).atZone(zone).toLocalDate())
            } else {
                "DUE:" + stamp.format(Instant.ofEpochMilli(due))
            }
        }
        lines += listOf("END:VTODO", "END:VCALENDAR")
        return lines.joinToString("\r\n", postfix = "\r\n") { fold(it) }
    }

    /** Splits a line into pieces of at most 75 bytes, never inside a character. */
    fun fold(line: String): String {
        if (line.toByteArray().size <= 75) return line
        val out = StringBuilder()
        var count = 0
        var i = 0
        while (i < line.length) {
            val cp = line.codePointAt(i)
            val chars = Character.charCount(cp)
            val bytes = String(Character.toChars(cp)).toByteArray().size
            val limit = if (out.isEmpty() || out.lastIndexOf("\r\n ") < 0) 75 else 74
            if (count + bytes > limit) {
                out.append("\r\n ")
                count = 0
            }
            out.append(line, i, i + chars)
            count += bytes
            i += chars
        }
        return out.toString()
    }
}

/** Why the server could not be used, in words the settings can show. */
enum class TaskProblem { Address, Login, NotFound, NoLists, Changed, Offline, Server }

class TaskException(val problem: TaskProblem) : IOException(problem.name)

/**
 * A small CalDAV client (RFC 4791): finds a user's task lists, reads their open tasks and
 * marks one done. Only https is spoken, with the password sent as Basic authentication.
 */
class CalDav(private val user: String, private val password: String, private val http: OkHttpClient = defaultClient) {
    private val xml = "application/xml; charset=utf-8".toMediaType()
    private val calendar = "text/calendar; charset=utf-8".toMediaType()

    /** The task lists the account can see, starting from an address the user typed. */
    suspend fun lists(address: String): List<RemoteList> = withContext(Dispatchers.IO) {
        val start = url(address)
        // The address may be a list, the account's folder of lists, the principal, or the server.
        val first = runCatching { propfind(start, 0, FIND) }.getOrElse { e ->
            if (e is TaskException && e.problem == TaskProblem.NotFound) null else throw e
        }
        first?.firstOrNull()?.let { own -> if (own.isTaskList) return@withContext listOf(own.asList(start)) }
        val home = first?.firstNotNullOfOrNull { it.home }
            ?: (first?.firstNotNullOfOrNull { it.principal } ?: principalFromWellKnown(start))
                ?.let { p -> propfind(start.resolve(p) ?: throw TaskException(TaskProblem.Address), 0, FIND).firstNotNullOfOrNull { it.home } }
            ?: start.encodedPath
        val homeUrl = start.resolve(home) ?: throw TaskException(TaskProblem.Address)
        val lists = propfind(homeUrl, 1, FIND).filter { it.isTaskList }.map { it.asList(homeUrl) }
        if (lists.isEmpty()) throw TaskException(TaskProblem.NoLists)
        lists.sortedBy { it.name.lowercase() }
    }

    private fun principalFromWellKnown(start: HttpUrl): String? = runCatching {
        val known = start.newBuilder().encodedPath("/.well-known/caldav").build()
        propfind(known, 0, FIND).firstNotNullOfOrNull { it.principal }
    }.getOrNull()

    /** The tasks in one list, open and done. */
    suspend fun tasks(server: String, list: String): List<RemoteTask> = withContext(Dispatchers.IO) {
        val target = url(server).resolve(list) ?: throw TaskException(TaskProblem.Address)
        val request = Request.Builder().url(target).header("Depth", "1").method("REPORT", QUERY.toRequestBody(xml))
        responses(text(request)).flatMap { r ->
            val data = r.data ?: return@flatMap emptyList()
            ICal.tasks(data, r.href, r.etag)
        }
    }

    /** Marks [task] done on the server and returns the task's new tag. */
    suspend fun complete(server: String, task: RemoteTask, now: Instant = Instant.now()): String? = withContext(Dispatchers.IO) {
        val target = url(server).resolve(task.href) ?: throw TaskException(TaskProblem.Address)
        val text = ICal.complete(task.ics, task.uid, now)
        val request = Request.Builder().url(target).put(text.toRequestBody(calendar))
        task.etag?.let { request.header("If-Match", it) }
        send(request) { response ->
            // Someone changed the task since it was read: read it again before trying once more.
            if (response.code == 412) throw TaskException(TaskProblem.Changed)
            check(response)
            response.header("ETag")
        }
    }

    /** Puts a new open task into [list] and returns it as the server now has it. */
    suspend fun create(server: String, list: String, title: String, due: Long?, allDay: Boolean, now: Instant = Instant.now()): RemoteTask =
        withContext(Dispatchers.IO) {
            val uid = java.util.UUID.randomUUID().toString()
            val folder = url(server).resolve(if (list.endsWith("/")) list else "$list/") ?: throw TaskException(TaskProblem.Address)
            val target = folder.resolve("$uid.ics") ?: throw TaskException(TaskProblem.Address)
            val text = ICal.create(uid, title, due, allDay, now)
            // Never over another task: the name is new, and the server is told it must be.
            val request = Request.Builder().url(target).put(text.toRequestBody(calendar)).header("If-None-Match", "*")
            val etag = send(request) { response ->
                if (response.code == 412) throw TaskException(TaskProblem.Changed)
                check(response)
                response.header("ETag")
            }
            RemoteTask(target.encodedPath, etag, uid, title, "", due, allDay, false, text)
        }

    private fun url(address: String): HttpUrl {
        val trimmed = address.trim()
        val full = if ("://" in trimmed) trimmed else "https://$trimmed"
        val parsed = full.toHttpUrlOrNull() ?: throw TaskException(TaskProblem.Address)
        if (!parsed.isHttps) throw TaskException(TaskProblem.Address)
        return parsed
    }

    private class Found(
        val href: String, val name: String?, val types: Set<String>, val components: Set<String>?,
        val home: String?, val principal: String?, val etag: String?, val data: String?,
    ) {
        val isTaskList: Boolean get() = "calendar" in types && (components == null || "VTODO" in components)
        fun asList(base: HttpUrl) = RemoteList(
            base.resolve(href)?.encodedPath ?: href,
            name?.takeIf { it.isNotBlank() } ?: href.trimEnd('/').substringAfterLast('/'),
        )
    }

    private fun propfind(url: HttpUrl, depth: Int, body: String): List<Found> {
        val request = Request.Builder().url(url).header("Depth", depth.toString()).method("PROPFIND", body.toRequestBody(xml))
        return responses(text(request))
    }

    /** The body of a successful answer. */
    private fun text(request: Request.Builder): String = send(request) { response ->
        check(response)
        response.body?.string().orEmpty()
    }

    /** Sends [request] signed in; a network that fails counts as offline. */
    private fun <T> send(request: Request.Builder, block: (okhttp3.Response) -> T): T {
        request.header("Authorization", Credentials.basic(user, password, Charsets.UTF_8))
        val response = try {
            http.newCall(request.build()).execute()
        } catch (_: IOException) {
            throw TaskException(TaskProblem.Offline)
        }
        return response.use(block)
    }

    private fun check(response: okhttp3.Response) {
        when {
            response.code == 401 || response.code == 403 -> throw TaskException(TaskProblem.Login)
            response.code == 404 -> throw TaskException(TaskProblem.NotFound)
            !response.isSuccessful -> throw TaskException(TaskProblem.Server)
        }
    }

    private fun responses(body: String): List<Found> {
        if (body.isBlank()) return emptyList()
        val doc = runCatching {
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                isExpandEntityReferences = false
            }.newDocumentBuilder().parse(body.byteInputStream())
        }.getOrElse { throw TaskException(TaskProblem.Server) }
        val out = ArrayList<Found>()
        val list = doc.getElementsByTagNameNS(DAV, "response")
        for (i in 0 until list.length) {
            val r = list.item(i) as Element
            val href = r.child(DAV, "href")?.textContent?.trim() ?: continue
            // Only the properties the server found (status 200) count.
            var name: String? = null
            val types = HashSet<String>()
            var components: MutableSet<String>? = null
            var home: String? = null
            var principal: String? = null
            var etag: String? = null
            var data: String? = null
            val stats = r.getElementsByTagNameNS(DAV, "propstat")
            for (s in 0 until stats.length) {
                val stat = stats.item(s) as Element
                if (stat.child(DAV, "status")?.textContent?.contains(" 200") == false) continue
                val prop = stat.child(DAV, "prop") ?: continue
                prop.child(DAV, "displayname")?.textContent?.let { name = it.trim() }
                prop.child(DAV, "resourcetype")?.let { t -> t.elements().forEach { types += it.localName } }
                prop.child(CALDAV, "supported-calendar-component-set")?.let { set ->
                    components = set.elements().mapNotNull { it.getAttribute("name").uppercase().ifEmpty { null } }.toMutableSet()
                }
                prop.child(CALDAV, "calendar-home-set")?.child(DAV, "href")?.textContent?.trim()?.let { home = it }
                prop.child(DAV, "current-user-principal")?.child(DAV, "href")?.textContent?.trim()?.let { principal = it }
                prop.child(DAV, "getetag")?.textContent?.trim()?.let { etag = it }
                prop.child(CALDAV, "calendar-data")?.textContent?.let { data = it }
            }
            out += Found(href, name, types, components, home, principal, etag, data)
        }
        return out
    }

    private fun Element.child(ns: String, name: String): Element? {
        var n = firstChild
        while (n != null) {
            if (n is Element && n.namespaceURI == ns && n.localName == name) return n
            n = n.nextSibling
        }
        return null
    }

    private fun Element.elements(): List<Element> {
        val out = ArrayList<Element>()
        var n = firstChild
        while (n != null) {
            if (n is Element) out += n
            n = n.nextSibling
        }
        return out
    }

    companion object {
        private const val DAV = "DAV:"
        private const val CALDAV = "urn:ietf:params:xml:ns:caldav"

        private val FIND = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">
  <d:prop><d:resourcetype/><d:displayname/><d:current-user-principal/><c:calendar-home-set/><c:supported-calendar-component-set/></d:prop>
</d:propfind>"""

        private val QUERY = """<?xml version="1.0" encoding="utf-8"?>
<c:calendar-query xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">
  <d:prop><d:getetag/><c:calendar-data/></d:prop>
  <c:filter><c:comp-filter name="VCALENDAR"><c:comp-filter name="VTODO"/></c:comp-filter></c:filter>
</c:calendar-query>"""

        val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(false)
                .build()
        }
    }
}
