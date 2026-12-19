package com.kongeskog.still.bridge

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A task in a list's chat. [id] is local and stays the same while the task is kept. */
data class TaskEntry(
    val id: Long,
    val list: String,
    val href: String,
    val etag: String?,
    val uid: String,
    val title: String,
    val notes: String,
    val due: Long?,
    val allDay: Boolean,
    /** When this phone first saw the task, like a message's time. */
    val seen: Long,
    val ics: String,
    /** When it was ticked off; null while it is open. */
    val done: Long? = null,
) {
    fun remote() = RemoteTask(href, etag, uid, title, notes, due, allDay, false, ics)
}

/** The task settings. The password is not part of them. */
data class TaskConfig(
    val enabled: Boolean,
    val server: String?,
    val user: String?,
    /** All lists the account has, as last found. */
    val lists: List<RemoteList>,
    /** The lists whose tasks are shown, each in a chat of its own. */
    val chosen: Set<String>,
    /** The lists in which new tasks can be written; the others can only be ticked off. */
    val writable: Set<String>,
    /** Hours between syncs: one of [Tasks.INTERVALS]. */
    val everyHours: Int,
    /** The first sync of the day, in minutes after midnight. */
    val atMinute: Int,
    val notifyDue: Boolean,
    val lastSync: Long,
    val problem: TaskProblem?,
) {
    val configured: Boolean get() = server != null && user != null && chosen.isNotEmpty()
}

/** One list's chat: its open tasks, nearest due first, and those ticked off, latest first. */
data class TaskListChat(
    /** Its thread id in the conversation list: see [Tasks.isChat]. */
    val id: Long,
    val list: String,
    val name: String,
    val open: List<TaskEntry>,
    val done: List<TaskEntry>,
    val unread: Int,
    val lastNew: Long,
    val writable: Boolean,
    val pinned: Boolean,
    val archived: Boolean,
)

/**
 * The task chats: a chat for each chosen CalDAV list, its open tasks shown like messages. Off
 * until turned on in the settings. Syncs at the times the user chose, through the connection
 * service, and notifies of new tasks as of new messages, and of tasks that fall due. The
 * password and the tasks are kept encrypted with a key held by the Android Keystore.
 */
object Tasks {
    /** Task chats have thread ids from here down; Signal's are positive. */
    private const val FIRST_CHAT = -100L
    val INTERVALS = listOf(1, 2, 3, 4, 6, 8, 12, 24)
    /** A failed sync is tried again after this long, not only at the next time chosen. */
    private const val RETRY_MS = 15 * 60 * 1000L
    /** Ticked-off tasks are kept to look back on for this long, and no more than [DONE_KEPT] a list. */
    private const val DONE_MS = 30 * 24 * 3_600_000L
    private const val DONE_KEPT = 100
    private const val PREFS = "tasks"
    private const val STATE_FILE = "tasks.bin"
    private const val KEY_FILE = "tasks.key"

    private val lock = Mutex()

    /** The 256-bit key of the state file. Tests put a fixed key here; the app keeps the Keystore's. */
    var stateKey: (Context) -> ByteArray = { context -> DbKeyStore.withKey(context, KEY_FILE) { it.copyOf() } }

    /** How the server is reached. Tests point it at a local server. */
    var http: OkHttpClient = CalDav.defaultClient
    private val _chats = MutableStateFlow<List<TaskListChat>?>(null)
    /** The chats once read; null while the task list is off. */
    val chats: StateFlow<List<TaskListChat>?> = _chats.asStateFlow()
    private val _changed = MutableStateFlow(0)
    /** Counts every change of the settings, for screens that show them. */
    val changed: StateFlow<Int> = _changed.asStateFlow()
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    /** True for the thread id of a task chat. */
    fun isChat(id: Long) = id <= FIRST_CHAT

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun set(context: Context, name: String) = prefs(context).getStringSet(name, emptySet())!!.toSet()

    fun config(context: Context): TaskConfig {
        val p = prefs(context)
        val lists = runCatching {
            val a = JSONArray(p.getString("lists", "[]"))
            (0 until a.length()).map { a.getJSONObject(it).let { o -> RemoteList(o.getString("href"), o.getString("name")) } }
        }.getOrDefault(emptyList())
        return TaskConfig(
            enabled = p.getBoolean("enabled", false),
            server = p.getString("server", null),
            user = p.getString("user", null),
            lists = lists,
            chosen = set(context, "chosen"),
            writable = set(context, "writable"),
            everyHours = p.getInt("every", 24),
            atMinute = p.getInt("at", 18 * 60),
            notifyDue = p.getBoolean("notify_due", true),
            lastSync = p.getLong("last_sync", 0),
            problem = p.getString("problem", null)?.let { runCatching { TaskProblem.valueOf(it) }.getOrNull() },
        )
    }

