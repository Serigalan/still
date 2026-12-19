package com.kongeskog.still.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.divider.HorizontalDividerMMD
import com.mudita.mmd.components.text.TextMMD
import com.mudita.mmd.components.text_field.TextFieldMMD

/** The longest group description Signal takes. */
const val DESCRIPTION_LIMIT = 480

/** A group's description: read, or written where this account may change it. */
@Composable
fun DescriptionScreen(group: String, current: String, canEdit: Boolean, onBack: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(current) }
    Screen(stringResource(R.string.group_description), onBack, label = group) {
        if (canEdit) {
            TextFieldMMD(
                value = text, onValueChange = { text = it.take(DESCRIPTION_LIMIT) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp).padding(16.dp),
                textStyle = MaterialTheme.typography.bodyLarge,
                placeholder = { TextMMD(stringResource(R.string.add_group_description), style = MaterialTheme.typography.bodyLarge) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            PrimaryButton(stringResource(R.string.save), Modifier.fillMaxWidth().padding(horizontal = 16.dp), enabled = text.trim() != current.trim()) { onSave(text.trim()) }
        } else {
            Column(Modifier.fillMaxSize().pagedScroll(rememberScrollState()).padding(16.dp)) {
                TextMMD(current, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** Who may join by the group link. */
enum class LinkMode { Off, Anyone, Approval }

data class GroupLinkUi(val group: String, val link: String?, val mode: LinkMode, val admin: Boolean)

/**
 * The group link: an admin turns it on or off, asks for approval and resets it; everyone in the
 * group may share it while it is on. Resetting takes a second tap.
 */
@Composable
fun GroupLinkScreen(
    state: GroupLinkUi, onBack: () -> Unit, onMode: (LinkMode) -> Unit, onShare: (String) -> Unit, onCopy: (String) -> Unit,
    onReset: () -> Unit,
) {
    var resetting by remember { mutableStateOf(false) }
    Screen(stringResource(R.string.group_link), onBack, label = state.group) {
        val on = state.mode != LinkMode.Off
        Column(Modifier.fillMaxSize().pagedScroll(rememberScrollState())) {
            if (state.admin) SwitchRow(stringResource(R.string.group_link), on) { onMode(if (it) LinkMode.Anyone else LinkMode.Off) }
            val link = state.link
            if (on && link != null) {
                TextMMD(link, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                TextMMD(
                    stringResource(if (state.mode == LinkMode.Approval) R.string.group_link_hint_approval else R.string.group_link_hint),
                    Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp), style = MaterialTheme.typography.bodyMedium,
                )
                NavRow(stringResource(R.string.share_link)) { onShare(link) }
                ListRow(stringResource(R.string.copy), onClick = { onCopy(link) })
                if (state.admin) {
                    SwitchRow(stringResource(R.string.require_admin_approval), state.mode == LinkMode.Approval) {
                        onMode(if (it) LinkMode.Approval else LinkMode.Anyone)
                    }
                    ListRow(
                        stringResource(if (resetting) R.string.tap_again_to_reset else R.string.reset_link),
                        onClick = { if (resetting) { resetting = false; onReset() } else resetting = true },
                    )
                }
            } else if (!state.admin) {
                TextMMD(stringResource(R.string.group_link_not_active), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
            } else if (on) {
                TextMMD(stringResource(R.string.working), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** People asking to join, and people invited who have not accepted yet. */
@Composable
fun PendingMembersScreen(
    group: String, requests: List<ContactItem>, invited: List<ContactItem>, admin: Boolean,
    onBack: () -> Unit, onRequest: (ContactItem) -> Unit, onInvite: (ContactItem) -> Unit,
) {
    Screen(stringResource(R.string.requests_and_invites), onBack, label = group) {
        val list = rememberLazyListState()
        PagedByKeys(list)
        LazyColumn(Modifier.fillMaxSize().pagedSwipe(list), state = list) {
            item(key = "rh") { GroupSectionHeader(stringResource(R.string.requests)) }
            if (requests.isEmpty()) {
                item(key = "r0") { TextMMD(stringResource(R.string.no_requests), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium) }
            }
            items(requests.size, key = { "r${requests[it].id}" }) { i ->
                val r = requests[i]
                if (admin) NavRow(r.name) { onRequest(r) } else ListRow(r.name)
            }
            item(key = "ih") { GroupSectionHeader(stringResource(R.string.invites)) }
            if (invited.isEmpty()) {
                item(key = "i0") { TextMMD(stringResource(R.string.no_invites), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium) }
            }
            items(invited.size, key = { "i${invited[it].id}" }) { i ->
                val p = invited[i]
                if (admin) NavRow(p.name) { onInvite(p) } else ListRow(p.name)
            }
        }
    }
}

@Composable
private fun GroupSectionHeader(text: String) {
    Column {
        TextMMD(text, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
        HorizontalDividerMMD(Modifier.padding(horizontal = 16.dp), thickness = 2.dp)
    }
}

/** Letting someone in who asked to join, or turning them away; turning away takes a second tap. */
@Composable
fun JoinRequestScreen(name: String, onBack: () -> Unit, onApprove: () -> Unit, onDeny: () -> Unit) {
    var denying by remember { mutableStateOf(false) }
    Screen(name, onBack, label = stringResource(R.string.requests)) {
        TextMMD(stringResource(R.string.join_request_line), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
        ListRow(stringResource(R.string.approve_request), onClick = onApprove)
        ListRow(stringResource(if (denying) R.string.tap_again_to_deny else R.string.deny_request), onClick = { if (denying) onDeny() else denying = true })
    }
}

/** Withdrawing someone's invitation, with a second tap. */
@Composable
fun InviteScreen(name: String, onBack: () -> Unit, onRevoke: () -> Unit) {
    var revoking by remember { mutableStateOf(false) }
    Screen(name, onBack, label = stringResource(R.string.invites)) {
        ListRow(stringResource(if (revoking) R.string.tap_again_to_revoke else R.string.revoke_invite), onClick = { if (revoking) onRevoke() else revoking = true })
    }
}

/** What stands where the composer would be in a group this account cannot write to. */
sealed interface GroupBar {
    /** Invited by [by]; joining or declining answers it. */
    data class Invited(val by: String?) : GroupBar
    /** Asked to join by link; an admin has not answered. */
    data object Requested : GroupBar
    /** Only admins send here. */
    data object AdminsOnly : GroupBar
    /** No longer in the group. */
    data object Gone : GroupBar
}

enum class GroupBarChoice { Accept, Decline, CancelRequest }

@Composable
fun GroupBarView(bar: GroupBar, onChoice: (GroupBarChoice) -> Unit) {
    var confirming by remember(bar) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (bar) {
            is GroupBar.Invited -> {
                TextMMD(
                    if (bar.by != null) stringResource(R.string.invited_you, bar.by) else stringResource(R.string.you_were_invited),
                    style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                TextMMD(stringResource(R.string.invite_hint), style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val text = stringResource(if (confirming) R.string.decline_confirm else R.string.decline)
                    val tap = { if (confirming) onChoice(GroupBarChoice.Decline) else confirming = true }
                    if (confirming) PrimaryButton(text, Modifier.weight(1f), onClick = tap) else SecondaryButton(text, Modifier.weight(1f), onClick = tap)
                    PrimaryButton(stringResource(R.string.join), Modifier.weight(1f)) { onChoice(GroupBarChoice.Accept) }
                }
            }
            GroupBar.Requested -> {
                TextMMD(stringResource(R.string.request_sent), style = MaterialTheme.typography.bodyMedium)
                SecondaryButton(stringResource(R.string.cancel_request), Modifier.fillMaxWidth()) { onChoice(GroupBarChoice.CancelRequest) }
            }
            GroupBar.AdminsOnly -> TextMMD(stringResource(R.string.only_admins_send), Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.bodyMedium)
            GroupBar.Gone -> TextMMD(stringResource(R.string.not_a_member), Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** What opening a group link shows. */
sealed interface JoinUi {
    data object Loading : JoinUi
    data class Ready(val title: String, val description: String?, val members: Int, val approval: Boolean, val requested: Boolean, val busy: Boolean = false) : JoinUi
    /** Why it cannot be joined, in words. */
    data class Problem(val text: String) : JoinUi
}

/** A group someone sent a link to: its name, description and size, and joining or asking to. */
@Composable
fun JoinGroupScreen(state: JoinUi, onBack: () -> Unit, onJoin: () -> Unit) {
    Screen(stringResource(R.string.join_group), onBack) {
        Column(Modifier.fillMaxSize().pagedScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (state) {
                JoinUi.Loading -> TextMMD(stringResource(R.string.working), style = MaterialTheme.typography.bodyLarge)
                is JoinUi.Problem -> TextMMD(state.text, style = MaterialTheme.typography.bodyLarge)
                is JoinUi.Ready -> {
                    TextMMD(state.title.ifBlank { stringResource(R.string.group) }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    TextMMD(pluralStringResource(R.plurals.group_size, state.members, state.members), style = MaterialTheme.typography.bodyMedium)
                    state.description?.let { TextMMD(it, style = MaterialTheme.typography.bodyMedium) }
                    if (state.requested) {
                        TextMMD(stringResource(R.string.request_sent), style = MaterialTheme.typography.bodyLarge)
                    } else {
                        TextMMD(stringResource(if (state.approval) R.string.join_needs_approval else R.string.join_direct), style = MaterialTheme.typography.bodyLarge)
                        PrimaryButton(
                            if (state.busy) stringResource(R.string.working) else stringResource(if (state.approval) R.string.request_to_join else R.string.join),
                            Modifier.fillMaxWidth(), enabled = !state.busy, onClick = onJoin,
                        )
                    }
                }
            }
        }
    }
}
