package com.kongeskog.still

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.kongeskog.still.bridge.TaskListChat
import com.kongeskog.still.bridge.TaskEntry
import com.kongeskog.still.bridge.TaskProblem
import com.kongeskog.still.bridge.Tasks
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.produceState
import com.kongeskog.still.ui.ConnectUi
import com.kongeskog.still.ui.TaskActionUi
import com.kongeskog.still.ui.TaskChatActionsScreen
import com.kongeskog.still.ui.TaskChatMenuScreen
import com.kongeskog.still.ui.TaskChatScreen
import com.kongeskog.still.ui.TaskDayScreen
import com.kongeskog.still.ui.TaskNewScreen
import com.kongeskog.still.ui.TaskNewUi
import com.kongeskog.still.ui.TaskRowUi
import com.kongeskog.still.ui.TaskTimeScreen
import com.kongeskog.still.ui.TaskListUi
import com.kongeskog.still.ui.TaskPage
import com.kongeskog.still.ui.TaskScreen
import com.kongeskog.still.ui.TaskSettingsScreen
import com.kongeskog.still.ui.TasksUi
import com.kongeskog.still.ui.ThreadItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Date
import com.kongeskog.still.ui.R as UiR

/** The words for why the task server could not be used. */
fun taskProblemText(context: Context, problem: TaskProblem): String = context.getString(
    when (problem) {
        TaskProblem.Address -> UiR.string.task_problem_address
        TaskProblem.Login -> UiR.string.task_problem_login
        TaskProblem.NotFound -> UiR.string.task_problem_not_found
        TaskProblem.NoLists -> UiR.string.task_problem_no_lists
        TaskProblem.Changed -> UiR.string.task_problem_changed
        TaskProblem.Offline -> UiR.string.task_problem_offline
        TaskProblem.Server -> UiR.string.task_problem_server
    },
)

/** "Due Fri 19 Dec, 17:00", or "Overdue since …" once that has passed. */
fun taskDueText(context: Context, task: TaskEntry, now: Long = System.currentTimeMillis()): String? {
    val due = task.due ?: return null
    val text = taskDayText(context, due, task.allDay)
    val over = (Tasks.dueAt(task) ?: due) < now
    return context.getString(if (over) UiR.string.task_overdue else UiR.string.task_due_at, text)
}

/** "Fri, 19 Dec, 17:00", or only the day for a task due on a whole day. */
fun taskDayText(context: Context, at: Long, allDay: Boolean): String {
    val day = DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL)
    return if (allDay) day else "$day, " + DateFormat.getTimeFormat(context).format(Date(at))
}

/**
 * The conversation list with the task chats in it: a pinned one after the pinned chats, the
 * others at the time their last new task arrived, as a chat stands at the time of its last
 * message. With [archived], the archived ones, for the list of archived chats.
 */
fun withTaskChats(
    context: Context, items: List<ThreadItem>, times: List<Long>, pinned: List<Boolean>,
    chats: List<TaskListChat>?, shortTime: (Long) -> String, archived: Boolean = false,
): List<ThreadItem> {
    val shown = chats.orEmpty().filter { it.archived == archived }
    if (shown.isEmpty()) return items
    val out = items.toMutableList()
    val outTimes = times.toMutableList()
    val outPinned = pinned.toMutableList()
    for (chat in shown.sortedByDescending { it.lastNew }) {
        // The task nearest due is what the chat says, as a chat shows its last message.
        val snippet = chat.open.firstOrNull()?.title ?: context.getString(UiR.string.task_none_open)
        val item = ThreadItem(chat.id, chat.name, snippet, if (chat.lastNew > 0) shortTime(chat.lastNew) else "", chat.unread, chat.pinned && !archived)
        val at = if (item.pinned) {
            outPinned.indexOfLast { it } + 1
        } else {
            out.indices.firstOrNull { !outPinned[it] && outTimes[it] < chat.lastNew } ?: out.size
        }
        out.add(at, item)
        outTimes.add(at, chat.lastNew)
        outPinned.add(at, item.pinned)
    }
    return out
}

/** The chat of one list, found by its thread id; leaves when the list is gone. */
@Composable
private fun taskChat(id: Long, onGone: () -> Unit): TaskListChat? {
    val chats by Tasks.chats.collectAsState()
    val chat = chats?.firstOrNull { it.id == id }
    if (chat == null) LaunchedEffect(Unit) { onGone() }
    return chat
}

/** The time now, a minute at a time, for what falls due while a chat is open. */
@Composable
private fun minuteNow(): Long {
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(60_000L - System.currentTimeMillis() % 60_000L)
            value = System.currentTimeMillis()
        }
    }
    return now
}

/**
 * A list's chat: its open tasks, the nearest due first, to tick off; and in a list that
 * allows it, a line that opens a new task, written on a page of its own as the Calendar
 * writes a new event, with its day and time each picked on a page of their own.
 */
