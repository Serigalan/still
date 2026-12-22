package com.kongeskog.still.ui

import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.ActionRow
import com.serigalan.kompakt.kit.ButtonSize
import com.serigalan.kompakt.kit.CheckRow
import com.serigalan.kompakt.kit.ChoiceRow
import com.serigalan.kompakt.kit.ConversationRow
import com.serigalan.kompakt.kit.EmptyState
import com.serigalan.kompakt.kit.EntryRow
import com.serigalan.kompakt.kit.Glyphs
import com.serigalan.kompakt.kit.Header
import com.serigalan.kompakt.kit.HeaderAction
import com.serigalan.kompakt.kit.InputField
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.ListRow
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.PagedRows
import com.serigalan.kompakt.kit.Paper
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.RemovableRow
import com.serigalan.kompakt.kit.SearchHeader
import com.serigalan.kompakt.kit.SearchPill
import com.serigalan.kompakt.kit.SecondaryButton
import com.serigalan.kompakt.kit.SectionHeading
import com.serigalan.kompakt.kit.SwitchRow
import com.serigalan.kompakt.kit.VolumeKeys
import com.serigalan.kompakt.kit.backAction
import com.serigalan.kompakt.kit.pagedItem
import com.serigalan.kompakt.kit.rememberPagedState

data class ContactItem(val id: Long, val name: String, val number: String?)

/** What can be started from the conversation list: a conversation, a group or a call link; and the call links there are. */
@Composable
fun CreateScreen(
    onBack: () -> Unit, onContacts: () -> Unit, onFind: (FindMode) -> Unit, onNewGroup: () -> Unit,
    onCallLink: () -> Unit, onCallLinks: () -> Unit,
) {
    Screen(stringResource(R.string.create), onBack) {
        PagedList(rememberPagedState(), inset = false) {
            MenuRow(stringResource(R.string.search_contacts), onContacts)
            MenuRow(stringResource(R.string.find_by_username), { onFind(FindMode.Username) })
            MenuRow(stringResource(R.string.find_by_phone_number), { onFind(FindMode.PhoneNumber) })
            MenuRow(stringResource(R.string.new_group), onNewGroup)
            MenuRow(stringResource(R.string.new_call_link), onCallLink)
            MenuRow(stringResource(R.string.call_links), onCallLinks)
        }
    }
}

/** People to pick one from, narrowed as a name is typed. */
@Composable
fun ContactsScreen(
    contacts: List<ContactItem>, onBack: () -> Unit,
    /** What the contact is picked for, with the search field below; without it the field is in the header. */
    title: String? = null,
    /** Set where a phone number or username that was typed can be looked up on Signal, as in Signal's "Find by". */
    onFind: ((FindMode, String) -> Unit)? = null,
    onOpen: (Long) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val typed = query.trim()
    val digits = typed.filter(Char::isDigit).trimStart('0')
    val shown = if (typed.isEmpty()) contacts else contacts.filter { c ->
        c.name.contains(typed, ignoreCase = true) ||
            (looksLikePhoneNumber(typed) && c.number?.filter(Char::isDigit)?.contains(digits) == true)
    }
    val hint = stringResource(R.string.search_name_or_number)
    Column(Modifier.fillMaxSize().background(Paper)) {
        if (title == null) {
            SearchHeader(query, { query = it }, hint, onBack)
        } else {
            Header(title, left = backAction(onBack))
            SearchPill(query, { query = it }, hint, Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
        }
        EntryList(
            buildList {
                shown.forEach { contact -> add(Entry(contact.id) { EntryRow(contact.name, contact.number, onClick = { onOpen(contact.id) }) }) }
                // What was typed, if it can be a number or a username, after the contacts it matches.
                fun find(mode: FindMode, label: Int) = add(Entry(mode) { MenuRow(stringResource(label), { onFind?.invoke(mode, typed) }, typed) })
                if (onFind != null && looksLikePhoneNumber(typed)) find(FindMode.PhoneNumber, R.string.find_by_phone_number)
                if (onFind != null && looksLikeUsername(typed)) find(FindMode.Username, R.string.find_by_username)
            },
            typed, Modifier.weight(1f),
        )
    }
}

/** Names a new group and picks who is in it. */
@Composable
fun NewGroupScreen(contacts: List<ContactItem>, busy: Boolean, onBack: () -> Unit, onCreate: (String, List<Long>) -> Unit) {
    var name by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf(emptySet<Long>()) }
    Screen(stringResource(R.string.new_group), onBack) {
        InputField(stringResource(R.string.group_name), name, { name = it.take(32) }, capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done)
        PagedRows(contacts.size, Modifier.weight(1f), rowHeight = 60.dp, key = { contacts[it].id }) { i ->
            val contact = contacts[i]
            CheckRow(contact.name, contact.id in picked, { picked = if (it) picked + contact.id else picked - contact.id })
        }
        PrimaryButton(
            stringResource(if (busy) R.string.creating else R.string.create), { onCreate(name.trim(), picked.toList()) },
            Modifier.fillMaxWidth().padding(16.dp, 8.dp), enabled = !busy && name.isNotBlank() && picked.isNotEmpty(),
        )
    }
}

