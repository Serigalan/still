package com.kongeskog.still.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.ActionRow
import com.serigalan.kompakt.kit.ButtonSize
import com.serigalan.kompakt.kit.CheckMark
import com.serigalan.kompakt.kit.CheckRow
import com.serigalan.kompakt.kit.ChoiceRow
import com.serigalan.kompakt.kit.DatePicker
import com.serigalan.kompakt.kit.DottedDivider
import com.serigalan.kompakt.kit.EmptyState
import com.serigalan.kompakt.kit.EntryRow
import com.serigalan.kompakt.kit.GlyphButton
import com.serigalan.kompakt.kit.Glyphs
import com.serigalan.kompakt.kit.HeaderAction
import com.serigalan.kompakt.kit.Ink
import com.serigalan.kompakt.kit.InputField
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.LocalBesideBar
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.PageText
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.Rule
import com.serigalan.kompakt.kit.SecondaryButton
import com.serigalan.kompakt.kit.SwitchRow
import com.serigalan.kompakt.kit.TimePicker
import com.serigalan.kompakt.kit.rememberPagedState
import java.time.LocalDate
import java.util.Locale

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
        if (page == TaskPage.Time) {
            TimePage(state, onAt)
            return@Screen
        }
        PagedList(rememberPagedState(page), inset = false) {
            when (page) {
                TaskPage.Main -> {
                    SwitchRow(stringResource(R.string.task_list), state.enabled, onEnabled)
                    if (!state.enabled) return@PagedList
                    MenuRow(
                        stringResource(R.string.task_account), { onOpen(TaskPage.Account) },
                        if (state.signedIn) "${state.user} · ${state.server}" else stringResource(R.string.task_not_set_up),
                    )
                    if (state.signedIn) {
                        val chosen = state.lists.filter { it.chosen }.joinToString(", ") { it.name }
                        MenuRow(stringResource(R.string.task_lists), { onOpen(TaskPage.Lists) }, chosen.ifEmpty { stringResource(R.string.task_no_list) })
                    }
                    MenuRow(stringResource(R.string.task_sync), { onOpen(TaskPage.Every) }, everyLabel(state.everyHours))
                    MenuRow(stringResource(R.string.task_time), { onOpen(TaskPage.Time) }, timeOfDayLabel(state.atMinute))
                    SwitchRow(stringResource(R.string.task_notify_due), state.notifyDue, onNotifyDue)
                    if (state.signedIn) {
                        EntryRow(stringResource(R.string.task_last_sync), state.problem ?: state.last ?: stringResource(R.string.task_never))
                        PrimaryButton(
                            stringResource(if (state.running) R.string.task_syncing else R.string.task_sync_now), onSyncNow,
                            Modifier.acrossPage(), ButtonSize.MEDIUM,
                            enabled = !state.running && state.lists.any { it.chosen },
                        )
                    }
                }
                TaskPage.Account -> AccountPage(state, connect, onConnect, onSignOut)
                TaskPage.Lists -> {
                    if (state.lists.isEmpty()) Paragraph(stringResource(R.string.task_lists_none))
                    state.lists.forEach { list -> CheckRow(list.name, list.chosen, { onChoose(list.id, it) }) }
                }
                TaskPage.Every -> TASK_INTERVALS.forEach { h -> ChoiceRow(everyLabel(h), state.everyHours == h, { onEvery(h) }) }
                TaskPage.Time -> Unit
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
    InputField(
        stringResource(R.string.task_server), server, { server = it.trim() },
        keyboardType = KeyboardType.Uri, capitalization = KeyboardCapitalization.None, autoCorrect = false,
    )
    InputField(
        stringResource(R.string.task_user), user, { user = it },
        keyboardType = KeyboardType.Email, capitalization = KeyboardCapitalization.None, autoCorrect = false,
    )
    InputField(
        stringResource(R.string.task_password), password, { password = it },
        keyboardType = KeyboardType.Password, capitalization = KeyboardCapitalization.None, autoCorrect = false, password = true,
        imeAction = ImeAction.Done,
    )
    (connect as? ConnectUi.Failed)?.let { Problem(it.text) }
    PrimaryButton(
        stringResource(if (busy) R.string.task_connecting else R.string.task_connect), { onConnect(server, user, password) }, Modifier.acrossPage(),
        enabled = !busy && server.isNotBlank() && user.isNotBlank() && password.isNotEmpty(),
    )
    if (state.signedIn) {
        val ask = rememberAsk()
        val title = stringResource(R.string.ask_remove_account)
        val remove = stringResource(R.string.remove)
        SecondaryButton(stringResource(R.string.task_sign_out), { ask(title, remove, state.user, onSignOut) }, Modifier.acrossPage(), enabled = !busy)
    }
}

/** The time of the first sync of the day, and below it the others that follow from it. */
@Composable
private fun TimePage(state: TasksUi, onAt: (Int) -> Unit) {
    TimePicker(state.atMinute, onAt, step = 5)
    if (state.everyHours < 24) {
        TextMMD(
            syncTimes(state.everyHours, state.atMinute).joinToString(" · ") { timeOfDayLabel(it) },
            Modifier.fillMaxWidth().padding(16.dp), style = KitType.BodySmall, textAlign = TextAlign.Center,
        )
    }
}

/** Ticking off a task. */
sealed interface TaskActionUi {
    data object Idle : TaskActionUi
    data object Busy : TaskActionUi
    data class Failed(val text: String) : TaskActionUi
}

/** One task, opened from its chat: what it says, and "Done" while it is open. */
@Composable
fun TaskScreen(title: String, due: String?, list: String?, notes: String, state: TaskActionUi, onBack: () -> Unit, onDone: (() -> Unit)?) {
    Screen(stringResource(R.string.task), onBack) {
        PagedList(rememberPagedState()) {
            PageText(AnnotatedString(title), KitType.Title)
            due?.let { TextMMD(it, style = KitType.Body) }
            list?.let { TextMMD(stringResource(R.string.task_in_list, it), style = KitType.BodySmall) }
            if (notes.isNotBlank()) {
                DottedDivider()
                PageText(AnnotatedString(notes), KitType.Body)
            }
            (state as? TaskActionUi.Failed)?.let { TextMMD(it.text, style = KitType.Heading) }
            if (onDone != null) {
                PrimaryButton(
                    stringResource(if (state == TaskActionUi.Busy) R.string.task_completing else R.string.task_done), onDone,
                    Modifier.fillMaxWidth(), enabled = state != TaskActionUi.Busy,
                )
            }
        }
    }
}

/** A task as its chat shows it. */
data class TaskRowUi(
    val id: Long,
    val title: String,
    val notes: String,
    /** Above the task, as a sender's name above a message: when it is due, or was done. */
    val label: String?,
    /** Due now or overdue: bold, its box too. */
    val due: Boolean = false,
    val done: Boolean = false,
    /** Being ticked off on the server. */
    val busy: Boolean = false,
)

/**
 * A task list as a chat: the open tasks, the nearest due first, each with a box to tick it off
 * on its left and its due date above. Below, where a conversation has its composer, a line that
 * opens a new task if the list allows it, and nothing if not. The bar's menu leads to the tasks
 * already done and to the list's settings.
 */
@Composable
fun TaskChatScreen(
    title: String,
    tasks: List<TaskRowUi>,
    empty: String,
    largeText: Boolean,
    onBack: () -> Unit,
    onMenu: (() -> Unit)?,
    onOpen: (Long) -> Unit,
    /** Null where the tasks are done already and cannot be ticked. */
    onTick: ((Long) -> Unit)?,
    /** Opens a new task; null where the list takes none. */
    onNew: (() -> Unit)? = null,
    label: String? = null,
    /** Why the last tick did not reach the server. */
    notice: String? = null,
) {
    val menu = onMenu?.let { HeaderAction(Glyphs.More, stringResource(R.string.details), onClick = it) }
    Screen(title, onBack, label = label, actions = listOfNotNull(menu)) {
        notice?.let { Problem(it) }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (tasks.isEmpty()) {
                EmptyState(empty)
            } else {
                PagedList(rememberPagedState(), inset = false, gap = 0.dp) {
                    tasks.forEach { task -> key(task.id) { TaskRow(task, largeText, onOpen, onTick) } }
                }
            }
        }
        if (onNew != null) NewTaskLine(onNew)
    }
}

