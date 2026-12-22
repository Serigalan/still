package com.kongeskog.still.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.ButtonSize
import com.serigalan.kompakt.kit.ChoiceRow
import com.serigalan.kompakt.kit.EntryRow
import com.serigalan.kompakt.kit.InputField
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.SecondaryButton
import com.serigalan.kompakt.kit.SectionHeading
import com.serigalan.kompakt.kit.SwitchRow
import com.serigalan.kompakt.kit.rememberPagedState

/** How often backups are written on their own; with [Off] only by hand. */
enum class BackupFrequency { Off, Daily, Weekly }

/** The backup settings pages: [Main] shows both kinds, [Local] and [Cloud] have the settings of one each. */
enum class BackupPage { Main, Local, Frequency, Keep, Key, Cloud, CloudFrequency }

/** How many backups may be kept. */
val BACKUP_KEEP_CHOICES = listOf(1, 2, 3, 5, 10)

data class BackupUi(
    /** Turned on, which takes a folder. */
    val on: Boolean = false,
    /** The chosen folder as the file picker names it; null until one is chosen. */
    val folder: String? = null,
    val frequency: BackupFrequency = BackupFrequency.Off,
    val keep: Int = 2,
    /** When the last backup was written, already formatted; null for never. */
    val last: String? = null,
    /** Why the last backup did not work, already worded. */
    val problem: String? = null,
    val next: NextBackup? = null,
    val running: Boolean = false,
    /** False when Still does not have the account's recovery key. */
    val hasKey: Boolean = true,
    /** The backup in Signal's cloud; null where there can be none, as on a linked device. */
    val cloud: CloudUi? = null,
)

/** When the next backup is written on its own. */
sealed interface NextBackup {
    /** From a moment on, already formatted. */
    data class From(val moment: String) : NextBackup
    /** It is time, and only something like a connection is missing. */
    data object Soon : NextBackup
}

data class CloudUi(
    val on: Boolean = false,
    val frequency: BackupFrequency = BackupFrequency.Daily,
    /** When the last one was written and how large it is, already formatted; null for never. */
    val last: String? = null,
    /** Why the last one did not work, already worded. */
    val problem: String? = null,
    val next: NextBackup? = null,
    val running: Boolean = false,
    /** When the last one was written, without its size. */
    val lastMoment: String? = last,
)

@Composable
private fun frequencyLabel(f: BackupFrequency) = stringResource(
    when (f) {
        BackupFrequency.Off -> R.string.backup_by_hand
        BackupFrequency.Daily -> R.string.backup_daily
        BackupFrequency.Weekly -> R.string.backup_weekly
    },
)

/**
 * One kind of backup in the overview: a switch, and only while it is on how often it is written,
 * with the last one below, and the way to its settings.
 */
@Composable
private fun BackupKind(
    heading: Int, on: Boolean, onSwitch: (Boolean) -> Unit, frequency: BackupFrequency, last: String?, failed: Boolean, running: Boolean,
    onFrequency: () -> Unit, onSettings: () -> Unit,
) {
    SectionHeading(stringResource(heading))
    SwitchRow(stringResource(R.string.backup), on, onSwitch)
    if (!on) return
    MenuRow(
        frequencyLabel(frequency), onFrequency,
        when {
            running -> stringResource(R.string.backup_running)
            failed -> stringResource(R.string.backup_last_failed)
            last != null -> stringResource(R.string.backup_last, last)
            else -> stringResource(R.string.backup_none_yet)
        },
    )
    MenuRow(stringResource(R.string.more_settings), onSettings)
}

/** The last backup, or why it did not work, and the next one if it comes on its own. */
@Composable
private fun BackupTimes(last: String?, problem: String?, next: NextBackup?) {
    EntryRow(stringResource(R.string.last_backup), problem ?: last ?: stringResource(R.string.backup_never))
    if (next != null) {
        EntryRow(
            stringResource(R.string.next_backup),
            if (next is NextBackup.From) stringResource(R.string.next_backup_from, next.moment) else stringResource(R.string.next_backup_soon),
        )
    }
}

