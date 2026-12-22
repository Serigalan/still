package com.kongeskog.still.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.serigalan.kompakt.kit.ChoiceRow
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.SectionHeading
import com.serigalan.kompakt.kit.SwitchRow

/** What announces itself, each with a switch and settings of its own. */
enum class NotifyKind(val label: Int, val call: Boolean) {
    Messages(R.string.private_messages, false), GroupMessages(R.string.group_messages, false),
    Calls(R.string.private_calls, true), GroupCalls(R.string.group_calls, true),
}

/** The notification settings pages: [Main] lists the kinds, [Kind] has the switch and settings of one, the others one of these. */
enum class NotifyPage { Main, Kind, Sound, Vibration, Content }

/** The sound chosen: the phone's own without a [uri], or none at all. */
data class SoundUi(val title: String = "", val uri: String? = null, val silent: Boolean = false)

enum class StrengthUi(val label: Int) {
    Off(R.string.off), Light(R.string.vibration_light), Medium(R.string.vibration_medium), Strong(R.string.vibration_strong),
}

enum class PatternUi(val label: Int) {
    Short(R.string.pattern_short), Long(R.string.pattern_long), Double(R.string.pattern_double), Triple(R.string.pattern_triple),
}

enum class ContentUi { NameAndMessage, NameOnly, Nothing }

data class NotifyUi(
    val on: Boolean = true,
    val sound: SoundUi = SoundUi(),
    val strength: StrengthUi = StrengthUi.Off,
    val pattern: PatternUi = PatternUi.Double,
    /** What a notification shows; a call has no message to show. */
    val content: ContentUi = ContentUi.NameAndMessage,
)

interface NotifyActions {
    fun turn(kind: NotifyKind, on: Boolean)
    fun sound(kind: NotifyKind, sound: SoundUi)
    fun strength(kind: NotifyKind, strength: StrengthUi)
    fun pattern(kind: NotifyKind, pattern: PatternUi)
    fun content(kind: NotifyKind, content: ContentUi)
}

@Composable
private fun soundLabel(sound: SoundUi) = when {
    sound.silent -> stringResource(R.string.silent)
    sound.uri == null || sound.title.isBlank() -> stringResource(R.string.system_default)
    else -> sound.title
}

private fun contentLabel(kind: NotifyKind, content: ContentUi) = when (content) {
    ContentUi.NameAndMessage -> R.string.name_and_message
    ContentUi.NameOnly -> if (kind.call) R.string.caller_name else R.string.name_only
    ContentUi.Nothing -> if (kind.call) R.string.no_caller_name else R.string.no_name_or_message
}

/** All of [its] settings on one line, short enough for the overview. */
@Composable
private fun summary(its: NotifyUi): String = if (!its.on) stringResource(R.string.off) else listOfNotNull(
    if (!its.sound.silent && its.sound.uri == null) stringResource(R.string.sound_default) else soundLabel(its.sound),
    if (its.strength == StrengthUi.Off) null else stringResource(its.strength.label),
    stringResource(
        when (its.content) {
            ContentUi.NameAndMessage -> R.string.name_and_text
            ContentUi.NameOnly -> R.string.caller_name
            ContentUi.Nothing -> R.string.no_caller_name
        },
    ),
).joinToString(" · ")

private fun soundTitle(kind: NotifyKind) = if (kind.call) R.string.call_ringtone else R.string.sound

/**
 * The notifications: messages and calls, from one person and in groups. The overview says how each
 * is set; its page has the switch, and below it, while it is on, sound, vibration and content.
 */
@Composable
fun NotificationScreen(
    page: NotifyPage, kind: NotifyKind, state: Map<NotifyKind, NotifyUi>,
    /** The sounds built into the phone for [kind]. */
    sounds: List<RingtoneOption>,
    actions: NotifyActions, onBack: () -> Unit, onOpen: (NotifyPage, NotifyKind) -> Unit,
) {
    val current = state[kind] ?: NotifyUi()
    val title = when (page) {
        NotifyPage.Main -> R.string.notifications
        NotifyPage.Kind -> kind.label
        NotifyPage.Sound -> soundTitle(kind)
        NotifyPage.Vibration -> R.string.vibration
        NotifyPage.Content -> R.string.notification_content
    }
    val label = when (page) {
        NotifyPage.Main -> null
        NotifyPage.Kind -> R.string.notifications
        else -> kind.label
    }
    Screen(stringResource(title), onBack, label = label?.let { stringResource(it) }) {
        val rows = buildList {
            fun row(key: Any, content: @Composable () -> Unit) = add(Entry(key, row = content))
            fun heading(label: Int) = add(Entry(label, heading = true) { SectionHeading(stringResource(label)) })
            when (page) {
                NotifyPage.Main -> NotifyKind.entries.forEach { k ->
                    row(k) { MenuRow(stringResource(k.label), { onOpen(NotifyPage.Kind, k) }, summary(state[k] ?: NotifyUi())) }
                }
                NotifyPage.Kind -> {
                    row("switch") { SwitchRow(stringResource(R.string.notify), current.on, { actions.turn(kind, it) }) }
                    if (current.on) {
                        row("sound") { MenuRow(stringResource(soundTitle(kind)), { onOpen(NotifyPage.Sound, kind) }, soundLabel(current.sound)) }
                        row("vibration") {
                            val strength = stringResource(current.strength.label)
                            MenuRow(
                                stringResource(R.string.vibration), { onOpen(NotifyPage.Vibration, kind) },
                                if (current.strength == StrengthUi.Off) strength else "$strength · ${stringResource(current.pattern.label)}",
                            )
                        }
                        row("content") {
                            MenuRow(stringResource(R.string.notification_content), { onOpen(NotifyPage.Content, kind) }, stringResource(contentLabel(kind, current.content)))
                        }
                    }
                }
                NotifyPage.Sound -> {
                    val chosen = current.sound
                    row("default") { ChoiceRow(stringResource(R.string.system_default), !chosen.silent && chosen.uri == null, { actions.sound(kind, SoundUi()) }) }
                    row("silent") { ChoiceRow(stringResource(R.string.silent), chosen.silent, { actions.sound(kind, SoundUi(silent = true)) }) }
                    sounds.forEach { s -> row(s.uri) { ChoiceRow(s.title, !chosen.silent && chosen.uri == s.uri, { actions.sound(kind, SoundUi(s.title, s.uri)) }) } }
                }
                NotifyPage.Vibration -> {
                    heading(R.string.vibration_strength)
                    StrengthUi.entries.forEach { s -> row(s) { ChoiceRow(stringResource(s.label), current.strength == s, { actions.strength(kind, s) }) } }
                    // How it vibrates only matters while it does.
                    if (current.strength != StrengthUi.Off) {
                        heading(R.string.vibration_pattern)
                        PatternUi.entries.forEach { p -> row(p) { ChoiceRow(stringResource(p.label), current.pattern == p, { actions.pattern(kind, p) }) } }
                    }
                }
                NotifyPage.Content -> ContentUi.entries.filter { !kind.call || it != ContentUi.NameAndMessage }.forEach { c ->
                    row(c) { ChoiceRow(stringResource(contentLabel(kind, c)), current.content == c, { actions.content(kind, c) }) }
                }
            }
        }
        // Strength and pattern fit on one page together.
        EntryList(rows, modifier = Modifier.weight(1f), rowHeight = if (page == NotifyPage.Vibration) 46.dp else 64.dp)
    }
}
