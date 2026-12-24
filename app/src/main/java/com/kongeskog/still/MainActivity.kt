package com.kongeskog.still

import android.content.Intent
import android.net.Uri
import com.kongeskog.still.ui.SearchChat
import com.kongeskog.still.bridge.RequestAnswer
import com.kongeskog.still.ui.RequestChoice
import com.kongeskog.still.bridge.FindResult
import com.kongeskog.still.ui.FindMode
import com.kongeskog.still.ui.FindUi
import com.kongeskog.still.ui.FindScreen
import com.kongeskog.still.ui.ForwardTargetsScreen
import com.kongeskog.still.ui.ForwardTargetUi
import com.kongeskog.still.ui.ForwardPickScreen
import com.kongeskog.still.ui.ForwardMessageUi
import android.location.LocationListener
import android.location.LocationManager
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt
import androidx.activity.compose.rememberLauncherForActivityResult
import com.kongeskog.still.ui.GeoPoint
import com.kongeskog.still.ui.LocationScreen
import com.kongeskog.still.ui.LocationUi
import com.kongeskog.still.ui.geoUri
import com.kongeskog.still.ui.locationLink
import android.provider.ContactsContract
import kotlinx.coroutines.flow.first
import com.kongeskog.still.ui.R as UiR
import com.kongeskog.still.bridge.TextStyle
import com.kongeskog.still.ui.ContactCardUi
import com.kongeskog.still.ui.MarkUi
import com.kongeskog.still.ui.MessageInfoScreen
import com.kongeskog.still.ui.MessageInfoUi
import com.kongeskog.still.ui.PreviewUi
import com.kongeskog.still.ui.ReactionUi
import com.kongeskog.still.ui.ReactionsScreen
import com.kongeskog.still.ui.TextMark
import com.kongeskog.still.ui.ViewOnceNote
import com.kongeskog.still.ui.ViewOnceUi
import android.os.Build
import android.app.KeyguardManager
import android.media.AudioManager
import android.os.Bundle
import android.view.KeyEvent
import com.kongeskog.still.bridge.ConnectionService
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.serigalan.kompakt.kit.AppFrame
import com.serigalan.kompakt.kit.KeyTurns
import com.serigalan.kompakt.kit.KompaktTheme
import com.serigalan.kompakt.kit.Overlays
import com.serigalan.kompakt.kit.VolumeKeys
import com.kongeskog.still.bridge.LinkDeviceResult
import com.kongeskog.still.bridge.LinkState
import com.kongeskog.still.bridge.SignalClient
import com.kongeskog.still.bridge.Spike
import com.kongeskog.still.ui.CheckLine
import com.kongeskog.still.ui.LinkScreen
import com.kongeskog.still.ui.LinkUi
import android.text.format.DateUtils
import com.kongeskog.still.bridge.MessageStatus
import com.kongeskog.still.ui.BubbleItem
import com.kongeskog.still.ui.ConversationListScreen
import com.kongeskog.still.ui.ConversationScreen
import com.kongeskog.still.ui.ThreadItem
import com.kongeskog.still.ui.UnreadView
import com.kongeskog.still.ui.ContactItem
import com.kongeskog.still.ui.ContactsScreen
import com.kongeskog.still.ui.CreateScreen
import com.kongeskog.still.ui.SettingsScreen
import com.kongeskog.still.ui.SettingsUi
import com.kongeskog.still.ui.SettingsActions
import com.kongeskog.still.ui.SettingsPage
import com.kongeskog.still.ui.DeviceRow
import com.kongeskog.still.ui.ScanQrScreen
import com.kongeskog.still.ui.DetailsScreen
import com.kongeskog.still.ui.DetailsUi
import com.kongeskog.still.ui.TIMER_DEFAULT
import com.kongeskog.still.ui.TimerScreen
import com.kongeskog.still.ui.RenameScreen
import com.kongeskog.still.ui.ActiveCallBar
import com.kongeskog.still.ui.CallAudioKindUi
import com.kongeskog.still.ui.CallAudioOption
import com.kongeskog.still.ui.CallAudioScreen
import com.kongeskog.still.ui.CallLinkDetailsScreen
import com.kongeskog.still.ui.CallLinkItem
import com.kongeskog.still.ui.CallLinkLobbyScreen
import com.kongeskog.still.ui.CallLinkLobbyUi
import com.kongeskog.still.ui.CallLinksScreen
import com.kongeskog.still.ui.CallParticipantUi
import com.kongeskog.still.ui.CallScreen
import com.kongeskog.still.ui.CallUi
import com.kongeskog.still.ui.CreateCallLinkScreen
import com.kongeskog.still.ui.OpenCallLinkScreen
import com.kongeskog.still.ui.PendingApprovalUi
import com.kongeskog.still.ui.SendCallLinkPickerScreen
import com.kongeskog.still.bridge.CallAudioKind
import com.kongeskog.still.bridge.CallAudioRoute
import com.kongeskog.still.bridge.CallKind
import com.kongeskog.still.bridge.CallLinkCreateResult
import com.kongeskog.still.bridge.CallLinkDeleteResult
import com.kongeskog.still.bridge.CallLinkReadResult
import com.kongeskog.still.bridge.CallLinks
import com.kongeskog.still.bridge.CallPhase
import com.kongeskog.still.bridge.Alert
import com.kongeskog.still.bridge.AlertKind
import com.kongeskog.still.bridge.AlertSound
import com.kongeskog.still.bridge.Alerts
import com.kongeskog.still.bridge.VibrationPattern
import com.kongeskog.still.bridge.VibrationStrength
import com.kongeskog.still.ui.ContentUi
import com.kongeskog.still.ui.NotificationScreen
import com.kongeskog.still.ui.NotifyActions
import com.kongeskog.still.ui.NotifyKind
import com.kongeskog.still.ui.NotifyPage
import com.kongeskog.still.ui.NotifyUi
import com.kongeskog.still.ui.PatternUi
import com.kongeskog.still.ui.SoundUi
import com.kongeskog.still.ui.StrengthUi
import com.kongeskog.still.ui.RingtoneOption
import com.kongeskog.still.ui.ConfirmScreen
import com.kongeskog.still.ui.LinkConfirmScreen
import com.kongeskog.still.ui.NewGroupScreen
import com.kongeskog.still.ui.MemberScreen
import com.kongeskog.still.ui.DescriptionScreen
import com.kongeskog.still.ui.GroupBar
import com.kongeskog.still.ui.GroupBarChoice
import com.kongeskog.still.ui.GroupLinkScreen
import com.kongeskog.still.ui.GroupLinkUi
import com.kongeskog.still.ui.InviteScreen
import com.kongeskog.still.ui.JoinGroupScreen
import com.kongeskog.still.ui.JoinRequestScreen
import com.kongeskog.still.ui.JoinUi
import com.kongeskog.still.ui.LinkMode
import com.kongeskog.still.ui.PendingMembersScreen
import com.kongeskog.still.ui.AboutScreen
import com.kongeskog.still.ui.ProfileNameScreen
import com.kongeskog.still.ui.ProfileScreen
import com.kongeskog.still.ui.ProfileUi
import com.kongeskog.still.ui.SaveUi
import com.kongeskog.still.ui.UsernameScreen
import com.kongeskog.still.bridge.ProfileResult
import com.kongeskog.still.bridge.BackupEvery
import com.kongeskog.still.bridge.BackupProblem
import com.kongeskog.still.bridge.Backups
import com.kongeskog.still.bridge.CloudConfig
import com.kongeskog.still.bridge.CloudProblem
import com.kongeskog.still.bridge.RestoreProblem
import com.kongeskog.still.bridge.RestoreStep
import com.kongeskog.still.ui.BackupFrequency
import com.kongeskog.still.ui.BackupPage
import com.kongeskog.still.ui.BackupScreen
import com.kongeskog.still.ui.BackupUi
import com.kongeskog.still.ui.CloudUi
import com.kongeskog.still.ui.NextBackup
import com.kongeskog.still.ui.RestoreScreen
import com.kongeskog.still.ui.RestoreUi
import com.kongeskog.still.bridge.GroupLink
import com.kongeskog.still.bridge.GroupStanding
import com.kongeskog.still.bridge.JoinResult
import com.kongeskog.still.bridge.LinkAccess
import com.kongeskog.still.bridge.LinkProblem
import com.kongeskog.still.ui.SafetyNumberScreen
import com.kongeskog.still.ui.SearchScreen
import com.kongeskog.still.ui.SearchItem
import com.kongeskog.still.ui.MessageScreen
import com.kongeskog.still.ui.MessageActionsUi
import com.kongeskog.still.bridge.Settings
import com.kongeskog.still.bridge.Preview
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.util.Log
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.produceState
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import com.kongeskog.still.bridge.AttachmentKind
import com.kongeskog.still.ui.AttachScreen
import com.kongeskog.still.ui.AttachmentItem
import com.kongeskog.still.ui.AttachmentMedia
import com.kongeskog.still.ui.AttachmentType
import com.kongeskog.still.ui.NewPollScreen
import com.kongeskog.still.ui.PhotoScreen
import com.kongeskog.still.ui.PollOptionUi
import com.kongeskog.still.ui.ChatActionsScreen
import com.kongeskog.still.ui.ChatActionsUi
import com.kongeskog.still.ui.WebContent
import com.kongeskog.still.ui.WebScreen
import com.kongeskog.still.ui.PdfScreen
import com.kongeskog.still.ui.PollUi
import com.kongeskog.still.ui.PollVotesOption
import com.kongeskog.still.ui.PollVotesScreen
import com.kongeskog.still.ui.PollVotesUi
import com.kongeskog.still.ui.RecordingUi
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.kongeskog.still.ui.SpikeScreen
import com.kongeskog.still.ui.WelcomeScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Page { Welcome, Link, Checks }

private const val PAGE_KEYS_PREFS = "still_page_keys"
/** Pictures that Android can draw, when sent as files. */
private val PICTURE_TYPES = setOf("image/jpeg", "image/png", "image/webp", "image/gif", "image/bmp", "image/heic", "image/heif")
private val PICTURE_ENDINGS = listOf(".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif")
/** Larger HTML files are handed to another app rather than read into memory. */
private const val MAX_HTML_BYTES = 4L * 1024 * 1024
private const val PAGE_KEYS_MODE = "mode"
/** How the unread conversations are opened. */
private const val UNREAD_PREFS = "still_unread"
private const val UNREAD_BUTTON = "button"
private const val UNREAD_BY_SCROLLING = "scrolling"
/** The names the choice has always been kept under. */
private val STORED_VOLUME_KEYS = mapOf(VolumeKeys.OFF to "Off", VolumeKeys.DOWN_FORWARD to "DownForward", VolumeKeys.UP_FORWARD to "UpForward")
/** How long to look for this phone's place, and a fix good enough to stop looking. */
private const val LOCATION_SEARCH_MS = 120_000L
private const val GOOD_FIX_METRES = 20f
/** How fast voice notes play, kept on this phone only. */
private const val VOICE_PREFS = "still_voice"
private const val VOICE_SPEED = "speed"

/** Messages loaded per step of "Load earlier". */
private const val PAGE = 60

/** How far back a conversation reaches on opening to show the first unread message. */
private const val MAX_UNREAD_PAGE = 1000
/** A link that lets people join a Signal group. */
private fun isGroupLink(url: String): Boolean =
    url.startsWith("https://signal.group/#") || url.startsWith("sgnl://signal.group/#")