data class DetailsUi(
    val title: String, val label: String?, val isGroup: Boolean, val timer: String,
    /** False in a group whose settings only its admins may change, when this account is not one. */
    val canEdit: Boolean,
    val muted: Boolean,
    val pinned: Boolean = false,
    val blocked: Boolean = false,
    val archived: Boolean = false,
    /** A group we are still in. */
    val canLeave: Boolean = false,
    val members: List<ContactItem>,
    /** A group's description; null when it has none. */
    val description: String? = null,
    /** This account is an admin of the group. */
    val admin: Boolean = false,
    /** This account may add people to the group. */
    val canAdd: Boolean = false,
    val announcementsOnly: Boolean = false,
    /** The group link is on. */
    val linkOn: Boolean = false,
    /** People asking to join plus people invited. */
    val pending: Int = 0,
    /** Members who are admins. */
    val admins: Set<Long> = emptySet(),
)

/** A conversation's details: its timer and, for a group, who is in it. */
@Composable
fun DetailsScreen(
    state: DetailsUi, onBack: () -> Unit, onTimer: () -> Unit, onRename: () -> Unit, onMute: (Boolean) -> Unit,
    onDelete: () -> Unit, onMember: (Long) -> Unit,
    onPin: (Boolean) -> Unit = {}, onBlock: (Boolean) -> Unit = {}, onSafetyNumber: () -> Unit = {},
    onAddMember: () -> Unit = {}, onLeave: () -> Unit = {}, onArchive: (Boolean) -> Unit = {},
    onSendFile: () -> Unit = {},
    onDescription: () -> Unit = {}, onAnnouncementsOnly: (Boolean) -> Unit = {}, onGroupLink: () -> Unit = {},
    onPending: () -> Unit = {},
) {
    val ask = rememberAsk()
    val leaveTitle = stringResource(R.string.ask_leave_group)
    val leave = stringResource(R.string.leave)
    val deleteTitle = stringResource(R.string.ask_delete_conversation)
    val delete = stringResource(R.string.delete)
    Screen(state.title, onBack, state.label) {
        PagedList(rememberPagedState(), inset = false) {
            MenuRow(stringResource(R.string.send_file), onSendFile)
            if (state.isGroup && state.canEdit) MenuRow(stringResource(R.string.group_name), onRename, state.title)
            if (state.isGroup && (state.canEdit || state.description != null)) {
                MenuRow(stringResource(R.string.group_description), onDescription, state.description ?: stringResource(R.string.add_group_description))
            }
            if (state.canEdit) MenuRow(stringResource(R.string.disappearing_messages), onTimer, state.timer)
            else EntryRow(stringResource(R.string.disappearing_messages), state.timer)
            SwitchRow(stringResource(R.string.mute), state.muted, onMute)
            SwitchRow(stringResource(R.string.pin), state.pinned, onPin)
            SwitchRow(stringResource(R.string.archive), state.archived, onArchive)
            SwitchRow(stringResource(R.string.block), state.blocked, onBlock)
            if (!state.isGroup) MenuRow(stringResource(R.string.safety_number), onSafetyNumber)
            if (state.isGroup && state.canAdd) MenuRow(stringResource(R.string.add_member), onAddMember)
            if (state.isGroup && (state.admin || state.linkOn)) {
                MenuRow(stringResource(R.string.group_link), onGroupLink, stringResource(if (state.linkOn) R.string.on else R.string.off))
            }
            if (state.isGroup && state.pending > 0) MenuRow(stringResource(R.string.requests_and_invites), onPending, state.pending.toString())
            if (state.isGroup && state.admin) SwitchRow(stringResource(R.string.only_admins_send_switch), state.announcementsOnly, onAnnouncementsOnly)
            if (state.canLeave) ActionRow(stringResource(R.string.leave_group), { ask(leaveTitle, leave, state.title, onLeave) })
            ActionRow(stringResource(R.string.delete_conversation), { ask(deleteTitle, delete, state.title, onDelete) })
            if (state.members.isNotEmpty()) {
                SectionHeading(pluralStringResource(R.plurals.group_size, state.members.size, state.members.size))
                state.members.forEach { member ->
                    EntryRow(member.name, if (member.id in state.admins) stringResource(R.string.admin) else null, onClick = { onMember(member.id) })
                }
            }
        }
    }
}

