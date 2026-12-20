package com.kongeskog.still.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import com.mudita.mmd.components.switcher.SwitchMMD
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
        if (onNew != null) {
            HorizontalDividerMMD(thickness = 2.dp)
            NewTaskLine(onNew)
        }
    }
}

/** Where a conversation has its composer: "New task" and a plus, both opening the new task. */
@Composable
private fun NewTaskLine(onNew: () -> Unit) {
    val text = stringResource(R.string.task_new)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onNew).padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextMMD(text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1)
        SquareButton(Icons.Plus, text, onNew)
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

/*
 * The new task and its pickers are drawn as Mudita's Calendar draws a new event and its
 * pickers. The Calendar sets its text larger than MMD does, in Lato: 18sp for days, 21sp for
 * labels and fields, 25sp for a month, 52sp for the digits of a time. Its rules are dashed,
 * 1dp high in dashes of 2dp.
 */
@Composable
private fun calendarText(size: Int, line: Int, weight: FontWeight) =
    MaterialTheme.typography.bodyLarge.copy(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)

/** The Calendar's dashed rule, from [start] to the edge. */
@Composable
private fun CalendarRule(start: Dp = 0.dp) {
    Canvas(Modifier.fillMaxWidth().padding(start = start).height(1.dp)) {
        drawLine(
            Color.Black, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = size.height,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 2.dp.toPx())),
        )
    }
}

/** A switch row of the Calendar's new event, as "All-day event": 80dp, the label in 21sp. */
@Composable
private fun CalendarSwitch(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(80.dp).clickable { onChange(!checked) }.padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextMMD(title, Modifier.weight(1f), style = calendarText(21, 23, FontWeight.Medium))
        SwitchMMD(checked = checked, onCheckedChange = onChange)
    }
}

/** A row of the Calendar's "From" and "To": a label 64dp wide, then its fields. */
@Composable
private fun CalendarFieldRow(label: String, fields: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        TextMMD(label, Modifier.width(64.dp), style = calendarText(21, 23, FontWeight.Medium), maxLines = 1)
        Spacer(Modifier.width(6.dp))
        fields()
    }
}

/** A field that opens a picker: 64dp high, a 2dp frame rounded by 10dp, its text heavy. */
@Composable
private fun CalendarField(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .height(64.dp)
            .border(2.dp, Color.Black, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        var size by remember(text) { mutableStateOf(21) }
        TextMMD(
            text, style = calendarText(size, size + 2, FontWeight.Black), maxLines = 1, softWrap = false,
            onTextLayout = { if (it.hasVisualOverflow && size > 14) size-- },
        )
    }
}

/** "Mon, 22 Dec" as the device words a short date. */
fun taskDayLabel(day: LocalDate, locale: Locale = Locale.getDefault()): String =
    day.format(java.time.format.DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEdMMM"), locale))

/**
 * A new task, laid out as the Calendar's new event: the title, then whether it is due, whether
 * all day, and the day and time, each in a frame that opens its picker; below, the button to add it.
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
    Screen(stringResource(R.string.task_new), onBack, backIcon = Icons.Close) {
        PagedColumn(Modifier.weight(1f).fillMaxWidth()) {
            CalendarFieldRow(stringResource(R.string.task_title)) {
                TitleField(state.title, onTitle, onCreate = { if (ready) onCreate() }, Modifier.weight(1f))
            }
            CalendarRule(16.dp)
            CalendarSwitch(stringResource(R.string.task_due_date), state.due, onDue)
            CalendarRule(16.dp)
            if (state.due) {
                CalendarSwitch(stringResource(R.string.task_all_day), state.allDay, onAllDay)
                CalendarRule(16.dp)
                CalendarFieldRow(stringResource(R.string.task_due_label)) {
                    CalendarField(taskDayLabel(state.day), Modifier.weight(1f), onPickDay)
                    if (!state.allDay) {
                        Spacer(Modifier.width(12.dp))
                        CalendarField(timeOfDayLabel(state.minute), onClick = onPickTime)
                    }
                }
                CalendarRule(16.dp)
            }
            state.error?.let {
                TextMMD(it, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
            }
            PrimaryButton(
                stringResource(if (state.busy) R.string.task_adding else R.string.task_take),
                Modifier.fillMaxWidth().padding(16.dp), enabled = ready, onClick = onCreate,
            )
        }
    }
}

/** The title, typed into a frame like the Calendar's fields. */
@Composable
private fun TitleField(value: String, onChange: (String) -> Unit, onCreate: () -> Unit, modifier: Modifier) {
    val style = calendarText(21, 25, FontWeight.Medium)
    BasicTextField(
        value, onChange,
        modifier.heightIn(min = 64.dp).border(2.dp, Color.Black, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
        textStyle = style,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onCreate() }),
        maxLines = 4,
        cursorBrush = SolidColor(Color.Black),
        decorationBox = { inner ->
            Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) TextMMD(stringResource(R.string.task_title_hint), style = style, maxLines = 1)
                inner()
            }
        },
    )
}