@Composable
fun TaskChatPage(id: Long, largeText: Boolean, scope: CoroutineScope, onBack: () -> Unit, onTask: (Long) -> Unit, onMenu: () -> Unit) {
    val context = LocalContext.current
    val chat = taskChat(id, onBack) ?: return
    // Opening the chat reads it, and so does every task that arrives while it is open.
    LaunchedEffect(chat.list) { Tasks.markRead(context, chat.list) }
    LaunchedEffect(chat.unread) { if (chat.unread > 0) Tasks.markRead(context, chat.list) }
    val now = minuteNow()
    var ticking by remember { mutableStateOf(setOf<Long>()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf<TaskNewUi?>(null) }
    var picking by remember { mutableStateOf(TaskPicker.None) }
    val zone = ZoneId.systemDefault()
    draft?.let { new ->
        when (picking) {
            TaskPicker.Day -> {
                BackHandler { picking = TaskPicker.None }
                TaskDayScreen(new.day, onBack = { picking = TaskPicker.None }, onDone = { draft = new.copy(day = it); picking = TaskPicker.None })
            }
            TaskPicker.Time -> {
                BackHandler { picking = TaskPicker.None }
                TaskTimeScreen(new.minute, onBack = { picking = TaskPicker.None }, onDone = { draft = new.copy(minute = it); picking = TaskPicker.None })
            }
            TaskPicker.None -> {
                BackHandler { if (!new.busy) draft = null }
                TaskNewScreen(
                    new,
                    onBack = { if (!new.busy) draft = null },
                    onTitle = { draft = draft?.copy(title = it) },
                    onDue = { draft = draft?.copy(due = it) },
                    onAllDay = { draft = draft?.copy(allDay = it) },
                    onPickDay = { picking = TaskPicker.Day },
                    onPickTime = { picking = TaskPicker.Time },
                    onCreate = {
                        val task = new.copy(title = new.title.trim(), busy = true, error = null)
                        draft = task
                        // The activity's scope: the server is told even if the chat is left meanwhile.
                        scope.launch {
                            val due = if (task.due) dueMillis(task.day, task.minute.takeUnless { task.allDay }, zone) else null
                            val failed = Tasks.create(context, chat.list, task.title, due, task.due && task.allDay)
                            draft = if (failed == null) null else draft?.copy(busy = false, error = taskProblemText(context, failed))
                        }
                    },
                )
            }
        }
        return
    }
    val rows = chat.open.map { t ->
        TaskRowUi(
            t.id, t.title, t.notes,
            label = t.due?.let { taskDayText(context, it, t.allDay) },
            due = (Tasks.dueAt(t) ?: Long.MAX_VALUE) <= now,
            busy = t.id in ticking,
        )
    }
    TaskChatScreen(
        title = chat.name, tasks = rows, empty = context.getString(UiR.string.task_none_open), largeText = largeText,
        onBack = onBack, onMenu = onMenu, onOpen = onTask,
        onTick = { taskId ->
            ticking = ticking + taskId
            problem = null
            // The activity's scope: leaving the chat does not stop the server being told.
            scope.launch {
                val failed = Tasks.complete(context, taskId)
                ticking = ticking - taskId
                problem = failed?.let { taskProblemText(context, it) }
            }
        },
        notice = problem,
        onNew = if (chat.writable) {
            {
                problem = null
                draft = TaskNewUi(day = LocalDate.now(), minute = nextHour())
            }
        } else null,
    )
}

/** Which picker of a new task is open. */
private enum class TaskPicker { None, Day, Time }

/** The next full hour, as the Calendar offers for a new event; 23:00 late in the evening. */
private fun nextHour(): Int = minOf(LocalTime.now().hour + 1, 23) * 60

private fun dueMillis(day: LocalDate, minute: Int?, zone: ZoneId): Long =
    if (minute == null) day.atStartOfDay(zone).toInstant().toEpochMilli()
    else day.atTime(minute / 60, minute % 60).atZone(zone).toInstant().toEpochMilli()

/** The tasks of a list ticked off in the last days, the latest first. */
@Composable
fun TaskDonePage(id: Long, largeText: Boolean, onBack: () -> Unit, onTask: (Long) -> Unit) {
    val context = LocalContext.current
    val chat = taskChat(id, onBack) ?: return
    val rows = chat.done.map { t ->
        TaskRowUi(t.id, t.title, t.notes, label = t.done?.let { context.getString(UiR.string.task_done_on, taskDayText(context, it, false)) }, done = true)
    }
    TaskChatScreen(
        title = context.getString(UiR.string.task_done_list), label = chat.name, tasks = rows,
        empty = context.getString(UiR.string.task_done_none), largeText = largeText,
        onBack = onBack, onMenu = null, onOpen = onTask, onTick = null,
    )
}

/** The menu of a list's chat. */
@Composable
fun TaskMenuPage(id: Long, scope: CoroutineScope, onBack: () -> Unit, onDone: () -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val chat = taskChat(id, onBack) ?: return
    TaskChatMenuScreen(
        chat.name, chat.done.size, chat.writable, onBack, onDone,
        onWritable = { on -> scope.launch { Tasks.setWritable(context, chat.list, on) } },
        onSettings = onSettings,
    )
}

/** A long press on a task chat in the conversation list. */
@Composable
fun TaskChatActionsPage(id: Long, scope: CoroutineScope, onBack: () -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val chat = taskChat(id, onBack) ?: return
    TaskChatActionsScreen(
        chat.name, unread = chat.unread > 0, pinned = chat.pinned, archived = chat.archived, onBack = onBack,
        onRead = { isUnread ->
            scope.launch { if (isUnread) Tasks.markRead(context, chat.list) else Tasks.markUnread(context, chat.list) }
            onBack()
        },
        onPin = { on -> scope.launch { Tasks.setPinned(context, chat.list, on) }; onBack() },
        onArchive = { on -> scope.launch { Tasks.setArchived(context, chat.list, on) }; onBack() },
        onSettings = onSettings,
        onTurnOff = { scope.launch { Tasks.setEnabled(context, false) }; onBack() },
    )
}

/** One task, and ticking it off while it is open. */
@Composable
fun TaskDetailPage(id: Long, scope: CoroutineScope, onBack: () -> Unit) {
    val context = LocalContext.current
    val chats by Tasks.chats.collectAsState()
    val chat = chats?.firstOrNull { c -> c.open.any { it.id == id } || c.done.any { it.id == id } }
    val task = chat?.let { c -> c.open.firstOrNull { it.id == id } ?: c.done.firstOrNull { it.id == id } }
    var state by remember { mutableStateOf<TaskActionUi>(TaskActionUi.Idle) }
    // Ticked off here: back to the chat. Gone altogether: nothing left to show.
    var ticked by remember { mutableStateOf(false) }
    if (task == null || (ticked && task.done != null)) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val due = if (task.done != null) task.done?.let { context.getString(UiR.string.task_done_on, taskDayText(context, it, false)) } else taskDueText(context, task)
    TaskScreen(
        task.title, due, chat.name, task.notes, state, onBack,
        onDone = if (task.done != null) null else {
            {
                state = TaskActionUi.Busy
                // The activity's scope: leaving the page does not stop the server being told.
                scope.launch {
                    val problem = Tasks.complete(context, id)
                    state = if (problem == null) TaskActionUi.Idle else TaskActionUi.Failed(taskProblemText(context, problem))
                    if (problem == null) ticked = true
                }
            }
        },
    )
}

/** The task list settings, with sync and sign-in running in [scope] so they outlive the page. */
@Composable
fun TaskSettingsPages(page: TaskPage, scope: CoroutineScope, onBack: () -> Unit, onOpen: (TaskPage) -> Unit, onReplace: (TaskPage) -> Unit) {
    val context = LocalContext.current
    val changed by Tasks.changed.collectAsState()
    val running by Tasks.running.collectAsState()
    var connect by remember { mutableStateOf<ConnectUi>(ConnectUi.Idle) }
    val c = remember(changed) { Tasks.config(context) }
    val state = TasksUi(
        enabled = c.enabled,
        server = c.server.orEmpty(),
        user = c.user.orEmpty(),
        signedIn = c.server != null && c.user != null,
        lists = c.lists.map { TaskListUi(it.href, it.name, it.href in c.chosen) },
        everyHours = c.everyHours,
        atMinute = c.atMinute,
        notifyDue = c.notifyDue,
        last = c.lastSync.takeIf { it > 0 }?.let {
            DateFormat.getMediumDateFormat(context).format(Date(it)) + ", " + DateFormat.getTimeFormat(context).format(Date(it))
        },
        problem = c.problem?.let { taskProblemText(context, it) },
        running = running,
    )
    TaskSettingsScreen(
        page, state, connect, onBack, onOpen,
        onEnabled = { on -> scope.launch { Tasks.setEnabled(context, on) } },
        onConnect = { server, user, password ->
            connect = ConnectUi.Busy
            scope.launch {
                val problem = Tasks.connect(context, server, user, password)
                connect = if (problem == null) ConnectUi.Idle else ConnectUi.Failed(taskProblemText(context, problem))
                // Signed in: on to choosing the lists, unless there was only one to choose.
                if (problem == null) {
                    if (Tasks.config(context).chosen.isEmpty()) onReplace(TaskPage.Lists) else { onBack(); Tasks.sync(context) }
                }
            }
        },
        onSignOut = { scope.launch { Tasks.signOut(context); onBack() } },
        onChoose = { list, on -> scope.launch { Tasks.choose(context, list, on) } },
        onEvery = { Tasks.setEvery(context, it); onBack() },
        onAt = { Tasks.setAt(context, it) },
        onNotifyDue = { Tasks.setNotifyDue(context, it) },
        onSyncNow = { scope.launch { Tasks.sync(context) } },
    )
}
