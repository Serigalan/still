package com.kongeskog.still

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.UUID

private const val MAX_IMPORT_BYTES = 100L * 1024L * 1024L

/** Ephemeral staging dir for freshly picked/recorded files before Rust vaults & deletes them. */
private fun outboxDir(context: Context) = File(context.cacheDir, "outbox").apply { mkdirs() }

/** Deletes any temporary decrypted copies handed to external viewer apps. */
fun clearOpenCache(context: Context) {
    File(context.cacheDir, "open").deleteRecursively()
}

/** Sweeps stale plaintext staging files left behind if a previous send/record crashed. */
fun clearOutboxCache(context: Context) {
    File(context.cacheDir, "outbox").deleteRecursively()
}

class Imported(val path: String, val contentType: String, val name: String?)

/** Copies a picked photo or document into ephemeral staging (capped at Signal's 100 MiB limit) so Rust can vault it. */
fun importUri(context: Context, uri: Uri): Imported? {
    val scheme = uri.scheme
    if (scheme == null || scheme == "file") {
        // Mudita's ImagePickerActivity returns a raw MediaStore _data filesystem path via Uri.parse(path),
        // which has scheme == null (and uri.toString() preserves filenames containing '#' or '?').
        val rawPath = if (scheme == null) uri.toString() else uri.path
        return rawPath?.takeIf { it.isNotBlank() }?.let { importLocalPath(context, it) }
    }
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
    val extFromName = name?.substringAfterLast('.', "")?.lowercase(Locale.US).orEmpty()
    val rawType = resolver.getType(uri)
    val type = when {
        !rawType.isNullOrBlank() && rawType != "application/octet-stream" -> rawType
        extFromName.isNotEmpty() -> mimeTypeForExtension(extFromName)
        else -> rawType ?: "application/octet-stream"
    }
    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(type)
        ?: extFromName.filter { it.isLetterOrDigit() }.ifEmpty { "bin" }
    val stream = try {
        resolver.openInputStream(uri)
    } catch (_: Exception) {
        null
    }
    if (stream == null) {
        Log.w("Still", "Could not open attachment stream (scheme=$scheme)")
        return null
    }
    return copyToOutbox(context, stream, type, name, extension)
}

private fun importLocalPath(context: Context, rawPath: String): Imported? {
    val canonical = runCatching { File(rawPath).canonicalFile }.getOrNull() ?: return null
    // Never import from Still's own private app directory via an external file path.
    val appData = runCatching { context.dataDir.canonicalFile }.getOrNull()
    if (appData != null && (canonical == appData || canonical.path.startsWith(appData.path + File.separator))) {
        return null
    }
    val name = canonical.name.ifBlank { null }
    val ext = canonical.extension.lowercase(Locale.US)
    val type = mimeTypeForExtension(ext)
    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(type)
        ?: ext.filter { it.isLetterOrDigit() }.ifEmpty { "bin" }
    val stream: InputStream = try {
        FileInputStream(canonical)
    } catch (_: Exception) {
        openMediaStoreByPath(context, rawPath) ?: openMediaStoreByPath(context, canonical.path)
    } ?: run {
        Log.w("Still", "Could not open local photo path")
        return null
    }
    return copyToOutbox(context, stream, type, name, extension)
}

@Suppress("DEPRECATION")
private fun openMediaStoreByPath(context: Context, path: String): InputStream? = try {
    val resolver = context.contentResolver
    val projection = arrayOf(MediaStore.Images.Media._ID)
    val selection = "${MediaStore.MediaColumns.DATA} = ?"
    resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, projection, selection, arrayOf(path), null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val id = cursor.getLong(0)
            val contentUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
            resolver.openInputStream(contentUri)
        } else {
            null
        }
    }
} catch (_: Exception) {
    null
}

private fun mimeTypeForExtension(ext: String): String {
    if (ext.isNotEmpty()) {
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
    }
    return when (ext) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "heic", "heif" -> "image/heic"
        "bmp" -> "image/bmp"
        else -> "application/octet-stream"
    }
}

private fun copyToOutbox(context: Context, input: InputStream, type: String, name: String?, extension: String): Imported? {
    val target = File(outboxDir(context), "out-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}.$extension")
    return try {
        var total = 0L
        val buf = ByteArray(64 * 1024)
        input.use { src ->
            FileOutputStream(target).use { out ->
                while (true) {
                    val n = src.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_IMPORT_BYTES) {
                        target.delete()
                        return null
                    }
                    out.write(buf, 0, n)
                }
            }
        }
        if (total > 0L) Imported(target.path, type, name) else {
            target.delete()
            null
        }
    } catch (_: Exception) {
        target.delete()
        null
    }
}

/** Hands an already-materialized file to whichever app can show it, deleting ephemeral files if launch fails. */
fun launchFileViewer(context: Context, file: File, contentType: String, ephemeral: Boolean): Boolean = try {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    context.startActivity(
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, contentType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
    )
    true
} catch (_: Exception) {
    if (ephemeral) file.delete()
    false
}

/**
 * Copies a file into the shared Download folder under its own name; if that name is taken, the
 * system adds a number. No permission is needed for files the app adds there itself.
 */