/** One member of a group: write to them, or take them out. */
@Composable
fun MemberScreen(
    name: String, canRemove: Boolean, onBack: () -> Unit, onMessage: () -> Unit, onRemove: () -> Unit,
    /** The member is an admin of the group. */
    isAdmin: Boolean = false,
    /** Set where this account, an admin, may make them one or take it away. */
    onAdmin: ((Boolean) -> Unit)? = null,
) {
    val ask = rememberAsk()
    val title = stringResource(R.string.ask_remove, name)
    val remove = stringResource(R.string.remove)
    Screen(name, onBack, label = if (isAdmin) stringResource(R.string.admin) else null) {
        PagedList(rememberPagedState(), inset = false) {
            MenuRow(stringResource(R.string.message), onMessage)
            if (onAdmin != null) ActionRow(stringResource(if (isAdmin) R.string.remove_admin else R.string.make_admin), { onAdmin(!isAdmin) })
            if (canRemove) ActionRow(stringResource(R.string.remove_from_group), { ask(title, remove, onConfirm = onRemove) })
        }
    }
}

/** The sixty digits both people can compare, set in the same four rows of three as Signal shows them. */
@Composable
fun SafetyNumberScreen(name: String, digits: String?, onBack: () -> Unit) {
    Screen(stringResource(R.string.safety_number), onBack, label = name) {
        if (digits == null) {
            EmptyState(stringResource(R.string.no_messages_exchanged_yet))
        } else {
            Column(Modifier.fillMaxWidth().padding(top = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                digits.chunked(5).chunked(3).forEach { row ->
                    TextMMD(row.joinToString("  "), Modifier.padding(vertical = 10.dp), style = KitType.BodyLarge.copy(fontFamily = FontFamily.Monospace))
                }
            }
        }
    }
}

data class SearchItem(val messageId: Long, val threadId: Long, val title: String, val body: String, val time: String)

/** A conversation whose name matches a search. */
data class SearchChat(val id: Long, val title: String, val detail: String)

/**
 * Searches as Signal does: first the conversations and contacts whose names match, then the
 * messages. Names are matched here; [onQuery] looks for messages.
 */
@Composable
fun SearchScreen(
    results: List<SearchItem>, onBack: () -> Unit, onQuery: (String) -> Unit, onOpen: (Long) -> Unit,
    chats: List<SearchChat> = emptyList(),
    contacts: List<ContactItem> = emptyList(),
    onContact: (Long) -> Unit = {},
) {
    var query by remember { mutableStateOf("") }
    val typed = query.trim()
    val namedChats = if (typed.isEmpty()) emptyList() else chats.filter { it.title.contains(typed, ignoreCase = true) }
    // A contact with a conversation is found as that conversation.
    val namedContacts = if (typed.isEmpty()) emptyList() else contacts.filter { c ->
        c.name.contains(typed, ignoreCase = true) && namedChats.none { it.title == c.name }
    }
    Column(Modifier.fillMaxSize().background(Paper)) {
        SearchHeader(query, { query = it; onQuery(it) }, stringResource(R.string.search), onBack)
        EntryList(
            buildList {
                fun heading(label: Int) = add(Entry(label, heading = true) { SectionHeading(stringResource(label)) })
                if (namedChats.isNotEmpty()) heading(R.string.search_header_chats)
                namedChats.forEach { chat -> add(Entry("c${chat.id}") { EntryRow(chat.title, chat.detail.ifBlank { null }, onClick = { onOpen(chat.id) }) }) }
                if (namedContacts.isNotEmpty()) heading(R.string.search_header_contacts)
                namedContacts.forEach { contact -> add(Entry("p${contact.id}") { EntryRow(contact.name, contact.number, onClick = { onContact(contact.id) }) }) }
                if (results.isNotEmpty()) heading(R.string.search_header_messages)
                results.forEach { hit -> add(Entry("m${hit.messageId}") { ConversationRow(hit.title, hit.body, hit.time, { onOpen(hit.threadId) }) }) }
            },
            typed, Modifier.weight(1f),
        )
    }
}

/** Seconds of each offered timer, as in Signal. */
val TIMER_CHOICES = listOf(0, 30, 300, 3600, 28800, 86400, 604800, 2419200)

@Composable
fun TimerScreen(current: Int, format: (Int) -> String, onBack: () -> Unit, onPick: (Int) -> Unit) {
    Screen(stringResource(R.string.disappearing_messages), onBack) {
        PagedList(rememberPagedState(), inset = false) {
            (TIMER_CHOICES + current).distinct().sorted().forEach { seconds ->
                ChoiceRow(format(seconds), seconds == current, { onPick(seconds) })
            }
        }
    }
}

/** One line of text to change, such as a group's name. */
@Composable
fun RenameScreen(title: String, current: String, onBack: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(current) }
    Screen(title, onBack) {
        PagedList(rememberPagedState(), inset = false) {
            InputField(null, text, { text = it.take(32) }, hint = title, capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done)
            PrimaryButton(
                stringResource(R.string.save), { onSave(text.trim()) }, Modifier.acrossPage(),
                enabled = text.isNotBlank() && text.trim() != current,
            )
        }
    }
}

