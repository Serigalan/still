package com.kongeskog.still.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.mudita.mmd.components.text_field.TextFieldMMD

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
        val pageScroll = rememberScrollState()
        PagedByKeys(pageScroll)
        Column(Modifier.fillMaxSize().pagedScroll(pageScroll)) {
            when (page) {
                BackupPage.Main -> {
                    if (!state.hasKey) {
                        HelpText(stringResource(R.string.backup_no_key))
                        return@Column
                    }
                    HelpText(stringResource(R.string.backup_explain))
                    NavRow(stringResource(R.string.backup_folder), state.folder ?: stringResource(R.string.backup_no_folder), onFolder)
                    NavRow(stringResource(R.string.backup_frequency), frequencyLabel(state.frequency)) { onOpen(BackupPage.Frequency) }
                    NavRow(stringResource(R.string.backup_keep), pluralStringResource(R.plurals.backups_kept, state.keep, state.keep)) { onOpen(BackupPage.Keep) }
                    NavRow(stringResource(R.string.view_recovery_key)) { onOpen(BackupPage.Key) }
                    ListRow(stringResource(R.string.last_backup), state.problem ?: state.last ?: stringResource(R.string.backup_never))
                    TextMMD("", Modifier.padding(4.dp))
                    PrimaryButton(
                        stringResource(if (state.running) R.string.backup_running else R.string.create_backup),
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        enabled = state.folder != null && !state.running,
                        onClick = onBackUpNow,
                    )
                    TextMMD("", Modifier.padding(4.dp))
                    NavRow(stringResource(R.string.restore_backup), onClick = onRestore)
                }
                BackupPage.Frequency -> BackupFrequency.entries.forEach { f ->
                    ChoiceRow(frequencyLabel(f), state.frequency == f) { onFrequency(f) }
                }
                BackupPage.Keep -> BACKUP_KEEP_CHOICES.forEach { n ->
                    ChoiceRow(pluralStringResource(R.plurals.backups_kept, n, n), state.keep == n) { onKeep(n) }
                }
                BackupPage.Key -> {
                    HelpText(stringResource(R.string.recovery_key_explain))
                    var shown by remember { mutableStateOf(false) }
                    if (recoveryKey == null) {
                        HelpText(stringResource(R.string.backup_no_key))
                    } else if (!shown) {
                        PrimaryButton(stringResource(R.string.show_recovery_key), Modifier.fillMaxWidth().padding(16.dp)) { shown = true }
                    } else {
                        RecoveryKeyGrid(recoveryKey)
                    }
                }
            }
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
                row.forEach { TextMMD(it, style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Monospace) }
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
        val pageScroll = rememberScrollState()
        PagedByKeys(pageScroll)
        Column(Modifier.fillMaxSize().pagedScroll(pageScroll)) {
            when (state) {
                RestoreUi.PickFolder, RestoreUi.NoBackup -> {
                    HelpText(stringResource(if (state == RestoreUi.NoBackup) R.string.restore_no_backup else R.string.restore_pick_folder))
                    PrimaryButton(stringResource(R.string.choose_folder), Modifier.fillMaxWidth().padding(16.dp), onClick = onPickFolder)
                }
                is RestoreUi.EnterKey -> {
                    var key by remember { mutableStateOf("") }
                    HelpText(stringResource(R.string.restore_enter_key, state.date))
                    TextFieldMMD(
                        value = key, onValueChange = { key = it.take(96) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp).padding(16.dp),
                        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                        placeholder = { TextMMD(stringResource(R.string.recovery_key), style = MaterialTheme.typography.bodyLarge) },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
                    )
                    val count = key.count { it.isLetterOrDigit() }
                    TextMMD("$count/64", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                    state.error?.let { TextMMD(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium) }
                    PrimaryButton(stringResource(R.string.restore), Modifier.fillMaxWidth().padding(16.dp), enabled = count == 64) { onRestore(key) }
                }
                is RestoreUi.Working -> HelpText(state.text)
                is RestoreUi.Done -> {
                    HelpText(state.text)
                    PrimaryButton(stringResource(R.string.done), Modifier.fillMaxWidth().padding(16.dp), onClick = onDone)
                }
                is RestoreUi.Failed -> {
                    HelpText(state.text)
                    PrimaryButton(stringResource(R.string.choose_folder), Modifier.fillMaxWidth().padding(16.dp), onClick = onPickFolder)
                }
            }
        }
    }
}
