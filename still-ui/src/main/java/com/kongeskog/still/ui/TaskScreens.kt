package com.kongeskog.still.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import java.time.YearMonth
import java.util.Locale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.mudita.mmd.components.divider.HorizontalDividerMMD
import com.mudita.mmd.components.text_field.TextFieldDefaultsMMD
import java.time.LocalDate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
        PagedColumn(Modifier.fillMaxSize()) {
            when (page) {
                TaskPage.Main -> {
                    SwitchRow(stringResource(R.string.task_list), state.enabled, onEnabled)
                    if (!state.enabled) return@PagedColumn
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
    TextMMD(
        timeOfDayLabel(state.atMinute), Modifier.fillMaxWidth().padding(vertical = 12.dp),
        style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
    if (state.everyHours < 24) {
        // The other times of the day follow from the first: listed, so they need no explaining.
        TextMMD(
            syncTimes(state.everyHours, state.atMinute).joinToString(" · ") { timeOfDayLabel(it) },
            Modifier.fillMaxWidth().padding(bottom = 8.dp), style = MaterialTheme.typography.bodyMedium,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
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

/** One task, opened from its chat: what it says, and "Done" while it is open. */
@Composable
fun TaskScreen(title: String, due: String?, list: String?, notes: String, state: TaskActionUi, onBack: () -> Unit, onDone: (() -> Unit)?) {
    Screen(stringResource(R.string.task), onBack) {
        PagedColumn(Modifier.fillMaxSize(), padding = PaddingValues(16.dp), spacing = 8.dp) {
            TextMMD(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            due?.let { TextMMD(it, style = MaterialTheme.typography.bodyLarge) }
            list?.let { TextMMD(stringResource(R.string.task_in_list, it), style = MaterialTheme.typography.bodyMedium) }
            if (notes.isNotBlank()) {
                DottedDivider()
                TextMMD(notes, style = MaterialTheme.typography.bodyLarge)
            }
            Spacer(Modifier.height(8.dp))
            (state as? TaskActionUi.Failed)?.let { TextMMD(it.text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold) }
            if (onDone != null) {
                PrimaryButton(
                    stringResource(if (state == TaskActionUi.Busy) R.string.task_completing else R.string.task_done),
                    Modifier.fillMaxWidth(),
                    enabled = state != TaskActionUi.Busy,
                    onClick = onDone,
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

/** The line for a new task, in a list that allows them. */
data class TaskComposerUi(
    /** The due date chosen for the new task, already worded; null for none. */
    val due: String?,
    val busy: Boolean,
    val error: String?,
)

/**
 * A task list as a chat: the open tasks, the nearest due first, each with a box to tick it off
 * on its left and its due date above. Below, where a conversation has its composer, a line for
 * a new task if the list allows it, and nothing if not. The bar's menu leads to the tasks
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
    composer: TaskComposerUi? = null,
    draft: String = "",
    onDraft: (String) -> Unit = {},
    onPickDue: () -> Unit = {},
    onClearDue: () -> Unit = {},
    onCreate: (String) -> Unit = {},
    label: String? = null,
    /** Why the last tick did not reach the server, where there is no composer to say so. */
    notice: String? = null,
) {
    val list = rememberLazyListState()
    PagedByKeys(list)
    Screen(title, onBack, label = label, actions = {
        if (onMenu != null) BarAction(Icons.More, stringResource(R.string.details), onMenu)
    }) {
        notice?.let { TextMMD(it, Modifier.padding(16.dp, 8.dp), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold) }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (tasks.isEmpty()) {
                TextMMD(empty, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
            } else {
                LazyColumn(Modifier.fillMaxSize().pagedSwipe(list), state = list, contentPadding = pageRoom()) {
                    items(tasks.size, key = { tasks[it].id }) { i -> TaskRow(tasks[i], largeText, onOpen, onTick) }
                }
            }
        }
        if (composer != null) {
            HorizontalDividerMMD(thickness = 2.dp)
            TaskComposer(composer, draft, onDraft, onPickDue, onClearDue, onCreate)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TaskRow(task: TaskRowUi, largeText: Boolean, onOpen: (Long) -> Unit, onTick: ((Long) -> Unit)?) {
    val style = if (largeText) MaterialTheme.typography.titleLarge.copy(lineHeight = 30.sp, fontWeight = FontWeight.Normal)
    else MaterialTheme.typography.bodyLarge.copy(lineHeight = 25.sp, letterSpacing = 0.2.sp)
    Column(Modifier.fillMaxWidth().padding(start = 4.dp, end = 30.dp, top = 12.dp)) {
        // As a sender's name stands above a message in a group.
        task.label?.let {
            TextMMD(it, Modifier.padding(start = 52.dp, bottom = 4.dp), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
        }
        Row {
            TaskBox(task, onTick)
            Column(
                Modifier
                    .border(if (task.due) 2.dp else 1.dp, Color.Black, RoundedCornerShape(12.dp))
                    .combinedClickable(onClick = { onOpen(task.id) }, onLongClick = { onOpen(task.id) })
                    .padding(10.dp, 8.dp),
            ) {
                TextMMD(task.title.ifBlank { "…" }, style = style, fontWeight = if (task.due) FontWeight.Bold else FontWeight.Normal)
                if (task.notes.isNotBlank()) {
                    TextMMD(task.notes, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The box to tick a task off: heavier when it is due, filled with a tick once it is done. */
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
        Box(
            Modifier
                .size(26.dp)
                .then(if (ticked) Modifier.background(Color.Black, RoundedCornerShape(4.dp)) else Modifier)
                .border(if (task.due) 3.dp else 1.5.dp, Color.Black, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (ticked) Icon(Icons.Check, null, Modifier.size(20.dp), tint = Color.White)
        }
    }
}

@Composable
private fun TaskComposer(state: TaskComposerUi, draft: String, onDraft: (String) -> Unit, onPickDue: () -> Unit, onClearDue: () -> Unit, onCreate: (String) -> Unit) {
    val create = { if (draft.isNotBlank() && !state.busy) onCreate(draft.trim()) }
    state.error?.let { TextMMD(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold) }
    if (state.due != null) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextMMD(
                stringResource(R.string.task_due_on, state.due), Modifier.weight(1f).clickable(onClick = onPickDue),
                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            BarAction(Icons.Close, stringResource(R.string.task_no_due), onClearDue)
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        BarAction(Icons.Calendar, stringResource(R.string.task_set_due), onPickDue)
        Box(Modifier.weight(1f).offset(x = (-10).dp), contentAlignment = Alignment.CenterStart) {
            TextFieldMMD(
                value = draft, onValueChange = onDraft, modifier = Modifier.fillMaxWidth(),
                placeholder = { TextMMD(stringResource(R.string.task_new), style = MaterialTheme.typography.bodyLarge) },
                textStyle = MaterialTheme.typography.bodyLarge,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { create() }),
                maxLines = 3,
                colors = TextFieldDefaultsMMD.colors(focusedIndicatorColor = Color.White, unfocusedIndicatorColor = Color.White),
            )
        }
        if (state.busy) {
            TextMMD("…", Modifier.size(48.dp).wrapContentSize(), style = MaterialTheme.typography.titleLarge)
        } else {
            SquareButton(Icons.Send, stringResource(R.string.task_add), create)
        }
    }
}

/**
 * When a new task is due, chosen as in Mudita's Calendar: a month at a time, the month and the
 * year each with arrows of their own, six weeks from Monday with today ringed in dots and the
 * chosen day filled. The arrows, a swipe or the volume keys turn the month. Below, the time,
 * set on a page of its own.
 */
@Composable
fun TaskDueScreen(day: LocalDate, minute: Int?, onBack: () -> Unit, onChange: (LocalDate, Int?) -> Unit, onApply: () -> Unit, onTime: () -> Unit) {
    var month by remember(day) { mutableStateOf(YearMonth.from(day)) }
    val locale = Locale.getDefault()
    PagedByKeys { forward -> month = month.plusMonths(if (forward) 1 else -1) }
    Screen(stringResource(R.string.task_set_due), onBack, backIcon = Icons.Close, actions = { DoneAction(onApply) }) {
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 10.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            MonthStepper(
                month.month.getDisplayName(java.time.format.TextStyle.FULL_STANDALONE, locale).replaceFirstChar { it.titlecase(locale) },
                Modifier.weight(1f), onLess = { month = month.minusMonths(1) }, onMore = { month = month.plusMonths(1) },
            )
            // The year needs less room than in the Calendar's 126dp; "September" needs it more.
            Spacer(Modifier.width(12.dp))
            MonthStepper(month.year.toString(), Modifier.width(104.dp), onLess = { month = month.minusYears(1) }, onMore = { month = month.plusYears(1) })
        }
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            for (i in 0 until 7) {
                val name = java.time.DayOfWeek.of(i + 1).getDisplayName(java.time.format.TextStyle.SHORT, locale).removeSuffix(".")
                TextMMD(name, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
        // Always six weeks, from the Monday on or before the first, as the Calendar shows them.
        val first = month.atDay(1).let { it.minusDays((it.dayOfWeek.value - 1).toLong()) }
        val today = LocalDate.now()
        Column(Modifier.weight(1f).fillMaxWidth().swipeToTurn { forward -> month = month.plusMonths(if (forward) 1 else -1) }) {
            for (week in 0 until 6) {
                if (week > 0) HorizontalDividerMMD()
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    for (d in 0 until 7) {
                        val date = first.plusDays((week * 7 + d).toLong())
                        DayCell(date, selected = date == day, today = date == today, Modifier.weight(1f)) { onChange(date, minute) }
                    }
                }
            }
        }
        HorizontalDividerMMD()
        ListRow(stringResource(R.string.task_time_of_day), minute?.let { timeOfDayLabel(it) } ?: stringResource(R.string.task_no_time), onClick = onTime) {
            Icon(Icons.Chevron, null, Modifier.size(24.dp))
        }
    }
}

/** "Done" in the bar, as the Calendar's pickers have it. */
@Composable
private fun DoneAction(onClick: () -> Unit) {
    TextMMD(
        stringResource(R.string.task_apply),
        Modifier.clickable(onClick = onClick).padding(start = 12.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
    )
}

/** A month or a year between two arrows. */
@Composable
private fun MonthStepper(label: String, modifier: Modifier, onLess: () -> Unit, onMore: () -> Unit) {
    Row(modifier, horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        StepArrow(com.mudita.mmd.R.drawable.chevron_filled_left, stringResource(R.string.previous_page), onLess)
        TextMMD(
            label, Modifier.weight(1f).padding(horizontal = 2.dp), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 1, softWrap = false,
        )
        StepArrow(com.mudita.mmd.R.drawable.chevron_filled_right, stringResource(R.string.next_page), onMore)
    }
}

@Composable
private fun StepArrow(icon: Int, description: String, onClick: () -> Unit) {
    // As narrow as the arrow, as in the Calendar, so that a long month's name fits between two.
    Box(Modifier.size(28.dp, 48.dp).clickable(onClick = onClick).semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(icon), null, Modifier.size(28.dp))
    }
}

/** A day of the month: filled when chosen, ringed in dots when it is today. */
@Composable
private fun DayCell(date: LocalDate, selected: Boolean, today: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier.fillMaxHeight().clickable(onClick = onClick).semantics { contentDescription = date.toString() },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(30.dp)
                .then(
                    when {
                        selected -> Modifier.background(Color.Black, shape)
                        today -> Modifier.drawBehind {
                            val stroke = 2.dp.toPx()
                            drawRoundRect(
                                Color.Black, topLeft = Offset(stroke / 2, stroke / 2), size = Size(size.width - stroke, size.height - stroke),
                                cornerRadius = CornerRadius(8.dp.toPx()),
                                style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(1.dp.toPx(), 3.dp.toPx()))),
                            )
                        }
                        else -> Modifier
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            TextMMD(
                date.dayOfMonth.toString(), style = MaterialTheme.typography.labelSmall,
                color = if (selected) Color.White else Color.Black, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

/** The time a new task is due, an hour or five minutes at a time; or none, for the whole day. */
@Composable
fun TaskTimeScreen(minute: Int?, onBack: () -> Unit, onNone: () -> Unit, onDone: (Int) -> Unit) {
    var at by remember { mutableStateOf(minute ?: 9 * 60) }
    Screen(stringResource(R.string.task_time_of_day), onBack, backIcon = Icons.Close, actions = { DoneAction { onDone(at) } }) {
        PagedColumn(Modifier.weight(1f).fillMaxWidth()) {
            TextMMD(
                timeOfDayLabel(at), Modifier.fillMaxWidth().padding(vertical = 16.dp),
                style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Stepper(stringResource(R.string.task_hour), onLess = { at = Math.floorMod(at - 60, 24 * 60) }, onMore = { at = (at + 60) % (24 * 60) })
            Stepper(stringResource(R.string.task_minute), onLess = { at = Math.floorMod(at - 5, 24 * 60) }, onMore = { at = (at + 5) % (24 * 60) })
            Spacer(Modifier.height(8.dp))
            ListRow(stringResource(R.string.task_no_time), onClick = onNone)
        }
    }
}

/** The menu of a list's chat: the tasks done, whether new ones can be written, the settings. */
@Composable
fun TaskChatMenuScreen(name: String, done: Int, writable: Boolean, onBack: () -> Unit, onDone: () -> Unit, onWritable: (Boolean) -> Unit, onSettings: () -> Unit) {
    Screen(name, onBack) {
        PagedColumn(Modifier.fillMaxSize()) {
            NavRow(stringResource(R.string.task_done_list), done.toString(), onDone)
            SwitchRow(stringResource(R.string.task_can_create), writable, onWritable)
            NavRow(stringResource(R.string.task_settings), onClick = onSettings)
        }
    }
}

/** A long press on a task chat in the conversation list. */
@Composable
fun TaskChatActionsScreen(
    name: String, unread: Boolean, pinned: Boolean, archived: Boolean, onBack: () -> Unit,
    onRead: (Boolean) -> Unit, onPin: (Boolean) -> Unit, onArchive: (Boolean) -> Unit, onSettings: () -> Unit, onTurnOff: () -> Unit,
) {
    var sure by remember { mutableStateOf(false) }
    Screen(name, onBack) {
        PagedColumn(Modifier.fillMaxSize()) {
            if (!archived) {
                ListRow(stringResource(if (unread) R.string.mark_read else R.string.mark_unread), onClick = { onRead(unread) })
                ListRow(stringResource(if (pinned) R.string.unpin_chat else R.string.pin_chat), onClick = { onPin(!pinned) })
            }
            ListRow(stringResource(if (archived) R.string.unarchive else R.string.archive), onClick = { onArchive(!archived) })
            NavRow(stringResource(R.string.task_settings), onClick = onSettings)
            ListRow(stringResource(if (sure) R.string.task_turn_off_sure else R.string.task_turn_off), onClick = { if (sure) onTurnOff() else sure = true })
        }
    }
}