/** One step that cannot be taken back: what it does, and the button. */
@Composable
fun ConfirmScreen(title: String, line: String, action: String, busy: Boolean, error: String?, onBack: () -> Unit, onConfirm: () -> Unit) {
    Screen(title, onBack) {
        PagedList(rememberPagedState(), inset = false) {
            Paragraph(error ?: line)
            PrimaryButton(if (busy) stringResource(R.string.working) else action, onConfirm, Modifier.acrossPage(), enabled = !busy)
        }
    }
}

/** Confirmation screen for linking another device, with optional message history transfer toggle and live progress. */
@Composable
fun LinkConfirmScreen(
    title: String,
    line: String,
    action: String,
    supportsHistoryTransfer: Boolean,
    transferHistory: Boolean,
    onTransferHistoryChange: (Boolean) -> Unit,
    busy: Boolean,
    status: String?,
    error: String?,
    onBack: () -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Screen(title, onBack = { if (busy) onCancel() else onBack() }) {
        PagedList(rememberPagedState(), inset = false) {
            Paragraph(error ?: status ?: line)
            if (supportsHistoryTransfer && !busy) SwitchRow(stringResource(R.string.transfer_history), transferHistory, onTransferHistoryChange)
            PrimaryButton(if (busy) stringResource(R.string.working) else action, onConfirm, Modifier.acrossPage(), enabled = !busy)
            if (busy) SecondaryButton(stringResource(R.string.cancel), onCancel, Modifier.acrossPage())
        }
    }
}

enum class SettingsPage { Main, Account, Devices, Privacy, Notifications, Ringtone, Chats, PageKeys, PageKeysHelp, Unread, Advanced, About }

/** One other device on the account, as the Linked devices screen shows it. */
data class DeviceRow(val id: Int, val name: String, val lastSeen: String)

/** One built-in phone ringtone listed on the Call ringtone screen. */
data class RingtoneOption(val title: String, val uri: String)

data class SettingsUi(
    val number: String, val device: String, val connection: String, val version: String,
    /** True once Still is the account's main device rather than a linked one. */
    val isMain: Boolean = false,
    /** True when Signal has revoked this device's credentials and it must link again. */
    val signedOut: Boolean = false,
    val updateDue: Boolean = false,
    val librariesUpdated: String = "",
    /** Null while they have not been read (or could not be); empty means only this device. */
    val devices: List<DeviceRow>? = null,
    val deviceStatus: String? = null,
    val deviceBusy: Boolean = false,
    val devicesRefreshing: Boolean = false,
    val devicesUpdatedAt: String? = null,
    val readReceipts: Boolean, val typingIndicators: Boolean,
    val notifications: Boolean, val preview: Int,
    val ringtoneLabel: String = "",
    val ringtoneMode: String = "default",
    val ringtoneUri: String? = null,
    val systemRingtones: List<RingtoneOption> = emptyList(),
    val enterSends: Boolean, val largeText: Boolean,
    val volumeKeys: VolumeKeys = VolumeKeys.DOWN_FORWARD,
    /** How the unread conversations are opened: by a button over the list, by scrolling up from its first page. */
    val unreadButton: Boolean = false, val unreadByScrolling: Boolean = true,
    /** Apps that take key presses before any app does, which can keep the volume keys from Still. */
    val keyCatchers: List<String> = emptyList(),
    val groupNotifications: Boolean = true,
    val callNotifications: Boolean = true,
    /** Messages and calls from people neither among the contacts nor accepted are dropped. */
    val blockUnknown: Boolean = false,
    /** The task chat is turned on. */
    val tasks: Boolean = false,
)

interface SettingsActions {
    fun readReceipts(on: Boolean)
    fun typingIndicators(on: Boolean)
    fun notifications(on: Boolean)
    fun preview(choice: Int)
    fun ringtoneDefault()
    fun ringtoneSilent()
    fun ringtoneSystem(uri: String, title: String)
    fun enterSends(on: Boolean)
    fun largeText(on: Boolean)
    fun volumeKeys(keys: VolumeKeys)
    fun unreadButton(on: Boolean)
    fun unreadByScrolling(on: Boolean)
    fun groupNotifications(on: Boolean)
    fun callNotifications(on: Boolean)
    fun blockUnknown(on: Boolean)
    /** Opens the phone's accessibility settings, where such apps are turned off. */
    fun accessibilitySettings()
    fun checks()
    fun transferHistory()
    fun makeMain()
    fun scanDevice()
    fun removeDevice(id: Int)
    fun refreshDevices()
    /** Opens the account's profile: name, "About" and username. */
    fun profile() {}
    /** Opens the backup settings. */
    fun backups() {}
    /** Opens the settings of the task chat. */
    fun tasks() {}
}

