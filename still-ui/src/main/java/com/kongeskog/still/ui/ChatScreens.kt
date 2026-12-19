package com.kongeskog.still.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import android.util.LruCache
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.unit.sp
import com.mudita.mmd.components.buttons.OutlinedButtonMMD
import com.mudita.mmd.components.divider.HorizontalDividerMMD
import com.mudita.mmd.components.text.TextMMD
import com.mudita.mmd.components.text_field.TextFieldDefaultsMMD
import com.mudita.mmd.components.text_field.TextFieldMMD
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class ThreadItem(
    val id: Long, val title: String, val snippet: String, val time: String, val unread: Int, val pinned: Boolean = false,
    /** Someone unknown wrote first, and the conversation waits to be accepted. */
    val request: Boolean = false,
)

/** The conversation list, laid out like the list in Messages. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ConversationListScreen(
    threads: List<ThreadItem>, status: String?, onOpen: (Long) -> Unit, onNew: () -> Unit, onSettings: () -> Unit, onSearch: () -> Unit = {},
    /** Number of archived conversations; a row at the end of the list opens them. */
    archived: Int = 0, onArchived: () -> Unit = {},
    /** Set when this screen is itself the archive. */
    onBack: (() -> Unit)? = null,
    /** Optional tap action for actionable status bars (e.g. "Signed out by Signal. Link again."). */
    onStatusClick: (() -> Unit)? = null,
    /** A long press on a conversation: what can be done with it. */
    onLongPress: (Long) -> Unit = {},
) {
    val haptics = LocalHapticFeedback.current
    Screen(if (onBack != null) stringResource(R.string.archived) else stringResource(R.string.chats), onBack, actions = {
        if (onBack == null) {
            BarAction(Icons.Search, stringResource(R.string.search), onSearch)
            BarAction(Icons.Settings, stringResource(R.string.settings), onSettings)
            BarPrimary(Icons.Plus, stringResource(R.string.new_message), onNew)
        }
    }) {
        Column(Modifier.weight(1f).fillMaxWidth()) {
            if (threads.isEmpty() && archived == 0) {
                // A new account's first screen: say why it is empty and where to start.
                TextMMD(stringResource(R.string.no_conversations_yet_tap_to_write_to_som), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
            }
            // Paged like Messages: whole rows a page at a time, with its bar on the right.
            val rows = threads.size + if (archived > 0) 1 else 0
            PagedRows(rows, 72.dp, Modifier.fillMaxSize(), key = { threads.getOrNull(it)?.id ?: "archived" }) { i, besideBar ->
                // Beside the page bar the row runs up to it, as in Messages.
                val end = if (besideBar) 0.dp else 16.dp
                if (i == threads.size) {
                    Box(Modifier.fillMaxSize()) {
                        Row(
                            Modifier.fillMaxSize().clickable(onClick = onArchived).padding(start = 16.dp, end = end),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                TextMMD(stringResource(R.string.archived), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1)
                                TextMMD("$archived", style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                            }
                            Icon(Icons.Chevron, null, Modifier.size(24.dp))
                        }
                        Box(Modifier.align(Alignment.BottomStart)) { DottedDivider(end) }
                    }
                    return@PagedRows
                }
                val thread = threads[i]
                val unread = thread.unread > 0
                Box(Modifier.fillMaxSize()) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .combinedClickable(
                                onClick = { onOpen(thread.id) },
                                onLongClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onLongPress(thread.id)
                                },
                            )
                            .padding(start = 16.dp, end = end),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextMMD(
                                thread.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.width(8.dp))
                            // Unread is a solid dot and a bold preview, never a colour.
                            if (unread) Box(Modifier.padding(end = 6.dp).size(10.dp).background(Color.Black, CircleShape))
                            TextMMD(thread.time, style = MaterialTheme.typography.bodySmall)
                        }
                        val snippet = if (thread.request) "${stringResource(R.string.request_label)} · ${thread.snippet}" else thread.snippet
                        TextMMD(
                            snippet, style = MaterialTheme.typography.bodyMedium, fontWeight = if (unread) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    // Pinned conversations come first; a solid rule closes them off from the rest.
                    Box(Modifier.align(Alignment.BottomStart)) {
                        if (thread.pinned && threads.getOrNull(i + 1)?.pinned != true) {
                            HorizontalDividerMMD(Modifier.padding(start = 16.dp, end = end), thickness = 3.dp)
                        } else {
                            DottedDivider(end)
                        }
                    }
                }
            }
        }
        if (status != null) {
            HorizontalDividerMMD()
            Row(
                Modifier
                    .fillMaxWidth()
                    .then(if (onStatusClick != null) Modifier.clickable(onClick = onStatusClick) else Modifier)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextMMD(status, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (onStatusClick != null) Icon(Icons.Chevron, null, Modifier.size(20.dp))
            }
        }
    }
}

data class BubbleItem(
    val id: Long, val outgoing: Boolean, val sender: String?, val body: String, val footer: String,
    /** Set on a message that was not sent; a tap then tries again. */
    val failed: Boolean = false,
    /** "Author: text" of the message replied to. */
    val quote: String? = null,
    val reactions: String? = null,
    val attachments: List<AttachmentItem> = emptyList(),
    /** Set on a poll, whose question is the [body]. */
    val poll: PollUi? = null,
    /** A centred line with no bubble: a date, a missed call, a group change. */
    val system: Boolean = false,
    /** True when this bubble continues a burst from the same sender right above it. */
    val groupedWithPrev: Boolean = false,
    /** True when the next bubble continues this same-sender burst right below it. */
    val groupedWithNext: Boolean = false,
    /** Set when the message text contains a Signal Call Link URL; renders a bordered "Join call" button. */
    val callLinkUrl: String? = null,
    /** True when the user is currently in the call for [callLinkUrl]; labels the button "Return to call". */
    val callLinkActive: Boolean = false,
    /** Styled parts of [body]: bold, italic, strikethrough, monospace and spoilers. */
    val marks: List<MarkUi> = emptyList(),
    val preview: PreviewUi? = null,
    val contacts: List<ContactCardUi> = emptyList(),
    /** Set on a photo or video that can be viewed once. */
    val viewOnce: ViewOnceUi? = null,
    /** The message replied to, when it is in this conversation: a tap on the quote goes there. */
    val quoteId: Long? = null,
    /** The first message not yet read when the conversation was opened: a line goes above it. */
    val firstUnread: Boolean = false,
)

data class PollOptionUi(val text: String, val votes: Int, val chosen: Boolean)

data class PollUi(val options: List<PollOptionUi>, val allowMultiple: Boolean, val ended: Boolean, val canVote: Boolean)

enum class AttachmentType { Photo, Voice, File }

/** A file on a message. [path] is null until it is on this phone. [seconds] is a voice note's length, once known. */
data class AttachmentItem(val id: Long, val type: AttachmentType, val path: String?, val label: String, val seconds: Int? = null)

/** The voice note being recorded: its length so far, such as "0:05". */
data class RecordingUi(val elapsed: String)