/** A word in the bar that acts, as the Calendar's "Done". */
@Composable
private fun TextAction(text: String, onClick: () -> Unit) {
    TextMMD(
        text, Modifier.clickable(onClick = onClick).padding(start = 12.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
    )
}

/**
 * The day a task is due, chosen as in the Calendar: a month at a time, the month and the year
 * each between arrows of their own, six weeks from Monday under dashed rules, today ringed in
 * dots and the chosen day filled. The arrows, a swipe or the volume keys turn the month.
 */
@Composable
fun TaskDayScreen(day: LocalDate, onBack: () -> Unit, onDone: (LocalDate) -> Unit) {
    var chosen by remember(day) { mutableStateOf(day) }
    var month by remember(day) { mutableStateOf(YearMonth.from(day)) }
    val locale = Locale.getDefault()
    PagedByKeys { forward -> month = month.plusMonths(if (forward) 1 else -1) }
    Screen(stringResource(R.string.task_due_label), onBack, backIcon = Icons.Close, actions = { TextAction(stringResource(R.string.task_apply)) { onDone(chosen) } }) {
        Spacer(Modifier.height(14.dp))
        val names = remember(locale) {
            java.time.Month.entries.map { it.getDisplayName(java.time.format.TextStyle.FULL_STANDALONE, locale).replaceFirstChar { c -> c.titlecase(locale) } }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 12.dp, bottom = 12.dp)) {
            // The Calendar sets month and year in 25sp; where its longest month or the year would
            // not fit between the arrows, both are set smaller, the same for every month.
            val measurer = rememberTextMeasurer()
            val full = calendarText(25, 28, FontWeight.Black)
            val density = LocalDensity.current
            // Each label has its stepper's width less two 28dp arrows and 6dp on either side.
            val besideArrows = 28.dp * 2 + 12.dp
            val monthRoom = maxWidth - YEAR_WIDTH - 20.dp - besideArrows
            val size = remember(names, monthRoom, month.year) {
                fun width(text: String) = measurer.measure(text, full, maxLines = 1, softWrap = false).size.width.toFloat()
                val fits = with(density) {
                    minOf(monthRoom.toPx() / names.maxOf(::width), (YEAR_WIDTH - besideArrows).toPx() / width(month.year.toString()))
                }
                if (fits >= 1f) 25f else maxOf(15f, kotlin.math.floor(25f * fits))
            }
            val style = full.copy(fontSize = size.sp, lineHeight = (size + 3).sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                MonthStepper(names[month.monthValue - 1], style, Modifier.weight(1f), onLess = { month = month.minusMonths(1) }, onMore = { month = month.plusMonths(1) })
                Spacer(Modifier.width(20.dp))
                MonthStepper(month.year.toString(), style, Modifier.width(YEAR_WIDTH), onLess = { month = month.minusYears(1) }, onMore = { month = month.plusYears(1) })
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            for (i in 0 until 7) {
                val name = java.time.DayOfWeek.of(i + 1).getDisplayName(java.time.format.TextStyle.SHORT, locale).removeSuffix(".")
                TextMMD(name, Modifier.weight(1f), style = calendarText(18, 18, FontWeight.Medium), textAlign = TextAlign.Center)
            }
        }
        // Always six weeks, from the Monday on or before the first, as the Calendar shows them.
        val first = month.atDay(1).let { it.minusDays((it.dayOfWeek.value - 1).toLong()) }
        val today = LocalDate.now()
        Column(Modifier.weight(1f).fillMaxWidth().swipeToTurn { forward -> month = month.plusMonths(if (forward) 1 else -1) }) {
            for (week in 0 until 6) {
                if (week > 0) CalendarRule()
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    for (d in 0 until 7) {
                        val date = first.plusDays((week * 7 + d).toLong())
                        DayCell(date, selected = date == chosen, today = date == today, Modifier.weight(1f)) { chosen = date }
                    }
                }
            }
        }
    }
}

/** The width of the year's stepper, as in the Calendar. */
private val YEAR_WIDTH = 126.dp