/** Settings as plain rows, one topic per screen. Labels only: a row says what it is and nothing more. */
@Composable
fun SettingsScreen(page: SettingsPage, state: SettingsUi, actions: SettingsActions, onBack: () -> Unit, onOpen: (SettingsPage) -> Unit) {
    val title = when (page) {
        SettingsPage.Main -> stringResource(R.string.settings)
        SettingsPage.Account -> stringResource(R.string.account)
        SettingsPage.Devices -> stringResource(R.string.linked_devices)
        SettingsPage.Privacy -> stringResource(R.string.privacy)
        SettingsPage.Notifications -> stringResource(R.string.notifications)
        SettingsPage.Ringtone -> stringResource(R.string.call_ringtone)
        SettingsPage.Chats -> stringResource(R.string.chats)
        SettingsPage.PageKeys, SettingsPage.PageKeysHelp -> stringResource(R.string.volume_keys)
        SettingsPage.Unread -> stringResource(R.string.unread_messages)
        SettingsPage.Advanced -> stringResource(R.string.advanced)
        SettingsPage.About -> stringResource(R.string.about)
    }
    val ask = rememberAsk()
    Screen(title, onBack) {
        PagedList(rememberPagedState(page), inset = false) {
            when (page) {
                SettingsPage.Main -> {
                    MenuRow(stringResource(R.string.profile), actions::profile)
                    MenuRow(stringResource(R.string.account), { onOpen(SettingsPage.Account) })
                    MenuRow(stringResource(R.string.privacy), { onOpen(SettingsPage.Privacy) })
                    MenuRow(stringResource(R.string.notifications), { onOpen(SettingsPage.Notifications) })
                    MenuRow(stringResource(R.string.chats), { onOpen(SettingsPage.Chats) })
                    MenuRow(stringResource(R.string.backups), actions::backups)
                    MenuRow(stringResource(R.string.advanced), { onOpen(SettingsPage.Advanced) })
                    MenuRow(stringResource(R.string.about), { onOpen(SettingsPage.About) })
                }
                SettingsPage.Account -> {
                    EntryRow(stringResource(R.string.number), state.number)
                    EntryRow(stringResource(R.string.this_device), state.device)
                    EntryRow(stringResource(R.string.connection), state.connection)
                    if (state.isMain && !state.signedOut) {
                        val count = state.devices?.let { stringResource(R.string.devices_other, it.size) }
                        MenuRow(stringResource(R.string.linked_devices), { onOpen(SettingsPage.Devices) }, count)
                    }
                    if (state.signedOut) {
                        MenuRow(stringResource(R.string.link_to_signal), actions::transferHistory)
                    } else if (!state.isMain) {
                        MenuRow(stringResource(R.string.transfer_history), actions::transferHistory)
                        MenuRow(stringResource(R.string.make_this_the_main_device), actions::makeMain)
                    }
                }
                SettingsPage.Devices -> {
                    MenuRow(stringResource(if (state.deviceBusy) R.string.linking else R.string.link_a_new_device), { if (!state.deviceBusy) actions.scanDevice() })
                    EntryRow(
                        stringResource(if (state.devicesRefreshing) R.string.refreshing else R.string.refresh),
                        state.devicesUpdatedAt?.let { stringResource(R.string.updated_at, it) },
                        onClick = { if (!state.devicesRefreshing) actions.refreshDevices() },
                    )
                    state.deviceStatus?.let { EntryRow(stringResource(R.string.last_result), it) }
                    val devices = state.devices
                    when {
                        devices == null && state.devicesRefreshing -> EntryRow(stringResource(R.string.devices), stringResource(R.string.refreshing))
                        devices == null -> EntryRow(stringResource(R.string.devices), stringResource(R.string.could_not_be_read))
                        devices.isEmpty() -> EntryRow(stringResource(R.string.devices), stringResource(R.string.none))
                        else -> {
                            SectionHeading(stringResource(R.string.devices))
                            val remove = stringResource(R.string.remove)
                            devices.forEach { d ->
                                val label = d.name.ifBlank { stringResource(R.string.unnamed_device) }
                                val question = stringResource(R.string.ask_remove, label)
                                RemovableRow(
                                    label, stringResource(R.string.last_active, d.lastSeen), stringResource(R.string.remove_device, label), onOpen = {},
                                    onRemove = { if (!state.deviceBusy) ask(question, remove) { actions.removeDevice(d.id) } },
                                )
                            }
                        }
                    }
                }
                SettingsPage.Privacy -> {
                    SwitchRow(stringResource(R.string.read_receipts), state.readReceipts, actions::readReceipts)
                    SwitchRow(stringResource(R.string.typing_indicators), state.typingIndicators, actions::typingIndicators)
                    SwitchRow(stringResource(R.string.block_unknown), state.blockUnknown, actions::blockUnknown)
                }
                SettingsPage.Notifications -> {
                    SwitchRow(stringResource(R.string.notifications), state.notifications, actions::notifications)
                    SwitchRow(stringResource(R.string.group_notifications), state.groupNotifications, actions::groupNotifications)
                    SwitchRow(stringResource(R.string.call_notifications), state.callNotifications, actions::callNotifications)
                    MenuRow(stringResource(R.string.call_ringtone), { onOpen(SettingsPage.Ringtone) }, state.ringtoneLabel)
                    listOf(R.string.name_and_message, R.string.name_only, R.string.no_name_or_message).forEachIndexed { i, label ->
                        ChoiceRow(stringResource(label), state.preview == i, { actions.preview(i) })
                    }
                }
                SettingsPage.Ringtone -> {
                    ChoiceRow(stringResource(R.string.system_default), state.ringtoneMode == "default", actions::ringtoneDefault)
                    ChoiceRow(stringResource(R.string.silent), state.ringtoneMode == "silent", actions::ringtoneSilent)
                    state.systemRingtones.forEach { rt ->
                        ChoiceRow(rt.title, state.ringtoneMode == "system" && state.ringtoneUri == rt.uri, { actions.ringtoneSystem(rt.uri, rt.title) })
                    }
                }
                SettingsPage.Chats -> {
                    SwitchRow(stringResource(R.string.large_text), state.largeText, actions::largeText)
                    SwitchRow(stringResource(R.string.enter_key_sends), state.enterSends, actions::enterSends)
                    MenuRow(stringResource(R.string.volume_keys), { onOpen(SettingsPage.PageKeys) }, stringResource(volumeKeysLabel(state.volumeKeys)))
                    MenuRow(stringResource(R.string.unread_messages), { onOpen(SettingsPage.Unread) }, stringResource(unreadLabel(state)))
                }
                SettingsPage.Unread -> {
                    SwitchRow(stringResource(R.string.unread_button), state.unreadButton, actions::unreadButton)
                    SwitchRow(stringResource(R.string.unread_by_scrolling), state.unreadByScrolling, actions::unreadByScrolling)
                }
                SettingsPage.PageKeys -> {
                    listOf(VolumeKeys.OFF, VolumeKeys.DOWN_FORWARD, VolumeKeys.UP_FORWARD).forEach { keys ->
                        ChoiceRow(stringResource(volumeKeysLabel(keys)), state.volumeKeys == keys, { actions.volumeKeys(keys) })
                    }
                    val catchers = state.keyCatchers.takeIf { it.isNotEmpty() }
                        ?.let { stringResource(R.string.page_keys_because_of, it.joinToString(", ")) }
                    MenuRow(stringResource(R.string.page_keys_trouble), { onOpen(SettingsPage.PageKeysHelp) }, catchers)
                }
                SettingsPage.PageKeysHelp -> {
                    Paragraph(stringResource(R.string.page_keys_trouble_explain))
                    if (state.keyCatchers.isEmpty()) {
                        Paragraph(stringResource(R.string.page_keys_no_catchers))
                    } else {
                        Paragraph(stringResource(R.string.page_keys_catchers))
                        state.keyCatchers.forEach { EntryRow(it) }
                        Paragraph(stringResource(R.string.page_keys_catchers_fix))
                    }
                    MenuRow(stringResource(R.string.accessibility_settings), actions::accessibilitySettings)
                    Paragraph(stringResource(R.string.page_keys_in_use))
                }
                SettingsPage.Advanced -> {
                    MenuRow(stringResource(R.string.task_list), actions::tasks, stringResource(if (state.tasks) R.string.on else R.string.off))
                }
                SettingsPage.About -> {
                    EntryRow("Sotto", state.version)
                    EntryRow(stringResource(if (state.updateDue) R.string.update_due else R.string.up_to_date), stringResource(R.string.libraries_from, state.librariesUpdated))
                    MenuRow(stringResource(R.string.library_checks), actions::checks)
                }
            }
        }
    }
}

