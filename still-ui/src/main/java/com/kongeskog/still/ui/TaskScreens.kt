package com.kongeskog.still.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.mudita.mmd.components.text_field.TextFieldMMD

/** The pages of the task list settings. */
enum class TaskPage { Main, Account, Lists, Every, Time }

/** Hours between syncs that can be chosen. */
val TASK_INTERVALS = listOf(1, 2, 3, 4, 6, 8, 12, 24)

data class TaskListUi(val id: String, val name: String, val chosen: Boolean)

data class TasksUi(
    val enabled: Boolean = false,
    val server: String = "",
    val user: String = "",
    /** True once an account is set up. */
    val signedIn: Boolean = false,
    val lists: List<TaskListUi> = emptyList(),
    val everyHours: Int = 24,
    /** The first sync of the day, in minutes after midnight. */
    val atMinute: Int = 18 * 60,
    val notifyDue: Boolean = true,
    /** When the last sync worked, already formatted; null for never. */
    val last: String? = null,
    /** Why the last sync did not work, already worded. */
    val problem: String? = null,
    val running: Boolean = false,
)

/** Signing in to the server, on the account page. */
sealed interface ConnectUi {
    data object Idle : ConnectUi
    data object Busy : ConnectUi
    data class Failed(val text: String) : ConnectUi
}

/** "18:00". */
fun timeOfDayLabel(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)

/** The times of day a sync is planned, as on the Time page: "06:00, 12:00, 18:00, 00:00". */
fun syncTimes(everyHours: Int, atMinute: Int): List<Int> {
    val first = atMinute % (everyHours * 60)
    return (0 until 24 / everyHours.coerceAtLeast(1)).map { (first + it * everyHours * 60) % (24 * 60) }
        .sortedBy { (it - atMinute + 24 * 60) % (24 * 60) }
}

@Composable
private fun everyLabel(hours: Int) = when (hours) {
    24 -> stringResource(R.string.task_once_daily)
    12 -> stringResource(R.string.task_twice_daily)
    1 -> stringResource(R.string.task_every_hour)
    else -> stringResource(R.string.task_every_hours, hours)
}

/** The plan in a few words: "Daily at 18:00", "Every 6 hours from 06:00". */
@Composable
fun scheduleLabel(everyHours: Int, atMinute: Int) =
    if (everyHours == 24) stringResource(R.string.task_daily_at, timeOfDayLabel(atMinute))
    else stringResource(R.string.task_every_from, everyHours, timeOfDayLabel(atMinute))

/**
 * The task list: a chat of tasks from a CalDAV server. Off by default; when on, the account,
 * the lists to show, when to sync, and whether to be told when a task falls due.
 */
@Composable
fun TaskSettingsScreen(
    page: TaskPage,
    state: TasksUi,
    connect: ConnectUi,
    onBack: () -> Unit,
    onOpen: (TaskPage) -> Unit,
    onEnabled: (Boolean) -> Unit,
    onConnect: (server: String, user: String, password: String) -> Unit,
    onSignOut: () -> Unit,
    onChoose: (id: String, on: Boolean) -> Unit,
    onEvery: (Int) -> Unit,
    onAt: (Int) -> Unit,
    onNotifyDue: (Boolean) -> Unit,
    onSyncNow: () -> Unit,
) {
    val title = when (page) {
        TaskPage.Main -> stringResource(R.string.task_list)
        TaskPage.Account -> stringResource(R.string.task_account)
        TaskPage.Lists -> stringResource(R.string.task_lists)
        TaskPage.Every -> stringResource(R.string.task_sync)
        TaskPage.Time -> stringResource(R.string.task_time)
    }
    Screen(title, onBack) {
        val pageScroll = rememberScrollState()
        PagedByKeys(pageScroll)
        Column(Modifier.fillMaxSize().pagedScroll(pageScroll)) {
            when (page) {
                TaskPage.Main -> {
                    SwitchRow(stringResource(R.string.task_list), state.enabled, onEnabled)
                    HelpText(stringResource(R.string.task_explain))
                    if (!state.enabled) return@Column
                    NavRow(
                        stringResource(R.string.task_account),
                        if (state.signedIn) "${state.user} · ${state.server}" else stringResource(R.string.task_not_set_up),
                    ) { onOpen(TaskPage.Account) }
                    if (state.signedIn) {
                        val chosen = state.lists.filter { it.chosen }.joinToString(", ") { it.name }
                        NavRow(stringResource(R.string.task_lists), chosen.ifEmpty { stringResource(R.string.task_no_list) }) { onOpen(TaskPage.Lists) }
                    }
                    NavRow(stringResource(R.string.task_sync), everyLabel(state.everyHours)) { onOpen(TaskPage.Every) }
                    NavRow(stringResource(R.string.task_time), timeOfDayLabel(state.atMinute)) { onOpen(TaskPage.Time) }
                    SwitchRow(stringResource(R.string.task_notify_due), state.notifyDue, onNotifyDue)
                    if (state.signedIn) {
                        ListRow(stringResource(R.string.task_last_sync), state.problem ?: state.last ?: stringResource(R.string.task_never))
                        Spacer(Modifier.height(8.dp))
                        PrimaryButton(
                            stringResource(if (state.running) R.string.task_syncing else R.string.task_sync_now),
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            enabled = !state.running && state.lists.any { it.chosen },
                            onClick = onSyncNow,
                        )
                    }
                }
                TaskPage.Account -> AccountPage(state, connect, onConnect, onSignOut)
                TaskPage.Lists -> {
                    if (state.lists.isEmpty()) {
                        HelpText(stringResource(R.string.task_lists_none))
                    } else {
                        HelpText(stringResource(R.string.task_lists_explain))
                        state.lists.forEach { list -> ChoiceRow(list.name, list.chosen) { onChoose(list.id, !list.chosen) } }
                    }
                }
                TaskPage.Every -> TASK_INTERVALS.forEach { h ->
                    ChoiceRow(everyLabel(h), state.everyHours == h) { onEvery(h) }
                }
                TaskPage.Time -> TimePage(state, onAt)
            }
        }
    }
}