private sealed interface Nav {
    data object Threads : Nav
    /** The unread conversations alone; it lies over [Threads] like a page before its first. */
    data object Unread : Nav
    data class Chat(val thread: Long) : Nav
    data class Message(val thread: Long, val message: Long) : Nav
    data class PollVotes(val thread: Long, val message: Long) : Nav
    data class Attach(val thread: Long) : Nav
    data class NewPoll(val thread: Long) : Nav
    data class Details(val thread: Long) : Nav
    data class ChatActions(val thread: Long) : Nav
    data class Timer(val thread: Long) : Nav
    data class Rename(val thread: Long) : Nav
    data class Member(val thread: Long, val member: Long, val name: String) : Nav
    data class AddMember(val thread: Long) : Nav
    data class Safety(val thread: Long) : Nav
    data object Search : Nav
    data object Archived : Nav
    data object NewGroup : Nav
    data class Photo(val path: String) : Nav
    /** A photo that can be viewed once; it is deleted when this screen closes. */
    data class ViewOnce(val path: String, val message: Long) : Nav
    data class Reactions(val message: Long) : Nav
    /** Looking someone up on Signal by phone number or username; with [text], straight away. */
    data class Find(val mode: FindMode, val text: String) : Nav
    /** Picking messages of a conversation to forward, starting from one. */
    data class ForwardPick(val thread: Long, val message: Long) : Nav
    /** Picking the conversations to forward [messages] to. */
    data class ForwardTo(val thread: Long, val messages: List<Long>) : Nav
    /** Finding this phone's place to send it to a conversation. */
    data class Location(val thread: Long) : Nav
    data class MessageInfo(val message: Long) : Nav
    /** A web page opened from a link in a message. */
    data class Web(val url: String) : Nav
    /** A sent HTML file, shown as a page. */
    data class HtmlFile(val file: com.kongeskog.still.bridge.ChatAttachment) : Nav
    data class Pdf(val file: com.kongeskog.still.bridge.ChatAttachment) : Nav
    /** What can be started: a conversation, a group or a call link. */
    data object Create : Nav
    data object Contacts : Nav
    data class Settings(val page: SettingsPage) : Nav
    data object Scan : Nav
    data class LinkConfirm(val code: String) : Nav
    data object Checks : Nav
    data object Relink : Nav
    data object MakeMain : Nav
    data object CallLinks : Nav
    data object CreateCallLink : Nav
    data object OpenCallLink : Nav
    data class CallLinkDetails(val roomId: String) : Nav
    data class RenameCallLink(val roomId: String) : Nav
    /** Sends a link into a conversation: a call link, or with [group] a group link. */
    data class SendCallLink(val url: String, val group: Boolean = false) : Nav
    data class Description(val thread: Long) : Nav
    data class GroupLink(val thread: Long) : Nav
    data class Pending(val thread: Long) : Nav
    data class JoinRequest(val thread: Long, val member: Long, val name: String) : Nav
    data class Invite(val thread: Long, val member: Long, val name: String) : Nav
    /** A group someone sent a link to. */
    data class JoinGroup(val url: String) : Nav
    data object Profile : Nav
    data object ProfileName : Nav
    data object ProfileAbout : Nav
    data object Username : Nav
    data class BackupSettings(val page: BackupPage) : Nav
    data class Notifications(val page: NotifyPage, val kind: NotifyKind = NotifyKind.Messages) : Nav
    data object Restore : Nav
    data class TaskSettings(val page: com.kongeskog.still.ui.TaskPage) : Nav
    data class TaskChat(val id: Long) : Nav
    data class TaskDone(val id: Long) : Nav
    data class TaskMenu(val id: Long) : Nav
    data class TaskChatActions(val id: Long) : Nav
    data class Task(val id: Long) : Nav
    data class CallLinkLobby(val url: String) : Nav
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        clearOpenCache(this)
        clearOutboxCache(this)
        takeIntent(intent)
        val client = SignalClient.get(this)
        AttachmentMedia.readBytes = client::readAttachmentBytes
        player.speed.floatValue = getSharedPreferences(VOICE_PREFS, MODE_PRIVATE).getFloat(VOICE_SPEED, 1f)
        player.onNotHeard = { why ->
            when (why) {
                NotHeard.VolumeAtZero -> overlays.tell(getString(R.string.app_media_volume_at_zero), getString(R.string.app_turn_up)) { player.turnUp() }
                NotHeard.CannotBePlayed -> showNotice(getString(R.string.app_could_not_play_the_voice_note))
            }
        }
        setContent {
            KompaktTheme {
                CompositionLocalProvider(LocalIndication provides NoIndication) {
                    var loaded by remember { mutableStateOf(false) }
                    LaunchedEffect(Unit) {
                        runCatching { client.load() }.onFailure {
                            Log.e("Still", "Could not open Still store: ${it.javaClass.simpleName}")
                        }
                        loaded = true
                    }
                    val account by client.account.collectAsState()
                    var page by remember { mutableStateOf(Page.Welcome) }

                    val current = account
                    AppFrame(overlays = overlays) {
                        when {
                            !loaded -> Unit // one blank white frame while the database opens
                            current != null -> Chats(client)
                            page == Page.Link -> Linking(client, onBack = { page = Page.Welcome })
                            page == Page.Checks -> Checks(onBack = { page = Page.Welcome })
                            else -> WelcomeScreen(
                                onLink = { Backups.restoreAfterLink(this@MainActivity, false); page = Page.Link },
                                onRestore = { Backups.restoreAfterLink(this@MainActivity, true); page = Page.Link },
                            )
                        }
                    }
                }
            }
        }
    }

    /** Set when a notification is tapped; the conversation list opens that thread once. */
    private val requestedThread = mutableStateOf<Long?>(null)
    /** What lies over the screen: the kit's sheets and its message bar. */
    private val overlays = Overlays()

    /** A short word that something worked, at the foot of whatever screen is shown. */
    private fun showNotice(text: String, waits: Boolean = true) = overlays.tell(text, waits = waits)

    /** Set when a call notification is tapped to bring the active call screen back to the front. */
    private val requestedCall = mutableStateOf(false)
    /** Set when the Answer button on an incoming-call notification is tapped. */
    private val requestedAnswerCall = mutableStateOf(false)
    /** Set when a Signal Call Link deep link (`https://signal.link/call/#key=...` or `sgnl://...`) is opened. */
    private val requestedCallLink = mutableStateOf<String?>(null)
    /** Set when a group link (`https://signal.group/#...`) is opened. */
    private val requestedGroupLink = mutableStateOf<String?>(null)
    private var resumed = false
    private val recorder by lazy { VoiceRecorder(this) }
    private val player = VoicePlayer(this)

    /** Which volume key pages forward. Kept on this phone only, like the ringtone. */
    private val volumeKeys by lazy {
        val stored = getSharedPreferences(PAGE_KEYS_PREFS, MODE_PRIVATE).getString(PAGE_KEYS_MODE, null)
        mutableStateOf(STORED_VOLUME_KEYS.entries.firstOrNull { it.value == stored }?.key ?: VolumeKeys.DOWN_FORWARD)
    }

    /** Whether a button, and scrolling up from the first page of the list, open the unread conversations. Kept on this phone only. */
    private val unreadButton by lazy { mutableStateOf(getSharedPreferences(UNREAD_PREFS, MODE_PRIVATE).getBoolean(UNREAD_BUTTON, false)) }
    private val unreadByScrolling by lazy { mutableStateOf(getSharedPreferences(UNREAD_PREFS, MODE_PRIVATE).getBoolean(UNREAD_BY_SCROLLING, true)) }

    /** Plays voice notes at the next speed, and keeps it for the next time. */
    private fun nextVoiceSpeed() {
        player.nextSpeed()
        getSharedPreferences(VOICE_PREFS, MODE_PRIVATE).edit().putFloat(VOICE_SPEED, player.speed.floatValue).apply()
    }

    private fun keepUnread(name: String, state: MutableState<Boolean>, on: Boolean) {
        getSharedPreferences(UNREAD_PREFS, MODE_PRIVATE).edit().putBoolean(name, on).apply()
        state.value = on
    }

    private fun setVolumeKeys(keys: VolumeKeys) {
        getSharedPreferences(PAGE_KEYS_PREFS, MODE_PRIVATE).edit().putString(PAGE_KEYS_MODE, STORED_VOLUME_KEYS[keys]).apply()
        volumeKeys.value = keys
    }

    /**
     * The volume keys page through the screen on top, as reading apps on the Kompakt do. They stay
     * volume keys in a call, while it rings, while a voice note plays, and where nothing pages.
     * Both the press and the release are taken, so the volume panel does not appear. The kit's own
     * PageKeys leaves the keys alone while a text field has the focus; in a conversation the
     * composer often still has it, with the keyboard away, and its messages are to page then too.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        val volumeKey = down || event.keyCode == KeyEvent.KEYCODE_VOLUME_UP
        val keys = volumeKeys.value
        val turn = KeyTurns.target
        if (volumeKey && keys != VolumeKeys.OFF && turn != null && !volumeInUse()) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) turn(down == (keys == VolumeKeys.DOWN_FORWARD))
            return true
        }
        // The Kompakt's keys are for the ringtone first; a voice note is heard at the media volume.
        if (volumeKey) volumeControlStream = if (player.playing.value != null) AudioManager.STREAM_MUSIC else AudioManager.USE_DEFAULT_STREAM_TYPE
        return super.dispatchKeyEvent(event)
    }

    /**
     * Turned-on accessibility services that filter key presses. They get every key before any app,
     * and apps that put shortcuts on the volume keys work this way; Still cannot tell which keys
     * they keep, only that they can.
     */
    private fun keyCatchers(): List<String> {
        resumes.value
        val manager = getSystemService(android.view.accessibility.AccessibilityManager::class.java) ?: return emptyList()
        val filter = android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        return manager.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .filter { it.flags and filter != 0 }
            .map { info ->
                val service = info.resolveInfo
                runCatching { service.loadLabel(packageManager).toString() }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: service.serviceInfo.packageName
            }
            .distinct()
            .sorted()
    }

    private fun volumeInUse(): Boolean =
        player.playing.value != null || SignalClient.get(this).call.value.phase != CallPhase.Idle
    /** The conversation a picked photo or file is for; set just before the picker opens. */
    private var attachTo: Long? = null
    /** Navigation (such as leaving the attach menu) run once a file is picked. */
    private var afterAttach: (() -> Unit)? = null

    private fun finishAttach(uri: Uri?) {
        val thread = attachTo
        val after = afterAttach
        attachTo = null
        afterAttach = null
        if (thread == null || uri == null) return
        after?.invoke()
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) { importUri(this@MainActivity, uri) } ?: return@launch
            SignalClient.get(this@MainActivity).enqueueFile(thread, file.path, file.contentType, file.name, voiceNote = false)
        }
    }

    private val muditaPhotoPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = if (result.resultCode == RESULT_OK) result.data else null
        val uri = data?.data ?: data?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
        finishAttach(uri)
    }
    private val fallbackPhotoPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        finishAttach(uri)
    }
    private val filePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        finishAttach(uri)
    }
    private val photoPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (attachTo == null) return@registerForActivityResult
        if (granted) {
            runCatching { muditaPhotoPicker.launch(muditaPhotoPickerIntent()) }
                .onFailure {
                    runCatching { fallbackPhotoPicker.launch("image/*") }
                        .onFailure { attachTo = null; afterAttach = null }
                }
        } else {
            runCatching { fallbackPhotoPicker.launch("image/*") }
                .onFailure { attachTo = null; afterAttach = null }
        }
    }

    private fun muditaPhotoPickerIntent(): Intent =
        Intent(Intent.ACTION_GET_CONTENT)
            .setPackage("com.mudita.camera")
            .setType("kompaktImage/*")

    private fun photoReadPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.READ_MEDIA_IMAGES
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun pickPhoto(threadId: Long, onPicked: () -> Unit) {
        attachTo = threadId
        afterAttach = onPicked
        val intent = muditaPhotoPickerIntent()
        if (intent.resolveActivity(packageManager) != null) {
            val permission = photoReadPermission()
            if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
                runCatching { muditaPhotoPicker.launch(intent) }
                    .onFailure {
                        runCatching { fallbackPhotoPicker.launch("image/*") }
                            .onFailure { attachTo = null; afterAttach = null }
                    }
            } else {
                photoPermission.launch(permission)
            }
        } else {
            runCatching { fallbackPhotoPicker.launch("image/*") }
                .onFailure { attachTo = null; afterAttach = null }
        }
    }

    private fun pickFile(threadId: Long, onPicked: () -> Unit) {
        attachTo = threadId
        afterAttach = onPicked
        runCatching { filePicker.launch("*/*") }
            .onFailure {
                attachTo = null
                afterAttach = null
            }
    }
    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) recorder.start()
    }
    /** What to do once the microphone is allowed: answer, or place a call. */
    private var afterMicrophone: (() -> Unit)? = null
    private val callMicrophone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) afterMicrophone?.invoke()
        afterMicrophone = null
    }

    private fun withMicrophone(action: () -> Unit) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) action()
        else {
            afterMicrophone = action
            callMicrophone.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    /** What to do once the camera is allowed: open the QR scanner. */
    private var afterCamera: (() -> Unit)? = null
    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) afterCamera?.invoke()
        afterCamera = null
    }

    private fun withCamera(action: () -> Unit) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) action()
        else {
            afterCamera = action
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }
    private val resumes = mutableStateOf(0)
    private var shownThread: Long? = null

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeIntent(intent)
    }

    private fun takeIntent(intent: Intent?) {
        val showCall = intent?.getBooleanExtra(SignalClient.EXTRA_SHOW_CALL, false) == true
        val answerCall = intent?.getBooleanExtra(SignalClient.EXTRA_ANSWER_CALL, false) == true
        if (showCall) requestedCall.value = true
        if (answerCall) requestedAnswerCall.value = true
        val id = intent?.getLongExtra(SignalClient.EXTRA_THREAD, 0L) ?: 0L
        if ((id > 0 || com.kongeskog.still.bridge.Tasks.isChat(id)) && !showCall) requestedThread.value = id
        val dataUri = intent?.data?.toString()
        if (dataUri != null && CallLinks.isCallLink(dataUri)) {
            requestedCallLink.value = dataUri
        } else if (dataUri != null && isGroupLink(dataUri)) {
            requestedGroupLink.value = dataUri
        }
    }

    override fun onResume() {
        super.onResume()
        // Any external viewer opened for an ephemeral decrypted file has finished once Still resumes.
        clearOpenCache(this)
        resumed = true
        resumes.value++
        publishVisible()
    }

    override fun onPause() {
        // Nothing records or plays once Still is out of sight.
        if (recorder.since.value != null) recorder.cancel()
        player.stop()
        // A draft being typed is kept even if Android ends Still while it is away.
        SignalClient.get(this).saveDrafts()
        resumed = false
        publishVisible()
        super.onPause()
    }

    /** Tells the client what is on screen, so it does not notify about it. */
    private fun publishVisible() {
        SignalClient.get(this).visibleThread = if (resumed) shownThread ?: SignalClient.LIST_VISIBLE else null
    }

    @Composable
    private fun Chats(client: SignalClient) {
        // The connection must outlive the activity; starting here is allowed because we are in the foreground.
        LaunchedEffect(Unit) { ConnectionService.start(this@MainActivity) }
        val stack = remember { mutableStateListOf<Nav>(Nav.Threads) }
        val push = { nav: Nav -> stack.add(nav); Unit }
        val pop = { if (stack.size > 1) stack.removeAt(stack.lastIndex); Unit }
        val top = stack.last()
        // Asked for on the welcome screen: the backup is read once Still is linked.
        LaunchedEffect(Unit) { if (Backups.takeRestoreAfterLink(this@MainActivity)) push(Nav.Restore) }
        val requested by requestedThread
        LaunchedEffect(requested) {
            requested?.let {
                stack.clear()
                stack.addAll(listOf(Nav.Threads, if (com.kongeskog.still.bridge.Tasks.isChat(it)) Nav.TaskChat(it) else Nav.Chat(it)))
                requestedThread.value = null
            }
        }
        LaunchedEffect(top) {
            shownThread = (top as? Nav.Chat)?.thread ?: (top as? Nav.TaskChat)?.id
            publishVisible()
        }
        BackHandler(enabled = stack.size > 1, onBack = pop)
        val scope = rememberCoroutineScope()
        // Device linking outlives the settings screen: a scan returns to the list, and the
        // confirmation has to be there when it does.
        var linkOutcome by remember { mutableStateOf<String?>(null) }
        var devicesVersion by remember { mutableIntStateOf(0) }
        val startLinkScan = { withCamera { push(Nav.Scan) } }
        val settings by client.settings.collectAsState()
        // Read once for the whole activity, so coming back to the list shows it at once
        // instead of an empty screen followed by a second redraw.
        val threads by remember { client.threads() }.collectAsState(emptyList())
        val archived by remember { client.archivedCount() }.collectAsState(0)
        val taskChats by com.kongeskog.still.bridge.Tasks.chats.collectAsState()
        LaunchedEffect(Unit) { com.kongeskog.still.bridge.Tasks.load(this@MainActivity) }
        // The message being replied to, per conversation, survives a visit to another screen.
        var reply by remember { mutableStateOf<Pair<Long, Long>?>(null) }
        var editing by remember { mutableStateOf<Pair<Long, Long>?>(null) }

        val call by client.call.collectAsState()
        var callMinimized by remember { mutableStateOf(false) }
        var pickingAudio by remember { mutableStateOf(false) }
        val wantCall by requestedCall
        val wantAnswer by requestedAnswerCall
        LaunchedEffect(call.phase) {
            if (call.phase == CallPhase.Idle || call.phase == CallPhase.Incoming) {
                callMinimized = false
                pickingAudio = false
            }
        }
        LaunchedEffect(wantCall) {
            if (wantCall) {
                callMinimized = false
                pickingAudio = false
                requestedCall.value = false
            }
        }
        LaunchedEffect(wantAnswer, call.phase) {
            if (wantAnswer) {
                requestedAnswerCall.value = false
                if (call.phase == CallPhase.Incoming) {
                    callMinimized = false
                    pickingAudio = false
                    withMicrophone(client::acceptCall)
                }
            }
        }
        LaunchedEffect(requested) {
            if (requested != null && call.phase != CallPhase.Idle && call.phase != CallPhase.Incoming) {
                callMinimized = true
                pickingAudio = false
            }
        }
        fun isActiveCallLink(url: String): Boolean {
            if (call.phase == CallPhase.Idle || call.kind != CallKind.CallLink) return false
            val targetRoom = CallLinks.roomIdFromUrl(url) ?: return false
            return targetRoom == call.roomId
        }
        fun openCallLink(url: String) {
            if (isActiveCallLink(url)) {
                callMinimized = false
                pickingAudio = false
            } else {
                push(Nav.CallLinkLobby(url))
            }
        }
        val requestedLink by requestedCallLink
        LaunchedEffect(requestedLink) {
            requestedLink?.let { url ->
                openCallLink(url)
                requestedCallLink.value = null
            }
        }
        val requestedGroup by requestedGroupLink
        LaunchedEffect(requestedGroup) {
            requestedGroup?.let { url ->
                push(Nav.JoinGroup(url))
                requestedGroupLink.value = null
            }
        }
        // A group link opens the group in Still; any other link the browser.
        val openLink = { url: String -> push(if (isGroupLink(url)) Nav.JoinGroup(url) else Nav.Web(url)) }
        val showingCallScreen = call.phase != CallPhase.Idle && !callMinimized
        // Only the full-screen call UI may show over the lock screen; minimized messages never may.
        LaunchedEffect(showingCallScreen) {
            setShowWhenLocked(showingCallScreen)
            setTurnScreenOn(showingCallScreen)
        }
        val callStatus = if (call.phase == CallPhase.Idle) "" else when (call.phase) {
            CallPhase.Incoming -> getString(
                if (call.kind == CallKind.Group) R.string.app_incoming_group_call else R.string.app_incoming_call,
            )
            CallPhase.Calling -> getString(R.string.app_calling)
            CallPhase.Ringing -> getString(R.string.app_ringing)
            CallPhase.Connecting -> getString(R.string.app_connecting)
            CallPhase.WaitingApproval -> getString(R.string.app_waiting_approval)
            else -> call.connectedAt?.let { elapsed(it) } ?: getString(R.string.app_connected)
        }
        val callSubtitle = when (call.kind) {
            CallKind.Group -> getString(R.string.app_group_call_subtitle)
            CallKind.CallLink -> getString(R.string.app_call_link_subtitle)
            CallKind.Direct -> "Signal"
        }
        if (showingCallScreen) {
            val hasMultipleAudio = call.audioRoutes.any { it.kind == CallAudioKind.Bluetooth || it.kind == CallAudioKind.Wired }
            LaunchedEffect(hasMultipleAudio) {
                if (!hasMultipleAudio) pickingAudio = false
            }
            if (pickingAudio && hasMultipleAudio && call.phase != CallPhase.Incoming) {
                BackHandler { pickingAudio = false }
                CallAudioScreen(
                    options = call.audioRoutes.map { CallAudioOption(it.id, it.kind.toUi(), audioRouteLabel(it)) },
                    selectedId = call.audioRoute.id,
                    onSelect = { id ->
                        client.setCallAudioRoute(id)
                        pickingAudio = false
                    },
                    onBack = { pickingAudio = false },
                )
                return
            }
            // As the phone app decides it: whether the phone is locked when the call starts ringing.
            val ringingLocked = remember(call.phase == CallPhase.Incoming) {
                call.phase == CallPhase.Incoming && getSystemService(KeyguardManager::class.java).isKeyguardLocked
            }
            // Who calls stays hidden on the locked phone too, if the notification is not to show it.
            val nameHidden = ringingLocked && settings.shows(if (call.kind == CallKind.Group) AlertKind.GroupCalls else AlertKind.Calls) == Preview.Nothing
            val minimize: (() -> Unit)? = if (call.phase == CallPhase.Incoming) null else ({ callMinimized = true; pickingAudio = false })
            BackHandler { minimize?.invoke() }
            CallScreen(
                CallUi(
                    name = if (nameHidden) getString(UiR.string.signal_call) else call.name,
                    status = callStatus,
                    incoming = call.phase == CallPhase.Incoming,
                    muted = call.muted,
                    audioKind = call.audioRoute.kind.toUi(),
                    audioLabel = audioRouteLabel(call.audioRoute),
                    hasMultipleAudio = hasMultipleAudio,
                    locked = ringingLocked,
                    subtitle = callSubtitle,
                    isMultiParty = call.kind != CallKind.Direct,
                    isHost = call.isHost,
                    participants = call.participants.map { CallParticipantUi(it.aci, it.demuxId, it.name, it.audioMuted) },
                    pendingApprovals = call.pendingApprovals.map { PendingApprovalUi(it.aci, it.name) },
                    waitingForApproval = call.phase == CallPhase.WaitingApproval,
                ),
                onAnswer = { withMicrophone(client::acceptCall) },
                onEnd = client::endCall,
                onMute = client::setCallMuted,
                onAudio = {
                    if (hasMultipleAudio) pickingAudio = true
                    else client.setCallSpeaker(call.audioRoute.kind != CallAudioKind.Speaker)
                },
                onMinimize = minimize,
                onApproveUser = client::approveCallLinkUser,
                onDenyUser = client::denyCallLinkUser,
                onRemoveParticipant = if (call.isHost) client::removeCallLinkClient else null,
            )
            return
        }

        Column(Modifier.fillMaxSize()) {
            if (call.phase != CallPhase.Idle) {
                ActiveCallBar(
                    name = call.name,
                    status = callStatus,
                    onReturn = { callMinimized = false; pickingAudio = false },
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
        when (top) {
            Nav.Archived -> {
                val archivedThreads by remember { client.threads(archived = true) }.collectAsState(lastArchived)
                if (archivedThreads != null) lastArchived = archivedThreads
                val list = archivedThreads ?: return
                val archivedItems = remember(list, taskChats) {
                    val items = list.map { ThreadItem(it.id, it.title, it.snippet, if (it.time > 0) shortTime(it.time) else "", it.unread, it.pinned, it.request) }
                    withTaskChats(this@MainActivity, items, list.map { it.time }, list.map { false }, taskChats, ::shortTime, archived = true)
                }
                ConversationListScreen(
                    archivedItems,
                    status = null, onOpen = { push(if (com.kongeskog.still.bridge.Tasks.isChat(it)) Nav.TaskChat(it) else Nav.Chat(it)) }, onNew = {}, onSettings = {}, onBack = pop,
                    onLongPress = { push(if (com.kongeskog.still.bridge.Tasks.isChat(it)) Nav.TaskChatActions(it) else Nav.ChatActions(it)) },
                )
            }
            Nav.NewGroup -> {
                val contacts by remember { client.contacts() }.collectAsState(lastContacts)
                if (contacts != null) lastContacts = contacts
                val list = contacts ?: return
                val contactItems = remember(list) { list.map { ContactItem(it.id, it.name, it.number) } }
                var busy by remember { mutableStateOf(false) }
                NewGroupScreen(contactItems, busy, onBack = pop) { name, members ->
                    busy = true
                    scope.launch {
                        val thread = try {
                            client.createGroup(name, members)
                        } catch (_: Exception) {
                            null
                        } finally {
                            busy = false
                        }
                        if (thread != null) { stack.clear(); stack.addAll(listOf(Nav.Threads, Nav.Chat(thread))) }
                    }
                }
            }
            Nav.Threads, Nav.Unread -> {
                val connection by client.connection.collectAsState()
                val history by client.history.collectAsState()
                // Hold transient reconnect states for 3s so brief wakes/network switches don't flash on E-Ink.
                var shownConnection by remember {
                    mutableStateOf(connection.takeUnless { it == "Connected" || it == "Connecting…" || it == "Not connected" })
                }
                LaunchedEffect(connection) {
                    when (connection) {
                        "Connected" -> shownConnection = null
                        "Connecting…", "Not connected" -> {
                            if (shownConnection == null) delay(3_000)
                            shownConnection = connection
                        }
                        else -> shownConnection = connection
                    }
                }
                val threadItems = remember(threads, taskChats) {
                    val items = threads.map { ThreadItem(it.id, it.title, it.snippet, if (it.time > 0) shortTime(it.time) else "", it.unread, it.pinned, it.request) }
                    withTaskChats(this@MainActivity, items, threads.map { it.time }, threads.map { it.pinned }, taskChats, ::shortTime)
                }
                ConversationListScreen(
                    archived = archived + (taskChats?.count { it.archived } ?: 0), onArchived = { push(Nav.Archived) },
                    threads = threadItems,
                    // A connection problem matters most, then a running import, then a build that is getting old.
                    status = shownConnection?.let(client::connectionText) ?: history ?: getString(R.string.app_update_due).takeIf { client.updateDue },
                    onOpen = { push(if (com.kongeskog.still.bridge.Tasks.isChat(it)) Nav.TaskChat(it) else Nav.Chat(it)) },
                    onNew = { push(Nav.Create) },
                    onSettings = { push(Nav.Settings(SettingsPage.Main)) },
                    onSearch = { push(Nav.Search) },
                    // A page of its own, so that a conversation opened from it leads back to it.
                    unread = UnreadView(top == Nav.Unread, unreadButton.value, unreadByScrolling.value) { show ->
                        if (show && stack.last() == Nav.Threads) push(Nav.Unread)
                        if (!show && stack.last() == Nav.Unread) pop()
                    },
                    onLongPress = {
                        push(if (com.kongeskog.still.bridge.Tasks.isChat(it)) Nav.TaskChatActions(it) else Nav.ChatActions(it))
                    },
                    onStatusClick = if (shownConnection == "Signed out by Signal. Link again.") ({ push(Nav.Relink) }) else null,
                )
            }
            is Nav.Chat -> Conversation(
                client, top.thread, settings,
                initialThread = threads.firstOrNull { it.id == top.thread },
                inCall = call.phase != CallPhase.Idle,
                activeCallRoomId = call.roomId.takeIf { call.phase != CallPhase.Idle && call.kind == CallKind.CallLink },
                replyTo = reply?.takeIf { it.first == top.thread }?.second,
                onReplyDone = { reply = null },
                editing = editing?.takeIf { it.first == top.thread }?.second,
                onEditDone = { editing = null },
                onBack = pop,
                onDetails = { push(Nav.Details(top.thread)) },
                onMessage = { push(Nav.Message(top.thread, it)) },
                onPhoto = { push(Nav.Photo(it)) },
                onFile = { file, message ->
                    // What Still can show opens at once; anything else offers what can be done with it.
                    val path = file.path
                    when {
                        path == null -> Unit
                        isPdf(file) -> push(Nav.Pdf(file))
                        isPicture(file) -> push(Nav.Photo(path))
                        isHtml(file) -> push(Nav.HtmlFile(file))
                        else -> push(Nav.Message(top.thread, message))
                    }
                },
                onLink = openLink,
                onAttach = { push(Nav.Attach(top.thread)) },
                onPollVotes = { push(Nav.PollVotes(top.thread, it)) },
                onOpenCallLink = ::openCallLink,
                onViewOnce = { path, message -> push(Nav.ViewOnce(path, message)) },
                onChatWith = { contact ->
                    scope.launch {
                        val chat = runCatching { client.threadWith(contact) }.getOrNull() ?: return@launch
                        push(Nav.Chat(chat))
                    }
                },
            )
            is Nav.PollVotes -> PollVotesPage(client, top.message, onBack = pop)
            is Nav.ChatActions -> {
                val thread by remember(top.thread) { client.thread(top.thread) }.collectAsState(lastThread[top.thread])
                val current = thread ?: return
                val scope = rememberCoroutineScope()
                ChatActionsScreen(
                    ChatActionsUi(current.title, unread = current.unread > 0, pinned = current.pinned, archived = current.archived),
                    onBack = pop,
                    onRead = { isUnread ->
                        if (isUnread) scope.launch { runCatching { client.markRead(top.thread) } } else client.markUnread(top.thread)
                        pop()
                    },
                    onPin = { client.setPinned(top.thread, it); pop() },
                    onArchive = { client.setArchived(top.thread, it); pop() },
                    onDelete = { client.clearConversation(top.thread); pop() },
                )
            }
            is Nav.Attach -> {
                val thread by remember(top.thread) { client.thread(top.thread) }.collectAsState(lastThread[top.thread])
                AttachScreen(
                    onBack = pop,
                    onPhoto = { pickPhoto(top.thread, onPicked = pop) },
                    onFile = { pickFile(top.thread, onPicked = pop) },
                    onPoll = if (thread?.isGroup == true) { { push(Nav.NewPoll(top.thread)) } } else null,
                    onLocation = { push(Nav.Location(top.thread)) },
                )
            }
            is Nav.NewPoll -> NewPollScreen(onBack = pop) { question, options, allowMultiple ->
                client.enqueuePoll(top.thread, question, options, allowMultiple)
                pop() // to the attach menu
                pop() // to the conversation
            }
            is Nav.Photo -> PhotoScreen(top.path, onBack = pop)
            is Nav.ViewOnce -> {
                // However the screen closes, the photo has been seen: delete it, here and on the other devices.
                DisposableEffect(top.message) { onDispose { client.viewOnceOpened(top.message) } }
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) { PhotoScreen(top.path, onBack = pop) }
                    ViewOnceNote()
                }
            }
            is Nav.Reactions -> {
                val reactions by remember(top.message) { client.reactions(top.message) }.collectAsState(emptyList())
                ReactionsScreen(reactions.map { ReactionUi(it.name, it.emoji) }, onBack = pop)
            }
            is Nav.MessageInfo -> MessageInfoPage(client, top.message, onBack = pop)
            is Nav.Location -> LocationPage(
                onBack = pop,
                onSend = { point ->
                    client.enqueueText(top.thread, "📍 " + locationLink(point))
                    pop() // to the attach menu
                    pop() // to the conversation
                },
            )
            is Nav.Web -> WebScreen(WebContent.Page(top.url), onBack = pop, onLink = { push(Nav.Web(it)) })
            is Nav.HtmlFile -> {
                val attachment = top.file
                val html by produceState<String?>(null, attachment) {
                    value = withContext(Dispatchers.IO) { readHtml(client, attachment) }
                    if (value == null) {
                        pop()
                        viewAttachment(client, attachment)
                    }
                }
                html?.let {
                    WebScreen(
                        WebContent.File(attachment.name.ifBlank { getString(com.kongeskog.still.ui.R.string.file) }, it),
                        onBack = pop, onLink = { url -> push(Nav.Web(url)) },
                    )
                }
            }
            is Nav.Pdf -> {
                val attachment = top.file
                // Kept encrypted on the phone: shown from a decrypted copy that goes with the screen.
                val file by produceState<File?>(null, attachment) {
                    val path = attachment.path ?: return@produceState
                    val ephemeral = path.endsWith(".stla")
                    val opened = if (ephemeral) withContext(Dispatchers.IO) { client.materializeAttachmentTemp(path, attachment.name) } else File(path)
                    if (opened == null) {
                        pop()
                        return@produceState
                    }
                    value = opened
                    awaitDispose { if (ephemeral) opened.delete() }
                }
                PdfScreen(
                    attachment.name.ifBlank { getString(com.kongeskog.still.ui.R.string.file) }, file, onBack = pop,
                    onCannotShow = { pop(); viewAttachment(client, attachment) },
                )
            }
            is Nav.Message -> MessagePage(
                client, top, settings, onBack = pop,
                request = threads.firstOrNull { it.id == top.thread }?.request == true,
                onReply = { editing = null; reply = top.thread to top.message; pop() },
                onEdit = { reply = null; editing = top.thread to top.message; pop() },
                onReactions = { push(Nav.Reactions(top.message)) },
                onInfo = { push(Nav.MessageInfo(top.message)) },
                onForward = { pop(); push(Nav.ForwardPick(top.thread, top.message)) },
            )
            is Nav.Find -> {
                var state by remember(top) { mutableStateOf(FindUi.Idle) }
                val find: (String) -> Unit = { text ->
                    state = FindUi.Busy
                    scope.launch {
                        val found = if (top.mode == FindMode.Username) client.findByUsername(text) else client.findByNumber(text)
                        state = when (found) {
                            is FindResult.Found -> {
                                stack.clear()
                                stack.addAll(listOf(Nav.Threads, Nav.Chat(found.threadId)))
                                FindUi.Idle
                            }
                            FindResult.NotFound -> FindUi.NotFound
                            FindResult.Invalid -> FindUi.Invalid
                            FindResult.Offline, FindResult.Failed -> FindUi.NetworkError
                        }
                    }
                }
                FindScreen(top.mode, top.text, state, onBack = pop, onFind = find)
            }
            is Nav.ForwardPick -> {
                val messages = lastMessages[top.thread].orEmpty().filter(::canForward)
                ForwardPickScreen(
                    messages.map { m ->
                        ForwardMessageUi(m.id, messagePreview(m), m.sender ?: getString(com.kongeskog.still.bridge.R.string.label_you), fullTime(m.sentAt))
                    },
                    initial = top.message,
                    onBack = pop,
                    onNext = { picked -> push(Nav.ForwardTo(top.thread, picked)) },
                )
            }
            is Nav.ForwardTo -> ForwardTargetsScreen(
                threads.map { ForwardTargetUi(it.id, it.title) },
                count = top.messages.size,
                onBack = pop,
                onSend = { targets ->
                    scope.launch {
                        val skipped = runCatching { client.forward(top.messages, targets) }.getOrElse { -1 }
                        showNotice(
                            when {
                                skipped < 0 -> getString(R.string.app_not_sent)
                                skipped == 0 -> getString(UiR.string.forwarded)
                                else -> resources.getQuantityString(UiR.plurals.forward_skipped, skipped, skipped)
                            },
                        )
                    }
                    // Back to the conversation the messages came from.
                    while (stack.lastOrNull() !is Nav.Chat && stack.size > 1) stack.removeAt(stack.lastIndex)
                },
            )
            is Nav.Details -> DetailsPage(
                client, top.thread, onBack = pop, onTimer = { push(Nav.Timer(top.thread)) }, onRename = { push(Nav.Rename(top.thread)) },
                onCleared = { stack.clear(); stack.add(Nav.Threads) },
                onMember = { id, name -> push(Nav.Member(top.thread, id, name)) },
                onSafetyNumber = { push(Nav.Safety(top.thread)) },
                onAddMember = { push(Nav.AddMember(top.thread)) },
                onDescription = { push(Nav.Description(top.thread)) },
                onGroupLink = { push(Nav.GroupLink(top.thread)) },
                onPending = { push(Nav.Pending(top.thread)) },
            )
            is Nav.Member -> {
                val thread by remember(top.thread) { client.thread(top.thread) }.collectAsState(null)
                val group by remember(top.thread) { client.groupInfo(top.thread) }.collectAsState(null)
                val self by produceState<Long?>(null) { value = client.ownRecipient() }
                val itsMe = self == top.member
                MemberScreen(
                    top.name, canRemove = thread?.canEdit == true && !itsMe, onBack = pop,
                    onMessage = {
                        scope.launch {
                            val chat = runCatching { client.threadWith(top.member) }.getOrNull() ?: return@launch
                            stack.clear(); stack.addAll(listOf(Nav.Threads, Nav.Chat(chat)))
                        }
                    },
                    onRemove = { client.removeMember(top.thread, top.member); pop() },
                    isAdmin = group?.admins?.contains(top.member) == true,
                    onAdmin = if (group?.admin == true && self != null && !itsMe) {
                        { admin -> client.setAdmin(top.thread, top.member, admin) }
                    } else null,
                )
            }
            is Nav.Notifications -> NotificationPages(client, top.page, top.kind, settings, onBack = pop, onOpen = { page, kind -> push(Nav.Notifications(page, kind)) })
            is Nav.BackupSettings -> BackupPages(client, top.page, onBack = pop, onOpen = { push(Nav.BackupSettings(it)) }, onRestore = { push(Nav.Restore) })
            Nav.Restore -> RestorePage(client, onBack = pop, onDone = { stack.clear(); stack.add(Nav.Threads) })
            is Nav.TaskSettings -> TaskSettingsPages(
                top.page, lifecycleScope, onBack = pop, onOpen = { push(Nav.TaskSettings(it)) },
                onReplace = { pop(); push(Nav.TaskSettings(it)) },
            )
            is Nav.TaskChat -> TaskChatPage(
                top.id, settings.largeText, lifecycleScope, onBack = pop,
                onTask = { push(Nav.Task(it)) }, onMenu = { push(Nav.TaskMenu(top.id)) },
            )
            is Nav.TaskDone -> TaskDonePage(top.id, settings.largeText, onBack = pop, onTask = { push(Nav.Task(it)) })
            is Nav.TaskMenu -> TaskMenuPage(
                top.id, lifecycleScope, onBack = pop, onDone = { push(Nav.TaskDone(top.id)) },
                onSettings = { push(Nav.TaskSettings(com.kongeskog.still.ui.TaskPage.Main)) },
            )
            is Nav.TaskChatActions -> TaskChatActionsPage(
                top.id, lifecycleScope, onBack = pop,
                onSettings = { pop(); push(Nav.TaskSettings(com.kongeskog.still.ui.TaskPage.Main)) },
            )
            is Nav.Task -> TaskDetailPage(top.id, lifecycleScope, onBack = pop)
            Nav.Profile -> {
                LaunchedEffect(Unit) {
                    profile = ProfileUi.Loading
                    profile = client.ownProfile()?.let(::profileUi) ?: ProfileUi.Offline
                }
                ProfileScreen(
                    profile, onBack = pop,
                    onName = { push(Nav.ProfileName) }, onAbout = { push(Nav.ProfileAbout) }, onUsername = { push(Nav.Username) },
                )
            }
            Nav.ProfileName, Nav.ProfileAbout, Nav.Username -> {
                val ready = profile as? ProfileUi.Ready
                val known = ready ?: return
                var save by remember(top) { mutableStateOf(SaveUi()) }
                fun problem(r: ProfileResult): String? = when (r) {
                    ProfileResult.Done, is ProfileResult.Username -> null
                    ProfileResult.Invalid -> getString(UiR.string.username_invalid)
                    ProfileResult.Taken -> getString(UiR.string.username_taken)
                    ProfileResult.TooMany -> getString(UiR.string.too_many_tries)
                    ProfileResult.Failed -> getString(UiR.string.profile_offline)
                }
                fun run(work: suspend () -> ProfileResult, notice: Int = UiR.string.saved) {
                    save = SaveUi(busy = true)
                    scope.launch {
                        val r = work()
                        val error = problem(r)
                        if (error != null) {
                            save = SaveUi(error = error)
                        } else {
                            profile = client.ownProfile()?.let(::profileUi) ?: profile
                            showNotice(getString(notice))
                            pop()
                        }
                    }
                }
                when (top) {
                    Nav.ProfileName -> ProfileNameScreen(known.given, known.family, save, onBack = pop) { given, family ->
                        run({ client.saveProfile(given, family, known.about) })
                    }
                    Nav.ProfileAbout -> AboutScreen(known.about, save, onBack = pop) { about ->
                        run({ client.saveProfile(known.given, known.family, about) })
                    }
                    else -> UsernameScreen(
                        known.username, save, onBack = pop,
                        onSave = { nickname, number -> run({ client.setUsername(nickname, number) }) },
                        onDelete = { run({ client.deleteUsername() }, notice = UiR.string.username_removed) },
                    )
                }
            }
            is Nav.Description -> {
                val thread by remember(top.thread) { client.thread(top.thread) }.collectAsState(null)
                val group by remember(top.thread) { client.groupInfo(top.thread) }.collectAsState(null)
                val current = thread ?: return
                val info = group ?: return
                DescriptionScreen(current.title, info.description.orEmpty(), canEdit = current.canEdit, onBack = pop) { text ->
                    client.setGroupDescription(top.thread, text)
                    pop()
                }
            }
            is Nav.GroupLink -> {
                val thread by remember(top.thread) { client.thread(top.thread) }.collectAsState(null)
                val group by remember(top.thread) { client.groupInfo(top.thread) }.collectAsState(null)
                val current = thread ?: return
                val info = group ?: return
                GroupLinkScreen(
                    GroupLinkUi(current.title, info.link, LinkMode.entries[info.linkAccess.ordinal], info.admin),
                    onBack = pop,
                    onMode = { mode -> client.setGroupLink(top.thread, LinkAccess.entries[mode.ordinal]) },
                    onShare = { url -> push(Nav.SendCallLink(url, group = true)) },
                    onCopy = { url ->
                        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(getString(UiR.string.group_link), url))
                        showNotice(getString(UiR.string.copied))
                    },
                    onReset = { client.setGroupLink(top.thread, info.linkAccess, reset = true) },
                )
            }
            is Nav.Pending -> {
                val thread by remember(top.thread) { client.thread(top.thread) }.collectAsState(null)
                val group by remember(top.thread) { client.groupInfo(top.thread) }.collectAsState(null)
                val current = thread ?: return
                val info = group ?: return
                PendingMembersScreen(
                    current.title,
                    requests = info.requests.map { ContactItem(it.id, it.name, null) },
                    invited = info.invited.map { ContactItem(it.id, it.name, null) },
                    admin = info.admin,
                    onBack = pop,
                    onRequest = { push(Nav.JoinRequest(top.thread, it.id, it.name)) },
                    onInvite = { push(Nav.Invite(top.thread, it.id, it.name)) },
                )
            }
            is Nav.JoinRequest -> JoinRequestScreen(
                top.name, onBack = pop,
                onApprove = { client.answerJoinRequest(top.thread, top.member, approve = true); pop() },
                onDeny = { client.answerJoinRequest(top.thread, top.member, approve = false); pop() },
            )
            is Nav.Invite -> InviteScreen(top.name, onBack = pop) {
                client.revokeInvite(top.thread, top.member)
                pop()
            }
            is Nav.JoinGroup -> {
                var state by remember(top.url) { mutableStateOf<JoinUi>(JoinUi.Loading) }
                fun problem(p: LinkProblem) = JoinUi.Problem(
                    getString(
                        when (p) {
                            LinkProblem.NotActive -> UiR.string.link_not_active
                            LinkProblem.Banned -> UiR.string.link_banned
                            LinkProblem.Gone -> UiR.string.link_no_longer_valid
                            LinkProblem.Invalid -> UiR.string.group_link_invalid
                            LinkProblem.Offline -> UiR.string.link_network_error
                        },
                    ),
                )
                LaunchedEffect(top.url) {
                    state = when (val link = client.groupLink(top.url)) {
                        is GroupLink.Join -> JoinUi.Ready(link.title, link.description, link.members, link.approval, link.requested)
                        is GroupLink.AlreadyIn -> {
                            // Already in it: straight to the conversation.
                            stack.removeAt(stack.lastIndex)
                            push(Nav.Chat(link.threadId))
                            return@LaunchedEffect
                        }
                        is GroupLink.Problem -> problem(link.problem)
                    }
                }
                JoinGroupScreen(state, onBack = pop) {
                    val ready = state as? JoinUi.Ready ?: return@JoinGroupScreen
                    state = ready.copy(busy = true)
                    scope.launch {
                        when (val result = client.joinGroup(top.url)) {
                            is JoinResult.Joined -> { stack.removeAt(stack.lastIndex); push(Nav.Chat(result.threadId)) }
                            is JoinResult.Requested -> { stack.removeAt(stack.lastIndex); push(Nav.Chat(result.threadId)) }
                            is JoinResult.Problem -> state = problem(result.problem)
                        }
                    }
                }
            }
            is Nav.AddMember -> {
                val contacts by remember { client.contacts() }.collectAsState(lastContacts)
                if (contacts != null) lastContacts = contacts
                val list = contacts ?: return
                val contactItems = remember(list) { list.map { ContactItem(it.id, it.name, it.number) } }
                ContactsScreen(contactItems, onBack = pop, title = getString(R.string.app_add_member)) { id ->
                    client.addMember(top.thread, id)
                    pop()
                }
            }
            is Nav.Safety -> {
                val thread by remember(top.thread) { client.thread(top.thread) }.collectAsState(null)
                val digits by produceState<String?>(null, top.thread) { value = client.safetyNumber(top.thread) }
                SafetyNumberScreen(thread?.title.orEmpty(), digits, onBack = pop)
            }
            Nav.Search -> {
                var results by remember { mutableStateOf(emptyList<SearchItem>()) }
                var searchJob by remember { mutableStateOf<Job?>(null) }
                val archivedChats by remember { client.threads(archived = true) }.collectAsState(emptyList())
                val contacts by remember { client.contacts() }.collectAsState(lastContacts)
                val chats = remember(threads, archivedChats) {
                    (threads + archivedChats).map { SearchChat(it.id, it.title, it.snippet) }
                }
                val people = remember(contacts) { contacts.orEmpty().map { ContactItem(it.id, it.name, it.number) } }
                SearchScreen(
                    results, onBack = pop,
                    chats = chats, contacts = people,
                    onContact = { id ->
                        scope.launch {
                            val thread = runCatching { client.threadWith(id) }.getOrNull() ?: return@launch
                            push(Nav.Chat(thread))
                        }
                    },
                    onQuery = { query ->
                        searchJob?.cancel()
                        searchJob = scope.launch {
                            results = runCatching {
                                client.search(query).map { SearchItem(it.messageId, it.threadId, it.title, it.body, shortTime(it.time)) }
                            }.getOrDefault(emptyList())
                        }
                    },
                    onOpen = { push(Nav.Chat(it)) },
                )
            }
            is Nav.Timer -> {
                val thread by remember(top.thread) { client.thread(top.thread) }.collectAsState(null)
                TimerScreen(thread?.expireTimer ?: 0, ::duration, onBack = pop) { seconds ->
                    client.setTimer(top.thread, seconds)
                    pop()
                }
            }
            is Nav.Rename -> {
                val thread by remember(top.thread) { client.thread(top.thread) }.collectAsState(null)
                thread?.let { current ->
                    RenameScreen(getString(R.string.app_group_name), current.title, onBack = pop) { name ->
                        client.renameGroup(top.thread, name)
                        pop()
                    }
                }
            }
            Nav.Create -> CreateScreen(
                onBack = pop,
                onContacts = { push(Nav.Contacts) },
                onFind = { mode -> push(Nav.Find(mode, "")) },
                onNewGroup = { push(Nav.NewGroup) },
                onCallLink = { push(Nav.CreateCallLink) },
            )
            Nav.Contacts -> {
                val contacts by remember { client.contacts() }.collectAsState(lastContacts)
                if (contacts != null) lastContacts = contacts
                val list = contacts ?: return
                val contactItems = remember(list) { list.map { ContactItem(it.id, it.name, it.number) } }
                ContactsScreen(
                    contactItems,
                    onBack = pop,
                    onFind = { mode, text -> push(Nav.Find(mode, text)) },
                    onOpen = { id ->
                        scope.launch {
                            val thread = runCatching { client.threadWith(id) }.getOrNull() ?: return@launch
                            stack.clear(); stack.addAll(listOf(Nav.Threads, Nav.Chat(thread)))
                        }
                    },
                )
            }
            is Nav.Settings -> SettingsPages(
                client, top.page, settings, onBack = pop, onOpen = { push(Nav.Settings(it)) },
                onProfile = { push(Nav.Profile) },
                onNotifications = { push(Nav.Notifications(NotifyPage.Main)) },
                onCallLinks = { push(Nav.CallLinks) },
                onBackups = { push(Nav.BackupSettings(BackupPage.Main)) },
                onTasks = { push(Nav.TaskSettings(com.kongeskog.still.ui.TaskPage.Main)) },
                onChecks = { push(Nav.Checks) }, onRelink = { push(Nav.Relink) }, onMakeMain = { push(Nav.MakeMain) },
                onScan = startLinkScan, devicesVersion = devicesVersion, linkOutcome = linkOutcome,
            )
            Nav.MakeMain -> {
                var busy by remember { mutableStateOf(false) }
                var error by remember { mutableStateOf<String?>(null) }
                ConfirmScreen(
                    getString(R.string.app_main_device), getString(R.string.app_signal_on_this_phone_will_be_signed_), getString(R.string.app_make_still_the_main_device),
                    busy, error, onBack = pop,
                ) {
                    busy = true
                    scope.launch {
                        error = client.becomeMainDevice()
                        busy = false
                        if (error == null) restart(client)
                    }
                }
            }
            // Linking again is how history is fetched: Signal only offers the transfer to a device as it links.
            // SignalClient already reloads the engine and starts the pending history transfer on link, so
            // return to the conversation list without shutting down the in-flight transfer.
            Nav.Relink -> Linking(
                client,
                relink = true,
                onBack = { client.cancelLinking(); pop() },
                onLinked = {
                    lastThread.clear()
                    lastMessages.clear()
                    lastContacts = null
                    lastArchived = null
                    reply = null
                    editing = null
                    client.clearLinkState()
                    ConnectionService.start(this@MainActivity)
                    stack.clear()
                    stack.add(Nav.Threads)
                },
            )
            Nav.Checks -> Checks(onBack = pop)
            Nav.Scan -> ScanQrScreen(
                onBack = pop,
                onRead = { text -> pop(); push(Nav.LinkConfirm(text)) },
                onUnavailable = {
                    showNotice(getString(UiR.string.scan_unavailable))
                    pop()
                },
            )
            is Nav.LinkConfirm -> {
                val codeInfo = remember(top.code) { client.inspectLinkCode(top.code) }
                var transferHistory by remember(top.code) { mutableStateOf(codeInfo.supportsHistoryTransfer) }
                var busy by remember { mutableStateOf(false) }
                var error by remember { mutableStateOf<String?>(null) }
                val transferStatus by client.linkTransferStatus.collectAsState()
                LinkConfirmScreen(
                    title = getString(R.string.app_link_device),
                    line = getString(R.string.app_link_warning),
                    action = getString(R.string.app_link),
                    supportsHistoryTransfer = codeInfo.supportsHistoryTransfer,
                    transferHistory = transferHistory,
                    onTransferHistoryChange = { transferHistory = it },
                    busy = busy,
                    status = transferStatus,
                    error = error,
                    onBack = pop,
                    onCancel = { client.cancelLinkDevice() },
                    onConfirm = {
                        val code = top.code
                        val shouldTransfer = codeInfo.supportsHistoryTransfer && transferHistory
                        busy = true
                        error = null
                        scope.launch {
                            val outcome = client.linkDevice(code, transferHistory = shouldTransfer)
                            busy = false
                            when (outcome) {
                                LinkDeviceResult.Linked -> {
                                    linkOutcome = getString(
                                        if (shouldTransfer) R.string.app_device_linked_with_history
                                        else R.string.app_device_linked
                                    )
                                    devicesVersion++
                                    pop()
                                }
                                is LinkDeviceResult.LinkedWithoutHistory -> {
                                    linkOutcome = if (outcome.reason == "cancelled") {
                                        getString(R.string.app_device_linked_history_cancelled)
                                    } else {
                                        getString(R.string.app_device_linked_without_history, outcome.reason)
                                    }
                                    devicesVersion++
                                    pop()
                                }
                                LinkDeviceResult.BadCode -> error = getString(R.string.app_not_a_link_code)
                                LinkDeviceResult.LimitReached -> error = getString(R.string.app_no_room_for_another_device)
                                LinkDeviceResult.NotPrimary -> error = getString(R.string.app_only_main_device_can_link)
                                LinkDeviceResult.NotConnected -> error = getString(R.string.app_not_connected)
                                is LinkDeviceResult.Failed -> error =
                                    if (outcome.reason.isBlank()) getString(R.string.app_linking_failed)
                                    else getString(R.string.app_linking_failed_reason, outcome.reason)
                            }
                        }
                    },
                )
            }
            Nav.CallLinks -> {
                LaunchedEffect(Unit) { client.refreshCallLinksFromStorage() }
                val links by remember { client.callLinks() }.collectAsState(emptyList())
                val items = remember(links) {
                    links.map {
                        CallLinkItem(
                            roomId = it.roomId,
                            name = it.name,
                            url = it.url,
                            requireApproval = it.requireApproval,
                            isAdmin = it.isAdmin,
                        )
                    }
                }
                CallLinksScreen(
                    links = items,
                    onBack = pop,
                    onCreate = { push(Nav.CreateCallLink) },
                    onOpenLink = { push(Nav.OpenCallLink) },
                    onSelect = { push(Nav.CallLinkDetails(it)) },
                )
            }
            Nav.CreateCallLink -> {
                var busy by remember { mutableStateOf(false) }
                var error by remember { mutableStateOf<String?>(null) }
                CreateCallLinkScreen(busy, error, onBack = pop) { name, requireApproval ->
                    busy = true
                    error = null
                    scope.launch {
                        when (val res = client.createCallLink(name, requireApproval)) {
                            is CallLinkCreateResult.Created -> {
                                // Back leads to the list of links if it was created from there, else to the conversations.
                                while (stack.size > 1 && stack.last() != Nav.CallLinks) stack.removeAt(stack.lastIndex)
                                push(Nav.CallLinkDetails(res.link.roomId))
                            }
                            is CallLinkCreateResult.Failed -> {
                                busy = false
                                error = getString(com.kongeskog.still.ui.R.string.call_link_create_failed)
                            }
                        }
                    }
                }
            }
            Nav.OpenCallLink -> {
                var error by remember { mutableStateOf<String?>(null) }
                OpenCallLinkScreen(error, onBack = pop) { raw ->
                    val normalized = CallLinks.findInText(raw) ?: raw.takeIf(CallLinks::isCallLink)
                    if (normalized != null) {
                        pop()
                        openCallLink(normalized)
                    } else {
                        error = getString(com.kongeskog.still.ui.R.string.link_invalid)
                    }
                }
            }
            is Nav.CallLinkDetails -> {
                LaunchedEffect(top.roomId) { runCatching { client.refreshCallLink(top.roomId) } }
                val link by remember(top.roomId) { client.callLink(top.roomId) }.collectAsState(null)
                var busy by remember(top.roomId) { mutableStateOf(false) }
                var copied by remember(top.roomId) { mutableStateOf(false) }
                var error by remember(top.roomId) { mutableStateOf<String?>(null) }
                val current = link
                if (current == null) {
                    LaunchedEffect(top.roomId) { delay(300); if (link == null) pop() }
                } else {
                    val inThisCall = call.phase != CallPhase.Idle && call.kind == CallKind.CallLink && call.roomId == current.roomId
                    CallLinkDetailsScreen(
                        link = CallLinkItem(
                            roomId = current.roomId,
                            name = current.name,
                            url = current.url,
                            requireApproval = current.requireApproval,
                            isAdmin = current.isAdmin,
                        ),
                        inCall = call.phase != CallPhase.Idle,
                        inThisCall = inThisCall,
                        busy = busy,
                        copied = copied,
                        error = error,
                        onBack = pop,
                        onJoin = {
                            if (inThisCall) {
                                callMinimized = false
                                pickingAudio = false
                            } else {
                                withMicrophone {
                                    client.joinCallLink(current.rootKeyBytes, current.adminPasskey, current.name)
                                }
                            }
                        },
                        onCopy = {
                            getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText("Signal call link", current.url))
                            copied = true
                        },
                        onSendToChat = { push(Nav.SendCallLink(current.url)) },
                        onRename = { push(Nav.RenameCallLink(current.roomId)) },
                        onRequireApprovalChange = { required ->
                            busy = true
                            error = null
                            scope.launch {
                                val ok = client.updateCallLinkRestrictions(current.roomId, required)
                                busy = false
                                if (!ok) error = getString(com.kongeskog.still.ui.R.string.call_link_update_failed)
                            }
                        },
                        onDelete = {
                            busy = true
                            error = null
                            scope.launch {
                                when (client.deleteCallLink(current.roomId)) {
                                    CallLinkDeleteResult.Deleted -> {
                                        busy = false
                                        pop()
                                    }
                                    CallLinkDeleteResult.InUse -> {
                                        busy = false
                                        error = getString(com.kongeskog.still.ui.R.string.link_in_use)
                                    }
                                    is CallLinkDeleteResult.Failed -> {
                                        busy = false
                                        error = getString(com.kongeskog.still.ui.R.string.call_link_delete_failed)
                                    }
                                }
                            }
                        },
                    )
                }
            }
            is Nav.RenameCallLink -> {
                val link by remember(top.roomId) { client.callLink(top.roomId) }.collectAsState(null)
                link?.let { current ->
                    RenameScreen(getString(R.string.app_call_name), current.name, onBack = pop) { newName ->
                        scope.launch {
                            client.updateCallLinkName(current.roomId, newName)
                            pop()
                        }
                    }
                }
            }
            is Nav.SendCallLink -> {
                val threadItems = remember(threads) {
                    threads.map { ThreadItem(it.id, it.title, it.snippet, if (it.time > 0) shortTime(it.time) else "", it.unread, request = it.request) }
                }
                SendCallLinkPickerScreen(threadItems, onBack = pop, title = if (top.group) getString(UiR.string.share_link) else null) { threadId ->
                    client.enqueueText(threadId, top.url)
                    stack.clear()
                    stack.addAll(listOf(Nav.Threads, Nav.Chat(threadId)))
                }
            }
            is Nav.CallLinkLobby -> {
                var retryKey by remember(top.url) { mutableIntStateOf(0) }
                var lobbyResult by remember(top.url, retryKey) { mutableStateOf<CallLinkReadResult?>(null) }
                LaunchedEffect(top.url, retryKey) {
                    lobbyResult = client.readCallLink(top.url)
                }
                val lobbyUi = when (val res = lobbyResult) {
                    null -> CallLinkLobbyUi.Loading
                    is CallLinkReadResult.Ready -> CallLinkLobbyUi.Ready(
                        name = res.name,
                        requireApproval = res.requireApproval,
                        activeCount = res.activeCount,
                        url = res.url,
                        isAdmin = res.adminPasskey != null,
                    )
                    CallLinkReadResult.Invalid -> CallLinkLobbyUi.Error(
                        getString(com.kongeskog.still.ui.R.string.link_invalid),
                        retryable = false,
                    )
                    CallLinkReadResult.Revoked -> CallLinkLobbyUi.Error(
                        getString(com.kongeskog.still.ui.R.string.link_revoked),
                        retryable = false,
                    )
                    is CallLinkReadResult.Failed -> CallLinkLobbyUi.Error(
                        getString(com.kongeskog.still.ui.R.string.link_could_not_be_opened),
                        retryable = true,
                    )
                }
                val inThisCall = isActiveCallLink(top.url)
                CallLinkLobbyScreen(
                    state = lobbyUi,
                    inCall = call.phase != CallPhase.Idle,
                    inThisCall = inThisCall,
                    onBack = pop,
                    onJoin = {
                        if (inThisCall) {
                            callMinimized = false
                            pickingAudio = false
                            pop()
                        } else {
                            val ready = lobbyResult as? CallLinkReadResult.Ready ?: return@CallLinkLobbyScreen
                            withMicrophone {
                                client.joinCallLink(ready.rootKeyBytes, ready.adminPasskey, ready.name)
                                pop()
                            }
                        }
                    },
                    onRetry = { retryKey++ },
                )
            }
        }
            }
        }
    }

    private fun CallAudioKind.toUi(): CallAudioKindUi = when (this) {
        CallAudioKind.Earpiece -> CallAudioKindUi.Earpiece
        CallAudioKind.Speaker -> CallAudioKindUi.Speaker
        CallAudioKind.Bluetooth -> CallAudioKindUi.Bluetooth
        CallAudioKind.Wired -> CallAudioKindUi.Wired
    }

    private fun audioRouteLabel(route: CallAudioRoute): String = when (route.kind) {
        CallAudioKind.Earpiece -> getString(com.kongeskog.still.ui.R.string.phone_earpiece)
        CallAudioKind.Speaker -> getString(com.kongeskog.still.ui.R.string.speaker)
        CallAudioKind.Bluetooth -> route.name.ifBlank { getString(com.kongeskog.still.ui.R.string.bluetooth) }
        CallAudioKind.Wired -> route.name.ifBlank { getString(com.kongeskog.still.ui.R.string.headset) }
    }

    private val lastThread = HashMap<Long, com.kongeskog.still.bridge.ThreadSummary>()
    private val lastMessages = HashMap<Long, List<com.kongeskog.still.bridge.ChatMessage>>()
    /** Text written but not sent, so that a visit to another screen does not lose it. */
    private var lastContacts: List<com.kongeskog.still.bridge.Contact>? = null
    /** The profile as last read, shared by the profile screens. */
    private var profile by mutableStateOf<ProfileUi>(ProfileUi.Loading)

    @Composable
    private fun BackupPages(client: SignalClient, page: BackupPage, onBack: () -> Unit, onOpen: (BackupPage) -> Unit, onRestore: () -> Unit) {
        val changed by Backups.changed.collectAsState()
        val running by Backups.running.collectAsState()
        var key by remember { mutableStateOf<String?>(null) }
        var keyRead by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { key = client.recoveryKey(); keyRead = true }
        val config = remember(changed) { Backups.config(this@MainActivity) }
        val cloudRunning by Backups.cloudRunning.collectAsState()
        val cloud by produceState<CloudConfig?>(null, changed) { value = Backups.cloud(this@MainActivity, client) }
        fun frequency(every: BackupEvery) = when (every) {
            BackupEvery.Off -> BackupFrequency.Off
            BackupEvery.Daily -> BackupFrequency.Daily
            BackupEvery.Weekly -> BackupFrequency.Weekly
        }
        fun every(frequency: BackupFrequency) = when (frequency) {
            BackupFrequency.Off -> BackupEvery.Off
            BackupFrequency.Daily -> BackupEvery.Daily
            BackupFrequency.Weekly -> BackupEvery.Weekly
        }
        fun moment(at: Long) = android.text.format.DateFormat.getMediumDateFormat(this).format(Date(at)) + ", " + timeOfDay(at)
        fun next(at: Long?) = at?.let { if (it <= System.currentTimeMillis()) NextBackup.Soon else NextBackup.From(moment(it)) }
        // The activity's scope: leaving the screen does not stop a backup half-way.
        val backUpToCloud = {
            lifecycleScope.launch {
                val problem = Backups.backUpToCloud(this@MainActivity, client)
                showNotice(problem?.let(::cloudProblem) ?: getString(UiR.string.backup_done))
            }
            Unit
        }
        val backUpNow = {
            // The activity's scope: leaving the screen does not stop a backup half-way.
            lifecycleScope.launch {
                val problem = Backups.backUp(this@MainActivity, client)
                showNotice(getString(if (problem == null) UiR.string.backup_done else UiR.string.backup_failed))
            }
            Unit
        }
        // The first one is written at once, as in the cloud, rather than some time soon.
        val turnOn = {
            Backups.setOn(this, true)
            if (Backups.due(this)) backUpNow()
        }
        // Turned on without a folder: that is chosen first.
        var turnOnAfterPick by rememberSaveable { mutableStateOf(false) }
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                Backups.setFolder(this@MainActivity, uri)
                if (turnOnAfterPick) turnOn()
            }
            turnOnAfterPick = false
        }
        val pickFolder = { runCatching { pick.launch(config.folder) }.onFailure { showNotice(getString(UiR.string.folder_picker_missing)) }; Unit }
        val state = BackupUi(
            on = config.on,
            folder = config.folderName,
            frequency = frequency(config.every),
            keep = config.keep,
            last = config.lastAt.takeIf { it > 0 }?.let(::moment),
            problem = config.lastProblem?.let {
                getString(
                    when (it) {
                        BackupProblem.NoFolder -> UiR.string.backup_folder_gone
                        BackupProblem.NoKey, BackupProblem.Failed -> UiR.string.backup_failed
                    },
                )
            },
            next = next(config.nextAt),
            running = running,
            hasKey = !keyRead || key != null,
            cloud = cloud?.let { c ->
                CloudUi(
                    on = c.on,
                    frequency = frequency(c.every),
                    last = c.lastAt.takeIf { it > 0 }?.let { moment(it) + " · " + android.text.format.Formatter.formatShortFileSize(this, c.bytes) },
                    problem = c.lastProblem?.let(::cloudProblem),
                    next = next(c.nextAt),
                    running = cloudRunning,
                    lastMoment = c.lastAt.takeIf { it > 0 }?.let(::moment),
                )
            },
        )
        BackupScreen(
            page, state, key, onBack, onOpen,
            onFolder = { turnOnAfterPick = false; pickFolder() },
            onFrequency = { Backups.setEvery(this, every(it)); onBack() },
            onKeep = { Backups.setKeep(this, it); onBack() },
            onBackUpNow = backUpNow,
            onRestore = onRestore,
            onLocal = { on ->
                when {
                    !on -> Backups.setOn(this, false)
                    config.folder == null -> { turnOnAfterPick = true; pickFolder() }
                    else -> turnOn()
                }
            },
            onCloud = { on ->
                if (on) {
                    Backups.setCloudOn(this)
                    backUpToCloud()
                } else {
                    lifecycleScope.launch {
                        val problem = Backups.deleteCloud(this@MainActivity, client)
                        showNotice(problem?.let(::cloudProblem) ?: getString(UiR.string.cloud_deleted))
                    }
                }
            },
            onCloudFrequency = { Backups.setCloudEvery(this, every(it)); onBack() },
            onCloudNow = backUpToCloud,
        )
    }

    /** Why something with the backup in Signal's cloud did not work, in words. */
    private fun cloudProblem(problem: CloudProblem): String = getString(
        when (problem) {
            CloudProblem.Offline -> UiR.string.profile_offline
            CloudProblem.Wait -> UiR.string.too_many_tries
            CloudProblem.TooLarge -> UiR.string.cloud_too_large
            CloudProblem.NoBackup -> UiR.string.restore_cloud_none
            CloudProblem.Unreadable -> UiR.string.restore_damaged
            CloudProblem.Failed -> UiR.string.backup_failed
        },
    )

    @Composable
    private fun RestorePage(client: SignalClient, onBack: () -> Unit, onDone: () -> Unit) {
        var state by remember { mutableStateOf<RestoreUi>(RestoreUi.PickFolder) }
        var snapshot by remember { mutableStateOf<com.kongeskog.still.bridge.BackupSnapshot?>(null) }
        val busy = state is RestoreUi.Working
        val status by client.linkTransferStatus.collectAsState()
        val cloud by produceState(false) { value = Backups.cloud(this@MainActivity, client) != null }
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            lifecycleScope.launch {
                val found = Backups.newestSnapshot(this@MainActivity, uri)
                snapshot = found
                state = if (found == null) RestoreUi.NoBackup else RestoreUi.EnterKey(
                    android.text.format.DateFormat.getMediumDateFormat(this@MainActivity).format(Date(found.at)),
                )
            }
        }
        BackHandler(enabled = busy) {}
        val shown = (state as? RestoreUi.Working)?.let { w -> if (w.text == getString(UiR.string.restore_reading)) RestoreUi.Working(status ?: w.text) else w } ?: state
        RestoreScreen(
            shown,
            onBack = { if (!busy) onBack() },
            onPickFolder = { runCatching { pick.launch(null) }.onFailure { showNotice(getString(UiR.string.folder_picker_missing)) } },
            onRestore = { key ->
                val found = snapshot ?: return@RestoreScreen
                val entered = state as? RestoreUi.EnterKey
                state = RestoreUi.Working(getString(UiR.string.restore_reading))
                lifecycleScope.launch {
                    Backups.restore(this@MainActivity, client, found, key) { step ->
                        state = when (step) {
                            is RestoreStep.Reading -> RestoreUi.Working(getString(UiR.string.restore_reading))
                            is RestoreStep.Media -> RestoreUi.Working(getString(UiR.string.restore_media, step.done, step.total))
                            is RestoreStep.Done -> RestoreUi.Done(getString(UiR.string.restore_done, step.messages, step.media))
                            is RestoreStep.Problem -> when (step.problem) {
                                RestoreProblem.InvalidKey -> RestoreUi.EnterKey(entered?.date.orEmpty(), getString(UiR.string.restore_invalid_key))
                                RestoreProblem.WrongKey -> RestoreUi.EnterKey(entered?.date.orEmpty(), getString(UiR.string.restore_wrong_key))
                                RestoreProblem.OtherAccount -> RestoreUi.Failed(getString(UiR.string.restore_other_account))
                                RestoreProblem.NoBackup -> RestoreUi.NoBackup
                                RestoreProblem.Damaged, RestoreProblem.Failed -> RestoreUi.Failed(getString(UiR.string.restore_damaged))
                            }
                        }
                    }
                }
            },
            onDone = onDone,
            onCloud = if (!cloud) null else ({
                state = RestoreUi.Working(getString(UiR.string.restore_reading))
                lifecycleScope.launch {
                    val (messages, problem) = Backups.restoreFromCloud(client)
                    state = when (problem) {
                        null -> RestoreUi.Done(getString(UiR.string.restore_cloud_done, messages))
                        CloudProblem.Failed -> RestoreUi.Failed(getString(UiR.string.restore_damaged))
                        else -> RestoreUi.Failed(cloudProblem(problem))
                    }
                }
            }),
        )
    }

    private fun profileUi(p: com.kongeskog.still.bridge.Profile) = ProfileUi.Ready(p.givenName, p.familyName, p.about, p.username)
    private var lastArchived: List<com.kongeskog.still.bridge.ThreadSummary>? = null

    /** Shown by Still itself rather than handed to another app. */
    private fun isPdf(file: com.kongeskog.still.bridge.ChatAttachment) =
        file.contentType.equals("application/pdf", ignoreCase = true) || file.name.endsWith(".pdf", ignoreCase = true)

    /** A picture sent as a file rather than as a photo: shown like one. */
    private fun isPicture(file: com.kongeskog.still.bridge.ChatAttachment): Boolean {
        val type = file.contentType.lowercase()
        val name = file.name.lowercase()
        return type in PICTURE_TYPES || PICTURE_ENDINGS.any { name.endsWith(it) }
    }

    private fun isHtml(file: com.kongeskog.still.bridge.ChatAttachment) =
        file.contentType.equals("text/html", ignoreCase = true) ||
            file.name.endsWith(".html", ignoreCase = true) || file.name.endsWith(".htm", ignoreCase = true)

    /** The text of a sent HTML file, or null if it cannot be read or is too large to show. */
    private fun readHtml(client: SignalClient, file: com.kongeskog.still.bridge.ChatAttachment): String? {
        val path = file.path ?: return null
        val ephemeral = path.endsWith(".stla")
        val source = (if (ephemeral) client.materializeAttachmentTemp(path, file.name) else File(path)) ?: return null
        return try {
            if (source.length() > MAX_HTML_BYTES) null else source.readText()
        } catch (_: Exception) {
            null
        } finally {
            if (ephemeral) source.delete()
        }
    }

    /** Hands a downloaded file to whichever app can show it. */
    private fun viewAttachment(client: SignalClient, file: com.kongeskog.still.bridge.ChatAttachment) {
        val path = file.path ?: return
        lifecycleScope.launch {
            val ephemeral = path.endsWith(".stla")
            val target = if (ephemeral) {
                withContext(Dispatchers.IO) { client.materializeAttachmentTemp(path, file.name) }
            } else {
                File(path)
            }
            if (target != null) launchFileViewer(this@MainActivity, target, file.contentType, ephemeral)
        }
    }

    /**
     * Keeps a copy of downloaded photos and files in the shared Download folder, as Signal's "Save"
     * does, and says on screen whether it worked.
     */
    private fun saveAttachments(client: SignalClient, files: List<com.kongeskog.still.bridge.ChatAttachment>) {
        val saving = files.filter { it.path != null }
        if (saving.isEmpty()) return
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                saving.all { file ->
                    val path = file.path ?: return@all false
                    val ephemeral = path.endsWith(".stla")
                    val source = if (ephemeral) client.materializeAttachmentTemp(path, file.name) else File(path)
                    try {
                        source != null && saveToDownloads(this@MainActivity, source, savedName(file), file.contentType)
                    } finally {
                        if (ephemeral) source?.delete()
                    }
                }
            }
            showNotice(getString(if (saved) com.kongeskog.still.ui.R.string.file_saved else com.kongeskog.still.ui.R.string.file_not_saved))
        }
    }

    /** Photos often come without a name; they are kept under one with the right ending. */
    private fun savedName(file: com.kongeskog.still.bridge.ChatAttachment): String {
        if (file.name.isNotBlank()) return file.name
        val ending = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(file.contentType)?.let { ".$it" }.orEmpty()
        return "Signal-${System.currentTimeMillis()}$ending"
    }

    @Composable
    private fun Conversation(
        client: SignalClient, id: Long, settings: Settings,
        initialThread: com.kongeskog.still.bridge.ThreadSummary? = null,
        inCall: Boolean = false,
        activeCallRoomId: String? = null,
        replyTo: Long?, onReplyDone: () -> Unit, editing: Long?, onEditDone: () -> Unit,
        onBack: () -> Unit, onDetails: () -> Unit, onMessage: (Long) -> Unit, onPhoto: (String) -> Unit,
        /** A tap on a downloaded file: the file and the message it came with. */
        onFile: (com.kongeskog.still.bridge.ChatAttachment, Long) -> Unit,
        onLink: (String) -> Unit,
        onAttach: () -> Unit,
        onPollVotes: (Long) -> Unit,
        onOpenCallLink: (String) -> Unit,
        /** A view-once photo, ready to be seen: its file and its message. */
        onViewOnce: (String, Long) -> Unit,
        /** "Message" on a contact card: the contact Still knows with one of its numbers. */
        onChatWith: (Long) -> Unit,
    ) {
        // Start from what was last shown for this conversation: single e-ink frame on the way in,
        // on the way back from another screen, or when loading earlier messages.
        val thread by remember(id) { client.thread(id) }.collectAsState(lastThread[id] ?: initialThread)
        var limit by remember(id) { mutableStateOf(PAGE) }
        val loadedMessages by remember(id, limit) { client.messages(id, limit) }.collectAsState(lastMessages[id])
        thread?.let { lastThread[id] = it }
        loadedMessages?.let { lastMessages[id] = it }
        val typing by client.typing.collectAsState()
        val groupPeeks by client.groupCallPeeks.collectAsState()
        val group by remember(id) { client.groupInfo(id) }.collectAsState(null)
        val current = thread ?: return
        val messages = loadedMessages ?: return
        LaunchedEffect(id, current.isGroup) {
            if (current.isGroup) client.peekGroupCall(id)
        }
        val activeGroupCallCount = if (current.isGroup && !inCall) (groupPeeks[id]?.activeCount ?: 0) else 0
        // The first message not read yet when the conversation opened: a line goes above it and the
        // conversation opens there. Read once before marking it read, and kept while it stays open.
        var firstUnread by remember(id) { mutableStateOf<Long?>(null) }
        var unreadKnown by remember(id) { mutableStateOf(false) }
        LaunchedEffect(id) {
            val waiting = current.unread
            // Enough messages to reach the first unread one, within reason.
            if (waiting >= limit) limit = (waiting + 5).coerceAtMost(MAX_UNREAD_PAGE)
            val fresh = runCatching { client.messages(id, limit).first() }.getOrNull().orEmpty()
            firstUnread = fresh.firstOrNull { it.unread && !it.outgoing && !it.isEvent }?.id
            unreadKnown = true
        }
        // Opening a conversation with unread messages, or receiving into the open one, marks it read.
        val latestId = messages.lastOrNull()?.id
        val unread = current.unread
        LaunchedEffect(id, latestId, unread, unreadKnown) {
            if (unreadKnown && unread > 0) runCatching { client.markRead(id) }
        }
        // A voice note that played to its end is followed by the one right after it, if there is
        // one; one still to be fetched plays as soon as it is here.
        var voiceWaiting by remember(id) { mutableStateOf<Long?>(null) }
        DisposableEffect(id) {
            player.onFinished = { done ->
                val list = lastMessages[id].orEmpty()
                val at = list.indexOfFirst { m -> m.attachments.any { it.id == done } }
                val note = list.getOrNull(at + 1)?.takeIf { at >= 0 && !it.isEvent }
                    ?.attachments?.firstOrNull { it.kind == AttachmentKind.Voice }
                val path = note?.path
                when {
                    note == null -> Unit
                    path != null -> player.toggle(lifecycleScope, note.id, path, client::readAttachmentBytes)
                    else -> {
                        voiceWaiting = note.id
                        client.download(note.id)
                    }
                }
            }
            onDispose { player.onFinished = null }
        }
        LaunchedEffect(messages, voiceWaiting) {
            val waiting = voiceWaiting ?: return@LaunchedEffect
            val note = messages.firstNotNullOfOrNull { m -> m.attachments.firstOrNull { it.id == waiting } }
            val path = note?.path
            if (note == null) voiceWaiting = null
            else if (path != null) {
                voiceWaiting = null
                if (player.playing.value == null) player.toggle(lifecycleScope, note.id, path, client::readAttachmentBytes)
            }
        }
        // A view-once photo still downloading opens as soon as it is here.
        var viewOnceWaiting by remember(id) { mutableStateOf<Long?>(null) }
        LaunchedEffect(messages, viewOnceWaiting) {
            val waiting = viewOnceWaiting ?: return@LaunchedEffect
            val m = messages.firstOrNull { it.id == waiting }
            val path = m?.attachments?.firstOrNull { it.kind == AttachmentKind.Photo }?.path
            if (m == null || m.viewOnce != false) viewOnceWaiting = null
            else if (path != null) {
                viewOnceWaiting = null
                onViewOnce(path, waiting)
            }
        }
        // Who an "@" can mention; read again with each message, as a change of members comes as one.
        val mentionable by produceState(emptyList<String>(), id, current.isGroup, latestId) {
            value = if (current.isGroup) client.mentionNames(id) else emptyList()
        }
        // Voice notes on this phone are measured once, since their length does not come with them.
        val voiceNotes = messages.flatMap { m -> m.attachments.filter { it.kind == AttachmentKind.Voice && it.path != null } }
        LaunchedEffect(voiceNotes.map { it.id }) {
            voiceNotes.forEach { note -> player.measure(lifecycleScope, note.id, note.path!!, client::readAttachmentBytes) }
        }
        val voiceLengths = voiceNotes.map { player.lengths[it.id] }
        val label = when {
            id in typing -> getString(R.string.app_typing)
            current.expireTimer > 0 -> getString(R.string.signal_timer, duration(current.expireTimer))
            else -> "Signal"
        }
        ConversationScreen(
            title = current.title,
            label = label,
            messages = remember(messages, current.isGroup, voiceLengths, activeCallRoomId, firstUnread) {
                val burstWindowMs = 3 * 60_000L
                fun sameBurst(a: com.kongeskog.still.bridge.ChatMessage, b: com.kongeskog.still.bridge.ChatMessage): Boolean {
                    if (a.isEvent || b.isEvent) return false
                    if (a.outgoing != b.outgoing) return false
                    if (!a.outgoing) {
                        if (current.isGroup && (a.sender == null || a.sender != b.sender)) return false
                        if (!current.isGroup && a.sender != b.sender) return false
                    }
                    if (dayLabel(a.sentAt) != dayLabel(b.sentAt)) return false
                    val gap = b.sentAt - a.sentAt
                    return gap in 0L..burstWindowMs
                }
                val items = ArrayList<BubbleItem>(messages.size + 8)
                var day = ""
                for (i in messages.indices) {
                    val m = messages[i]
                    // A line with the date wherever the day changes.
                    val date = dayLabel(m.sentAt)
                    if (date != day) {
                        day = date
                        items += BubbleItem(-m.id, false, null, date, "", system = true)
                    }
                    if (m.isEvent) {
                        items += BubbleItem(m.id, false, null, if (current.isGroup) listOfNotNull(m.sender, m.body).joinToString(": ") else m.body, "", system = true)
                        continue
                    }
                    val groupedWithPrev = i > 0 && sameBurst(messages[i - 1], m)
                    val groupedWithNext = i + 1 < messages.size && sameBurst(m, messages[i + 1])
                    val failed = m.outgoing && m.status == MessageStatus.Failed
                    val showFooter = !groupedWithNext || failed || m.edited
                    val callLinkUrl = CallLinks.findInText(m.body)
                    val callLinkActive = callLinkUrl != null &&
                        activeCallRoomId != null &&
                        CallLinks.roomIdFromUrl(callLinkUrl) == activeCallRoomId
                    items += BubbleItem(
                        m.id, m.outgoing, m.sender, m.body,
                        footer = when {
                            failed -> getString(R.string.app_not_sent)
                            showFooter -> (if (m.edited) getString(R.string.app_edited) else "") + timeOfDay(m.sentAt) + if (m.outgoing) mark(m.status) else ""
                            else -> ""
                        },
                        failed = failed, quote = m.quote, reactions = m.reactions,
                        attachments = m.attachments.map {
                            val waiting = if (it.path == null) getString(R.string.tap_to_load) else ""
                            when (it.kind) {
                                AttachmentKind.Photo -> AttachmentItem(it.id, AttachmentType.Photo, it.path, getString(com.kongeskog.still.ui.R.string.photo) + waiting)
                                AttachmentKind.Voice -> AttachmentItem(it.id, AttachmentType.Voice, it.path, getString(com.kongeskog.still.ui.R.string.voice_note) + waiting, player.lengths[it.id])
                                AttachmentKind.File -> AttachmentItem(it.id, AttachmentType.File, it.path, it.name)
                            }
                        },
                        poll = m.poll?.let { p ->
                            PollUi(
                                p.options.map { PollOptionUi(it.text, it.votes, it.chosen) }, p.allowMultiple, p.ended,
                                canVote = !p.ended && m.status != MessageStatus.Sending && m.status != MessageStatus.Failed,
                            )
                        },
                        groupedWithPrev = groupedWithPrev,
                        groupedWithNext = groupedWithNext,
                        callLinkUrl = callLinkUrl,
                        callLinkActive = callLinkActive,
                        marks = m.styles.mapNotNull { span ->
                            val mark = when (span.style) {
                                TextStyle.Bold -> TextMark.Bold
                                TextStyle.Italic -> TextMark.Italic
                                TextStyle.Spoiler -> TextMark.Spoiler
                                TextStyle.Strikethrough -> TextMark.Strikethrough
                                TextStyle.Monospace -> TextMark.Monospace
                            }
                            MarkUi(span.start, span.start + span.length, mark).takeIf { span.length > 0 }
                        },
                        preview = m.preview?.let { PreviewUi(it.url, it.title, it.description, siteOf(it.url)) },
                        contacts = m.contacts.map { ContactCardUi(it.name, it.numbers, canMessage = it.contactId != null) },
                        viewOnce = when (m.viewOnce) {
                            null -> null
                            true -> ViewOnceUi.Viewed
                            false -> if (m.attachments.any { it.kind == AttachmentKind.Photo }) ViewOnceUi.Photo else ViewOnceUi.Video
                        },
                        quoteId = m.quoteId,
                        firstUnread = m.id == firstUnread,
                    )
                }
                items
            },
            editing = editing?.let { target -> messages.firstOrNull { it.id == target } }?.body,
            onCancelEdit = onEditDone,
            onLoadEarlier = if (messages.size >= limit) { { limit += PAGE } } else null,
            playing = player.playing.value,
            playedSeconds = player.position.intValue,
            voiceSpeed = player.speed.floatValue,
            onVoiceSpeed = ::nextVoiceSpeed,
            onAttachment = { attachmentId ->
                val file = messages.firstNotNullOfOrNull { m -> m.attachments.firstOrNull { it.id == attachmentId } }
                val path = file?.path
                when {
                    file == null -> Unit
                    path == null -> client.download(attachmentId)
                    file.kind == AttachmentKind.Photo -> onPhoto(path)
                    file.kind == AttachmentKind.Voice -> player.toggle(lifecycleScope, attachmentId, path, client::readAttachmentBytes)
                    else -> onFile(file, messages.first { m -> m.attachments.any { it.id == attachmentId } }.id)
                }
            },
            onAttach = onAttach,
            // Nothing goes to someone whose message request is open, not even a vote.
            onVote = if (current.request) { _, _ -> } else client::vote,
            onPollVotes = onPollVotes,
            onLink = onLink,
            draft = client.draft(id),
            onDraft = { client.setDraft(id, it) },
            mentionable = mentionable,
            recording = recorder.since.value?.let { RecordingUi(elapsed(it)) },
            onRecord = {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) recorder.start()
                else microphone.launch(Manifest.permission.RECORD_AUDIO)
            },
            onRecordCancel = recorder::cancel,
            onCall = if (!current.isSelf && !inCall) {
                {
                    withMicrophone {
                        ConnectionService.start(this)
                        if (current.isGroup) client.startGroupCall(id, ringIfEmpty = true)
                        else client.startCall(id)
                    }
                }
            } else null,
            activeGroupCallCount = activeGroupCallCount,
            onJoinGroupCall = if (current.isGroup && !inCall && activeGroupCallCount > 0) {
                { withMicrophone { client.joinGroupCall(id) } }
            } else null,
            onOpenCallLink = onOpenCallLink,
            onShowOnMap = { point -> showOnMap(point, onLink) },
            onRequest = if (current.request) {
                { choice ->
                    lifecycleScope.launch {
                        val answer = when (choice) {
                            RequestChoice.Accept -> RequestAnswer.Accept
                            RequestChoice.Block -> RequestAnswer.Block
                            RequestChoice.Delete -> RequestAnswer.Delete
                        }
                        val done = client.answerRequest(id, answer)
                        when {
                            // The request is still there to be answered, so this is said beside it.
                            !done -> showNotice(getString(R.string.app_not_sent), waits = false)
                            choice == RequestChoice.Block -> { showNotice(getString(com.kongeskog.still.ui.R.string.request_blocked)); onBack() }
                            choice == RequestChoice.Delete -> { showNotice(getString(com.kongeskog.still.ui.R.string.request_deleted)); onBack() }
                        }
                    }
                }
            } else null,
            groupBar = group?.let { g ->
                when {
                    !current.isGroup -> null
                    g.standing == GroupStanding.Invited -> GroupBar.Invited(g.invitedBy)
                    g.standing == GroupStanding.Requested -> GroupBar.Requested
                    g.standing == GroupStanding.Gone -> GroupBar.Gone
                    !g.canSend -> GroupBar.AdminsOnly
                    else -> null
                }
            },
            onGroupBar = { choice ->
                when (choice) {
                    GroupBarChoice.Accept -> client.acceptInvite(id)
                    GroupBarChoice.Decline -> { client.declineInvite(id); onBack() }
                    GroupBarChoice.CancelRequest -> client.cancelJoinRequest(id)
                }
            },
            onContactMessage = { messageId, index ->
                messages.firstOrNull { it.id == messageId }?.contacts?.getOrNull(index)?.contactId?.let(onChatWith)
            },
            onContactSave = { messageId, index ->
                messages.firstOrNull { it.id == messageId }?.contacts?.getOrNull(index)?.let(::addToPhoneBook)
            },
            onViewOnce = { messageId ->
                val photo = messages.firstOrNull { it.id == messageId }?.attachments?.firstOrNull { it.kind == AttachmentKind.Photo }
                val path = photo?.path
                when {
                    photo == null -> Unit
                    path != null -> onViewOnce(path, messageId)
                    else -> {
                        viewOnceWaiting = messageId
                        client.download(photo.id)
                    }
                }
            },
            conversationKey = id,
            onRecordSend = {
                recorder.finish()?.let { file -> client.enqueueFile(id, file.path, "audio/aac", null, voiceNote = true) }
            },
            showSenders = current.isGroup,
            largeText = settings.largeText,
            enterSends = settings.enterSends,
            replyingTo = replyTo?.let { target -> messages.firstOrNull { it.id == target } }?.let { "${it.sender ?: getString(com.kongeskog.still.bridge.R.string.label_you)}: ${messagePreview(it)}" },
            onCancelReply = onReplyDone,
            onBack = onBack,
            onDetails = onDetails,
            onMessage = onMessage,
            onRetry = { messageId -> client.retry(messageId, id) },
            onTyping = { started -> client.typing(id, started) },
            onSend = { text ->
                if (editing != null) client.edit(editing, text) else client.enqueueText(id, text, replyTo)
                onReplyDone()
                onEditDone()
            },
        )
    }

    /** Minutes and seconds since [start], re-read once a second while a recording runs. */
    @Composable
    private fun elapsed(start: Long): String {
        val now by produceState(System.currentTimeMillis(), start) {
            while (true) {
                delay(1000)
                value = System.currentTimeMillis()
            }
        }
        val seconds = ((now - start) / 1000).coerceAtLeast(0)
        return "%d:%02d".format(seconds / 60, seconds % 60)
    }

    /** Inside a conversation the date lines carry the day, so each message shows only its time. */
    private fun timeOfDay(time: Long): String = android.text.format.DateFormat.getTimeFormat(this).format(Date(time))

    private fun dayLabel(time: Long): String = when {
        DateUtils.isToday(time) -> getString(R.string.app_today)
        DateUtils.isToday(time + DateUtils.DAY_IN_MILLIS) -> getString(R.string.app_yesterday)
        else -> SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(time))
    }

    private fun mark(status: MessageStatus) = when (status) {
        MessageStatus.Sending -> " ·"
        MessageStatus.Sent -> " ✓"
        MessageStatus.Delivered, MessageStatus.Read -> " ✓✓"
        MessageStatus.Failed -> ""
    }

    @Composable
    private fun MessagePage(
        client: SignalClient, nav: Nav.Message, settings: Settings, onBack: () -> Unit, onReply: () -> Unit, onEdit: () -> Unit,
        onReactions: () -> Unit, onInfo: () -> Unit, onForward: () -> Unit,
        /** The conversation is a message request: nothing may be sent to it yet. */
        request: Boolean = false,
    ) {
        var loaded by remember(nav.message) { mutableStateOf(false) }
        var message by remember(nav.message) { mutableStateOf<com.kongeskog.still.bridge.ChatMessage?>(null) }
        LaunchedEffect(nav.message) {
            client.message(nav.message).collect {
                message = it
                loaded = true
            }
        }
        val current = message
        // Deleted while open, or not loaded yet: nothing to act on.
        if (current == null) {
            if (loaded) LaunchedEffect(Unit) { onBack() }
            return
        }
        val status = when (current.status) {
            MessageStatus.Sending -> getString(R.string.app_sending)
            MessageStatus.Sent -> getString(R.string.app_sent)
            MessageStatus.Delivered -> getString(R.string.app_delivered)
            MessageStatus.Read -> getString(R.string.app_read)
            MessageStatus.Failed -> getString(R.string.app_not_sent)
        }
        MessageScreen(
            MessageActionsUi(
                body = messagePreview(current), sent = fullTime(current.sentAt), status = status.takeIf { current.outgoing },
                own = current.outgoing && current.status != MessageStatus.Failed,
                canWrite = !request,
                // Signal accepts edits for a day after sending.
                canEdit = current.outgoing && current.body.isNotEmpty() && current.attachments.isEmpty() && current.poll == null && current.status != MessageStatus.Failed &&
                    System.currentTimeMillis() - current.sentAt < DateUtils.DAY_IN_MILLIS,
                canCopy = current.body.isNotEmpty(),
                canEndPoll = current.outgoing && current.poll?.ended == false && current.status != MessageStatus.Sending && current.status != MessageStatus.Failed,
                canSave = current.attachments.any { it.path != null && it.kind != AttachmentKind.Voice },
                canOpenWith = current.attachments.any { it.path != null && it.kind == AttachmentKind.File },
                reactions = current.reactions?.takeIf { it.isNotBlank() },
                canForward = canForward(current),
            ),
            onBack = onBack,
            onReactions = onReactions,
            onInfo = onInfo,
            onForward = onForward,
            onReact = { emoji -> client.react(current.id, emoji); onBack() },
            onReply = onReply,
            onEdit = onEdit,
            onCopy = {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(getString(R.string.app_message), current.body))
                onBack()
            },
            onDeleteForMe = { client.deleteForMe(current.id); onBack() },
            onDeleteForEveryone = { client.deleteForEveryone(current.id); onBack() },
            onEndPoll = { client.endPoll(current.id); onBack() },
            onSave = {
                saveAttachments(client, current.attachments.filter { it.kind != AttachmentKind.Voice })
                onBack()
            },
            onOpenWith = {
                current.attachments.firstOrNull { it.path != null && it.kind == AttachmentKind.File }?.let { viewAttachment(client, it) }
                onBack()
            },
        )
    }

    /** When a message was sent, received and edited, and who got and read it; follows receipts while open. */
    @Composable
    private fun MessageInfoPage(client: SignalClient, messageId: Long, onBack: () -> Unit) {
        var loaded by remember(messageId) { mutableStateOf(false) }
        val info by produceState<com.kongeskog.still.bridge.MessageInfo?>(null, messageId) {
            client.messageInfo(messageId).collect { value = it; loaded = true }
        }
        val current = info
        if (current == null) {
            if (loaded) LaunchedEffect(Unit) { onBack() }
            return
        }
        val times = buildList {
            add(getString(UiR.string.info_sent) to fullTime(current.sentAt))
            if (!current.outgoing) add(getString(UiR.string.info_received) to fullTime(current.receivedAt))
            current.editedAt?.let { add(getString(UiR.string.info_edited) to fullTime(it)) }
        }
        val recipients = if (!current.outgoing) emptyList() else current.recipients.map { r ->
            val readAt = r.readAt
            val deliveredAt = r.deliveredAt
            r.name to when {
                readAt != null -> getString(UiR.string.info_read_at, fullTime(readAt))
                deliveredAt != null -> getString(UiR.string.info_delivered_at, fullTime(deliveredAt))
                else -> getString(UiR.string.info_not_delivered)
            }
        }
        val ui = MessageInfoUi(times, recipients)
        MessageInfoScreen(ui, onBack)
    }

    /** Text or a file that can be sent on: not a poll, a view-once message or a line of news. */
    private fun canForward(m: com.kongeskog.still.bridge.ChatMessage): Boolean =
        !m.isEvent && m.poll == null && m.viewOnce == null && m.status != MessageStatus.Failed &&
            (m.body.isNotBlank() || m.attachments.any { it.path != null })

    /** Opens a place in a map app on the phone; without one, the map on the web inside Still. */
    private fun showOnMap(point: GeoPoint, onLink: (String) -> Unit) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(geoUri(point)))
        runCatching { startActivity(intent) }.onFailure { onLink(locationLink(point)) }
    }

    /**
     * Finds this phone's place. The first fix can be sent at once; better ones replace it as they
     * come, until one is good to a few metres or two minutes have passed.
     */
    @Composable
    private fun LocationPage(onBack: () -> Unit, onSend: (GeoPoint) -> Unit) {
        var attempt by remember { mutableIntStateOf(0) }
        var asked by remember { mutableStateOf(false) }
        var state by remember { mutableStateOf<LocationUi>(LocationUi.Searching(0)) }
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { attempt++ }
        LaunchedEffect(attempt) {
            val allowed = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                .any { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
            if (!allowed) {
                if (asked) {
                    state = LocationUi.Denied
                    asked = false
                } else {
                    asked = true
                    permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }
                return@LaunchedEffect
            }
            val manager = getSystemService(LocationManager::class.java)
            if (manager == null || !manager.isLocationEnabled) {
                state = LocationUi.Off
                return@LaunchedEffect
            }
            state = LocationUi.Searching(0)
            var best: android.location.Location? = null
            fun show(fix: android.location.Location, refining: Boolean) {
                state = LocationUi.Found(
                    GeoPoint(fix.latitude, fix.longitude),
                    if (fix.hasAccuracy()) fix.accuracy.roundToInt() else null,
                    refining,
                )
            }
            withTimeoutOrNull(LOCATION_SEARCH_MS) {
                val ticker = launch {
                    var seconds = 0
                    while (best == null) {
                        delay(1000)
                        seconds++
                        if (best == null) state = LocationUi.Searching(seconds)
                    }
                }
                try {
                    locationFixes(manager).first { fix ->
                        val previous = best
                        // Only a clearly better fix redraws the screen.
                        if (previous == null || (fix.hasAccuracy() && fix.accuracy < previous.accuracy * 0.8f)) {
                            best = fix
                            show(fix, refining = true)
                        }
                        fix.hasAccuracy() && fix.accuracy <= GOOD_FIX_METRES
                    }
                } finally {
                    ticker.cancel()
                }
            }
            state = best?.let { LocationUi.Found(GeoPoint(it.latitude, it.longitude), if (it.hasAccuracy()) it.accuracy.roundToInt() else null) }
                ?: LocationUi.NotFound
        }
        LocationScreen(
            state, onBack = onBack, onSend = onSend,
            onRetry = { attempt++ },
            onSettings = { runCatching { startActivity(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) } },
        )
    }

    /** Fixes from every location source the phone has turned on, as they come. */
    @android.annotation.SuppressLint("MissingPermission")
    private fun locationFixes(manager: LocationManager) = callbackFlow {
        // A fix from the last two minutes is a good start.
        manager.getProviders(true).mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .filter { android.os.SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < 120_000_000_000L }
            .minByOrNull { if (it.hasAccuracy()) it.accuracy else Float.MAX_VALUE }
            ?.let { trySend(it) }
        val listener = LocationListener { trySend(it) }
        manager.getProviders(true).filter { it != LocationManager.PASSIVE_PROVIDER }.forEach { provider ->
            runCatching { manager.requestLocationUpdates(provider, 1000L, 0f, listener, android.os.Looper.getMainLooper()) }
        }
        awaitClose { manager.removeUpdates(listener) }
    }

    /** Opens the phone book with a new contact filled in from a contact card. */
    private fun addToPhoneBook(card: com.kongeskog.still.bridge.SharedContact) {
        val intent = Intent(ContactsContract.Intents.Insert.ACTION).apply {
            type = ContactsContract.RawContacts.CONTENT_TYPE
            putExtra(ContactsContract.Intents.Insert.NAME, card.name)
            card.numbers.getOrNull(0)?.let { putExtra(ContactsContract.Intents.Insert.PHONE, it) }
            card.numbers.getOrNull(1)?.let { putExtra(ContactsContract.Intents.Insert.SECONDARY_PHONE, it) }
            card.numbers.getOrNull(2)?.let { putExtra(ContactsContract.Intents.Insert.TERTIARY_PHONE, it) }
        }
        runCatching { startActivity(intent) }.onFailure { Log.w("Still", "No phone book to add a contact to") }
    }

    /** The site a link is on, without "www.": what a link preview names below its text. */
    private fun siteOf(url: String): String =
        runCatching { Uri.parse(url).host }.getOrNull()?.removePrefix("www.") ?: url

    /** Who voted for what in one poll; follows new votes while open. */
    @Composable
    private fun PollVotesPage(client: SignalClient, messageId: Long, onBack: () -> Unit) {
        var loaded by remember(messageId) { mutableStateOf(false) }
        val message by produceState<com.kongeskog.still.bridge.ChatMessage?>(null, messageId) {
            client.message(messageId).collect { value = it; loaded = true }
        }
        val voters by remember(messageId) { client.pollVoters(messageId) }.collectAsState(emptyList())
        val current = message
        val poll = current?.poll
        // Deleted while open: nothing left to show.
        if (current == null || poll == null) {
            if (loaded) LaunchedEffect(Unit) { onBack() }
            return
        }
        val most = poll.options.maxOfOrNull { it.votes } ?: 0
        PollVotesScreen(
            PollVotesUi(
                question = current.body,
                ended = poll.ended,
                options = poll.options.mapIndexed { i, option ->
                    PollVotesOption(option.text, voters.getOrNull(i).orEmpty(), leading = most > 0 && option.votes == most)
                },
                canEnd = current.outgoing && !poll.ended && current.status != MessageStatus.Sending && current.status != MessageStatus.Failed,
            ),
            onBack = onBack,
            onEnd = { client.endPoll(current.id) },
        )
    }

    @Composable
    private fun DetailsPage(client: SignalClient, id: Long, onBack: () -> Unit, onTimer: () -> Unit, onRename: () -> Unit, onMember: (Long, String) -> Unit, onCleared: () -> Unit,
        onSafetyNumber: () -> Unit, onAddMember: () -> Unit,
        onDescription: () -> Unit, onGroupLink: () -> Unit, onPending: () -> Unit,
    ) {
        val thread by remember(id) { client.thread(id) }.collectAsState(null)
        val group by remember(id) { client.groupInfo(id) }.collectAsState(null)
        val settings by client.settings.collectAsState()
        var members by remember(id) { mutableStateOf(emptyList<ContactItem>()) }
        // Members are read again when the group changes, as after making someone admin.
        LaunchedEffect(id, group) { members = client.groupMembers(id).map { ContactItem(it.id, it.name, null) } }
        // Requests to join reach Still only when the group is read, so it is read on opening.
        LaunchedEffect(id) { if (thread?.isGroup != false) client.refreshGroup(id) }
        // Turned off and on again, messages stay as long as before.
        var lastTimer by remember(id) { mutableIntStateOf(TIMER_DEFAULT) }
        val current = thread ?: return
        val info = group
        DetailsScreen(
            DetailsUi(
                title = current.title,
                label = if (current.isGroup) getString(R.string.group_members, members.size) else "Signal",
                isGroup = current.isGroup,
                timer = current.expireTimer.takeIf { it > 0 }?.let(::duration),
                canEdit = !current.isGroup || current.canEdit,
                muted = current.muted, pinned = current.pinned, blocked = current.blocked, archived = current.archived,
                canLeave = current.isGroup && members.isNotEmpty() && info?.standing != GroupStanding.Gone,
                members = members,
                description = info?.description,
                admin = info?.admin == true,
                canAdd = info?.canAdd ?: current.canEdit,
                announcementsOnly = info?.announcementsOnly == true,
                linkOn = info?.link != null,
                pending = info?.let { it.requests.size + it.invited.size } ?: 0,
                admins = info?.admins.orEmpty(),
            ),
            onBack = onBack, onTimer = onTimer, onRename = onRename,
            onTimerOn = { on ->
                if (!on) lastTimer = current.expireTimer
                client.setTimer(id, if (on) lastTimer else 0)
            },
            onMember = { memberId -> onMember(memberId, members.firstOrNull { it.id == memberId }?.name.orEmpty()) },
            onPin = { client.setPinned(id, it) },
            onBlock = { client.setBlocked(id, it) },
            onArchive = { client.setArchived(id, it) },
            onSafetyNumber = onSafetyNumber, onAddMember = onAddMember,
            onLeave = { client.leaveGroup(id); onBack() },
            onDescription = onDescription,
            onAnnouncementsOnly = { client.setAnnouncementsOnly(id, it) },
            onGroupLink = onGroupLink,
            onPending = onPending,
            onMute = { client.setMuted(id, it) },
            onDelete = { client.clearConversation(id); onCleared() },
        )
    }

    @Composable
    private fun NotificationPages(
        client: SignalClient, page: NotifyPage, kind: NotifyKind, settings: Settings, onBack: () -> Unit, onOpen: (NotifyPage, NotifyKind) -> Unit,
    ) {
        // The enums of the screens and of the bridge have the same entries in the same order.
        fun alertKind(k: NotifyKind) = AlertKind.entries[k.ordinal]
        var alerts by remember { mutableStateOf(NotifyKind.entries.associateWith { Alerts.current(this, alertKind(it)) }) }
        var trying by remember { mutableStateOf<Alerts.Handle?>(null) }
        // What is tried out ends with the page.
        DisposableEffect(page, kind) { onDispose { trying?.stop(); trying = null } }
        val sounds by produceState(emptyList<RingtoneOption>(), page, kind) {
            value = if (page != NotifyPage.Sound) emptyList() else withContext(Dispatchers.IO) {
                Alerts.builtIn(this@MainActivity, alertKind(kind)).map { RingtoneOption(it.title, it.uri) }
            }
        }
        fun change(k: NotifyKind, attempt: (AlertKind) -> Alerts.Handle, to: Alert.() -> Alert) {
            val next = alerts.getValue(k).to()
            Alerts.save(this, alertKind(k), next)
            alerts = alerts + (k to next)
            trying?.stop()
            trying = attempt(alertKind(k))
        }
        val actions = object : NotifyActions {
            override fun turn(kind: NotifyKind, on: Boolean) = client.update { it.withNotifies(alertKind(kind), on) }
            override fun content(kind: NotifyKind, content: ContentUi) = client.update { it.withShows(alertKind(kind), Preview.entries[content.ordinal]) }
            override fun sound(kind: NotifyKind, sound: SoundUi) = change(kind, { Alerts.trySound(this@MainActivity, it) }) {
                val uri = sound.uri
                copy(sound = if (sound.silent) AlertSound.Silent else if (uri == null) AlertSound.Default else AlertSound.BuiltIn(uri, sound.title))
            }
            override fun strength(kind: NotifyKind, strength: StrengthUi) =
                change(kind, { Alerts.tryVibration(this@MainActivity, it) }) { copy(strength = VibrationStrength.entries[strength.ordinal]) }
            override fun pattern(kind: NotifyKind, pattern: PatternUi) =
                change(kind, { Alerts.tryVibration(this@MainActivity, it) }) { copy(pattern = VibrationPattern.entries[pattern.ordinal]) }
        }
        val state = NotifyKind.entries.associateWith { k ->
            val alert = alerts.getValue(k)
            NotifyUi(
                on = settings.notifies(alertKind(k)),
                sound = when (val s = alert.sound) {
                    AlertSound.Default -> SoundUi()
                    AlertSound.Silent -> SoundUi(silent = true)
                    is AlertSound.BuiltIn -> SoundUi(s.title, s.uri)
                },
                strength = StrengthUi.entries[alert.strength.ordinal],
                pattern = PatternUi.entries[alert.pattern.ordinal],
                content = ContentUi.entries[settings.shows(alertKind(k)).ordinal],
            )
        }
        NotificationScreen(page, kind, state, sounds, actions, onBack, onOpen)
    }

    @Composable
    private fun SettingsPages(
        client: SignalClient, page: SettingsPage, settings: Settings,
        onBack: () -> Unit, onOpen: (SettingsPage) -> Unit, onChecks: () -> Unit, onRelink: () -> Unit, onMakeMain: () -> Unit,
        onScan: () -> Unit, devicesVersion: Int, linkOutcome: String?,
        onProfile: () -> Unit = {},
        onNotifications: () -> Unit = {},
        onCallLinks: () -> Unit = {},
        onBackups: () -> Unit = {},
        onTasks: () -> Unit = {},
    ) {
        val account by client.account.collectAsState()
        val tasksChanged by com.kongeskog.still.bridge.Tasks.changed.collectAsState()
        val tasksOn = remember(tasksChanged) { com.kongeskog.still.bridge.Tasks.config(this@MainActivity).enabled }
        val connection by client.connection.collectAsState()
        val scope = rememberCoroutineScope()
        var devices by remember { mutableStateOf<List<DeviceRow>?>(null) }
        var deviceStatus by remember { mutableStateOf<String?>(null) }
        var deviceBusy by remember { mutableStateOf(false) }
        var devicesRefreshing by remember { mutableStateOf(false) }
        var devicesUpdatedAt by remember { mutableStateOf<String?>(null) }

        fun refreshDevices() {
            if (devicesRefreshing) return
            scope.launch {
                devicesRefreshing = true
                try {
                    val fetched = client.linkedDevices()?.map {
                        DeviceRow(it.id, it.name, android.text.format.DateFormat.getMediumDateFormat(this@MainActivity).format(Date(it.lastSeen)))
                    }
                    devices = fetched
                    if (fetched != null) {
                        devicesUpdatedAt = timeOfDay(System.currentTimeMillis())
                    }
                } finally {
                    devicesRefreshing = false
                }
            }
        }

        LaunchedEffect(page, devicesVersion, account?.deviceId) {
            if (page == SettingsPage.Devices) {
                linkOutcome?.let { deviceStatus = it }
                refreshDevices()
            } else if (page == SettingsPage.Account && account?.deviceId == 1) {
                refreshDevices()
            }
        }

        val actions = object : SettingsActions {
            override fun readReceipts(on: Boolean) = client.update { it.copy(readReceipts = on) }
            override fun typingIndicators(on: Boolean) = client.update { it.copy(typingIndicators = on) }
            override fun enterSends(on: Boolean) = client.update { it.copy(enterSends = on) }
            override fun largeText(on: Boolean) = client.update { it.copy(largeText = on) }
            override fun blockUnknown(on: Boolean) = client.update { it.copy(blockUnknown = on) }
            override fun volumeKeys(keys: VolumeKeys) = setVolumeKeys(keys)
            override fun unreadButton(on: Boolean) = keepUnread(UNREAD_BUTTON, unreadButton, on)
            override fun unreadByScrolling(on: Boolean) = keepUnread(UNREAD_BY_SCROLLING, unreadByScrolling, on)
            override fun accessibilitySettings() {
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }
            override fun checks() = onChecks()
            override fun transferHistory() = onRelink()
            override fun makeMain() = onMakeMain()
            override fun scanDevice() = onScan()
            override fun refreshDevices() = refreshDevices()
            override fun profile() = onProfile()
            override fun notifications() = onNotifications()
            override fun callLinks() = onCallLinks()
            override fun backups() = onBackups()
            override fun tasks() = onTasks()
            override fun removeDevice(id: Int) {
                if (deviceBusy) return
                scope.launch {
                    deviceBusy = true
                    deviceStatus = if (client.removeLinkedDevice(id)) getString(R.string.app_device_removed) else getString(R.string.app_could_not_remove_the_device)
                    deviceBusy = false
                    refreshDevices()
                }
            }
        }
        val versionName = remember { packageManager.getPackageInfo(packageName, 0).versionName ?: "" }
        SettingsScreen(
            page,
            SettingsUi(
                number = account?.number ?: getString(R.string.app_unknown),
                device = if (account?.deviceId == 1) getString(R.string.app_main_device) else getString(R.string.linked_device_n, account?.deviceId ?: 0),
                connection = client.connectionText(connection),
                isMain = account?.deviceId == 1,
                signedOut = connection == "Signed out by Signal. Link again.",
                updateDue = client.updateDue, librariesUpdated = client.librariesUpdated,
                devices = devices, deviceStatus = deviceStatus, deviceBusy = deviceBusy,
                devicesRefreshing = devicesRefreshing, devicesUpdatedAt = devicesUpdatedAt,
                version = versionName,
                readReceipts = settings.readReceipts, typingIndicators = settings.typingIndicators,
                blockUnknown = settings.blockUnknown,
                tasks = tasksOn,
                enterSends = settings.enterSends, largeText = settings.largeText,
                volumeKeys = volumeKeys.value,
                unreadButton = unreadButton.value, unreadByScrolling = unreadByScrolling.value,
                keyCatchers = if (page == SettingsPage.PageKeys || page == SettingsPage.PageKeysHelp) keyCatchers() else emptyList(),
            ),
            actions, onBack, onOpen,
        )
    }

    private fun messagePreview(m: com.kongeskog.still.bridge.ChatMessage): String =
        m.body.ifEmpty {
            val att = m.attachments.firstOrNull()
            when (att?.kind) {
                AttachmentKind.Photo -> getString(com.kongeskog.still.ui.R.string.photo)
                AttachmentKind.Voice -> getString(com.kongeskog.still.ui.R.string.voice_note)
                AttachmentKind.File -> att.name.ifBlank { getString(com.kongeskog.still.ui.R.string.file) }
                null -> ""
            }
        }

    private fun duration(seconds: Int): String = when {
        seconds == 0 -> getString(R.string.app_off)
        seconds % 604800 == 0 -> getString(com.kongeskog.still.bridge.R.string.label_weeks, "${seconds / 604800}")
        seconds % 86400 == 0 -> getString(com.kongeskog.still.bridge.R.string.label_days, "${seconds / 86400}")
        seconds % 3600 == 0 -> getString(com.kongeskog.still.bridge.R.string.label_hours, "${seconds / 3600}")
        seconds % 60 == 0 -> getString(com.kongeskog.still.bridge.R.string.label_minutes, "${seconds / 60}")
        else -> getString(com.kongeskog.still.bridge.R.string.label_seconds, "$seconds")
    }

    private fun fullTime(time: Long): String =
        SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(time)) + ", " + android.text.format.DateFormat.getTimeFormat(this).format(Date(time))

    /**
     * Tears down the running connection and relaunches Still on a clean activity stack so
     * a newly linked or promoted device starts with a fresh Rust core, RingRTC manager, and service.
     */
    private suspend fun restart(client: SignalClient) {
        stopService(Intent(this, ConnectionService::class.java))
        withContext(Dispatchers.IO) { client.shutdown() }
        startActivity(Intent.makeRestartActivityTask(componentName))
    }

    /** Time of day for today, in the system's 12- or 24-hour style; otherwise day and month. */
    private fun shortTime(time: Long): String =
        if (DateUtils.isToday(time)) android.text.format.DateFormat.getTimeFormat(this).format(Date(time))
        else SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(time))

    @Composable
    private fun Linking(client: SignalClient, relink: Boolean = false, onBack: () -> Unit, onLinked: (() -> Unit)? = null) {
        var armed by remember { mutableStateOf(!relink) }
        // Linking belongs to the client, not this screen, so Back does not cancel it.
        LaunchedEffect(Unit) {
            if (relink) {
                client.restartLinking()
                armed = true
            } else {
                client.startLinking()
            }
        }
        val link by client.linkState.collectAsState()
        if (armed && onLinked != null && link == LinkState.Linked) LaunchedEffect(Unit) { onLinked() }
        val state = when (val it = link) {
            null, LinkState.Connecting -> LinkUi.Connecting
            is LinkState.ShowCode -> LinkUi.Code(it.url)
            LinkState.Registering, LinkState.Linked -> if (armed) LinkUi.Registering else LinkUi.Connecting
            is LinkState.Failed -> LinkUi.Failed(it.reason)
        }
        BackHandler(onBack = onBack)
        LinkScreen(state, onBack, onRetry = { client.restartLinking() })
    }

    @Composable
    private fun Checks(onBack: () -> Unit) {
        val lines = remember { mutableStateListOf<CheckLine>() }
        var running by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        BackHandler(onBack = onBack)
        SpikeScreen(lines, running, onBack) {
            lines.clear()
            running = true
            scope.launch {
                withContext(Dispatchers.IO) {
                    Spike.run(applicationContext) { step -> runOnUiThread { lines += CheckLine(step.name, step.ok, step.detail) } }
                }
                running = false
            }
        }
    }
}

/** Disables Material ripple animations globally so taps snap cleanly on e-ink in a single frame. */
private object NoIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = object : Modifier.Node() {}
    override fun hashCode(): Int = -1
    override fun equals(other: Any?): Boolean = other === this
}