    private fun edit(context: Context, block: android.content.SharedPreferences.Editor.() -> Unit) {
        prefs(context).edit().apply(block).apply()
        _changed.value++
    }

    /** The thread ids of the lists, given out once and kept, so that a list's chat keeps its place. */
    private fun chatIds(context: Context): Map<String, Long> = runCatching {
        val o = JSONObject(prefs(context).getString("chat_ids", "{}")!!)
        o.keys().asSequence().associateWith { o.getLong(it) }
    }.getOrDefault(emptyMap())

    private fun chatId(context: Context, list: String): Long {
        val ids = chatIds(context)
        ids[list]?.let { return it }
        val id = (ids.values.minOrNull() ?: (FIRST_CHAT + 1)) - 1
        val o = JSONObject(ids as Map<*, *>).put(list, id)
        prefs(context).edit().putString("chat_ids", o.toString()).apply()
        return id
    }

    /** The list whose chat has thread id [id]. */
    fun listOf(context: Context, id: Long): String? = chatIds(context).entries.firstOrNull { it.value == id }?.key

    suspend fun setEnabled(context: Context, on: Boolean) {
        edit(context) { putBoolean("enabled", on) }
        if (on) load(context) else { _chats.value = null; Notifier.cancelTasks(context, null) }
    }

    fun setNotifyDue(context: Context, on: Boolean) = edit(context) { putBoolean("notify_due", on) }

    fun setEvery(context: Context, hours: Int) = edit(context) { putInt("every", hours.takeIf { it in INTERVALS } ?: 24) }

    fun setAt(context: Context, minute: Int) = edit(context) { putInt("at", Math.floorMod(minute, 24 * 60)) }

    private suspend fun toggle(context: Context, name: String, list: String, on: Boolean) {
        val now = set(context, name).toMutableSet()
        if (on) now += list else now -= list
        edit(context) { putStringSet(name, now) }
        load(context)
    }

    /** Whether new tasks can be written in [list]'s chat. */
    suspend fun setWritable(context: Context, list: String, on: Boolean) = toggle(context, "writable", list, on)

    suspend fun setPinned(context: Context, list: String, on: Boolean) = toggle(context, "pinned", list, on)

    suspend fun setArchived(context: Context, list: String, on: Boolean) = toggle(context, "archived", list, on)

    /** Marks [list]'s chat unread, as a conversation can be, until it is opened again. */
    suspend fun markUnread(context: Context, list: String) = toggle(context, "marked", list, true)

    /**
     * Signs in to [server] and finds its task lists. On success the account is kept, its lists
     * listed, and a list chosen when it is the only one.
     */
    suspend fun connect(context: Context, server: String, user: String, password: String): TaskProblem? {
        val lists = try {
            CalDav(user, password, http).lists(server)
        } catch (e: TaskException) {
            return e.problem
        } catch (t: Throwable) {
            Log.w("SottoTasks", "Lists failed: ${t.javaClass.simpleName}")
            return TaskProblem.Server
        }
        lock.withLock {
            val state = read(context).apply { put("password", password); put("tasks", JSONArray()) }
            write(context, state)
        }
        edit(context) {
            putString("server", server.trim())
            putString("user", user)
            putString("lists", JSONArray(lists.map { JSONObject().put("href", it.href).put("name", it.name) }).toString())
            putStringSet("chosen", if (lists.size == 1) setOf(lists[0].href) else emptySet())
            putLong("last_sync", 0)
            remove("problem")
        }
        load(context)
        return null
    }

    suspend fun choose(context: Context, href: String, on: Boolean) {
        val chosen = config(context).chosen.toMutableSet()
        if (on) chosen += href else chosen -= href
        edit(context) { putStringSet("chosen", chosen); putLong("last_sync", 0) }
        load(context)
    }

    /** Forgets the account, its password and its tasks. */
    suspend fun signOut(context: Context) {
        lock.withLock { File(context.noBackupFilesDir, STATE_FILE).delete() }
        edit(context) {
            listOf("server", "user", "lists", "chosen", "last_sync", "problem", "writable", "pinned", "archived", "marked").forEach { remove(it) }
        }
        load(context)
        Notifier.cancelTasks(context, null)
    }

    /** Reads the stored tasks into [chats]; nothing happens while the task list is off. */
    suspend fun load(context: Context) {
        if (!config(context).enabled) { _chats.value = null; return }
        lock.withLock { publish(context, read(context)) }
    }