/** Where a conversation has its composer: "New task" and a plus, both opening the new task. */
@Composable
private fun NewTaskLine(onNew: () -> Unit) {
    val text = stringResource(R.string.task_new)
    Rule()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(onClick = onNew).padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextMMD(text, Modifier.weight(1f), style = KitType.Name, maxLines = 1)
        GlyphButton(Glyphs.Add, text, onNew)
    }
}

/** A task as a message: its due date above, the box to tick it off on the left. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TaskRow(task: TaskRowUi, largeText: Boolean, onOpen: (Long) -> Unit, onTick: ((Long) -> Unit)?) {
    Column(Modifier.fillMaxWidth().padding(start = 4.dp, end = if (LocalBesideBar.current) 4.dp else 16.dp, top = 12.dp)) {
        // As a sender's name stands above a message in a group.
        task.label?.let { TextMMD(it, Modifier.padding(start = 52.dp, bottom = 4.dp), style = SmallBold) }
        Row {
            TaskBox(task, onTick)
            Column(
                Modifier
                    .border(if (task.due) 2.dp else 1.dp, Ink, RoundedCornerShape(12.dp))
                    .combinedClickable(onClick = { onOpen(task.id) }, onLongClick = { onOpen(task.id) })
                    .padding(10.dp, 8.dp),
            ) {
                TextMMD(task.title.ifBlank { "…" }, style = messageStyle(largeText), fontWeight = if (task.due) FontWeight.Bold else FontWeight.Normal)
                if (task.notes.isNotBlank()) {
                    TextMMD(task.notes, Modifier.padding(top = 4.dp), style = KitType.BodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The kit's box, to tick a task off, with room for a finger. */
