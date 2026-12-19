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

/** A task shown in the task chat. [id] is local and stays the same while the task is open. */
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
    /** When this phone first saw the task: its place in the chat, like a message's time. */
    val seen: Long,
    val ics: String,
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
    /** The lists whose tasks are shown. */
    val chosen: Set<String>,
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

/** What the task chat shows. */
data class TaskChat(val tasks: List<TaskEntry>, val unread: Int, val lastNew: Long)

/**
 * The task chat: open tasks from CalDAV lists, shown like messages. Off until turned on in the
 * settings. Syncs at the times the user chose, through the connection service, and notifies
 * of new tasks as of new messages, and of tasks that fall due. The password and the tasks are
 * kept encrypted with a key held by the Android Keystore.
 */
object Tasks {
    /** The thread id of the task chat in the conversation list; Signal's are positive. */
    const val THREAD_ID = -2L
    val INTERVALS = listOf(1, 2, 3, 4, 6, 8, 12, 24)
    /** A failed sync is tried again after this long, not only at the next time chosen. */
    private const val RETRY_MS = 15 * 60 * 1000L
    private const val PREFS = "tasks"
    private const val STATE_FILE = "tasks.bin"
    private const val KEY_FILE = "tasks.key"

    private val lock = Mutex()

    /** The 256-bit key of the state file. Tests put a fixed key here; the app keeps the Keystore's. */
    var stateKey: (Context) -> ByteArray = { context -> DbKeyStore.withKey(context, KEY_FILE) { it.copyOf() } }

    /** How the server is reached. Tests point it at a local server. */
    var http: OkHttpClient = CalDav.defaultClient
    private val _chat = MutableStateFlow<TaskChat?>(null)
    /** The chat's tasks once read; null while turned off. */
    val chat: StateFlow<TaskChat?> = _chat.asStateFlow()
    private val _changed = MutableStateFlow(0)
    /** Counts every change of the settings, for screens that show them. */
    val changed: StateFlow<Int> = _changed.asStateFlow()
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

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
            chosen = p.getStringSet("chosen", emptySet())!!.toSet(),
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

    suspend fun setEnabled(context: Context, on: Boolean) {
        edit(context) { putBoolean("enabled", on) }
        if (on) load(context) else _chat.value = null
    }

    fun setNotifyDue(context: Context, on: Boolean) = edit(context) { putBoolean("notify_due", on) }

    fun setEvery(context: Context, hours: Int) = edit(context) { putInt("every", hours.takeIf { it in INTERVALS } ?: 24) }

    fun setAt(context: Context, minute: Int) = edit(context) { putInt("at", Math.floorMod(minute, 24 * 60)) }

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
            _chat.value = TaskChat(emptyList(), 0, 0)
        }
        edit(context) {
            putString("server", server.trim())
            putString("user", user)
            putString("lists", JSONArray(lists.map { JSONObject().put("href", it.href).put("name", it.name) }).toString())
            putStringSet("chosen", if (lists.size == 1) setOf(lists[0].href) else emptySet())
            putLong("last_sync", 0)
            remove("problem")
        }
        return null
    }

    fun choose(context: Context, href: String, on: Boolean) {
        val chosen = config(context).chosen.toMutableSet()
        if (on) chosen += href else chosen -= href
        edit(context) { putStringSet("chosen", chosen); putLong("last_sync", 0) }
    }

    /** Forgets the account, its password and its tasks. */
    suspend fun signOut(context: Context) {
        lock.withLock {
            File(context.noBackupFilesDir, STATE_FILE).delete()
            _chat.value = if (config(context).enabled) TaskChat(emptyList(), 0, 0) else null
        }
        edit(context) {
            remove("server"); remove("user"); remove("lists"); remove("chosen"); remove("last_sync"); remove("problem")
        }
        Notifier.cancelTasks(context)
    }

    /** Reads the stored tasks into [chat]; nothing happens while the task chat is off. */
    suspend fun load(context: Context) {
        if (!config(context).enabled) { _chat.value = null; return }
        lock.withLock { publish(context, read(context)) }
    }

    /** The chat was opened: its tasks count as read, and their notification goes. */
    suspend fun markRead(context: Context) {
        lock.withLock {
            val state = read(context)
            state.put("read_at", System.currentTimeMillis())
            write(context, state)
            publish(context, state)
        }
        Notifier.cancelTasks(context)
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
     * Fetches the chosen lists and updates the chat. New tasks are announced like new messages,
     * except on the first sync after the account or its lists changed: those count as read.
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
                val fresh = merge(state, fetched.filter { !it.second.closed && it.second.uid.isNotEmpty() }, first)
                write(context, state)
                publish(context, state)
                if (fresh.isNotEmpty() && !first) Notifier.newTasks(context, fresh.map { it.title })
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

    /** Marks a task done on the server, and takes it out of the chat. */
    suspend fun complete(context: Context, id: Long): TaskProblem? {
        val c = config(context)
        return lock.withLock {
            val state = read(context)
            val task = entries(state).firstOrNull { it.id == id } ?: return@withLock null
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
            val left = JSONArray()
            entries(state).filter { it.id != id }.forEach { left.put(json(it)) }
            state.put("tasks", left)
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
            var changed = false
            for (task in entries(state)) {
                val due = dueAt(task) ?: continue
                val key = "${task.uid}@$due"
                if (due > now || told.has(key)) continue
                told.put(key, now)
                changed = true
                // Only what fell due in the last day: an old overdue task is not news.
                if (c.notifyDue && now - due < 24 * 3_600_000L) Notifier.taskDue(context, task.id, task.title)
            }
            // Forget what no task needs any more.
            val keys = entries(state).mapNotNull { t -> dueAt(t)?.let { "${t.uid}@$it" } }.toSet()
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

    /** Folds fetched open tasks into [state]; returns those not seen before. */
    private fun merge(state: JSONObject, fetched: List<Pair<String, RemoteTask>>, first: Boolean): List<TaskEntry> {
        val old = entries(state).associateBy { it.list + "\n" + it.uid }
        var nextId = state.optLong("next_id", 1)
        val now = System.currentTimeMillis()
        val fresh = ArrayList<TaskEntry>()
        val merged = fetched.map { (list, t) ->
            val before = old[list + "\n" + t.uid]
            val entry = TaskEntry(
                id = before?.id ?: nextId++, list = list, href = t.href, etag = t.etag, uid = t.uid,
                title = t.title, notes = t.notes, due = t.due, allDay = t.allDay, seen = before?.seen ?: now, ics = t.ics,
            )
            if (before == null) fresh += entry
            entry
        }
        state.put("next_id", nextId)
        state.put("tasks", JSONArray().apply { merged.forEach { put(json(it)) } })
        if (fresh.isNotEmpty()) state.put("last_new", now)
        if (first) state.put("read_at", now)
        return fresh
    }

    private fun publish(context: Context, state: JSONObject) {
        if (!config(context).enabled) { _chat.value = null; return }
        val tasks = entries(state).sortedWith(compareBy({ it.seen }, { it.id }))
        val readAt = state.optLong("read_at", 0)
        _chat.value = TaskChat(tasks, tasks.count { it.seen > readAt }, state.optLong("last_new", 0))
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
                )
            }.getOrNull()
        }
    }

    private fun json(t: TaskEntry) = JSONObject().apply {
        put("id", t.id); put("list", t.list); put("href", t.href); t.etag?.let { put("etag", it) }
        put("uid", t.uid); put("title", t.title); put("notes", t.notes)
        t.due?.let { put("due", it) }; put("all_day", t.allDay); put("seen", t.seen); put("ics", t.ics)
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
