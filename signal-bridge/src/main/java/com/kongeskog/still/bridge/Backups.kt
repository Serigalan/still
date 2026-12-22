package com.kongeskog.still.bridge

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** How often a backup is written on its own; with [Off] only by hand. */
enum class BackupEvery(val millis: Long) { Off(0), Daily(DAY), Weekly(7 * DAY) }

private const val HOUR = 60 * 60 * 1000L
private const val DAY = 24 * HOUR

/** Why the last backup did not work. */
enum class BackupProblem { NoFolder, NoKey, Failed }

data class BackupConfig(
    /** Turned on, which takes a folder. */
    val on: Boolean,
    val folder: Uri?,
    val folderName: String?,
    val every: BackupEvery,
    val keep: Int,
    /** When the last backup was written, in milliseconds; 0 for never. */
    val lastAt: Long,
    val lastProblem: BackupProblem?,
    /** From when on the next one is written on its own; null if none is. */
    val nextAt: Long?,
)

/**
 * From when on the next scheduled backup is written: at night, once [every] has nearly passed since
 * the last one at [lastAt], or six hours late at the latest. After a failure at [failedAt] it is
 * tried again six hours later.
 */
internal fun nextBackup(every: BackupEvery, lastAt: Long, failedAt: Long?, zone: ZoneId = ZoneId.systemDefault()): Long? {
    if (every == BackupEvery.Off) return null
    val from = Instant.ofEpochMilli(lastAt + every.millis - HOUR).atZone(zone)
    val night = when {
        from.hour in NIGHT -> from
        from.hour < NIGHT.first -> from.truncatedTo(ChronoUnit.DAYS).withHour(NIGHT.first)
        else -> from.truncatedTo(ChronoUnit.DAYS).plusDays(1).withHour(NIGHT.first)
    }
    val at = minOf(night.toInstant().toEpochMilli(), lastAt + every.millis + 6 * HOUR)
    return if (failedAt == null) at else maxOf(at, failedAt + 6 * HOUR)
}

private val NIGHT = 2..5

/** Why something with the backup in Signal's cloud did not work. */
enum class CloudProblem { Offline, Wait, TooLarge, NoBackup, Unreadable, Failed }

data class CloudConfig(
    val on: Boolean,
    val every: BackupEvery,
    /** When the last backup was written, in milliseconds, and its size; 0 for never. */
    val lastAt: Long,
    val bytes: Long,
    val lastProblem: CloudProblem?,
    /** From when on the next one is written on its own; null if none is. */
    val nextAt: Long?,
)

/** How a restore goes, step by step. */
sealed interface RestoreStep {
    data class Reading(val status: String?) : RestoreStep
    data class Media(val done: Int, val total: Int) : RestoreStep
    data class Done(val messages: Int, val media: Int) : RestoreStep
    data class Problem(val problem: RestoreProblem) : RestoreStep
}

enum class RestoreProblem { NoBackup, InvalidKey, WrongKey, OtherAccount, Damaged, Failed }

/** A snapshot found in a backup folder. */
class BackupSnapshot internal constructor(internal val dir: SafDir, internal val files: SafDir?, val at: Long)

/**
 * Backups in Signal's on-device folder format: `SignalBackups/signal-backup-…/{metadata, main,
 * files}` with the media in `SignalBackups/files/`. The core writes a snapshot into a staging
 * folder; this copies it into the folder the user chose, keeps the newest few and removes media
 * no snapshot uses any more. Signal-Android reads the same folders.
 */
object Backups {
    private const val PREFS = "backups"
    private const val FOLDER = "folder"
    private const val EVERY = "every"
    private const val ON = "on"
    private const val KEEP = "keep"
    private const val LAST_AT = "last_at"
    private const val LAST_TRY = "last_try"
    private const val LAST_PROBLEM = "last_problem"
    private const val RESTORE_AFTER_LINK = "restore_after_link"
    private const val CLOUD_ON = "cloud_on"
    private const val CLOUD_EVERY = "cloud_every"
    private const val CLOUD_LAST_TRY = "cloud_last_try"
    private const val CLOUD_LAST_PROBLEM = "cloud_last_problem"