/** Backups on this device and in Signal's cloud: an overview of both, the settings of each, the recovery key, and restoring one. */
@Composable
fun BackupScreen(
    page: BackupPage,
    state: BackupUi,
    recoveryKey: String?,
    onBack: () -> Unit,
    onOpen: (BackupPage) -> Unit,
    onFolder: () -> Unit,
    onFrequency: (BackupFrequency) -> Unit,
    onKeep: (Int) -> Unit,
    onBackUpNow: () -> Unit,
    onRestore: () -> Unit,
    /** Turns the local backups on, which takes a folder, or off. */
    onLocal: (Boolean) -> Unit = {},
    /** Turns the cloud backup on, which writes the first one, or off, which deletes it. */
    onCloud: (Boolean) -> Unit = {},
    onCloudFrequency: (BackupFrequency) -> Unit = {},
    onCloudNow: () -> Unit = {},
) {
    val ask = rememberAsk()
    val title = when (page) {
        BackupPage.Main -> stringResource(R.string.backups)
        BackupPage.Frequency -> stringResource(R.string.backup_frequency)
        BackupPage.Keep -> stringResource(R.string.backup_keep)
        BackupPage.Key -> stringResource(R.string.recovery_key_title)
        BackupPage.Local -> stringResource(R.string.local_backups)
        BackupPage.Cloud -> stringResource(R.string.cloud_backups)
        BackupPage.CloudFrequency -> stringResource(R.string.backup_frequency)
    }
    val cloud = state.cloud
    Screen(title, onBack) {
        PagedList(rememberPagedState(page), Modifier.weight(1f), inset = false) {
            when (page) {
                BackupPage.Main -> {
                    if (!state.hasKey) {
                        Paragraph(stringResource(R.string.backup_no_key))
                        return@PagedList
                    }
                    BackupKind(
                        R.string.local_backups, state.on, onLocal, state.frequency, state.last, state.problem != null, state.running,
                        onFrequency = { onOpen(BackupPage.Frequency) }, onSettings = { onOpen(BackupPage.Local) },
                    )
                    if (cloud != null) {
                        val onTitle = stringResource(R.string.ask_cloud_on)
                        val onText = stringResource(R.string.ask_cloud_on_text)
                        val turnOn = stringResource(R.string.turn_on)
                        val offTitle = stringResource(R.string.ask_cloud_off)
                        val offText = stringResource(R.string.ask_cloud_off_text)
                        val delete = stringResource(R.string.delete)
                        val switch = { on: Boolean ->
                            when {
                                cloud.running -> Unit
                                on -> ask(onTitle, turnOn, onText) { onCloud(true) }
                                else -> ask(offTitle, delete, offText) { onCloud(false) }
                            }
                        }
                        BackupKind(
                            R.string.cloud_backups, cloud.on, switch, cloud.frequency, cloud.lastMoment, cloud.problem != null, cloud.running,
                            onFrequency = { onOpen(BackupPage.CloudFrequency) }, onSettings = { onOpen(BackupPage.Cloud) },
                        )
                    } else {
                        SectionHeading(stringResource(R.string.cloud_backups))
                        SwitchRow(stringResource(R.string.backup), false, {}, stringResource(R.string.cloud_main_device_only), enabled = false)
                    }
                    SectionHeading(stringResource(R.string.restore))
                    MenuRow(stringResource(R.string.restore_backup), onRestore)
                    MenuRow(stringResource(R.string.view_recovery_key), { onOpen(BackupPage.Key) })
                }
                BackupPage.Local -> {
                    MenuRow(stringResource(R.string.backup_folder), onFolder, state.folder)
                    MenuRow(stringResource(R.string.backup_keep), { onOpen(BackupPage.Keep) }, pluralStringResource(R.plurals.backups_kept, state.keep, state.keep))
                    BackupTimes(state.last, state.problem, state.next)
                }
                BackupPage.Cloud -> if (cloud != null) BackupTimes(cloud.last, cloud.problem, cloud.next)
                BackupPage.Frequency -> FrequencyChoice(state.frequency, onFrequency)
                BackupPage.CloudFrequency -> if (cloud != null) FrequencyChoice(cloud.frequency, onCloudFrequency)
                BackupPage.Keep -> BACKUP_KEEP_CHOICES.forEach { n ->
                    ChoiceRow(pluralStringResource(R.plurals.backups_kept, n, n), state.keep == n, { onKeep(n) })
                }
                BackupPage.Key -> {
                    Paragraph(stringResource(R.string.recovery_key_explain))
                    var shown by remember { mutableStateOf(false) }
                    if (recoveryKey == null) {
                        Paragraph(stringResource(R.string.backup_no_key))
                    } else if (!shown) {
                        PrimaryButton(stringResource(R.string.show_recovery_key), { shown = true }, Modifier.acrossPage(), ButtonSize.MEDIUM)
                    } else {
                        RecoveryKeyGrid(recoveryKey)
                    }
                }
            }
        }
        // Below the settings, so that it is always in view.
        if (page == BackupPage.Local) {
            BackUpButton(state.running, onBackUpNow)
        } else if (page == BackupPage.Cloud && cloud != null) {
            BackUpButton(cloud.running, onCloudNow)
        }
    }
}