    /** [list]'s chat was opened: its tasks count as read, and its notification goes. */
    suspend fun markRead(context: Context, list: String) {
        lock.withLock {
            val state = read(context)
            val readAt = state.optJSONObject("read_at") ?: JSONObject()
            readAt.put(list, System.currentTimeMillis())
            state.put("read_at", readAt)
            write(context, state)
        }
        if (list in set(context, "marked")) toggle(context, "marked", list, false) else load(context)
        Notifier.cancelTasks(context, chatIds(context)[list])
    }

    /** True when a sync is due at [now] by the times chosen, or a failed one may be tried again. */
    fun due(context: Context, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val c = config(context)
        if (!c.enabled || !c.configured) return false
        val lastTry = prefs(context).getLong("last_try", 0)
        if (c.problem != null && now - lastTry < RETRY_MS) return false
        if (c.lastSync == 0L) return true
        return now >= nextSync(c.lastSync, c.everyHours, c.atMinute, zone)
    }

    /** The first planned sync after [after]: every [everyHours] hours from [atMinute] each day. */
    fun nextSync(after: Long, everyHours: Int, atMinute: Int, zone: ZoneId = ZoneId.systemDefault()): Long {
        val start = Instant.ofEpochMilli(after).atZone(zone).toLocalDate().minusDays(1)
        for (d in 0..2L) {
            val day = start.plusDays(d)
            var minute = Math.floorMod(atMinute, 24 * 60) % (everyHours * 60)
            while (minute < 24 * 60) {
                val at = ZonedDateTime.of(day, LocalTime.of(minute / 60, minute % 60), zone).toInstant().toEpochMilli()
                if (at > after) return at
                minute += everyHours * 60
            }
        }
        return after + everyHours * 3_600_000L
    }

    /**
     * Fetches the chosen lists and updates their chats. New tasks are announced like new
     * messages, except on the first sync after the account or its lists changed: those count
     * as read.
     */
    suspend fun sync(context: Context): TaskProblem? {
        val c = config(context)
        if (!c.enabled || !c.configured) return null
        _running.value = true
        try {
            val result = lock.withLock {
                val state = read(context)
                val password = state.optString("password", "")
                if (password.isEmpty()) return@withLock TaskProblem.Login
                val dav = CalDav(c.user!!, password, http)
                val fetched = try {
                    c.chosen.flatMap { list -> dav.tasks(c.server!!, list).map { list to it } }
                } catch (e: TaskException) {
                    return@withLock e.problem
                } catch (t: Throwable) {
                    Log.w("SottoTasks", "Sync failed: ${t.javaClass.simpleName}")
                    return@withLock TaskProblem.Server
                }
                // The first sync after a change of account or lists brings what was there already.
                val first = c.lastSync == 0L
                val fresh = merge(state, fetched.filter { it.second.uid.isNotEmpty() }, c.chosen, first)
                write(context, state)
                publish(context, state)
                if (!first) {
                    val names = c.lists.associate { it.href to it.name }
                    fresh.groupBy { it.list }.forEach { (list, tasks) ->
                        Notifier.newTasks(context, chatId(context, list), names[list] ?: context.getString(R.string.tasks), tasks.map { it.title })
                    }
                }
                null
            }
            val now = System.currentTimeMillis()
            edit(context) {
                putLong("last_try", now)
                if (result == null) { putLong("last_sync", now); remove("problem") } else putString("problem", result.name)
            }
            return result
        } finally {
            _running.value = false
        }
    }

    /** Marks a task done on the server; it moves to the ticked-off tasks of its list. */
    suspend fun complete(context: Context, id: Long): TaskProblem? {
        val c = config(context)
        return lock.withLock {
            val state = read(context)
            val task = entries(state).firstOrNull { it.id == id && it.done == null } ?: return@withLock null
            val password = state.optString("password", "")
            val dav = CalDav(c.user ?: return@withLock TaskProblem.Login, password, http)
            val server = c.server ?: return@withLock TaskProblem.Address
            try {
                try {
                    dav.complete(server, task.remote())
                } catch (e: TaskException) {
                    if (e.problem != TaskProblem.Changed) throw e
                    // Changed elsewhere: read it again and mark the new version done, if still open.
                    val now = dav.tasks(server, task.list).firstOrNull { it.uid == task.uid && it.href == task.href }
                    if (now != null && !now.closed) dav.complete(server, now)
                }
            } catch (e: TaskException) {
                return@withLock e.problem
            } catch (t: Throwable) {
                Log.w("SottoTasks", "Completing failed: ${t.javaClass.simpleName}")
                return@withLock TaskProblem.Server
            }
            val now = System.currentTimeMillis()
            state.put("tasks", JSONArray().apply { entries(state).forEach { put(json(if (it.id == id) it.copy(done = now) else it)) } })
            write(context, state)
            publish(context, state)
            null
        }
    }

