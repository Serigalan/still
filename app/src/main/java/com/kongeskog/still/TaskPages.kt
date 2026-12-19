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
import com.kongeskog.still.bridge.TaskChat
import com.kongeskog.still.bridge.TaskEntry
import com.kongeskog.still.bridge.TaskProblem
import com.kongeskog.still.bridge.Tasks
import com.kongeskog.still.ui.BubbleItem
import com.kongeskog.still.ui.ConnectUi
import com.kongeskog.still.ui.ConversationScreen
import com.kongeskog.still.ui.TaskActionUi
import com.kongeskog.still.ui.TaskListUi
import com.kongeskog.still.ui.TaskPage
import com.kongeskog.still.ui.TaskScreen
import com.kongeskog.still.ui.TaskSettingsScreen
import com.kongeskog.still.ui.TasksUi
import com.kongeskog.still.ui.ThreadItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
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
    val day = DateUtils.formatDateTime(context, due, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL)
    val text = if (task.allDay) day else "$day, " + DateFormat.getTimeFormat(context).format(Date(due))
    val over = (Tasks.dueAt(task) ?: due) < now
    return context.getString(if (over) UiR.string.task_overdue else UiR.string.task_due_at, text)
}

/**
 * The conversation list with the task chat in it: after the pinned chats, at the time its
 * last new task arrived, as a chat stands at the time of its last message.
 */
fun withTaskChat(context: Context, items: List<ThreadItem>, times: List<Long>, pinned: List<Boolean>, chat: TaskChat?, shortTime: (Long) -> String): List<ThreadItem> {
    chat ?: return items
    val last = chat.tasks.maxByOrNull { it.seen }
    val item = ThreadItem(
        Tasks.THREAD_ID,
        context.getString(UiR.string.task_chat),
        last?.title ?: context.getString(UiR.string.task_none_open),
        if (chat.lastNew > 0) shortTime(chat.lastNew) else "",
        chat.unread,
    )
    var at = items.size
    for (i in items.indices) {
        if (!pinned[i] && times[i] < chat.lastNew) { at = i; break }
    }
    return items.toMutableList().apply { add(at, item) }
}

/** The task chat: every open task a message, nothing to write. */
@Composable
fun TaskChatPage(largeText: Boolean, enterSends: Boolean, onBack: () -> Unit, onTask: (Long) -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val chat by Tasks.chat.collectAsState()
    // Opening the chat reads it, and so does every task that arrives while it is open.
    LaunchedEffect(Unit) { Tasks.markRead(context) }
    LaunchedEffect(chat?.unread) { if ((chat?.unread ?: 0) > 0) Tasks.markRead(context) }
    val tasks = chat?.tasks.orEmpty()
    val bubbles = remember(tasks) {
        tasks.map { t ->
            BubbleItem(
                id = t.id, outgoing = false, sender = null,
                body = if (t.notes.isBlank()) t.title else t.title + "\n\n" + t.notes,
                footer = taskDueText(context, t) ?: DateFormat.getTimeFormat(context).format(Date(t.seen)),
            )
        }
    }
    ConversationScreen(
        title = context.getString(UiR.string.task_chat), label = null, messages = bubbles,
        showSenders = false, largeText = largeText, enterSends = enterSends,
        replyingTo = null, onCancelReply = {},
        onBack = onBack, onDetails = onSettings, onMessage = onTask, onRetry = {}, onTyping = {},
        conversationKey = "tasks",
        readOnly = context.getString(UiR.string.task_read_only),
        onSend = null,
    )
}

/** One task, and ticking it off. */
@Composable
fun TaskDetailPage(id: Long, scope: CoroutineScope, onBack: () -> Unit) {
    val context = LocalContext.current
    val chat by Tasks.chat.collectAsState()
    val task = chat?.tasks?.firstOrNull { it.id == id }
    var state by remember { mutableStateOf<TaskActionUi>(TaskActionUi.Idle) }
    if (task == null) {
        // Done, here or elsewhere: nothing left to show.
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val listName = Tasks.config(context).lists.firstOrNull { it.href == task.list }?.name
    TaskScreen(task.title, taskDueText(context, task), listName, task.notes, state, onBack) {
        state = TaskActionUi.Busy
        // The activity's scope: leaving the page does not stop the server being told.
        scope.launch {
            val problem = Tasks.complete(context, id)
            state = if (problem == null) TaskActionUi.Idle else TaskActionUi.Failed(taskProblemText(context, problem))
        }
    }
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
        onChoose = { list, on -> Tasks.choose(context, list, on) },
        onEvery = { Tasks.setEvery(context, it); onBack() },
        onAt = { Tasks.setAt(context, it) },
        onNotifyDue = { Tasks.setNotifyDue(context, it) },
        onSyncNow = { scope.launch { Tasks.sync(context) } },
    )
}