@Composable
private fun TaskBox(task: TaskRowUi, onTick: ((Long) -> Unit)?) {
    val description = stringResource(if (task.done) R.string.task_ticked else R.string.task_tick)
    val ticked = task.done || task.busy
    Box(
        Modifier
            .size(48.dp)
            .semantics { contentDescription = description }
            .then(if (onTick != null && !ticked) Modifier.clickable(role = Role.Checkbox) { onTick(task.id) } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        CheckMark(ticked)
    }
}

/** A new task as it is being written: its title, and when it is due if it is. */
data class TaskNewUi(
    val title: String = "",
    val due: Boolean = false,
    /** Due on the day, at no particular time. */
    val allDay: Boolean = false,
    val day: LocalDate,
    /** Minutes after midnight; unused for a task due all day. */
    val minute: Int,
    val busy: Boolean = false,
    val error: String? = null,
)

/** "Mon, 22 Dec" as the device words a short date. */
fun taskDayLabel(day: LocalDate, locale: Locale = Locale.getDefault()): String =
    day.format(java.time.format.DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEdMMM"), locale))

/**
 * A new task: the title, then whether it is due, whether all day, and the day and time, each
 * opening its picker; below, the button to add it.
 */
@Composable
fun TaskNewScreen(
    state: TaskNewUi,
    onBack: () -> Unit,
    onTitle: (String) -> Unit,
    onDue: (Boolean) -> Unit,
    onAllDay: (Boolean) -> Unit,
    onPickDay: () -> Unit,
    onPickTime: () -> Unit,
    onCreate: () -> Unit,
) {
    val ready = state.title.isNotBlank() && !state.busy
    Screen(stringResource(R.string.task_new), onBack, close = true) {
        PagedList(rememberPagedState(), inset = false) {
            InputField(
                stringResource(R.string.task_title), state.title, onTitle, hint = stringResource(R.string.task_title_hint),
                singleLine = false, minLines = 1, imeAction = ImeAction.Done, onImeAction = { if (ready) onCreate() },
                capitalization = KeyboardCapitalization.Sentences,
            )
            SwitchRow(stringResource(R.string.task_due_date), state.due, onDue)
            if (state.due) {
                SwitchRow(stringResource(R.string.task_all_day), state.allDay, onAllDay)
                MenuRow(stringResource(R.string.task_due_label), onPickDay, taskDayLabel(state.day))
                if (!state.allDay) MenuRow(stringResource(R.string.task_time), onPickTime, timeOfDayLabel(state.minute))
            }
            state.error?.let { Problem(it) }
            PrimaryButton(
                stringResource(if (state.busy) R.string.task_adding else R.string.task_take), onCreate,
                Modifier.acrossPage(), ButtonSize.MEDIUM, enabled = ready,
            )
        }
    }
}

/** The word in the header that takes over what a picker shows. */
@Composable
private fun doneAction(onDone: () -> Unit): HeaderAction {
    val done = stringResource(R.string.task_apply)
    return HeaderAction(null, done, label = done, style = HeaderAction.Style.FILLED, onClick = onDone)
}

/** The day a task is due, chosen from a month at a time. */
@Composable
fun TaskDayScreen(day: LocalDate, onBack: () -> Unit, onDone: (LocalDate) -> Unit) {
    var chosen by remember(day) { mutableStateOf(day) }
    Screen(stringResource(R.string.task_due_label), onBack, close = true, actions = listOf(doneAction { onDone(chosen) })) {
        DatePicker(chosen, { chosen = it }, Modifier.weight(1f))
    }
}

/** The time a task is due. */
@Composable
fun TaskTimeScreen(minute: Int, onBack: () -> Unit, onDone: (Int) -> Unit) {
    var at by remember { mutableStateOf(minute) }
    Screen(stringResource(R.string.task_set_time), onBack, close = true, actions = listOf(doneAction { onDone(at) })) {
        TimePicker(at, { at = it })
    }
}

/** The menu of a list's chat: the tasks done, whether new ones can be written, the settings. */
@Composable
fun TaskChatMenuScreen(name: String, done: Int, writable: Boolean, onBack: () -> Unit, onDone: () -> Unit, onWritable: (Boolean) -> Unit, onSettings: () -> Unit) {
    Screen(name, onBack) {
        PagedList(rememberPagedState(), inset = false) {
            MenuRow(stringResource(R.string.task_done_list), onDone, done.toString())
            SwitchRow(stringResource(R.string.task_can_create), writable, onWritable)
            MenuRow(stringResource(R.string.task_settings), onSettings)
        }
    }
}

/** A long press on a task chat in the conversation list. */
@Composable
fun TaskChatActionsScreen(
    name: String, unread: Boolean, pinned: Boolean, archived: Boolean, onBack: () -> Unit,
    onRead: (Boolean) -> Unit, onPin: (Boolean) -> Unit, onArchive: (Boolean) -> Unit, onSettings: () -> Unit, onTurnOff: () -> Unit,
) {
    val ask = rememberAsk()
    val title = stringResource(R.string.ask_turn_off_tasks)
    val turnOff = stringResource(R.string.turn_off)
    Screen(name, onBack) {
        PagedList(rememberPagedState(), inset = false) {
            if (!archived) {
                ActionRow(stringResource(if (unread) R.string.mark_read else R.string.mark_unread), { onRead(unread) })
                ActionRow(stringResource(if (pinned) R.string.unpin_chat else R.string.pin_chat), { onPin(!pinned) })
            }
            ActionRow(stringResource(if (archived) R.string.unarchive else R.string.archive), { onArchive(!archived) })
            MenuRow(stringResource(R.string.task_settings), onSettings)
            ActionRow(stringResource(R.string.task_turn_off), { ask(title, turnOff, onConfirm = onTurnOff) })
        }
    }
}
