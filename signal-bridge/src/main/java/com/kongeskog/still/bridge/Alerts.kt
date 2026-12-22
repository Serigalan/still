package com.kongeskog.still.bridge

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/** What announces itself, each with a switch, a content, a sound and a vibration of its own. */
enum class AlertKind(internal val key: String, val call: Boolean) {
    Messages("messages", false), GroupMessages("group_messages", false),
    Calls("calls", true), GroupCalls("group_calls", true),
}

/** The sound of an [AlertKind]: the phone's own, none, or one of those built into the phone. */
sealed interface AlertSound {
    data object Default : AlertSound
    data object Silent : AlertSound
    data class BuiltIn(val uri: String, val title: String) : AlertSound
}

enum class VibrationStrength { Off, Light, Medium, Strong }

enum class VibrationPattern { Short, Long, Double, Triple }

data class Alert(
    val sound: AlertSound = AlertSound.Default,
    val strength: VibrationStrength = VibrationStrength.Off,
    val pattern: VibrationPattern = VibrationPattern.Double,
)

/** A vibration in milliseconds, off and on by turns, beginning with off, and how hard the motor turns while on. */
internal class Pulses(val timings: LongArray, val amplitude: Int)

/**
 * The [pattern] of a [strength]. Many phones cannot vary how hard the motor turns, so a stronger
 * vibration is also a longer one. A call vibrates longer than a message, and ends with the pause
 * before it starts over.
 */
internal fun pulses(strength: VibrationStrength, pattern: VibrationPattern, call: Boolean): Pulses? {
    val (short, amplitude) = when (strength) {
        VibrationStrength.Off -> return null
        VibrationStrength.Light -> 60L to 90
        VibrationStrength.Medium -> 130L to 170
        VibrationStrength.Strong -> 250L to 255
    }
    val beat = if (call) short * 2 else short
    val beats = when (pattern) {
        VibrationPattern.Short -> listOf(beat)
        VibrationPattern.Long -> listOf(beat * 3)
        VibrationPattern.Double -> listOf(beat, beat)
        VibrationPattern.Triple -> listOf(beat, beat, beat)
    }
    val timings = beats.flatMapIndexed { i, on -> listOf(if (i == 0) 0L else 180L, on) }
    return Pulses((if (call) timings + 1000L else timings).toLongArray(), amplitude)
}

/**
 * How each [AlertKind] sounds and vibrates, kept on this phone only. A message's sound is played
 * by Android through the notification's channel; the ringing of a call and every vibration, whose
 * strength a channel does not know, come from here.
 */
object Alerts {
    private const val TAG = "StillAlerts"
    private const val PREFS = "sotto_alerts"
    /** Up to 0.9.0 there was one ringtone for all calls, kept here. */
    private const val OLD_PREFS = "still_call_ringtone"
    private const val DEFAULT = "default"
    private const val SILENT = "silent"
    private const val SYSTEM = "system"

    /** Messages that arrive together, as after a time without a connection, vibrate once. */
    private const val TOGETHER = 3000L
    @Volatile private var lastVibration = 0L

    /** Something that rings or vibrates until it is stopped, or has come to its end. */
    class Handle internal constructor(private val ringtone: Ringtone?, private val vibrator: Vibrator?) {
        fun stop() {
            try { ringtone?.stop() } catch (_: Throwable) { }
            try { vibrator?.cancel() } catch (_: Throwable) { }
        }
    }

    private fun prefs(context: Context, name: String = PREFS) = context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    fun current(context: Context, kind: AlertKind): Alert {
        val p = prefs(context)
        val none = Alert()
        val sound = when {
            p.contains("${kind.key}.mode") -> sound(p.getString("${kind.key}.mode", null), p.getString("${kind.key}.uri", null), p.getString("${kind.key}.label", null))
            kind.call -> prefs(context, OLD_PREFS).let { sound(it.getString("mode", null), it.getString("uri", null), it.getString("label", null)) }
            else -> none.sound
        }
        return Alert(
            sound,
            VibrationStrength.entries.getOrElse(p.getInt("${kind.key}.strength", none.strength.ordinal)) { none.strength },
            VibrationPattern.entries.getOrElse(p.getInt("${kind.key}.pattern", none.pattern.ordinal)) { none.pattern },
        )
    }

    private fun sound(mode: String?, uri: String?, title: String?): AlertSound = when {
        mode == SILENT -> AlertSound.Silent
        mode == SYSTEM && uri != null -> AlertSound.BuiltIn(uri, title.orEmpty())
        else -> AlertSound.Default
    }

    fun save(context: Context, kind: AlertKind, alert: Alert) {
        val sound = alert.sound
        prefs(context).edit()
            .putString("${kind.key}.mode", when (sound) { AlertSound.Default -> DEFAULT; AlertSound.Silent -> SILENT; is AlertSound.BuiltIn -> SYSTEM })
            .putString("${kind.key}.uri", (sound as? AlertSound.BuiltIn)?.uri)
            .putString("${kind.key}.label", (sound as? AlertSound.BuiltIn)?.title)
            .putInt("${kind.key}.strength", alert.strength.ordinal)
            .putInt("${kind.key}.pattern", alert.pattern.ordinal)
            .apply()
    }