fun saveToDownloads(context: Context, source: File, name: String, contentType: String): Boolean {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name.replace('/', '_').ifBlank { "file" })
        put(MediaStore.Downloads.MIME_TYPE, contentType.ifBlank { "application/octet-stream" })
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val uri = try {
        resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
    } catch (_: Exception) {
        null
    } ?: return false
    return try {
        val out = resolver.openOutputStream(uri) ?: throw IllegalStateException("no output")
        out.use { sink -> FileInputStream(source).use { it.copyTo(sink) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        true
    } catch (e: Exception) {
        Log.w("Still", "Could not save attachment: ${e.javaClass.simpleName}")
        runCatching { resolver.delete(uri, null, null) }
        false
    }
}

/** Records one voice note at a time, in the AAC format Signal uses for them. */
class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    /** When the current recording began, or null. Compose state, so the composer follows it. */
    val since = mutableStateOf<Long?>(null)

    fun start(): Boolean = try {
        val target = File(outboxDir(context), "out-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}.m4a")
        recorder = MediaRecorder(context).apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioChannels(1)
            setAudioSamplingRate(44_100)
            setAudioEncodingBitRate(32_000)
            setOutputFile(target.path)
            prepare()
            start()
        }
        file = target
        since.value = System.currentTimeMillis()
        true
    } catch (_: Exception) {
        release()
        false
    }

    /** Ends the recording and returns its file, or null if nothing usable was recorded. */
    fun finish(): File? {
        val result = file
        val ok = try {
            recorder?.stop()
            true
        } catch (_: Exception) {
            false // stopped before any audio arrived
        }
        release()
        if (!ok || result == null || result.length() == 0L) {
            result?.delete()
            return null
        }
        return result
    }

    fun cancel() {
        try { recorder?.stop() } catch (_: Exception) { }
        file?.delete()
        release()
    }

    private fun release() {
        recorder?.release()
        recorder = null
        file = null
        since.value = null
    }
}

/** Serves decrypted bytes to the media framework, and zeroes them once it lets go of them. */
private class ZeroingSource(private val bytes: ByteArray) : MediaDataSource() {
    private val lock = Any()
    private var closed = false

    override fun getSize(): Long = bytes.size.toLong()

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position < 0) return -1
        if (size <= 0) return 0
        synchronized(lock) {
            if (closed || position >= bytes.size) return -1
            val count = minOf(size, (bytes.size - position).toInt())
            System.arraycopy(bytes, position.toInt(), buffer, offset, count)
            return count
        }
    }

    override fun close() {
        synchronized(lock) {
            if (!closed) {
                closed = true
                bytes.fill(0)
            }
        }
    }
}

/** Why a voice note that was asked for is not heard. */
enum class NotHeard { VolumeAtZero, CannotBePlayed }

/**
 * Plays one voice note at a time, decrypting `.stla` off the main thread into a zeroizing
 * [MediaDataSource]. Also knows how long voice notes are, since Signal does not send it along.
 */