private fun unreadLabel(state: SettingsUi) = when {
    state.unreadButton && state.unreadByScrolling -> R.string.unread_both
    state.unreadButton -> R.string.unread_only_button
    state.unreadByScrolling -> R.string.unread_only_scrolling
    else -> R.string.off
}

private fun volumeKeysLabel(keys: VolumeKeys) = when (keys) {
    VolumeKeys.OFF -> R.string.page_keys_off
    VolumeKeys.DOWN_FORWARD -> R.string.page_keys_down_forward
    VolumeKeys.UP_FORWARD -> R.string.page_keys_up_forward
}

// --- Signal Call Links ---

data class CallLinkItem(
    val roomId: String,
    val name: String,
    val url: String,
    val requireApproval: Boolean,
    val isAdmin: Boolean,
)

/** Lists saved/synced Signal Call Links, with actions to create a new link or paste an existing one. */
@Composable
fun CallLinksScreen(
    links: List<CallLinkItem>,
    onBack: () -> Unit,
    onCreate: () -> Unit,
    onOpenLink: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val new = HeaderAction(Glyphs.Add, stringResource(R.string.new_call_link), style = HeaderAction.Style.FILLED, onClick = onCreate)
    Screen(stringResource(R.string.call_links), onBack, actions = listOf(new)) {
        PagedList(rememberPagedState(), inset = false) {
            MenuRow(stringResource(R.string.open_call_link), onOpenLink)
            if (links.isEmpty()) Paragraph(stringResource(R.string.no_call_links_yet))
            links.forEach { link ->
                val approval = stringResource(if (link.requireApproval) R.string.approval_required else R.string.open_to_anyone)
                MenuRow(
                    link.name.ifBlank { stringResource(R.string.signal_call) }, { onSelect(link.roomId) },
                    if (link.isAdmin) approval else "$approval · ${stringResource(R.string.call_link_guest)}",
                )
            }
        }
    }
}