    private const val MAIN_DIR = "SignalBackups"
    private const val FILES_DIR = "files"
    private const val PREFIX = "signal-backup-"
    private const val TMP = "-tmp"
    private const val NO_MEDIA = ".nomedia"

    /** On mobile data a scheduled cloud backup waits for Wi-Fi, but not longer than this. */
    private const val WAIT_FOR_WIFI = 7 * DAY

    private val lock = Mutex()
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running
    private val _cloudRunning = MutableStateFlow(false)
    val cloudRunning: StateFlow<Boolean> = _cloudRunning
    private val _changed = MutableStateFlow(0)
    /** Bumps whenever the configuration or the last result changes. */
    val changed: StateFlow<Int> = _changed

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun config(context: Context): BackupConfig {
        val p = prefs(context)
        val folder = p.getString(FOLDER, null)?.let(Uri::parse)
        val every = p.getString(EVERY, null)?.let { runCatching { BackupEvery.valueOf(it) }.getOrNull() } ?: BackupEvery.Off
        val lastAt = p.getLong(LAST_AT, 0)
        val problem = p.getString(LAST_PROBLEM, null)?.let { runCatching { BackupProblem.valueOf(it) }.getOrNull() }
        // Whoever had chosen a folder before there was a switch has backups, if only by hand.
        val on = folder != null && p.getBoolean(ON, true)
        return BackupConfig(
            on = on,
            folder = folder,
            folderName = folder?.let { folderLabel(it) },
            every = every,
            keep = p.getInt(KEEP, 2),
            lastAt = lastAt,
            lastProblem = problem,
            nextAt = if (!on) null else nextBackup(every, lastAt, problem?.let { p.getLong(LAST_TRY, 0) }),
        )
    }

    /** The folder's path below the storage root, as the file picker shows it. */
    private fun folderLabel(uri: Uri): String {
        val id = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return uri.toString()
        return id.substringAfter(':').ifEmpty { id.substringBefore(':') }
    }