@Composable
private fun FrequencyChoice(chosen: BackupFrequency, onChoose: (BackupFrequency) -> Unit) =
    listOf(BackupFrequency.Daily, BackupFrequency.Weekly, BackupFrequency.Off).forEach { f ->
        ChoiceRow(frequencyLabel(f), chosen == f, { onChoose(f) })
    }

@Composable
private fun BackUpButton(running: Boolean, onClick: () -> Unit) = PrimaryButton(
    stringResource(if (running) R.string.backup_running else R.string.create_backup), onClick,
    Modifier.fillMaxWidth().padding(16.dp, 8.dp), enabled = !running,
)

/** The key in four rows of four groups, as Signal shows it. */
@Composable
private fun RecoveryKeyGrid(key: String) {
    val groups = key.split(' ').filter { it.isNotEmpty() }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        groups.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                row.forEach { TextMMD(it, style = KitType.BodyLarge, fontFamily = FontFamily.Monospace) }
            }
        }
    }
}

/** The restore screen, step by step. */
sealed interface RestoreUi {
    data object PickFolder : RestoreUi
    /** No backup in the folder picked. */
    data object NoBackup : RestoreUi
    data class EnterKey(val date: String, val error: String? = null) : RestoreUi
    data class Working(val text: String) : RestoreUi
    data class Done(val text: String) : RestoreUi
    data class Failed(val text: String) : RestoreUi
}

/** Restoring a backup: the folder, then the recovery key, then reading it in. */
@Composable
fun RestoreScreen(
    state: RestoreUi, onBack: () -> Unit, onPickFolder: () -> Unit, onRestore: (String) -> Unit, onDone: () -> Unit,
    /** Set where a backup can be read from Signal's cloud. */
    onCloud: (() -> Unit)? = null,
) {
    Screen(stringResource(R.string.restore), onBack) {
        PagedList(rememberPagedState(state::class), inset = false) {
            when (state) {
                RestoreUi.PickFolder, RestoreUi.NoBackup -> {
                    Paragraph(stringResource(if (state == RestoreUi.NoBackup) R.string.restore_no_backup else R.string.restore_pick_folder))
                    PrimaryButton(stringResource(R.string.choose_folder), onPickFolder, Modifier.acrossPage())
                    if (onCloud != null) SecondaryButton(stringResource(R.string.restore_from_cloud), onCloud, Modifier.acrossPage())
                }
                is RestoreUi.EnterKey -> {
                    var key by remember { mutableStateOf("") }
                    Paragraph(stringResource(R.string.restore_enter_key, state.date))
                    InputField(
                        stringResource(R.string.recovery_key), key, { key = it.take(96) },
                        singleLine = false, keyboardType = KeyboardType.Ascii, autoCorrect = false,
                        capitalization = KeyboardCapitalization.None, textStyle = KitType.Body.copy(fontFamily = FontFamily.Monospace),
                    )
                    val count = key.count { it.isLetterOrDigit() }
                    TextMMD("$count/64", Modifier.padding(horizontal = 16.dp), style = KitType.Caption)
                    state.error?.let { Problem(it) }
                    PrimaryButton(stringResource(R.string.restore), { onRestore(key) }, Modifier.acrossPage(), enabled = count == 64)
                }
                is RestoreUi.Working -> Paragraph(state.text)
                is RestoreUi.Done -> {
                    Paragraph(state.text)
                    PrimaryButton(stringResource(R.string.done), onDone, Modifier.acrossPage())
                }
                is RestoreUi.Failed -> {
                    Paragraph(state.text)
                    PrimaryButton(stringResource(R.string.choose_folder), onPickFolder, Modifier.acrossPage())
                    if (onCloud != null) SecondaryButton(stringResource(R.string.restore_from_cloud), onCloud, Modifier.acrossPage())
                }
            }
        }
    }
}