/** Creates a new Signal Call Link with an optional name and approval requirement; below it, the way to those there are. */
@Composable
fun CreateCallLinkScreen(
    busy: Boolean,
    error: String?,
    onBack: () -> Unit,
    onLinks: () -> Unit,
    onCreate: (name: String, requireApproval: Boolean) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var requireApproval by remember { mutableStateOf(true) }
    Screen(stringResource(R.string.new_call_link), onBack) {
        PagedList(rememberPagedState(), inset = false) {
            InputField(
                stringResource(R.string.call_name_optional), name, { name = it.take(64) },
                capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done,
            )
            SwitchRow(stringResource(R.string.require_approval), requireApproval, { requireApproval = it })
            if (error != null) Problem(error)
            PrimaryButton(
                stringResource(if (busy) R.string.creating else R.string.create), { onCreate(name.trim(), requireApproval) },
                Modifier.acrossPage().padding(bottom = 12.dp), enabled = !busy,
            )
            MenuRow(stringResource(R.string.call_links), onLinks)
        }
    }
}

/** Paste a Signal Call Link URL manually (e.g. from SMS or email) to inspect and join it. */
@Composable
fun OpenCallLinkScreen(
    error: String?,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    var pasteNotice by remember { mutableStateOf<String?>(null) }
    val emptyNotice = stringResource(R.string.clipboard_empty)
    Screen(stringResource(R.string.open_call_link), onBack) {
        PagedList(rememberPagedState(), inset = false) {
            InputField(
                stringResource(R.string.paste_call_link), text,
                {
                    text = it
                    pasteNotice = null
                },
                keyboardType = KeyboardType.Uri, autoCorrect = false, imeAction = ImeAction.Done,
            )
            (error ?: pasteNotice)?.let { Problem(it) }
            Row(Modifier.acrossPage(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SecondaryButton(
                    stringResource(R.string.paste),
                    {
                        val clip = context.getSystemService(ClipboardManager::class.java)
                            ?.primaryClip
                            ?.takeIf { it.itemCount > 0 }
                            ?.getItemAt(0)
                            ?.coerceToText(context)
                            ?.toString()
                            ?.trim()
                        if (!clip.isNullOrEmpty()) {
                            text = clip
                            pasteNotice = null
                        } else {
                            pasteNotice = emptyNotice
                        }
                    },
                    Modifier.weight(1f), ButtonSize.MEDIUM,
                )
                PrimaryButton(stringResource(R.string.open), { onOpen(text.trim()) }, Modifier.weight(1f), ButtonSize.MEDIUM, enabled = text.isNotBlank())
            }
        }
    }
}

/** Details, sharing, and host settings for one Signal Call Link. */
@Composable
fun CallLinkDetailsScreen(
    link: CallLinkItem,
    inCall: Boolean,
    inThisCall: Boolean = false,
    busy: Boolean,
    copied: Boolean,
    error: String?,
    onBack: () -> Unit,
    onJoin: () -> Unit,
    onCopy: () -> Unit,
    onSendToChat: () -> Unit,
    onRename: () -> Unit,
    onRequireApprovalChange: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val ask = rememberAsk()
    val deleteTitle = stringResource(R.string.ask_delete_link)
    val delete = stringResource(R.string.delete)
    val title = link.name.ifBlank { stringResource(R.string.signal_call) }
    val approval = stringResource(R.string.require_approval)
    Screen(title, onBack, label = stringResource(R.string.call_link)) {
        PagedList(rememberPagedState(), inset = false) {
            ListRow {
                TextMMD(link.url, Modifier.weight(1f), style = KitType.BodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            PrimaryButton(
                stringResource(if (inThisCall) R.string.return_to_call else R.string.join_call), onJoin,
                Modifier.acrossPage(), enabled = inThisCall || (!inCall && !busy),
            )
            if (inCall && !inThisCall) Paragraph(stringResource(R.string.already_in_call_hint), KitType.BodySmall)
            if (error != null) Problem(error)
            Spacer(Modifier.pagedItem(before = 0.dp).height(8.dp))
            ActionRow(stringResource(if (copied) R.string.copied else R.string.copy), onCopy)
            MenuRow(stringResource(R.string.send), onSendToChat)
            if (link.isAdmin) {
                MenuRow(stringResource(R.string.call_name), onRename, title)
                SwitchRow(approval, link.requireApproval, { if (!busy) onRequireApprovalChange(it) })
                ActionRow(stringResource(R.string.delete_link), { if (!busy) ask(deleteTitle, delete, title, onDelete) })
            } else {
                EntryRow(approval, stringResource(if (link.requireApproval) R.string.approval_required else R.string.open_to_anyone))
                EntryRow(stringResource(R.string.call_link_not_admin), bold = false)
            }
        }
    }
}

sealed interface CallLinkLobbyUi {
    data object Loading : CallLinkLobbyUi
    data class Ready(
        val name: String,
        val requireApproval: Boolean,
        val activeCount: Int,
        val url: String,
        val isAdmin: Boolean = false,
    ) : CallLinkLobbyUi
    data class Error(val message: String, val retryable: Boolean = true) : CallLinkLobbyUi
}

/** Pre-join screen for inspecting a Signal Call Link before connecting audio. */
@Composable
fun CallLinkLobbyScreen(
    state: CallLinkLobbyUi,
    inCall: Boolean,
    inThisCall: Boolean = false,
    onBack: () -> Unit,
    onJoin: () -> Unit,
    onRetry: () -> Unit,
) {
    Screen(stringResource(R.string.signal_call), onBack, label = stringResource(R.string.call_link)) {
        PagedList(rememberPagedState()) {
            when (state) {
                CallLinkLobbyUi.Loading -> TextMMD(stringResource(R.string.checking_link), style = KitType.Body)
                is CallLinkLobbyUi.Error -> {
                    TextMMD(state.message, style = KitType.Body)
                    if (state.retryable) SecondaryButton(stringResource(R.string.try_again), onRetry, Modifier.fillMaxWidth())
                }
                is CallLinkLobbyUi.Ready -> {
                    val approval = stringResource(if (state.requireApproval) R.string.approval_required else R.string.open_to_anyone)
                    val count = if (state.activeCount > 0) stringResource(R.string.in_call_count, state.activeCount) else stringResource(R.string.call_empty)
                    TextMMD(state.name.ifBlank { stringResource(R.string.signal_call) }, style = KitType.Title)
                    TextMMD("$approval · $count", style = KitType.Body)
                    TextMMD(stringResource(R.string.audio_only_call), style = KitType.BodySmall)
                    val join = when {
                        inThisCall -> R.string.return_to_call
                        state.requireApproval && !state.isAdmin -> R.string.ask_to_join
                        else -> R.string.join_call
                    }
                    PrimaryButton(stringResource(join), onJoin, Modifier.fillMaxWidth(), enabled = inThisCall || !inCall)
                    if (inCall && !inThisCall) TextMMD(stringResource(R.string.already_in_call_hint), style = KitType.BodySmall)
                }
            }
        }
    }
}

/** Picks an existing conversation to send a Signal Call Link to. */
@Composable
fun SendCallLinkPickerScreen(
    threads: List<ThreadItem>,
    onBack: () -> Unit,
    /** The screen's title; a call link's by default. */
    title: String? = null,
    onPick: (Long) -> Unit,
) {
    Screen(title ?: stringResource(R.string.send_call_link_to), onBack) {
        PagedRows(threads.size, rowHeight = 60.dp, key = { threads[it].id }) { i -> EntryRow(threads[i].title, onClick = { onPick(threads[i].id) }) }
    }
}