class VoicePlayer(context: Context) {
    private val audio by lazy { context.getSystemService(AudioManager::class.java) }
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    /** Music pauses for a voice note, and a voice note stops for whatever else is to be heard, such as a call. */
    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener({ change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stop()
            }, Handler(Looper.getMainLooper()))
            .build()
    }
    private var player: MediaPlayer? = null
    private var pendingJob: Job? = null
    private var tickJob: Job? = null
    /** The attachment that is playing, or null. */
    val playing = mutableStateOf<Long?>(null)
    /** How far the playing voice note has got, in whole seconds. */
    val position = mutableIntStateOf(0)
    /** The length of each voice note measured so far, in seconds, by attachment. */
    val lengths = mutableStateMapOf<Long, Int>()
    /** How fast voice notes play: 1, 1.5 or 2 times. */
    val speed = mutableFloatStateOf(1f)
    /** Told which voice note played to its end, so that the next one can follow. */
    var onFinished: ((Long) -> Unit)? = null
    /** Told why there is nothing to hear, so that it can be shown. */
    var onNotHeard: ((NotHeard) -> Unit)? = null
    private val measuring = HashSet<Long>()
    /** One voice note is decrypted at a time for measuring, so a long chat does not fill memory. */
    private val measureLock = Mutex()

    /** Finds out how long a voice note on this phone is, once; [lengths] gets the answer. */
    fun measure(scope: CoroutineScope, id: Long, path: String, readBytes: (String) -> ByteArray?) {
        if (id in lengths || !measuring.add(id)) return
        scope.launch {
            val seconds = measureLock.withLock { withContext(Dispatchers.IO) { lengthOf(path, readBytes) } }
            if (seconds != null) lengths[id] = seconds
        }
    }

    private fun lengthOf(path: String, readBytes: (String) -> ByteArray?): Int? {
        val bytes = if (path.endsWith(".stla")) readBytes(path) ?: return null else null
        val millis = try {
            fromMetadata(bytes, path) ?: fromPlayer(bytes, path)
        } finally {
            bytes?.fill(0)
        }
        return millis?.takeIf { it > 0 }?.let { ((it + 500) / 1000).toInt().coerceAtLeast(1) }
    }

    /** The length the file states. A copy of the bytes is used, since closing a source zeroes them. */
    private fun fromMetadata(bytes: ByteArray?, path: String): Long? {
        val retriever = MediaMetadataRetriever()
        return try {
            if (bytes != null) retriever.setDataSource(ZeroingSource(bytes.copyOf())) else retriever.setDataSource(path)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }
        } catch (_: Exception) {
            null
        } finally {
            try { retriever.release() } catch (_: Exception) { }
        }
    }

    /** Some recordings, such as bare AAC, state no length: the player estimates it instead. */
    private fun fromPlayer(bytes: ByteArray?, path: String): Long? {
        val mp = MediaPlayer()
        return try {
            if (bytes != null) mp.setDataSource(ZeroingSource(bytes.copyOf())) else mp.setDataSource(path)
            mp.prepare()
            mp.duration.toLong().takeIf { it > 0 }
        } catch (_: Exception) {
            null
        } finally {
            try { mp.release() } catch (_: Exception) { }
        }
    }

    fun toggle(scope: CoroutineScope, id: Long, path: String, readBytes: (String) -> ByteArray?) {
        if (playing.value == id) return stop()
        end()
        playing.value = id
        pendingJob = scope.launch {
            val bytes = if (path.endsWith(".stla")) {
                withContext(Dispatchers.IO) { readBytes(path) }
            } else {
                null
            }
            if (path.endsWith(".stla") && bytes == null) {
                fail()
                return@launch
            }
            if (playing.value != id) {
                bytes?.fill(0)
                return@launch
            }
            val mp = MediaPlayer()
            player = mp
            var dataSourceAttached = false
            try {
                mp.setAudioAttributes(attributes)
                if (bytes != null) {
                    mp.setDataSource(ZeroingSource(bytes))
                    dataSourceAttached = true
                } else {
                    mp.setDataSource(path)
                }
                mp.setOnCompletionListener {
                    end()
                    onFinished?.invoke(id)
                    // Music goes on once no other voice note follows.
                    if (playing.value == null) audio.abandonAudioFocusRequest(focus)
                }
                mp.setOnErrorListener { _, what, extra ->
                    Log.w("VoicePlayer", "A voice note broke off: $what, $extra")
                    fail()
                    true
                }
                withContext(Dispatchers.IO) { mp.prepare() }
                if (id !in lengths && mp.duration > 0) lengths[id] = ((mp.duration + 500) / 1000).coerceAtLeast(1)
                untilAudible()
                audio.requestAudioFocus(focus)
                mp.start()
                if (speed.floatValue != 1f) applySpeed(mp)
                // Whole seconds only, so the screen redraws once a second at most.
                tickJob = scope.launch {
                    while (player === mp) {
                        position.intValue = try { mp.currentPosition / 1000 } catch (_: IllegalStateException) { break }
                        delay(250)
                    }
                }
            } catch (e: Exception) {
                if (!dataSourceAttached) bytes?.fill(0)
                // Otherwise it was stopped meanwhile, and the voice note asked for since must play on.
                if (player === mp) {
                    Log.w("VoicePlayer", "Could not play a voice note", e)
                    fail()
                }
            }
        }
    }

    /**
     * With the media volume at zero a voice note would play unheard, so it begins once that is
     * turned up. It is easily overlooked: the Kompakt's own control panel only has the ringtone's.
     */
    private suspend fun untilAudible() {
        if (audible()) return
        onNotHeard?.invoke(NotHeard.VolumeAtZero)
        while (!audible()) delay(250)
    }

    private fun audible() = audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0

    /** Turns the media volume up, to a third at least, which is where Android starts out, and shows it. */
    fun turnUp() {
        val most = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val louder = maxOf(audio.getStreamVolume(AudioManager.STREAM_MUSIC) + 1, most / 3)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, minOf(louder, most), AudioManager.FLAG_SHOW_UI)
    }

    private fun fail() {
        stop()
        onNotHeard?.invoke(NotHeard.CannotBePlayed)
    }

    /** The next speed after the present one: 1, 1.5, 2, then 1 again. Applies at once to what plays. */
    fun nextSpeed() {
        speed.floatValue = when (speed.floatValue) {
            1f -> 1.5f
            1.5f -> 2f
            else -> 1f
        }
        player?.let(::applySpeed)
    }

    private fun applySpeed(mp: MediaPlayer) {
        try {
            if (mp.isPlaying) mp.playbackParams = mp.playbackParams.setSpeed(speed.floatValue)
        } catch (_: Exception) {
            // Some decoders cannot change speed; the note plays on as it was.
        }
    }

    fun stop() {
        if (playing.value == null) return
        end()
        audio.abandonAudioFocusRequest(focus)
    }

    /** Ends what plays, but keeps the sound to itself, since another voice note may follow. */
    private fun end() {
        pendingJob?.cancel()
        pendingJob = null
        tickJob?.cancel()
        tickJob = null
        val mp = player
        player = null
        playing.value = null
        position.intValue = 0
        try { mp?.release() } catch (_: Exception) { }
    }
}