/** A month or a year between two arrows. */
@Composable
private fun MonthStepper(label: String, style: androidx.compose.ui.text.TextStyle, modifier: Modifier, onLess: () -> Unit, onMore: () -> Unit) {
    Row(modifier, horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        StepArrow(com.mudita.mmd.R.drawable.chevron_filled_left, stringResource(R.string.previous_page), onLess)
        TextMMD(
            label, Modifier.weight(1f).padding(horizontal = 6.dp), style = style,
            textAlign = TextAlign.Center, maxLines = 1, softWrap = false,
        )
        StepArrow(com.mudita.mmd.R.drawable.chevron_filled_right, stringResource(R.string.next_page), onMore)
    }
}

@Composable
private fun StepArrow(icon: Int, description: String, onClick: () -> Unit) {
    Box(Modifier.size(28.dp, 48.dp).clickable(onClick = onClick).semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        Image(painterResource(icon), null, Modifier.size(28.dp))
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
                date.dayOfMonth.toString(), style = calendarText(18, 18, FontWeight.Medium),
                color = if (selected) Color.White else Color.Black, textAlign = TextAlign.Center,
            )
        }
    }
}

/** Minutes the arrows move a time by, as in the Calendar. */
private const val MINUTE_STEP = 15

/**
 * The time a task is due, set as in the Calendar: the hour and the minutes each in a frame of
 * their own, an arrow above to raise it and one below to lower it, or typed in.
 */
@Composable
fun TaskTimeScreen(minute: Int, onBack: () -> Unit, onDone: (Int) -> Unit) {
    var at by remember { mutableStateOf(minute) }
    val day = 24 * 60
    Screen(stringResource(R.string.task_set_time), onBack, backIcon = Icons.Close, actions = { TextAction(stringResource(R.string.task_apply)) { onDone(at) } }) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(40.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TimeColumn(
                    at / 60, 23, stringResource(R.string.task_hour),
                    onUp = { at = (at + 60) % day }, onDown = { at = Math.floorMod(at - 60, day) },
                    onTyped = { at = it * 60 + at % 60 },
                )
                TextMMD(
                    ":", Modifier.padding(horizontal = 6.6.dp),
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 46.7.sp, lineHeight = 46.7.sp, fontWeight = FontWeight.Normal),
                )
                TimeColumn(
                    at % 60, 59, stringResource(R.string.task_minute),
                    onUp = { at = Math.floorMod((at / MINUTE_STEP + 1) * MINUTE_STEP, day) },
                    onDown = { at = Math.floorMod(((at + MINUTE_STEP - 1) / MINUTE_STEP - 1) * MINUTE_STEP, day) },
                    onTyped = { at = at / 60 * 60 + it },
                )
            }
        }
    }
}

/** One part of a time: an arrow up, the number in a 96 by 80dp frame, an arrow down. */
@Composable
private fun TimeColumn(value: Int, max: Int, description: String, onUp: () -> Unit, onDown: () -> Unit, onTyped: (Int) -> Unit) {
    val shown = "%02d".format(value)
    var typed by remember { mutableStateOf<String?>(null) }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        TimeArrow(com.mudita.mmd.R.drawable.chevron_filled_up, "$description +", onUp)
        BasicTextField(
            typed ?: shown,
            { text ->
                val digits = text.filter(Char::isDigit).takeLast(2)
                typed = digits
                digits.toIntOrNull()?.takeIf { it <= max }?.let(onTyped)
            },
            Modifier
                .size(96.dp, 80.dp)
                .border(2.dp, Color.Black, RoundedCornerShape(16.dp))
                .padding(vertical = 6.7.dp)
                .onFocusChanged { if (!it.isFocused) typed = null }
                .semantics { contentDescription = description },
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 52.sp, lineHeight = 60.sp, fontWeight = FontWeight.Normal, textAlign = TextAlign.Center),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            singleLine = true,
            cursorBrush = SolidColor(Color.Black),
            decorationBox = { inner -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { inner() } },
        )
        TimeArrow(com.mudita.mmd.R.drawable.chevron_filled_down, "$description −", onDown)
    }
}

@Composable
private fun TimeArrow(icon: Int, description: String, onClick: () -> Unit) {
    Box(
        Modifier.clickable(onClick = onClick).semantics { contentDescription = description }.padding(horizontal = 25.15.dp, vertical = 21.dp),
        contentAlignment = Alignment.Center,
    ) {
        Image(painterResource(icon), null, Modifier.size(37.dp))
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