    /**
     * Writes a new task into [list], due at [due] (a whole day if [allDay]), and shows it in the
     * list's chat at once. Only in a list that allows it.
     */
    suspend fun create(context: Context, list: String, title: String, due: Long?, allDay: Boolean): TaskProblem? {
        val c = config(context)
        if (list !in c.writable || list !in c.chosen) return null
        return lock.withLock {
            val state = read(context)
            val password = state.optString("password", "")
            val dav = CalDav(c.user ?: return@withLock TaskProblem.Login, password, http)
            val server = c.server ?: return@withLock TaskProblem.Address
            val made = try {
                dav.create(server, list, title, due, allDay)
            } catch (e: TaskException) {
                return@withLock e.problem
            } catch (t: Throwable) {
                Log.w("SottoTasks", "Creating failed: ${t.javaClass.simpleName}")
                return@withLock TaskProblem.Server
            }
            val now = System.currentTimeMillis()
            val id = state.optLong("next_id", 1)
            state.put("next_id", id + 1)
            val entry = TaskEntry(id, list, made.href, made.etag, made.uid, made.title, "", made.due, made.allDay, now, made.ics)
            state.put("tasks", (state.optJSONArray("tasks") ?: JSONArray()).put(json(entry)))
            // Written here, so read here; and the chat moves up, as after sending a message.
            (state.optJSONObject("read_at") ?: JSONObject()).let { state.put("read_at", it.put(list, now)) }
            (state.optJSONObject("last_new") ?: JSONObject()).let { state.put("last_new", it.put(list, now)) }
            write(context, state)
            publish(context, state)
            null
        }
    }

    /** Notifies of tasks that fell due since the last check. Called every minute. */
    suspend fun checkDue(context: Context, now: Long = System.currentTimeMillis()) {
        val c = config(context)
        if (!c.enabled) return
        lock.withLock {
            val state = read(context)
            val told = state.optJSONObject("told") ?: JSONObject()
            val open = entries(state).filter { it.done == null }
            var changed = false
            for (task in open) {
                val due = dueAt(task) ?: continue
                val key = "${task.uid}@$due"
                if (due > now || told.has(key)) continue
                told.put(key, now)
                changed = true
                // Only what fell due in the last day: an old overdue task is not news.
                if (c.notifyDue && now - due < 24 * 3_600_000L) Notifier.taskDue(context, chatId(context, task.list), task.id, task.title)
            }
            // Forget what no task needs any more.
            val keys = open.mapNotNull { t -> dueAt(t)?.let { "${t.uid}@$it" } }.toSet()
            told.keys().asSequence().toList().filter { it !in keys }.forEach { told.remove(it); changed = true }
            if (changed) { state.put("told", told); write(context, state) }
        }
    }

    /** When a task falls due: its time, or for a whole day at 9:00 that morning. */
    fun dueAt(task: TaskEntry, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val due = task.due ?: return null
        if (!task.allDay) return due
        val day = Instant.ofEpochMilli(due).atZone(zone).toLocalDate()
        return ZonedDateTime.of(day, LocalTime.of(9, 0), zone).toInstant().toEpochMilli()
    }

    /**
     * Folds the fetched tasks of the [chosen] lists into [state]: the open ones, and those done
     * in the last [DONE_MS]. Returns the open tasks not seen before.
     */
    private fun merge(state: JSONObject, fetched: List<Pair<String, RemoteTask>>, chosen: Set<String>, first: Boolean): List<TaskEntry> {
        val old = entries(state).associateBy { it.list + "\n" + it.uid }
        var nextId = state.optLong("next_id", 1)
        val now = System.currentTimeMillis()
        val fresh = ArrayList<TaskEntry>()
        val merged = fetched.mapNotNull { (list, t) ->
            val before = old[list + "\n" + t.uid]
            // Done without the server saying when: when it was ticked off here, or else when that
            // was noticed. Done before it was ever seen here, it is of no interest.
            val done = when {
                !t.closed -> null
                t.completed != null -> t.completed
                before != null -> before.done ?: now
                else -> return@mapNotNull null
            }
            if (done != null && now - done > DONE_MS) return@mapNotNull null
            val entry = TaskEntry(
                id = before?.id ?: nextId++, list = list, href = t.href, etag = t.etag, uid = t.uid,
                title = t.title, notes = t.notes, due = t.due, allDay = t.allDay, seen = before?.seen ?: now, ics = t.ics, done = done,
            )
            if (before == null && done == null) fresh += entry
            entry
        }.groupBy { it.list }.values.flatMap { tasks ->
            tasks.filter { it.done == null } + tasks.filter { it.done != null }.sortedByDescending { it.done }.take(DONE_KEPT)
        }
        state.put("next_id", nextId)
        state.put("tasks", JSONArray().apply { merged.forEach { put(json(it)) } })
        val lastNew = state.optJSONObject("last_new") ?: JSONObject()
        val readAt = state.optJSONObject("read_at") ?: JSONObject()
        fresh.groupBy { it.list }.keys.forEach { lastNew.put(it, now) }
        if (first) chosen.forEach { readAt.put(it, now) }
        state.put("last_new", lastNew)
        state.put("read_at", readAt)
        return fresh
    }