    /** Keeps the user's choice of folder, with lasting permission to write there. */
    fun setFolder(context: Context, uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
        val old = prefs(context).getString(FOLDER, null)
        if (old != null && old != uri.toString()) {
            runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(old), flags) }
        }
        prefs(context).edit().putString(FOLDER, uri.toString()).remove(LAST_PROBLEM).apply()
        _changed.value++
    }

    fun setEvery(context: Context, every: BackupEvery) {
        prefs(context).edit().putString(EVERY, every.name).apply()
        _changed.value++
    }

    /** Turns the backups on, weekly unless another rhythm was chosen before, or off. What is in the folder stays. */
    fun setOn(context: Context, on: Boolean) {
        val every = prefs(context).getString(EVERY, null) ?: (if (on) BackupEvery.Weekly else BackupEvery.Off).name
        prefs(context).edit().putBoolean(ON, on).putString(EVERY, every).apply()
        _changed.value++
    }

    fun setKeep(context: Context, keep: Int) {
        prefs(context).edit().putInt(KEEP, keep.coerceIn(1, 30)).apply()
        _changed.value++
    }

    /** True when a scheduled backup should be written now. */
    fun due(context: Context, now: Long = System.currentTimeMillis()): Boolean = config(context).nextAt?.let { now >= it } ?: false

    /** The backup in Signal's cloud; null unless this is the account's main device and has its recovery key. */
    suspend fun cloud(context: Context, client: SignalClient): CloudConfig? {
        val state = client.cloudBackupState()?.takeIf { it.available } ?: return null
        val p = prefs(context)
        val on = p.getBoolean(CLOUD_ON, false)
        val every = p.getString(CLOUD_EVERY, null)?.let { runCatching { BackupEvery.valueOf(it) }.getOrNull() } ?: BackupEvery.Daily
        val problem = p.getString(CLOUD_LAST_PROBLEM, null)?.let { runCatching { CloudProblem.valueOf(it) }.getOrNull() }
        return CloudConfig(
            on = on,
            every = every,
            lastAt = state.at,
            bytes = state.bytes,
            lastProblem = problem,
            nextAt = if (!on) null else nextBackup(every, state.at, problem?.let { p.getLong(CLOUD_LAST_TRY, 0) }),
        )
    }

    /** Turns the cloud backup on. It is turned off by [deleteCloud]. */
    fun setCloudOn(context: Context) {
        prefs(context).edit().putBoolean(CLOUD_ON, true).apply()
        _changed.value++
    }

    fun setCloudEvery(context: Context, every: BackupEvery) {
        prefs(context).edit().putString(CLOUD_EVERY, every.name).apply()
        _changed.value++
    }

    /** Writes the scheduled backup to Signal's cloud if it is time to, or else sees to it that Signal keeps the last one. */
    suspend fun keepCloud(context: Context, client: SignalClient, now: Long = System.currentTimeMillis()) {
        val c = cloud(context, client)?.takeIf { it.on } ?: return
        if (c.nextAt != null && now >= c.nextAt) {
            val metered = context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered != false
            if (!metered || now - c.lastAt >= c.every.millis + WAIT_FOR_WIFI) backUpToCloud(context, client)
        } else {
            lock.withLock { client.refreshCloudBackup() }
        }
    }

    /** Writes a backup to Signal's cloud now, in place of the one there. Null when it worked. */
    suspend fun backUpToCloud(context: Context, client: SignalClient): CloudProblem? = lock.withLock {
        _cloudRunning.value = true
        val staging = File(context.noBackupFilesDir, "cloud_staging")
        val problem = try {
            problemOf(client.writeCloudBackup(staging.path)?.outcome)
        } finally {
            withContext(Dispatchers.IO) { staging.deleteRecursively() }
            _cloudRunning.value = false
        }
        prefs(context).edit().apply {
            putLong(CLOUD_LAST_TRY, System.currentTimeMillis())
            if (problem == null) remove(CLOUD_LAST_PROBLEM) else putString(CLOUD_LAST_PROBLEM, problem.name)
        }.apply()
        _changed.value++
        problem
    }

    /** Turns the cloud backup off and removes it from Signal. Null when it worked; otherwise it stays on. */
    suspend fun deleteCloud(context: Context, client: SignalClient): CloudProblem? = lock.withLock {
        _cloudRunning.value = true
        val problem = try {
            problemOf(client.deleteCloudBackup()?.outcome)
        } finally {
            _cloudRunning.value = false
        }
        if (problem == null) prefs(context).edit().remove(CLOUD_ON).remove(CLOUD_LAST_PROBLEM).remove(CLOUD_LAST_TRY).apply()
        _changed.value++
        problem
    }

    /** Reads the backup in Signal's cloud back in: how many messages were not there yet, or why not. */
    suspend fun restoreFromCloud(client: SignalClient): Pair<Int, CloudProblem?> = lock.withLock {
        val read = client.readCloudBackup()
        (read?.messages?.toInt() ?: 0) to problemOf(read?.outcome)
    }

    private fun problemOf(outcome: Int?): CloudProblem? = when (outcome) {
        0 -> null
        3 -> CloudProblem.Offline
        4 -> CloudProblem.Wait
        5 -> CloudProblem.TooLarge
        6 -> CloudProblem.NoBackup
        7 -> CloudProblem.Unreadable
        else -> CloudProblem.Failed
    }

    /** Asks that the restore screen opens once Still is linked. */
    fun restoreAfterLink(context: Context, on: Boolean) = prefs(context).edit().putBoolean(RESTORE_AFTER_LINK, on).apply()

    /** True once, if a restore was asked for before linking. */
    fun takeRestoreAfterLink(context: Context): Boolean {
        val p = prefs(context)
        val asked = p.getBoolean(RESTORE_AFTER_LINK, false)
        if (asked) p.edit().remove(RESTORE_AFTER_LINK).apply()
        return asked
    }

    /** Writes a backup into the chosen folder now. Null when it worked. */
    suspend fun backUp(context: Context, client: SignalClient): BackupProblem? = lock.withLock {
        _running.value = true
        val now = System.currentTimeMillis()
        val problem = try {
            withContext(Dispatchers.IO) { write(context, client, now) }
        } catch (t: Throwable) {
            Log.w("StillBackup", "Backup failed: ${t.javaClass.simpleName}")
            BackupProblem.Failed
        } finally {
            _running.value = false
        }
        prefs(context).edit().apply {
            putLong(LAST_TRY, now)
            if (problem == null) putLong(LAST_AT, now).remove(LAST_PROBLEM) else putString(LAST_PROBLEM, problem.name)
        }.apply()
        _changed.value++
        problem
    }

    private suspend fun write(context: Context, client: SignalClient, now: Long): BackupProblem? {
        val tree = config(context).folder ?: return BackupProblem.NoFolder
        val resolver = context.contentResolver
        val root = SafDir.root(resolver, tree) ?: return BackupProblem.NoFolder
        val backups = mainDir(root, create = true) ?: return BackupProblem.NoFolder
        if (backups.child(NO_MEDIA) == null) backups.createFile(NO_MEDIA)
        val files = backups.makeDir(FILES_DIR) ?: return BackupProblem.Failed

        // Left over from a backup that stopped half-way.
        backups.list().filter { it.isDir && it.name.startsWith(PREFIX) && it.name.endsWith(TMP) }.forEach { backups.delete(it) }

        val folders = files.list().filter { it.isDir }.associateBy { it.name }.toMutableMap()
        val existing = folders.values.flatMap { files.dir(it).list() }.filter { !it.isDir }.map { it.name }

        val staging = File(context.noBackupFilesDir, "backup_staging")
        try {
            val written = client.writeLocalBackup(staging.path, existing) ?: return BackupProblem.Failed
            when (written.outcome) {
                0 -> Unit
                1 -> return BackupProblem.NoKey
                else -> return BackupProblem.Failed
            }
            val name = snapshotName(now)
            val snapshot = backups.makeDir(name + TMP) ?: return BackupProblem.Failed
            for (part in listOf("metadata", "main", "files")) {
                if (!copyIn(resolver, File(staging, part), snapshot, part)) return BackupProblem.Failed
            }
            for (media in written.newMedia) {
                val folderName = media.take(2)
                val folder = folders[folderName]?.let { files.dir(it) }
                    ?: files.makeDir(folderName)?.also { d -> folders[folderName] = SafDir.Entry(d.docId, folderName, true, 0) }
                    ?: return BackupProblem.Failed
                val source = File(File(staging, "media"), media)
                if (!copyIn(resolver, source, folder, media)) return BackupProblem.Failed
                source.delete()
            }
            if (!snapshot.rename(name)) return BackupProblem.Failed
            prune(backups, files, config(context).keep)
            return null
        } finally {
            staging.deleteRecursively()
        }
    }

    /** Keeps the newest [keep] snapshots, then removes media none of them names. */
    private fun prune(backups: SafDir, files: SafDir, keep: Int) {
        val snapshots = backups.list()
            .filter { it.isDir && it.name.startsWith(PREFIX) && !it.name.endsWith(TMP) }
            .sortedByDescending { it.name }
        snapshots.drop(keep).forEach { backups.delete(it) }
        val used = HashSet<String>()
        for (s in snapshots.take(keep)) {
            val dir = backups.dir(s)
            val list = dir.child("files") ?: return // can't tell what is in use: keep everything
            val bytes = backups.resolver.openInputStream(dir.fileUri(list))?.use { it.readBytes() } ?: return
            used += parseFilesList(bytes)
        }
        for (folder in files.list().filter { it.isDir }) {
            val dir = files.dir(folder)
            dir.list().filter { !it.isDir && it.name !in used }.forEach { dir.delete(it) }
        }
    }

    /** Copies a file into the folder; a half-written copy is removed, so it never counts as there. */
    private fun copyIn(resolver: ContentResolver, source: File, dir: SafDir, name: String): Boolean {
        val uri = dir.createFile(name) ?: return false
        val ok = try {
            resolver.openOutputStream(uri, "w")?.use { out -> source.inputStream().use { it.copyTo(out) }; true } ?: false
        } catch (t: Throwable) {
            false
        }
        if (!ok) runCatching { DocumentsContract.deleteDocument(resolver, uri) }
        return ok
    }

    private fun mainDir(root: SafDir, create: Boolean): SafDir? {
        root.childDir(MAIN_DIR)?.let { return it }
        // The folder chosen may be SignalBackups itself.
        val list = root.list()
        if (list.any { it.isDir && it.name == FILES_DIR } && (root.name == MAIN_DIR || list.any { it.isDir && it.name.startsWith(PREFIX) })) return root
        return if (create) root.makeDir(MAIN_DIR) else null
    }

    private fun snapshotName(now: Long): String =
        PREFIX + SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(now))

    private fun snapshotTime(name: String): Long? = runCatching {
        SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            .parse(name.removePrefix(PREFIX))?.time
    }.getOrNull()

    /** Reads a snapshot's `files` list: length-prefixed protos with one string field. */
    fun parseFilesList(bytes: ByteArray): List<String> {
        val names = ArrayList<String>()
        var i = 0
        fun varint(): Int? {
            var shift = 0
            var v = 0
            while (i < bytes.size && shift < 35) {
                val b = bytes[i++].toInt() and 0xff
                v = v or ((b and 0x7f) shl shift)
                if (b and 0x80 == 0) return v
                shift += 7
            }
            return null
        }
        while (i < bytes.size) {
            val len = varint() ?: break
            val end = i + len
            if (len < 0 || end > bytes.size) break
            while (i < end) {
                val tag = varint() ?: break
                if (tag != 0x0a) { i = end; break }
                val n = varint() ?: break
                if (i + n > end) { i = end; break }
                names += String(bytes, i, n, Charsets.UTF_8)
                i += n
            }
            i = end
        }
        return names
    }

    /** The newest snapshot in a folder the user picked: SignalBackups, or the folder above it. */
    suspend fun newestSnapshot(context: Context, tree: Uri): BackupSnapshot? = withContext(Dispatchers.IO) {
        val root = SafDir.root(context.contentResolver, tree) ?: return@withContext null
        val backups = mainDir(root, create = false) ?: return@withContext null
        val newest = backups.list()
            .filter { it.isDir && it.name.startsWith(PREFIX) && !it.name.endsWith(TMP) }
            .mapNotNull { e -> snapshotTime(e.name)?.let { e to it } }
            .maxByOrNull { it.second } ?: return@withContext null
        BackupSnapshot(backups.dir(newest.first), backups.childDir(FILES_DIR), newest.second)
    }

    /** Restores a snapshot: messages first, then each media file. */
    suspend fun restore(context: Context, client: SignalClient, snapshot: BackupSnapshot, key: String, onStep: (RestoreStep) -> Unit) {
        val staging = File(context.noBackupFilesDir, "restore_staging")
        try {
            withContext(Dispatchers.IO) {
                staging.deleteRecursively()
                staging.mkdirs()
                val resolver = context.contentResolver
                for (part in listOf("metadata", "main")) {
                    val entry = snapshot.dir.child(part)
                    if (entry == null) { onStep(RestoreStep.Problem(RestoreProblem.Damaged)); return@withContext }
                    resolver.openInputStream(snapshot.dir.fileUri(entry))?.use { input ->
                        File(staging, part).outputStream().use { input.copyTo(it) }
                    }
                }
                onStep(RestoreStep.Reading(null))
                val read = client.readLocalBackup(staging.path, key)
                if (read == null) { onStep(RestoreStep.Problem(RestoreProblem.Failed)); return@withContext }
                val problem = when (read.outcome) {
                    0 -> null
                    1 -> RestoreProblem.InvalidKey
                    2 -> RestoreProblem.WrongKey
                    3 -> RestoreProblem.OtherAccount
                    4 -> RestoreProblem.Damaged
                    else -> RestoreProblem.Failed
                }
                if (problem != null) { onStep(RestoreStep.Problem(problem)); return@withContext }
                File(staging, "main").delete()
                val media = read.media
                var filled = 0
                val folders = snapshot.files?.list()?.filter { it.isDir }?.associateBy { it.name }.orEmpty()
                val listed = HashMap<String, List<SafDir.Entry>>()
                media.forEachIndexed { index, name ->
                    onStep(RestoreStep.Media(index, media.size))
                    val folder = folders[name.take(2)] ?: return@forEachIndexed
                    val dir = snapshot.files!!.dir(folder)
                    val entry = listed.getOrPut(folder.name) { dir.list() }.firstOrNull { it.name == name } ?: return@forEachIndexed
                    val copy = File(staging, "m")
                    val ok = resolver.openInputStream(dir.fileUri(entry))?.use { input -> copy.outputStream().use { input.copyTo(it) }; true } ?: false
                    if (ok && client.restoreBackupMedia(name, copy.path)) filled++
                }
                client.finishBackupRestore()
                onStep(RestoreStep.Done(read.messages.toInt(), filled))
            }
        } catch (t: Throwable) {
            Log.w("StillBackup", "Restore failed: ${t.javaClass.simpleName}")
            client.finishBackupRestore()
            onStep(RestoreStep.Problem(RestoreProblem.Failed))
        } finally {
            withContext(Dispatchers.IO) { staging.deleteRecursively() }
        }
    }
}

