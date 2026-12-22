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
import com.serigalan.kompakt.kit.rememberPagedState

/** How often backups are written on their own. */
enum class BackupFrequency { Off, Daily, Weekly }

/** The backup settings pages. */
enum class BackupPage { Main, Frequency, Keep, Key }

/** How many backups may be kept. */
val BACKUP_KEEP_CHOICES = listOf(1, 2, 3, 5, 10)

data class BackupUi(
    /** The chosen folder as the file picker names it; null until one is chosen. */
    val folder: String? = null,
    val frequency: BackupFrequency = BackupFrequency.Off,
    val keep: Int = 2,
    /** When the last backup was written, already formatted; null for never. */
    val last: String? = null,
    /** Why the last backup did not work, already worded. */
    val problem: String? = null,
    val running: Boolean = false,
    /** False when Still does not have the account's recovery key. */
    val hasKey: Boolean = true,
)

@Composable
private fun frequencyLabel(f: BackupFrequency) = stringResource(
    when (f) {
        BackupFrequency.Off -> R.string.off
        BackupFrequency.Daily -> R.string.backup_daily
        BackupFrequency.Weekly -> R.string.backup_weekly
    },
)

/** Backups: folder, how often, how many, the recovery key, and writing or restoring one. */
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
) {
    val title = when (page) {
        BackupPage.Main -> stringResource(R.string.backups)
        BackupPage.Frequency -> stringResource(R.string.backup_frequency)
        BackupPage.Keep -> stringResource(R.string.backup_keep)
        BackupPage.Key -> stringResource(R.string.recovery_key_title)
    }
    Screen(title, onBack) {
        PagedList(rememberPagedState(page), Modifier.weight(1f), inset = false) {
            when (page) {
                BackupPage.Main -> {
                    if (!state.hasKey) {
                        Paragraph(stringResource(R.string.backup_no_key))
                        return@PagedList
                    }
                    Paragraph(stringResource(R.string.backup_explain))
                    MenuRow(stringResource(R.string.backup_folder), onFolder, state.folder ?: stringResource(R.string.backup_no_folder))
                    MenuRow(stringResource(R.string.backup_frequency), { onOpen(BackupPage.Frequency) }, frequencyLabel(state.frequency))
                    MenuRow(stringResource(R.string.backup_keep), { onOpen(BackupPage.Keep) }, pluralStringResource(R.plurals.backups_kept, state.keep, state.keep))
                    MenuRow(stringResource(R.string.view_recovery_key), { onOpen(BackupPage.Key) })
                    EntryRow(stringResource(R.string.last_backup), state.problem ?: state.last ?: stringResource(R.string.backup_never))
                    MenuRow(stringResource(R.string.restore_backup), onRestore)
                }
                BackupPage.Frequency -> BackupFrequency.entries.forEach { f ->
                    ChoiceRow(frequencyLabel(f), state.frequency == f, { onFrequency(f) })
                }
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
        // Below the pages, so that it is there on each of them.
        if (page == BackupPage.Main && state.hasKey) {
            PrimaryButton(
                stringResource(if (state.running) R.string.backup_running else R.string.create_backup), onBackUpNow,
                Modifier.fillMaxWidth().padding(16.dp, 8.dp), enabled = state.folder != null && !state.running,
            )
        }
    }
}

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
fun RestoreScreen(state: RestoreUi, onBack: () -> Unit, onPickFolder: () -> Unit, onRestore: (String) -> Unit, onDone: () -> Unit) {
    Screen(stringResource(R.string.restore), onBack) {
        PagedList(rememberPagedState(state::class), inset = false) {
            when (state) {
                RestoreUi.PickFolder, RestoreUi.NoBackup -> {
                    Paragraph(stringResource(if (state == RestoreUi.NoBackup) R.string.restore_no_backup else R.string.restore_pick_folder))
                    PrimaryButton(stringResource(R.string.choose_folder), onPickFolder, Modifier.acrossPage())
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
                }
            }
        }
    }
}