    /** Open tasks, the nearest due first; those without a date after them, as they came. */
    private val nearestFirst = compareBy<TaskEntry>({ dueAt(it) == null }, { dueAt(it) ?: 0L }, { it.seen }, { it.id })

    private fun publish(context: Context, state: JSONObject) {
        val c = config(context)
        if (!c.enabled) { _chats.value = null; return }
        val readAt = state.optJSONObject("read_at") ?: JSONObject()
        val lastNew = state.optJSONObject("last_new") ?: JSONObject()
        val pinned = set(context, "pinned")
        val archived = set(context, "archived")
        val marked = set(context, "marked")
        val byList = entries(state).groupBy { it.list }
        _chats.value = c.lists.filter { it.href in c.chosen }.map { list ->
            val tasks = byList[list.href].orEmpty()
            val open = tasks.filter { it.done == null }.sortedWith(nearestFirst)
            val read = readAt.optLong(list.href, 0)
            val unread = open.count { it.seen > read }
            TaskListChat(
                id = chatId(context, list.href), list = list.href, name = list.name,
                open = open, done = tasks.filter { it.done != null }.sortedByDescending { it.done },
                unread = if (list.href in marked) maxOf(unread, 1) else unread,
                lastNew = lastNew.optLong(list.href, 0),
                writable = list.href in c.writable, pinned = list.href in pinned, archived = list.href in archived,
            )
        }
    }

    private fun entries(state: JSONObject): List<TaskEntry> {
        val a = state.optJSONArray("tasks") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            runCatching {
                val o = a.getJSONObject(i)
                TaskEntry(
                    o.getLong("id"), o.getString("list"), o.getString("href"), o.optString("etag").ifEmpty { null },
                    o.getString("uid"), o.getString("title"), o.optString("notes"),
                    if (o.has("due")) o.getLong("due") else null, o.optBoolean("all_day"), o.getLong("seen"), o.getString("ics"),
                    if (o.has("done")) o.getLong("done") else null,
                )
            }.getOrNull()
        }
    }

    private fun json(t: TaskEntry) = JSONObject().apply {
        put("id", t.id); put("list", t.list); put("href", t.href); t.etag?.let { put("etag", it) }
        put("uid", t.uid); put("title", t.title); put("notes", t.notes)
        t.due?.let { put("due", it) }; put("all_day", t.allDay); put("seen", t.seen); put("ics", t.ics)
        t.done?.let { put("done", it) }
    }

    // The state file: AES-256-GCM under a key that the Keystore wraps, as for the database.
    private fun read(context: Context): JSONObject {
        val file = File(context.noBackupFilesDir, STATE_FILE)
        if (!file.exists()) return JSONObject()
        return runCatching {
            val bytes = file.readBytes()
            val plain = withKey(context) { key ->
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, bytes, 0, 12))
                cipher.doFinal(bytes, 12, bytes.size - 12)
            }
            JSONObject(String(plain, Charsets.UTF_8))
        }.getOrElse {
            Log.w("SottoTasks", "Task state unreadable: ${it.javaClass.simpleName}")
            JSONObject()
        }
    }

    private fun <T> withKey(context: Context, block: (ByteArray) -> T): T {
        val key = stateKey(context)
        return try { block(key) } finally { key.fill(0) }
    }

    private fun write(context: Context, state: JSONObject) {
        val dir = context.noBackupFilesDir.apply { mkdirs() }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val sealed = withKey(context) { key ->
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            cipher.doFinal(state.toString().toByteArray(Charsets.UTF_8))
        }
        val tmp = File(dir, "$STATE_FILE.tmp")
        tmp.writeBytes(iv + sealed)
        if (!tmp.renameTo(File(dir, STATE_FILE))) throw java.io.IOException("Could not store tasks")
    }
}
