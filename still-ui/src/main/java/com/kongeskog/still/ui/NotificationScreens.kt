package com.kongeskog.still.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.serigalan.kompakt.kit.ChoiceRow
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.SwitchRow
import com.serigalan.kompakt.kit.rememberPagedState

/** What announces itself, each with a switch and settings of its own. */
enum class NotifyKind(val label: Int, val call: Boolean) {
    Messages(R.string.private_messages, false), GroupMessages(R.string.group_messages, false),
    Calls(R.string.private_calls, true), GroupCalls(R.string.group_calls, true),
}

/** The notification settings pages: [Main] has the switches, [Kind] the settings of one kind, the others one of them. */
enum class NotifyPage { Main, Kind, Sound, Strength, Pattern, Content }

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

private fun soundTitle(kind: NotifyKind) = if (kind.call) R.string.call_ringtone else R.string.sound

/**
 * The notifications: messages and calls, from one person and in groups, each turned on by itself.
 * What is on has its sound, vibration and content below, on pages of their own.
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
        NotifyPage.Strength -> R.string.vibration_strength
        NotifyPage.Pattern -> R.string.vibration_pattern
        NotifyPage.Content -> R.string.notification_content
    }
    val label = when (page) {
        NotifyPage.Main -> null
        NotifyPage.Kind -> R.string.notifications
        else -> kind.label
    }
    Screen(stringResource(title), onBack, label = label?.let { stringResource(it) }) {
        if (page == NotifyPage.Main) {
            val rows = buildList {
                NotifyKind.entries.forEach { k ->
                    val its = state[k] ?: NotifyUi()
                    add(Entry(k) { SwitchRow(stringResource(k.label), its.on, { actions.turn(k, it) }) })
                    if (its.on) add(
                        Entry("$k settings") {
                            val vibration = if (its.strength != StrengthUi.Off) " · ${stringResource(R.string.vibration)}" else ""
                            MenuRow(stringResource(R.string.sound_vibration_content), { onOpen(NotifyPage.Kind, k) }, soundLabel(its.sound) + vibration)
                        },
                    )
                }
            }
            // With all four on, the eight rows fill the page.
            EntryList(rows, modifier = Modifier.weight(1f), rowHeight = 57.dp)
            return@Screen
        }
        PagedList(rememberPagedState(page), inset = false) {
            when (page) {
                NotifyPage.Main -> Unit
                NotifyPage.Kind -> {
                    MenuRow(stringResource(soundTitle(kind)), { onOpen(NotifyPage.Sound, kind) }, soundLabel(current.sound))
                    MenuRow(stringResource(R.string.vibration_strength), { onOpen(NotifyPage.Strength, kind) }, stringResource(current.strength.label))
                    if (current.strength != StrengthUi.Off) {
                        MenuRow(stringResource(R.string.vibration_pattern), { onOpen(NotifyPage.Pattern, kind) }, stringResource(current.pattern.label))
                    }
                    MenuRow(stringResource(R.string.notification_content), { onOpen(NotifyPage.Content, kind) }, stringResource(contentLabel(kind, current.content)))
                }
                NotifyPage.Sound -> {
                    val chosen = current.sound
                    ChoiceRow(stringResource(R.string.system_default), !chosen.silent && chosen.uri == null, { actions.sound(kind, SoundUi()) })
                    ChoiceRow(stringResource(R.string.silent), chosen.silent, { actions.sound(kind, SoundUi(silent = true)) })
                    sounds.forEach { s -> ChoiceRow(s.title, !chosen.silent && chosen.uri == s.uri, { actions.sound(kind, SoundUi(s.title, s.uri)) }) }
                }
                NotifyPage.Strength -> StrengthUi.entries.forEach { s ->
                    ChoiceRow(stringResource(s.label), current.strength == s, { actions.strength(kind, s) })
                }
                NotifyPage.Pattern -> PatternUi.entries.forEach { p ->
                    ChoiceRow(stringResource(p.label), current.pattern == p, { actions.pattern(kind, p) })
                }
                NotifyPage.Content -> ContentUi.entries.filter { !kind.call || it != ContentUi.NameAndMessage }.forEach { c ->
                    ChoiceRow(stringResource(contentLabel(kind, c)), current.content == c, { actions.content(kind, c) })
                }
            }
        }
    }
}