@Composable
private fun AccountPage(state: TasksUi, connect: ConnectUi, onConnect: (String, String, String) -> Unit, onSignOut: () -> Unit) {
    var server by remember { mutableStateOf(state.server) }
    var user by remember { mutableStateOf(state.user) }
    var password by remember { mutableStateOf("") }
    val busy = connect == ConnectUi.Busy
    HelpText(stringResource(R.string.task_account_explain))
    val field = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
    TextFieldMMD(
        value = server, onValueChange = { server = it.trim() }, modifier = field, singleLine = true,
        placeholder = { TextMMD(stringResource(R.string.task_server), style = MaterialTheme.typography.bodyLarge) },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
    )
    TextFieldMMD(
        value = user, onValueChange = { user = it }, modifier = field, singleLine = true,
        placeholder = { TextMMD(stringResource(R.string.task_user), style = MaterialTheme.typography.bodyLarge) },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Email),
    )
    TextFieldMMD(
        value = password, onValueChange = { password = it }, modifier = field, singleLine = true,
        placeholder = { TextMMD(stringResource(R.string.task_password), style = MaterialTheme.typography.bodyLarge) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
    )
    (connect as? ConnectUi.Failed)?.let { TextMMD(it.text, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold) }
    PrimaryButton(
        stringResource(if (busy) R.string.task_connecting else R.string.task_connect),
        Modifier.fillMaxWidth().padding(16.dp),
        enabled = !busy && server.isNotBlank() && user.isNotBlank() && password.isNotEmpty(),
    ) { onConnect(server, user, password) }
    if (state.signedIn) {
        var sure by remember { mutableStateOf(false) }
        SecondaryButton(
            stringResource(if (sure) R.string.task_sign_out_sure else R.string.task_sign_out),
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            enabled = !busy,
        ) { if (sure) onSignOut() else sure = true }
    }
}

/** The time of the first sync of the day, set an hour or five minutes at a time. */
@Composable
private fun TimePage(state: TasksUi, onAt: (Int) -> Unit) {
    val times = syncTimes(state.everyHours, state.atMinute).joinToString(", ") { timeOfDayLabel(it) }
    HelpText(
        if (state.everyHours == 24) stringResource(R.string.task_time_daily)
        else stringResource(R.string.task_time_every, state.everyHours, times),
    )
    TextMMD(
        timeOfDayLabel(state.atMinute), Modifier.fillMaxWidth().padding(vertical = 12.dp),
        style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
    Stepper(stringResource(R.string.task_hour), onLess = { onAt(state.atMinute - 60) }, onMore = { onAt(state.atMinute + 60) })
    Stepper(stringResource(R.string.task_minute), onLess = { onAt(state.atMinute - 5) }, onMore = { onAt(state.atMinute + 5) })
}

@Composable
private fun Stepper(label: String, onLess: () -> Unit, onMore: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextMMD(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        SecondaryButton("−", Modifier.width(72.dp), onClick = onLess)
        SecondaryButton("+", Modifier.width(72.dp), onClick = onMore)
    }
}

/** Ticking off a task. */
sealed interface TaskActionUi {
    data object Idle : TaskActionUi
    data object Busy : TaskActionUi
    data class Failed(val text: String) : TaskActionUi
}

/** One task, opened with a long press in the task chat: what it says, and "Done". */
@Composable
fun TaskScreen(title: String, due: String?, list: String?, notes: String, state: TaskActionUi, onBack: () -> Unit, onDone: () -> Unit) {
    Screen(stringResource(R.string.task), onBack) {
        val pageScroll = rememberScrollState()
        PagedByKeys(pageScroll)
        Column(Modifier.fillMaxSize().pagedScroll(pageScroll).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextMMD(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            due?.let { TextMMD(it, style = MaterialTheme.typography.bodyLarge) }
            list?.let { TextMMD(stringResource(R.string.task_in_list, it), style = MaterialTheme.typography.bodyMedium) }
            if (notes.isNotBlank()) {
                DottedDivider()
                TextMMD(notes, style = MaterialTheme.typography.bodyLarge)
            }
            Spacer(Modifier.height(8.dp))
            (state as? TaskActionUi.Failed)?.let { TextMMD(it.text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold) }
            PrimaryButton(
                stringResource(if (state == TaskActionUi.Busy) R.string.task_completing else R.string.task_done),
                Modifier.fillMaxWidth(),
                enabled = state != TaskActionUi.Busy,
                onClick = onDone,
            )
        }
    }
}