    /** The sounds built into the phone for [kind]: its ringtones for a call, its notification sounds for a message. */
    fun builtIn(context: Context, kind: AlertKind): List<AlertSound.BuiltIn> {
        val out = ArrayList<AlertSound.BuiltIn>()
        try {
            val mgr = RingtoneManager(context.applicationContext).apply { setType(type(kind)) }
            mgr.cursor?.use { cursor ->
                while (cursor.moveToNext()) {
                    val title = cursor.getString(RingtoneManager.TITLE_COLUMN_INDEX)?.trim()
                    val uri = mgr.getRingtoneUri(cursor.position)?.toString()
                    if (!title.isNullOrEmpty() && !uri.isNullOrEmpty()) out.add(AlertSound.BuiltIn(uri, title))
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Could not list the phone's sounds: ${t.javaClass.simpleName}")
        }
        return out
    }

    private fun type(kind: AlertKind) = if (kind.call) RingtoneManager.TYPE_RINGTONE else RingtoneManager.TYPE_NOTIFICATION

    internal fun uri(kind: AlertKind, sound: AlertSound): Uri? = when (sound) {
        AlertSound.Default -> RingtoneManager.getDefaultUri(type(kind))
        AlertSound.Silent -> null
        is AlertSound.BuiltIn -> Uri.parse(sound.uri)
    }

    internal fun attributes(usage: Int): AudioAttributes =
        AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

    /** Rings and vibrates for a call until stopped. */
    fun ring(context: Context, kind: AlertKind): Handle {
        val alert = current(context, kind)
        return Handle(play(context, kind, alert.sound, looping = true), vibrationUsage(context, kind)?.let { vibrate(context, kind, alert, it, looping = true) })
    }

    /** Vibrates for a message whose notification has just been shown. */
    internal fun vibrateForMessage(context: Context, kind: AlertKind) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastVibration < TOGETHER) return
        val usage = vibrationUsage(context, kind) ?: return
        if (vibrate(context, kind, current(context, kind), usage, looping = false) != null) lastVibration = now
    }

    /** Lets the sound just chosen for [kind] be heard once. */
    fun trySound(context: Context, kind: AlertKind) = Handle(play(context, kind, current(context, kind).sound, looping = false), null)

    /** Lets the vibration just chosen for [kind] be felt once. */
    fun tryVibration(context: Context, kind: AlertKind) =
        Handle(null, vibrate(context, kind, current(context, kind), AudioAttributes.USAGE_NOTIFICATION, looping = false))

    /**
     * What a vibration is declared as, or null when the phone is to stay still: while it is silent,
     * and under "Do not disturb", except that there Android decides whether calls may come through.
     */
    private fun vibrationUsage(context: Context, kind: AlertKind): Int? {
        if (context.getSystemService(AudioManager::class.java).ringerMode == AudioManager.RINGER_MODE_SILENT) return null
        return when (context.getSystemService(NotificationManager::class.java).currentInterruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_ALL, NotificationManager.INTERRUPTION_FILTER_UNKNOWN -> AudioAttributes.USAGE_NOTIFICATION
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> if (kind.call) AudioAttributes.USAGE_NOTIFICATION_RINGTONE else null
            else -> null
        }
    }

    private fun vibrate(context: Context, kind: AlertKind, alert: Alert, usage: Int, looping: Boolean): Vibrator? {
        val pulses = pulses(alert.strength, alert.pattern, kind.call) ?: return null
        return try {
            val vibrator = context.getSystemService(VibratorManager::class.java).defaultVibrator
            val amplitudes = IntArray(pulses.timings.size) { if (it % 2 == 1) pulses.amplitude else 0 }
            @Suppress("DEPRECATION") // What replaces it came with Android 13; the Kompakt runs 12.
            vibrator.vibrate(VibrationEffect.createWaveform(pulses.timings, amplitudes, if (looping) 0 else -1), attributes(usage))
            vibrator
        } catch (t: Throwable) {
            Log.w(TAG, "Could not vibrate: ${t.javaClass.simpleName}")
            null
        }
    }

    private fun play(context: Context, kind: AlertKind, sound: AlertSound, looping: Boolean): Ringtone? = try {
        uri(kind, sound)?.let { RingtoneManager.getRingtone(context.applicationContext, it) }?.apply {
            audioAttributes = attributes(if (kind.call) AudioAttributes.USAGE_NOTIFICATION_RINGTONE else AudioAttributes.USAGE_NOTIFICATION)
            isLooping = looping
            play()
        }
    } catch (t: Throwable) {
        Log.w(TAG, "Could not play a sound: ${t.javaClass.simpleName}")
        null
    }
}