/** A conversation in the style of Mudita's Messages app. [onSend] is null where writing is not allowed. */
@Composable
fun ConversationScreen(
    title: String,
    label: String?,
    messages: List<BubbleItem>,
    showSenders: Boolean,
    largeText: Boolean,
    enterSends: Boolean,
    /** "Author: text" of the message being replied to, shown above the composer. */
    replyingTo: String?,
    onCancelReply: () -> Unit,
    /** The text of the sent message being edited; it fills the composer. */
    editing: String? = null,
    onCancelEdit: () -> Unit = {},
    /** Set while older messages exist that are not shown. */
    onLoadEarlier: (() -> Unit)? = null,
    onBack: () -> Unit,
    onDetails: () -> Unit,
    onMessage: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onTyping: (Boolean) -> Unit,
    /** The voice note that is playing, if any. */
    playing: Long? = null,
    /** How far the playing voice note has got, in seconds. */
    playedSeconds: Int = 0,
    onAttachment: (Long) -> Unit = {},
    onAttach: () -> Unit = {},
    /** A tap on an option of a poll: the message and the option's position. */
    onVote: (Long, Int) -> Unit = { _, _ -> },
    /** "View votes" under a poll: the message. */
    onPollVotes: (Long) -> Unit = {},
    /** A tap on a web link in a message. */
    onLink: (String) -> Unit = {},
    recording: RecordingUi? = null,
    onRecord: () -> Unit = {},
    onRecordCancel: () -> Unit = {},
    onRecordSend: () -> Unit = {},
    /** Set where a voice call can be placed (1:1 or group chat). */
    onCall: (() -> Unit)? = null,
    /** Number of people currently in an active group voice call; shows a static Join banner when > 0. */
    activeGroupCallCount: Int = 0,
    onJoinGroupCall: (() -> Unit)? = null,
    /** Invoked when the user taps the explicit "Join call" button on a Signal Call Link message. */
    onOpenCallLink: ((String) -> Unit)? = null,
    /** Stable identity for composer draft/typing state (defaults to [title]). */
    conversationKey: Any = title,
    /** Unsent text from an earlier visit; [onDraft] reports every change to it. */
    draft: String = "",
    onDraft: (String) -> Unit = {},
    /** Who an "@" can mention: the other members of a group, by name. */
    mentionable: List<String> = emptyList(),
    /** "Message" on a contact card: the message and which of its cards. */
    onContactMessage: (Long, Int) -> Unit = { _, _ -> },
    /** "Add to contacts" on a contact card: the message and which of its cards. */
    onContactSave: (Long, Int) -> Unit = { _, _ -> },
    /** "View photo" on a message that can be viewed once. */
    onViewOnce: (Long) -> Unit = {},
    /** Opens a place a message links to in a map app; null shows no map button. */
    onShowOnMap: ((GeoPoint) -> Unit)? = null,
    /** Set while the conversation is a message request: its answer takes the composer's place. */
    onRequest: ((RequestChoice) -> Unit)? = null,
    /** Set in a group this account cannot write to: what stands in the composer's place. */
    groupBar: GroupBar? = null,
    onGroupBar: (GroupBarChoice) -> Unit = {},
    /** How fast voice notes play, and the button that changes it while one plays. */
    voiceSpeed: Float = 1f,
    onVoiceSpeed: () -> Unit = {},
    onSend: ((String) -> Unit)?,
) {
    val list = rememberLazyListState()
    // Where the list is held while its photos load: the first unread message at the top, or,
    // with none, the newest at the bottom. A photo that finishes late would otherwise push the
    // messages about; holding ends when the reader turns a page or taps.
    var holding by remember(conversationKey) { mutableStateOf(false) }
    var holdTop by remember(conversationKey) { mutableStateOf<Long?>(null) }
    // Hidden until it is first placed, so that e-ink draws it once, where it belongs.
    var placed by remember(conversationKey) { mutableStateOf(false) }
    // Laid out from the bottom: forward, down the screen, is towards newer messages.
    PagedByKeys(list, reversed = true, onTurn = { holding = false })
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    // A tap on the messages closes the keyboard; a drag still scrolls.
    val dismissKeyboard = {
        keyboard?.hide()
        focus.clearFocus()
    }
    val tapToDismiss = Modifier.pointerInput(Unit) {
        detectTapGestures {
            holding = false
            dismissKeyboard()
        }
    }
    val scope = rememberCoroutineScope()
    // Opened with unread messages, the first of them is shown at the top, once it is known; after
    // that, and whenever a message arrives, the newest is in view.
    val unreadAt = messages.indexOfFirst { it.firstUnread }
    val unreadId = messages.getOrNull(unreadAt)?.id
    var shownUnread by remember(conversationKey) { mutableStateOf<Long?>(null) }
    val current by rememberUpdatedState(messages)
    val hold: suspend () -> Unit = {
        val top = holdTop
        val at = if (top == null) -1 else current.indexOfFirst { it.id == top }
        if (at >= 0) showAtTop(list, current.lastIndex - at) else list.scrollToItem(0)
    }
    LaunchedEffect(messages.lastOrNull()?.id, unreadId) {
        if (messages.isEmpty()) return@LaunchedEffect
        try {
            val top = if (unreadId != null && unreadId != shownUnread) unreadId else null
            if (top != null) shownUnread = top
            // The photos of what will be in view are loaded first, so that they take their room
            // before the list is placed. A slow one is not waited for long: holding covers it.
            val from = if (top != null) unreadAt else (messages.size - PRELOAD).coerceAtLeast(0)
            val photos = messages.subList(from, minOf(messages.size, from + PRELOAD))
                .filter { it.viewOnce == null }
                .flatMap { m -> m.attachments.mapNotNull { if (it.type == AttachmentType.Photo) it.path else null } }
            if (photos.isNotEmpty()) {
                withTimeoutOrNull(2_000) { coroutineScope { photos.map { async { BubbleImages.load(it) } }.awaitAll() } }
            }
            holdTop = top
            holding = true
            hold()
        } finally {
            placed = true
        }
    }
    LaunchedEffect(holding) {
        if (!holding) return@LaunchedEffect
        var viewport = -1
        var sizes = emptyMap<Any, Int>()
        snapshotFlow { list.layoutInfo.viewportSize.height to list.layoutInfo.visibleItemsInfo.associate { it.key to it.size } }
            .collect { (height, now) ->
                // The keyboard or the mention list changing the room ends it: that is the reader's doing.
                if (viewport >= 0 && height != viewport) {
                    holding = false
                    return@collect
                }
                val grew = now.any { (key, size) -> sizes[key].let { it != null && it != size } }
                viewport = height
                sizes = now
                if (grew) hold()
            }
    }
    // A tap on a quote goes to the message it quotes, loading earlier messages until it is there.
    var seeking by remember(conversationKey) { mutableStateOf<Long?>(null) }
    LaunchedEffect(messages.size, seeking) {
        val target = seeking ?: return@LaunchedEffect
        val at = messages.indexOfFirst { it.id == target }
        when {
            at >= 0 -> {
                seeking = null
                showAtTop(list, messages.lastIndex - at)
            }
            onLoadEarlier != null -> onLoadEarlier()
            else -> seeking = null
        }
    }
    val onQuote: (Long) -> Unit = { target ->
        holding = false
        val at = messages.indexOfFirst { it.id == target }
        if (at >= 0) scope.launch { showAtTop(list, messages.lastIndex - at) } else seeking = target
    }

    // The composer's text and cursor live here, so that the members an "@" can mention are
    // listed over the messages: that area only ever has the room the keyboard leaves.
    var field by remember(conversationKey) { mutableStateOf(TextFieldValue(draft, TextRange(draft.length))) }
    var composerFocused by remember { mutableStateOf(false) }
    val mention = if (composerFocused && onSend != null && recording == null && mentionable.isNotEmpty()) mentionQuery(field) else null
    val candidates = mention?.let { mentionMatches(mentionable, it.text) }.orEmpty()

    Screen(title, onBack, label, onTitle = onDetails, actions = {
        if (onCall != null) BarAction(Icons.Phone, stringResource(R.string.call), onCall)
        BarAction(Icons.More, stringResource(R.string.details), onDetails)
    }) {
        if (activeGroupCallCount > 0 && onJoinGroupCall != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .clickable(onClick = onJoinGroupCall)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Phone, null, Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                TextMMD(
                    stringResource(R.string.group_call_active, activeGroupCallCount),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .border(2.dp, Color.Black, RoundedCornerShape(8.dp))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    TextMMD(stringResource(R.string.join), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                }
            }
            HorizontalDividerMMD(thickness = 2.dp)
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (messages.isEmpty()) {
                Spacer(Modifier.fillMaxSize().then(tapToDismiss))
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = if (placed) 1f else 0f }
                        .then(tapToDismiss)
                        .pagedSwipe(list, reversed = true, onTurn = { holding = false }),
                    state = list,
                    // Laid out from the newest message up, so that it stays in view when the keyboard
                    // opens, a photo finishes loading or a reaction arrives.
                    reverseLayout = true,
                    contentPadding = PaddingValues(12.dp, 12.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp, Alignment.Bottom),
                ) {
                    items(messages.size, key = { messages[messages.lastIndex - it].id }) { fromNewest ->
                        val index = messages.lastIndex - fromNewest
                        val item = messages[index]
                        val topGap = when {
                            index == 0 -> 0.dp
                            item.groupedWithPrev -> 4.dp
                            else -> 16.dp
                        }
                        // Only the bubble that plays is handed the position, so the others stay as they are each second.
                        val played = if (playing != null && item.attachments.any { it.id == playing }) playedSeconds else 0
                        Column {
                            if (item.firstUnread) UnreadDivider()
                            Bubble(
                                item, showSenders, largeText, playing, played, topGap, onMessage, onRetry, onAttachment, onVote, onPollVotes, onLink, onOpenCallLink, dismissKeyboard,
                                onQuote = onQuote,
                                onContactMessage = { onContactMessage(item.id, it) },
                                onContactSave = { onContactSave(item.id, it) },
                                onViewOnce = { onViewOnce(item.id) },
                                voiceSpeed = voiceSpeed,
                                onVoiceSpeed = onVoiceSpeed,
                                onShowOnMap = onShowOnMap,
                            )
                        }
                    }
                    if (onLoadEarlier != null) {
                        item(key = "earlier") {
                            Box(Modifier.fillMaxWidth().height(48.dp).clickable(onClick = onLoadEarlier), contentAlignment = Alignment.Center) {
                                TextMMD(stringResource(R.string.load_earlier), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
            if (mention != null && candidates.isNotEmpty()) {
                MentionPicker(candidates, maxHeight, Modifier.align(Alignment.BottomCenter)) { name ->
                    // "@" and what was typed become the whole name and a space, the cursor after them.
                    val inserted = "@$name "
                    val text = field.text.substring(0, mention.at) + inserted + field.text.substring(field.selection.start)
                    field = TextFieldValue(text, TextRange(mention.at + inserted.length))
                }
            }
        }
        HorizontalDividerMMD()
        if (onRequest != null) {
            RequestBar(title, onRequest)
        } else if (groupBar != null) {
            GroupBarView(groupBar, onGroupBar)
        } else if (onSend == null) {
            Box(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                TextMMD(stringResource(R.string.sending_is_off_in_settings), style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            val banner = if (editing != null) stringResource(R.string.editing) else replyingTo
            if (banner != null) {
                Row(Modifier.fillMaxWidth().height(48.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(2.dp).height(28.dp).background(Color.Black))
                    TextMMD(banner, Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    BarAction(Icons.Close, stringResource(R.string.cancel), if (editing != null) onCancelEdit else onCancelReply)
                }
            }
            if (recording != null) {
                // Recording takes the composer's place; only the digits change while it runs.
                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextMMD(stringResource(R.string.recording, recording.elapsed), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    SquareButton(Icons.Close, stringResource(R.string.discard), onRecordCancel)
                    SquareButton(Icons.Send, stringResource(R.string.send_voice_note), onRecordSend)
                }
            } else {
                Composer(conversationKey, field, { field = it }, { composerFocused = it }, onDraft, editing, enterSends, onTyping, onAttach, onRecord, onSend)
            }
        }
        HorizontalDividerMMD()
    }
}

/** How a message request is answered. */
enum class RequestChoice { Accept, Block, Delete }

/**
 * The answer to a message request, where the composer would be. Blocking and deleting take a
 * second tap, since neither can be taken back here.
 */
@Composable
private fun RequestBar(name: String, onAnswer: (RequestChoice) -> Unit) {
    var confirming by remember(name) { mutableStateOf<RequestChoice?>(null) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextMMD(stringResource(R.string.request_title, name), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        TextMMD(stringResource(R.string.request_hint), style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                RequestChoice.Block to (R.string.request_block to R.string.request_block_confirm),
                RequestChoice.Delete to (R.string.request_delete to R.string.request_delete_confirm),
            ).forEach { (choice, labels) ->
                val sure = confirming == choice
                val text = stringResource(if (sure) labels.second else labels.first)
                val tap = { if (sure) onAnswer(choice) else confirming = choice }
                if (sure) PrimaryButton(text, Modifier.weight(1f), onClick = tap) else SecondaryButton(text, Modifier.weight(1f), onClick = tap)
            }
        }
        PrimaryButton(stringResource(R.string.request_accept), Modifier.fillMaxWidth()) { onAnswer(RequestChoice.Accept) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bubble(
    item: BubbleItem, showSender: Boolean, largeText: Boolean, playing: Long?, played: Int,
    topGap: androidx.compose.ui.unit.Dp,
    onMessage: (Long) -> Unit, onRetry: (Long) -> Unit, onAttachment: (Long) -> Unit, onVote: (Long, Int) -> Unit, onPollVotes: (Long) -> Unit,
    onLink: (String) -> Unit, onOpenCallLink: ((String) -> Unit)?, onDismissKeyboard: () -> Unit,
    onQuote: (Long) -> Unit = {},
    onContactMessage: (Int) -> Unit = {},
    onContactSave: (Int) -> Unit = {},
    onViewOnce: () -> Unit = {},
    voiceSpeed: Float = 1f,
    onVoiceSpeed: () -> Unit = {},
    onShowOnMap: ((GeoPoint) -> Unit)? = null,
) {
    val style = if (largeText) MaterialTheme.typography.titleLarge.copy(lineHeight = 30.sp, fontWeight = FontWeight.Normal)
    else MaterialTheme.typography.bodyLarge.copy(lineHeight = 25.sp, letterSpacing = 0.2.sp)
    if (item.system) {
        Box(Modifier.fillMaxWidth().padding(top = topGap), contentAlignment = Alignment.Center) {
            TextMMD(item.body, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
        }
        return
    }
    val haptics = LocalHapticFeedback.current
    val openMessage = {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        onMessage(item.id)
    }
    val shape = if (item.outgoing) {
        RoundedCornerShape(
            topStart = 12.dp,
            topEnd = if (item.groupedWithPrev) 4.dp else 12.dp,
            bottomEnd = when {
                item.groupedWithNext -> 4.dp
                item.groupedWithPrev -> 12.dp
                else -> 0.dp
            },
            bottomStart = 12.dp,
        )
    } else {
        RoundedCornerShape(
            topStart = if (item.groupedWithPrev) 4.dp else 12.dp,
            topEnd = 12.dp,
            bottomEnd = 12.dp,
            bottomStart = if (item.groupedWithNext) 4.dp else 12.dp,
        )
    }
    Column(
        Modifier.fillMaxWidth().padding(
            top = topGap,
            start = if (item.outgoing) 30.dp else 0.dp,
            end = if (item.outgoing) 0.dp else 30.dp,
        ),
        horizontalAlignment = if (item.outgoing) Alignment.End else Alignment.Start,
    ) {
        if (showSender && !item.outgoing && item.sender != null && !item.groupedWithPrev) {
            TextMMD(item.sender, Modifier.padding(start = 4.dp, bottom = 4.dp), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
        }
        // Direction is carried by border weight and corner, never by fill.
        // Long-press anywhere on a bubble (text, photo, voice note, or file) vibrates and opens message actions.
        Column(
            Modifier
                .border(if (item.outgoing) 2.dp else 1.dp, Color.Black, shape)
                .combinedClickable(onClick = onDismissKeyboard, onLongClick = openMessage)
                .padding(10.dp, 8.dp),
        ) {
            if (item.quote != null) {
                val quoteId = item.quoteId
                val goTo = stringResource(R.string.go_to_quoted)
                Row(
                    Modifier
                        .padding(bottom = 6.dp)
                        .height(IntrinsicSize.Min)
                        .then(
                            if (quoteId != null) {
                                Modifier
                                    .combinedClickable(onClick = { onQuote(quoteId) }, onLongClick = openMessage)
                                    .semantics { contentDescription = goTo }
                            } else Modifier,
                        ),
                ) {
                    Box(Modifier.width(2.dp).fillMaxHeight().background(Color.Black))
                    TextMMD(item.quote, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (item.viewOnce != null) ViewOnceItem(item.viewOnce, onViewOnce)
            item.contacts.forEachIndexed { i, card ->
                if (i > 0) Spacer(Modifier.height(10.dp))
                ContactCard(card, onMessage = { onContactMessage(i) }, onSave = { onContactSave(i) })
            }
            if (item.viewOnce == null) item.attachments.forEach { file ->
                if (file.type == AttachmentType.Photo && file.path != null) {
                    BubbleImage(file.path, onClick = { onAttachment(file.id) }, onLongClick = openMessage)
                } else if (file.type == AttachmentType.Voice && file.seconds != null) {
                    VoiceNote(file, playing == file.id, played, voiceSpeed, onClick = { onAttachment(file.id) }, onLongClick = openMessage, onSpeed = onVoiceSpeed)
                } else {
                    Row(
                        Modifier
                            .heightIn(min = 48.dp)
                            .combinedClickable(onClick = { onAttachment(file.id) }, onLongClick = openMessage),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val icon = when (file.type) {
                            AttachmentType.Voice -> if (playing == file.id) Icons.Stop else Icons.Play
                            AttachmentType.Photo -> Icons.Attach
                            AttachmentType.File -> Icons.File
                        }
                        Icon(icon, null, Modifier.size(28.dp))
                        TextMMD(file.label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (item.body.isNotEmpty()) {
                MessageText(item.body, item.marks, style, if (item.poll != null) FontWeight.Bold else null, onLink, key = item.id)
            }
            item.preview?.let { preview -> LinkPreviewBox(preview) { onLink(preview.url) } }
            if (onShowOnMap != null) {
                val place = remember(item.body) { findLocation(item.body) }
                if (place != null) MapButton { onShowOnMap(place) }
            }
            if (item.callLinkUrl != null && onOpenCallLink != null) {
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .border(2.dp, Color.Black, RoundedCornerShape(8.dp))
                        .clickable { onOpenCallLink(item.callLinkUrl) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Phone, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    TextMMD(
                        stringResource(if (item.callLinkActive) R.string.return_to_call else R.string.join_call),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            if (item.poll != null) PollOptions(item.poll, style, onVote = { onVote(item.id, it) }, onVotes = { onPollVotes(item.id) }, onLongClick = openMessage)
        }
        if (item.reactions != null) {
            Spacer(Modifier.height(4.dp))
            Box(
                Modifier
                    .border(1.dp, Color.Black, RoundedCornerShape(12.dp))
                    .combinedClickable(onClick = onDismissKeyboard, onLongClick = openMessage)
                    .padding(8.dp, 2.dp),
            ) {
                TextMMD(item.reactions, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (item.footer.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            if (item.failed) {
                Box(Modifier.height(48.dp).clickable { onRetry(item.id) }.padding(horizontal = 4.dp), contentAlignment = Alignment.CenterStart) {
                    TextMMD(item.footer, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                }
            } else {
                TextMMD(item.footer, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/**
 * A voice note with its length. While it plays, it shows "played/length" with a bar below that
 * fills from the left; both move once a second, which the e-ink screen keeps up with.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VoiceNote(
    file: AttachmentItem, playing: Boolean, played: Int, speed: Float,
    onClick: () -> Unit, onLongClick: () -> Unit, onSpeed: () -> Unit,
) {
    val length = file.seconds ?: 0
    val at = played.coerceIn(0, length)
    val spoken = if (playing) stringResource(R.string.voice_note_at, clock(at), clock(length)) else stringResource(R.string.voice_note_length, clock(length))
    Row(
        Modifier
            .heightIn(min = 48.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .semantics(mergeDescendants = true) { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (playing) Icons.Stop else Icons.Play, null, Modifier.size(28.dp))
        // Only the bar needs a set width; at rest the name and its length take what they need.
        Column(Modifier.padding(start = 8.dp).then(if (playing) Modifier.width(VOICE_BAR_WIDTH) else Modifier)) {
            if (playing) {
                // While it plays: the speed, which a tap changes, "0:50/2:05", and a bar below that fills from the left.
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val factor = speedLabel(speed)
                    val spokenSpeed = stringResource(R.string.voice_speed, factor)
                    Box(
                        Modifier
                            .heightIn(min = 36.dp)
                            .widthIn(min = 52.dp)
                            .border(2.dp, Color.Black, RoundedCornerShape(8.dp))
                            .clickable(onClick = onSpeed)
                            .semantics { contentDescription = spokenSpeed }
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        TextMMD("$factor×", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    Spacer(Modifier.weight(1f))
                    TextMMD("${clock(at)}/${clock(length)}", style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                }
                Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(6.dp).border(1.dp, Color.Black)) {
                    if (at > 0 && length > 0) Box(Modifier.fillMaxHeight().fillMaxWidth(at.toFloat() / length).background(Color.Black))
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextMMD(file.label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // The length in a frame, so it reads as a figure of its own beside the name.
                    Box(Modifier.padding(start = 8.dp).border(1.dp, Color.Black, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp)) {
                        TextMMD(clock(length), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                    }
                }
            }
        }
    }
}

private val VOICE_BAR_WIDTH = 190.dp

/** A speed as this language writes it: "1", "1,5" or "2". */
private fun speedLabel(speed: Float): String =
    java.text.NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(speed)

/** Minutes and seconds, such as "1:05". */
private fun clock(seconds: Int): String = "%d:%02d".format(seconds / 60, seconds % 60)

/**
 * Scrolls a conversation, laid out from the bottom, so that the item [fromNewest] starts at the
 * top of the screen, or as near as the newest message allows.
 */
private suspend fun showAtTop(list: LazyListState, fromNewest: Int) {
    list.scrollToItem(fromNewest)
    val info = list.layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == fromNewest } ?: return
    // Offsets run up from the bottom here: the room between the item's upper edge and the top.
    val room = info.viewportEndOffset - info.afterContentPadding - (item.offset + item.size)
    if (room != 0) list.scrollBy(-room.toFloat())
}

/** The options of a poll with their votes; a tap votes, another takes it back. Below them, who voted. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PollOptions(poll: PollUi, style: TextStyle, onVote: (Int) -> Unit, onVotes: () -> Unit, onLongClick: () -> Unit) {
    val caption = when {
        poll.ended -> R.string.poll_final_results
        poll.allowMultiple -> R.string.poll_select_several
        else -> R.string.poll_select_one
    }
    TextMMD(stringResource(caption), style = MaterialTheme.typography.bodySmall)
    poll.options.forEachIndexed { position, option ->
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .combinedClickable(onClick = { if (poll.canVote) onVote(position) }, onLongClick = onLongClick),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (option.chosen) Icons.Chosen else Icons.Choice,
                if (option.chosen) stringResource(R.string.selected) else null,
                Modifier.size(24.dp),
            )
            TextMMD(option.text, Modifier.weight(1f).padding(horizontal = 8.dp), style = style)
            TextMMD("${option.votes}", style = style, fontWeight = FontWeight.Bold)
        }
    }
    Spacer(Modifier.height(8.dp))
    // As in Signal: nothing to open before the first vote, and "results" once the poll is over.
    if (poll.options.none { it.votes > 0 }) {
        Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
            TextMMD(stringResource(R.string.poll_no_votes), style = MaterialTheme.typography.bodyMedium)
        }
    } else {
        OutlinedButtonMMD(onVotes, Modifier.fillMaxWidth().height(48.dp)) {
            TextMMD(
                stringResource(if (poll.ended) R.string.poll_view_results else R.string.poll_view_votes),
                style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold, maxLines = 1,
            )
        }
    }
}

/** The "@" being typed just before the cursor and what follows it, or null if there is none. */
private data class MentionQuery(val at: Int, val text: String)

private fun mentionQuery(field: TextFieldValue): MentionQuery? {
    if (!field.selection.collapsed) return null
    val before = field.text.substring(0, field.selection.start)
    val at = before.lastIndexOf('@')
    // As when sending: an "@" counts at the start or after a space, so an address stays text.
    if (at < 0 || (at > 0 && !before[at - 1].isWhitespace())) return null
    val text = before.substring(at + 1)
    // A name has single spaces; a space at the end closes the query until the next letter.
    if (text.length > 40 || text.any { it == '\n' } || text.endsWith(' ') || text.startsWith(' ')) return null
    return MentionQuery(at, text)
}

/** The names that [query] can still become: those it starts, then those with a word it starts. */
private fun mentionMatches(names: List<String>, query: String): List<String> {
    val whole = names.filter { it.startsWith(query, ignoreCase = true) }
    val word = names.filter { name -> name !in whole && name.split(' ').any { it.startsWith(query, ignoreCase = true) } }
    return whole + word
}

/**
 * The members an "@" can mention, over the newest messages just above the composer. Drawn for
 * e-ink like Mudita's lists: black on white, dotted rules between rows, no shadow or animation,
 * rows a finger high. At most four rows, and never more than the room the keyboard leaves.
 */
@Composable
private fun MentionPicker(names: List<String>, room: androidx.compose.ui.unit.Dp, modifier: Modifier, onPick: (String) -> Unit) {
    val rows = names.size.coerceAtMost(4)
    Column(modifier.fillMaxWidth().background(Color.White)) {
        // Set off from the messages, unless it fills their room: the header's rule is there already.
        if (56.dp * rows + 1.dp * rows < room) HorizontalDividerMMD()
        PagedColumn(Modifier.fillMaxWidth().heightIn(max = 224.dp), keys = false) {
            names.forEachIndexed { index, name ->
                if (index > 0) DottedDivider()
                Row(
                    Modifier.fillMaxWidth().height(56.dp).clickable { onPick(name) }.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextMMD("@", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    TextMMD(
                        name, Modifier.weight(1f).padding(start = 8.dp),
                        style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun Composer(
    conversation: Any, field: TextFieldValue, onField: (TextFieldValue) -> Unit, onFocused: (Boolean) -> Unit,
    onDraft: (String) -> Unit, editing: String?, enterSends: Boolean, onTyping: (Boolean) -> Unit,
    onAttach: () -> Unit, onRecord: () -> Unit, onSend: (String) -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val draft = field.text
    var wasEditing by remember(conversation) { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    // A newly opened conversation shows a blinking cursor like Messages. It is drawn, not real
    // focus, because real focus always raises the keyboard. Gone after a send.
    var justOpened by remember(conversation) { mutableStateOf(true) }
    var typing by remember(conversation) { mutableStateOf(false) }
    // Starting an edit puts the old text in the field; leaving it empties the field again.
    LaunchedEffect(editing) {
        if (editing != null || wasEditing) editing.orEmpty().let { onField(TextFieldValue(it, TextRange(it.length))) }
        wasEditing = editing != null
    }
    // The text of an edit belongs to that edit, not to the next message.
    LaunchedEffect(draft, editing) { if (editing == null) onDraft(draft) }
    val send = {
        if (draft.isNotBlank()) {
            onSend(draft.trim())
            onField(TextFieldValue())
            typing = false
            justOpened = false
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        BarAction(Icons.PlusCircle, stringResource(R.string.attach), onAttach)
        // Pulled left: the field's own 16dp inset on top of the button's margin left the cursor adrift.
        Box(Modifier.weight(1f).offset(x = (-10).dp), contentAlignment = Alignment.CenterStart) {
            TextFieldMMD(
                value = field,
                onValueChange = {
                    onField(it)
                    // One "started" per burst of typing, one "stopped" when the field empties.
                    if (it.text.isNotEmpty() != typing) {
                        typing = it.text.isNotEmpty()
                        onTyping(typing)
                    }
                },
                modifier = Modifier.fillMaxWidth().onFocusChanged {
                    focused = it.isFocused
                    onFocused(it.isFocused)
                },
                textStyle = MaterialTheme.typography.bodyLarge,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = if (enterSends) ImeAction.Send else ImeAction.Default,
                ),
                keyboardActions = KeyboardActions(onSend = { send() }),
                maxLines = 4,
                // Borderless, like Messages: the rules above and below already bound the composer.
                colors = TextFieldDefaultsMMD.colors(focusedIndicatorColor = Color.White, unfocusedIndicatorColor = Color.White),
            )
            if (justOpened && !focused && draft.isEmpty()) DrawnCursor()
        }
        // An empty field offers a voice note instead, as Signal does.
        if (draft.isEmpty()) SquareButton(Icons.Mic, stringResource(R.string.record_voice_note), onRecord) else SquareButton(Icons.Send, stringResource(R.string.send), send)
    }
}

/** How many messages, from where a conversation opens, have their photos loaded before it is shown. */
private const val PRELOAD = 8

/** The photos of the bubbles, decoded small, kept while there is room so that they are there at once. */
object BubbleImages {
    private val cache = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.asAndroidBitmap().byteCount
    }

    fun cached(path: String): ImageBitmap? = cache.get(path)

    suspend fun load(path: String): ImageBitmap? = cache.get(path) ?: withContext(Dispatchers.IO) {
        decode(path, 480)?.also { cache.put(path, it) }
    }
}

/** A photo inside a bubble, decoded small off the main thread. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BubbleImage(path: String, onClick: () -> Unit, onLongClick: () -> Unit) {
    val image by produceState(BubbleImages.cached(path), path) { if (value == null) value = BubbleImages.load(path) }
    val bitmap = image
    if (bitmap == null) {
        Box(Modifier.size(200.dp, 120.dp).combinedClickable(onClick = onClick, onLongClick = onLongClick))
    } else {
        Image(
            bitmap, stringResource(R.string.photo),
            Modifier
                .padding(bottom = 4.dp)
                .widthIn(max = 260.dp)
                .heightIn(max = 320.dp)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick),
            contentScale = ContentScale.Fit,
        )
    }
}

/** Optional hook allowing the app layer to decrypt encrypted `.stla` images directly in RAM. */
object AttachmentMedia {
    @Volatile
    var readBytes: ((String) -> ByteArray?)? = null
}

/** Decodes a picture no larger than about [maxSide] pixels on its longer side. */
fun decode(path: String, maxSide: Int): ImageBitmap? = try {
    val loader = AttachmentMedia.readBytes
    if (loader != null && path.endsWith(".stla")) {
        val bytes = loader(path) ?: return null
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
        } finally {
            bytes.fill(0)
        }
    } else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    }
} catch (_: Throwable) {
    null
}

/** One photo, as large as the screen allows. */
@Composable
fun PhotoScreen(path: String, onBack: () -> Unit) {
    val image by produceState<ImageBitmap?>(null, path) { value = withContext(Dispatchers.IO) { decode(path, 1200) } }
    Screen(stringResource(R.string.photo), onBack) {
        image?.let { Image(it, stringResource(R.string.photo), Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
    }
}

/** Matches the text field's own cursor. Takes no touches, so a tap reaches the field below. */
@Composable
private fun DrawnCursor() {
    var on by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            on = !on
        }
    }
    if (on) Box(Modifier.padding(start = 16.dp).size(2.dp, 25.dp).background(Color.Black))
}

data class MessageActionsUi(
    val body: String, val sent: String, val status: String?, val own: Boolean,
    val canWrite: Boolean = true,
    /** Our own text, recent enough that Signal still lets it be changed. */
    val canEdit: Boolean = false,
    /** True when the message has text that can be copied to the clipboard. */
    val canCopy: Boolean = true,
    /** Our own poll that still takes votes. */
    val canEndPoll: Boolean = false,
    /** A downloaded photo or file that can be kept in the Download folder. */
    val canSave: Boolean = false,
    /** A downloaded file that another app may be able to show. */
    val canOpenWith: Boolean = false,
    /** The reactions in short, such as "👍 2  ❤️ 1"; null when there are none. */
    val reactions: String? = null,
    /** Text or a file that can be sent on to other conversations. */
    val canForward: Boolean = false,
)

/** What can be done with one message. A full screen, not a pop-up: overlays ghost on this display. */
@Composable
fun MessageScreen(
    state: MessageActionsUi,
    onBack: () -> Unit,
    onReact: (String) -> Unit,
    onReply: () -> Unit,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onDeleteForMe: () -> Unit,
    onDeleteForEveryone: () -> Unit,
    onEndPoll: () -> Unit = {},
    onSave: () -> Unit = {},
    onOpenWith: () -> Unit = {},
    onReactions: () -> Unit = {},
    onInfo: () -> Unit = {},
    onForward: () -> Unit = {},
) {
    // Ending a poll asks once more in the same row, as deleting a conversation does.
    var ending by remember { mutableStateOf(false) }
    // A long list of actions pages with the volume keys like any other.
    Screen(stringResource(R.string.message), onBack, label = listOfNotNull(state.sent, state.status).joinToString(" · ")) {
      PagedColumn(Modifier.fillMaxSize()) {
        TextMMD(state.body, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge, maxLines = 4, overflow = TextOverflow.Ellipsis)
        HorizontalDividerMMD(thickness = 1.dp)
        if (state.canWrite) {
            Row(Modifier.fillMaxWidth().height(72.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf("👍", "❤️", "😂", "😮", "😢", "🙏").forEach { emoji ->
                    Box(Modifier.weight(1f).fillMaxHeight().clickable { onReact(emoji) }, contentAlignment = Alignment.Center) {
                        TextMMD(emoji, style = MaterialTheme.typography.headlineLarge)
                    }
                }
            }
            DottedDivider()
            ListRow(stringResource(R.string.reply), onClick = onReply) { Icon(Icons.Reply, null, Modifier.size(24.dp)) }
        }
        if (state.canEdit) ListRow(stringResource(R.string.edit), onClick = onEdit)
        if (state.canEndPoll) ListRow(stringResource(if (ending) R.string.tap_again_to_end else R.string.end_poll), onClick = { if (ending) onEndPoll() else ending = true })
        if (state.canForward) NavRow(stringResource(R.string.forward), onClick = onForward)
        if (state.canCopy) ListRow(stringResource(R.string.copy), onClick = onCopy)
        if (state.canSave) ListRow(stringResource(R.string.save_file), onClick = onSave)
        if (state.canOpenWith) ListRow(stringResource(R.string.open_with), onClick = onOpenWith)
        if (state.reactions != null) NavRow(stringResource(R.string.reactions), state.reactions, onReactions)
        NavRow(stringResource(R.string.message_info), onClick = onInfo)
        ListRow(stringResource(R.string.delete_for_me), onClick = onDeleteForMe)
        if (state.own && state.canWrite) ListRow(stringResource(R.string.delete_for_everyone), onClick = onDeleteForEveryone)
      }
    }
}

/** One option of a poll with the names of those who chose it. [leading] marks the option with the most votes. */
data class PollVotesOption(val text: String, val voters: List<String>, val leading: Boolean)

data class PollVotesUi(
    val question: String,
    val ended: Boolean,
    val options: List<PollVotesOption>,
    /** Our own poll that still takes votes. */
    val canEnd: Boolean = false,
)

/** Who voted for what in a poll, as Signal's poll details show it. */
@Composable
fun PollVotesScreen(state: PollVotesUi, onBack: () -> Unit, onEnd: () -> Unit) {
    var ending by remember { mutableStateOf(false) }
    Screen(stringResource(if (state.ended) R.string.poll_results else R.string.poll_details), onBack) {
        val pageList = rememberLazyListState()
        PagedByKeys(pageList)
        LazyColumn(Modifier.fillMaxSize().pagedSwipe(pageList), state = pageList, contentPadding = pageRoom()) {
            item {
                TextMMD(stringResource(R.string.question), Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp), style = MaterialTheme.typography.bodySmall)
                TextMMD(state.question, Modifier.padding(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 12.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                HorizontalDividerMMD(thickness = 1.dp)
            }
            state.options.forEachIndexed { index, option ->
                item(key = "option$index") {
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextMMD(option.text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        if (option.leading) Icon(Icons.Star, stringResource(R.string.poll_winner), Modifier.padding(horizontal = 6.dp).size(20.dp))
                        if (option.voters.isNotEmpty()) {
                            TextMMD(pluralStringResource(R.plurals.poll_votes, option.voters.size, option.voters.size), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    if (option.voters.isEmpty()) {
                        TextMMD(stringResource(R.string.poll_no_votes), Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                    option.voters.forEach { name ->
                        TextMMD(
                            name, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    DottedDivider()
                }
            }
            if (state.canEnd) item {
                ListRow(stringResource(if (ending) R.string.tap_again_to_end else R.string.end_poll), onClick = { if (ending) onEnd() else ending = true })
            }
        }
    }
}

data class ChatActionsUi(val title: String, val unread: Boolean, val pinned: Boolean, val archived: Boolean)

/**
 * What can be done with a conversation from the list, as Signal offers on a long press. A full
 * screen, not a pop-up: overlays ghost on this display. In the archive, as in Signal, only taking
 * it out and deleting are offered.
 */
@Composable
fun ChatActionsScreen(
    state: ChatActionsUi, onBack: () -> Unit,
    onRead: (Boolean) -> Unit, onPin: (Boolean) -> Unit, onArchive: (Boolean) -> Unit, onDelete: () -> Unit,
) {
    var deleting by remember { mutableStateOf(false) }
    Screen(state.title, onBack) {
        if (!state.archived) {
            ListRow(stringResource(if (state.unread) R.string.mark_read else R.string.mark_unread), onClick = { onRead(state.unread) })
            ListRow(stringResource(if (state.pinned) R.string.unpin_chat else R.string.pin_chat), onClick = { onPin(!state.pinned) })
        }
        ListRow(stringResource(if (state.archived) R.string.unarchive else R.string.archive), onClick = { onArchive(!state.archived) })
        ListRow(stringResource(if (deleting) R.string.tap_again_to_delete else R.string.delete), onClick = { if (deleting) onDelete() else deleting = true })
    }
}

/** What can be added to a conversation. */
@Composable
fun AttachScreen(
    onBack: () -> Unit, onPhoto: () -> Unit, onFile: () -> Unit, /** Null where polls are not offered. */ onPoll: (() -> Unit)?,
    onLocation: (() -> Unit)? = null,
) {
    Screen(stringResource(R.string.attach), onBack) {
        NavRow(stringResource(R.string.choose_photo), onClick = onPhoto)
        NavRow(stringResource(R.string.choose_file), onClick = onFile)
        if (onPoll != null) NavRow(stringResource(R.string.create_poll), onClick = onPoll)
        if (onLocation != null) NavRow(stringResource(R.string.send_location), onClick = onLocation)
    }
}

/** Signal's limits for a poll. */
private const val POLL_MAX_CHARS = 100
private const val POLL_MIN_OPTIONS = 2
private const val POLL_MAX_OPTIONS = 10

/** A question and its options. An empty line for one more option appears as the last one is filled. */
@Composable
fun NewPollScreen(onBack: () -> Unit, onSend: (question: String, options: List<String>, allowMultiple: Boolean) -> Unit) {
    var question by remember { mutableStateOf("") }
    var options by remember { mutableStateOf(List(POLL_MIN_OPTIONS) { "" }) }
    var allowMultiple by remember { mutableStateOf(false) }
    val filled = options.map { it.trim() }.filter { it.isNotEmpty() }
    Screen(stringResource(R.string.create_poll), onBack) {
        PagedColumn(Modifier.weight(1f).fillMaxWidth()) {
            PollField(question, stringResource(R.string.question)) { question = it }
            options.forEachIndexed { i, text ->
                PollField(text, stringResource(R.string.option_n, i + 1)) { changed ->
                    val next = options.toMutableList().also { it[i] = changed }
                    if (next.last().isNotBlank() && next.size < POLL_MAX_OPTIONS) next += ""
                    options = next
                }
            }
            SwitchRow(stringResource(R.string.multiple_answers), allowMultiple) { allowMultiple = it }
        }
        PrimaryButton(
            stringResource(R.string.send), Modifier.fillMaxWidth().padding(16.dp, 8.dp),
            enabled = question.isNotBlank() && filled.size >= POLL_MIN_OPTIONS,
        ) { onSend(question.trim(), filled, allowMultiple) }
    }
}

@Composable
private fun PollField(value: String, hint: String, onChange: (String) -> Unit) {
    TextFieldMMD(
        value = value, onValueChange = { onChange(it.take(POLL_MAX_CHARS)) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        textStyle = MaterialTheme.typography.bodyLarge, singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
        placeholder = { TextMMD(hint, style = MaterialTheme.typography.bodyLarge) },
    )
}

enum class CallAudioKindUi { Earpiece, Speaker, Bluetooth, Wired }

/** One selectable audio output endpoint shown on [CallAudioScreen]. */
data class CallAudioOption(val id: Int, val kind: CallAudioKindUi, val label: String)

/** One remote participant connected in a group or call-link voice call. */
data class CallParticipantUi(val aci: String, val demuxId: Long, val name: String, val muted: Boolean)

/** One person waiting for host approval to join a call link. */
data class PendingApprovalUi(val aci: String, val name: String)

data class CallUi(
    val name: String,
    val status: String,
    val incoming: Boolean,
    val muted: Boolean,
    val audioKind: CallAudioKindUi = CallAudioKindUi.Earpiece,
    val audioLabel: String = "",
    /** True when Bluetooth or wired headphones are connected in addition to phone and speaker. */
    val hasMultipleAudio: Boolean = false,
    /** Ringing over the lock screen: answered with the slider, as the Kompakt's phone does there. */
    val locked: Boolean = false,
    val subtitle: String = "Signal",
    /** True for group voice calls and call links; renders static participant roster & optional host bar. */
    val isMultiParty: Boolean = false,
    val isHost: Boolean = false,
    val participants: List<CallParticipantUi> = emptyList(),
    val pendingApprovals: List<PendingApprovalUi> = emptyList(),
    val waitingForApproval: Boolean = false,
)

/**
 * A voice call (1:1, group, or call link), laid out like the Kompakt's own phone call screens:
 * status and name at the top, optional static participant list for multi-party calls, round buttons
 * with a label under each, and the lowered handset at the bottom. Only the timer changes while a call runs.
 */
@Composable
fun CallScreen(
    state: CallUi,
    onAnswer: () -> Unit,
    onEnd: () -> Unit,
    onMute: (Boolean) -> Unit,
    onAudio: () -> Unit,
    /** Minimizes the call screen so the user can browse messages while staying on the call. */
    onMinimize: (() -> Unit)? = null,
    onApproveUser: (String) -> Unit = {},
    onDenyUser: (String) -> Unit = {},
    onRemoveParticipant: ((Long) -> Unit)? = null,
) {
    val audioIcon = when {
        !state.hasMultipleAudio -> Icons.Speaker
        state.audioKind == CallAudioKindUi.Bluetooth -> Icons.Bluetooth
        state.audioKind == CallAudioKindUi.Wired -> Icons.Headset
        state.audioKind == CallAudioKindUi.Speaker -> Icons.Speaker
        else -> Icons.Phone
    }
    val audioLabel = when {
        !state.hasMultipleAudio -> stringResource(R.string.speaker)
        state.audioLabel.isNotBlank() -> state.audioLabel
        state.audioKind == CallAudioKindUi.Bluetooth -> stringResource(R.string.bluetooth)
        state.audioKind == CallAudioKindUi.Wired -> stringResource(R.string.headset)
        state.audioKind == CallAudioKindUi.Speaker -> stringResource(R.string.speaker)
        else -> stringResource(R.string.phone_earpiece)
    }
    val audioFilled = if (state.hasMultipleAudio) state.audioKind != CallAudioKindUi.Earpiece else state.audioKind == CallAudioKindUi.Speaker
    val audioOutlined = state.hasMultipleAudio && state.audioKind == CallAudioKindUi.Earpiece

    if (state.isMultiParty && !state.incoming) {
        // Compact header + single-row bottom controls so the participant roster and host approval bar
        // have generous room on Kompakt's 480x800 E-Ink screen.
        Column(Modifier.fillMaxSize().background(Color.White)) {
            Row(
                Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onMinimize != null) {
                    BarAction(Icons.Back, stringResource(R.string.back), onMinimize)
                    Spacer(Modifier.width(4.dp))
                } else {
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    val headerMeta = if (!state.waitingForApproval && state.participants.isNotEmpty()) {
                        "${state.status} · ${stringResource(R.string.in_call_count, state.participants.size + 1)}"
                    } else {
                        "${state.status} · ${state.subtitle}"
                    }
                    TextMMD(
                        headerMeta,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextMMD(
                        state.name,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            HorizontalDividerMMD()

            if (state.isHost && state.pendingApprovals.isNotEmpty()) {
                val pending = state.pendingApprovals.first()
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .border(2.dp, Color.Black, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextMMD(
                            stringResource(R.string.wants_to_join, pending.name),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (state.pendingApprovals.size > 1) {
                            Spacer(Modifier.width(8.dp))
                            TextMMD(
                                stringResource(R.string.request_counter, 1, state.pendingApprovals.size),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SecondaryButton(
                            stringResource(R.string.deny),
                            Modifier.weight(1f),
                            onClick = { onDenyUser(pending.aci) },
                        )
                        PrimaryButton(
                            stringResource(R.string.allow),
                            Modifier.weight(1f),
                            onClick = { onApproveUser(pending.aci) },
                        )
                    }
                }
                HorizontalDividerMMD(thickness = 1.dp)
            }

            var confirmingRemove by remember(state.participants) { mutableStateOf<Long?>(null) }
            val people = rememberLazyListState()
            PagedByKeys(people)
            LazyColumn(Modifier.weight(1f).fillMaxWidth().pagedSwipe(people), state = people, contentPadding = pageRoom()) {
                if (state.waitingForApproval) {
                    item(key = "waiting_approval") {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 28.dp)) {
                            TextMMD(
                                stringResource(R.string.waiting_for_approval_title),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.height(8.dp))
                            TextMMD(
                                stringResource(R.string.waiting_for_approval_body),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                } else if (state.participants.isEmpty()) {
                    item(key = "alone") {
                        TextMMD(
                            stringResource(R.string.call_only_you),
                            Modifier.padding(horizontal = 16.dp, vertical = 20.dp),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                } else {
                    item(key = "self") {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .height(56.dp)
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextMMD(
                                stringResource(if (state.isHost) R.string.you_host_label else R.string.you_label),
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (state.muted) {
                                Spacer(Modifier.width(8.dp))
                                Icon(Icons.MicOff, stringResource(R.string.mute), Modifier.size(22.dp))
                            }
                        }
                        DottedDivider()
                    }
                    items(state.participants.size, key = { state.participants[it].demuxId }) { i ->
                        val p = state.participants[i]
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .height(56.dp)
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextMMD(
                                p.name,
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (p.muted) {
                                Spacer(Modifier.width(8.dp))
                                Icon(Icons.MicOff, stringResource(R.string.mute), Modifier.size(22.dp))
                            }
                            if (state.isHost && onRemoveParticipant != null) {
                                Spacer(Modifier.width(10.dp))
                                val confirming = confirmingRemove == p.demuxId
                                Box(
                                    Modifier
                                        .heightIn(min = 40.dp)
                                        .then(
                                            if (confirming) Modifier.background(Color.Black, RoundedCornerShape(8.dp))
                                            else Modifier.border(1.dp, Color.Black, RoundedCornerShape(8.dp)),
                                        )
                                        .clickable {
                                            if (confirming) {
                                                confirmingRemove = null
                                                onRemoveParticipant(p.demuxId)
                                            } else {
                                                confirmingRemove = p.demuxId
                                            }
                                        }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    TextMMD(
                                        if (confirming) stringResource(R.string.confirm_remove) else stringResource(R.string.remove),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Bold,
                                        color = if (confirming) Color.White else Color.Black,
                                    )
                                }
                            }
                        }
                        DottedDivider()
                    }
                }
            }

            HorizontalDividerMMD(thickness = 1.dp)
            Row(
                Modifier.fillMaxWidth().padding(vertical = 16.dp, horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.Top,
            ) {
                CallButton(Icons.MicOff, stringResource(R.string.mute), filled = state.muted, outlined = false, compact = true) { onMute(!state.muted) }
                CallButton(audioIcon, audioLabel, filled = audioFilled, outlined = audioOutlined, compact = true, onClick = onAudio)
                CallButton(Icons.Phone, stringResource(R.string.leave_call), filled = false, lowered = true, compact = true, onClick = onEnd)
            }
        }
        return
    }

    Column(Modifier.fillMaxSize().background(Color.White), horizontalAlignment = Alignment.CenterHorizontally) {
        if (!state.incoming && onMinimize != null) {
            Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                BarAction(Icons.Back, stringResource(R.string.back), onMinimize)
            }
            Spacer(Modifier.height(16.dp))
        } else {
            Spacer(Modifier.height(72.dp))
        }
        TextMMD(state.status, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        TextMMD(
            state.name, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        TextMMD(state.subtitle, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.weight(1f))
        if (state.incoming && state.locked) {
            AnswerSlider(onAnswer = onAnswer, onDecline = onEnd)
        } else if (state.incoming) {
            Row(Modifier.padding(bottom = 40.dp), verticalAlignment = Alignment.Top) {
                CallButton(Icons.Phone, stringResource(R.string.decline), filled = false, lowered = true, onClick = onEnd)
                Spacer(Modifier.width(104.dp))
                CallButton(Icons.Phone, stringResource(R.string.accept), filled = true, onClick = onAnswer)
            }
        } else {
            Row(Modifier.padding(bottom = 40.dp), verticalAlignment = Alignment.Top) {
                CallButton(Icons.MicOff, stringResource(R.string.mute), filled = state.muted, outlined = false) { onMute(!state.muted) }
                Spacer(Modifier.width(72.dp))
                CallButton(audioIcon, audioLabel, filled = audioFilled, outlined = audioOutlined, onClick = onAudio)
            }
            Box(Modifier.padding(bottom = 32.dp)) {
                CallButton(Icons.Phone, stringResource(R.string.end_call), filled = false, lowered = true, onClick = onEnd)
            }
        }
    }
}

/** Full-screen audio output picker for calls when Bluetooth or wired headphones are available. */
@Composable
fun CallAudioScreen(options: List<CallAudioOption>, selectedId: Int, onSelect: (Int) -> Unit, onBack: () -> Unit) {
    Screen(stringResource(R.string.audio), onBack) {
        val pageList = rememberLazyListState()
        PagedByKeys(pageList)
        LazyColumn(Modifier.fillMaxSize().pagedSwipe(pageList), state = pageList, contentPadding = pageRoom()) {
            items(options.size, key = { options[it].id }) { i ->
                val option = options[i]
                ChoiceRow(option.label, option.id == selectedId) { onSelect(option.id) }
            }
        }
    }
}

/** Slim top bar shown while browsing messages during an active voice call; tap to return to the call. */
@Composable
fun ActiveCallBar(name: String, status: String, onReturn: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Color.White).clickable(onClick = onReturn)) {
        Row(
            Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Phone, stringResource(R.string.return_to_call), Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            TextMMD(
                name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
            TextMMD(status, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        HorizontalDividerMMD(thickness = 2.dp)
    }
}

/** How far the button must go, as a share of the way to either end, to answer or decline. */
private const val SLIDER_THRESHOLD = 0.7f

/**
 * The Kompakt phone's answer slider for a call that rings while the phone is locked: a dashed
 * pill with "Decline" on the left, "Accept" on the right and the round answer button between
 * them. The button must be dragged, from the button itself, most of the way to one end; a tap
 * or a short push does nothing, so a call is not answered in a pocket. Let go early and the
 * button is back in the middle at once, without animation.
 */
@Composable
private fun AnswerSlider(onAnswer: () -> Unit, onDecline: () -> Unit) {
    val density = LocalDensity.current
    val accept = stringResource(R.string.accept)
    val decline = stringResource(R.string.decline)
    var offset by remember { mutableStateOf(0f) }
    BoxWithConstraints(
        Modifier
            .padding(start = 16.dp, end = 16.dp, bottom = 96.dp)
            .fillMaxWidth()
            .heightIn(min = 90.dp)
            .drawBehind {
                val stroke = 2.dp.toPx()
                drawRoundRect(
                    Color.Black,
                    topLeft = Offset(stroke / 2, stroke / 2),
                    size = Size(size.width - stroke, size.height - stroke),
                    cornerRadius = CornerRadius(44.dp.toPx()),
                    style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx()))),
                )
            }
            .padding(5.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = "$accept, $decline"
                customActions = listOf(
                    CustomAccessibilityAction(accept) { onAnswer(); true },
                    CustomAccessibilityAction(decline) { onDecline(); true },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        // From the middle to either end, less a small gap, as the phone app measures it.
        val travel = with(density) { (maxWidth / 2 - 40.dp - 4.dp).toPx() }.coerceAtLeast(1f)
        val label = MaterialTheme.typography.bodyLarge.copy(fontSize = 21.sp, fontWeight = FontWeight.Medium)
        // Each label centred in the room between its end and the button, as in the phone app.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { TextMMD(decline, style = label, maxLines = 1) }
            Spacer(Modifier.width(80.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { TextMMD(accept, style = label, maxLines = 1) }
        }
        Box(
            Modifier
                .offset { IntOffset(offset.roundToInt(), 0) }
                .size(80.dp)
                .background(Color.Black, CircleShape)
                .draggable(
                    state = rememberDraggableState { delta -> offset = (offset + delta).coerceIn(-travel, travel) },
                    orientation = Orientation.Horizontal,
                    onDragStopped = {
                        val share = offset / travel
                        offset = 0f
                        when {
                            share >= SLIDER_THRESHOLD -> onAnswer()
                            share <= -SLIDER_THRESHOLD -> onDecline()
                        }
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Phone, null, Modifier.size(36.dp), tint = Color.White)
        }
    }
}

/**
 * A round call button with its label underneath. Filled black means "on" or "accept";
 * an outline with a lowered handset means hanging up; a bare icon is a switch that is off.
 */
@Composable
private fun CallButton(
    icon: ImageVector,
    label: String,
    filled: Boolean,
    outlined: Boolean = true,
    lowered: Boolean = false,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val circleSize = if (compact) 58.dp else 72.dp
    val iconSize = if (compact) 28.dp else 36.dp
    val width = if (compact) 96.dp else 112.dp
    Column(Modifier.width(width).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(circleSize)
                .then(if (filled) Modifier.background(Color.Black, CircleShape) else if (outlined) Modifier.border(2.dp, Color.Black, CircleShape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(iconSize).then(if (lowered) Modifier.rotate(135f) else Modifier), tint = if (filled) Color.White else Color.Black)
        }
        TextMMD(label, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