/** A folder inside a tree the user granted, through DocumentsContract alone. */
internal class SafDir(val resolver: ContentResolver, private val tree: Uri, val docId: String, val name: String) {
    data class Entry(val docId: String, val name: String, val isDir: Boolean, val size: Long)

    private val uri: Uri get() = DocumentsContract.buildDocumentUriUsingTree(tree, docId)

    fun fileUri(e: Entry): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, e.docId)

    fun list(): List<Entry> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
        return runCatching {
            resolver.query(children, columns, null, null, null)?.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        add(Entry(c.getString(0), c.getString(1) ?: "", c.getString(2) == Document.MIME_TYPE_DIR, if (c.isNull(3)) 0 else c.getLong(3)))
                    }
                }
            }
        }.getOrNull().orEmpty()
    }

    fun dir(e: Entry) = SafDir(resolver, tree, e.docId, e.name)
    fun child(name: String): Entry? = list().firstOrNull { it.name == name }
    fun childDir(name: String): SafDir? = child(name)?.takeIf { it.isDir }?.let(::dir)

    fun makeDir(name: String): SafDir? = childDir(name) ?: runCatching {
        DocumentsContract.createDocument(resolver, uri, Document.MIME_TYPE_DIR, name)
    }.getOrNull()?.let { SafDir(resolver, tree, DocumentsContract.getDocumentId(it), name) }

    fun createFile(name: String): Uri? = runCatching { DocumentsContract.createDocument(resolver, uri, "application/octet-stream", name) }.getOrNull()

    fun delete(e: Entry): Boolean = runCatching { DocumentsContract.deleteDocument(resolver, fileUri(e)) }.getOrDefault(false)

    fun rename(newName: String): Boolean = runCatching { DocumentsContract.renameDocument(resolver, uri, newName) != null }.getOrDefault(false)

    companion object {
        fun root(resolver: ContentResolver, tree: Uri): SafDir? = runCatching {
            val id = DocumentsContract.getTreeDocumentId(tree)
            val name = resolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, id), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: ""
            SafDir(resolver, tree, id, name)
        }.getOrNull()
    }
}
