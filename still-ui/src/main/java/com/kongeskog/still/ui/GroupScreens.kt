package com.kongeskog.still.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.ActionRow
import com.serigalan.kompakt.kit.ButtonSize
import com.serigalan.kompakt.kit.EntryRow
import com.serigalan.kompakt.kit.HoldMessages
import com.serigalan.kompakt.kit.InputField
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.PageText
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.SecondaryButton
import com.serigalan.kompakt.kit.SectionHeading
import com.serigalan.kompakt.kit.SwitchRow
import com.serigalan.kompakt.kit.rememberPagedState

/** The longest group description Signal takes. */
const val DESCRIPTION_LIMIT = 480

/** A group's description: read, or written where this account may change it. */
@Composable
fun DescriptionScreen(group: String, current: String, canEdit: Boolean, onBack: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(current) }
    Screen(stringResource(R.string.group_description), onBack, label = group) {
        PagedList(rememberPagedState(), inset = !canEdit) {
            if (canEdit) {
                InputField(
                    null, text, { text = it.take(DESCRIPTION_LIMIT) }, hint = stringResource(R.string.add_group_description),
                    singleLine = false, capitalization = KeyboardCapitalization.Sentences,
                )
                PrimaryButton(
                    stringResource(R.string.save), { onSave(text.trim()) }, Modifier.acrossPage(),
                    enabled = text.trim() != current.trim(),
                )
            } else {
                PageText(AnnotatedString(current), KitType.Body)
            }
        }
    }
}

/** Who may join by the group link. */
enum class LinkMode { Off, Anyone, Approval }

data class GroupLinkUi(val group: String, val link: String?, val mode: LinkMode, val admin: Boolean)

/**
 * The group link: an admin turns it on or off, asks for approval and resets it; everyone in the
 * group may share it while it is on. Resetting is asked about first.
 */
@Composable
fun GroupLinkScreen(
    state: GroupLinkUi, onBack: () -> Unit, onMode: (LinkMode) -> Unit, onShare: (String) -> Unit, onCopy: (String) -> Unit,
    onReset: () -> Unit,
) {
    val ask = rememberAsk()
    val resetTitle = stringResource(R.string.ask_reset_link)
    val reset = stringResource(R.string.reset)
    Screen(stringResource(R.string.group_link), onBack, label = state.group) {
        val on = state.mode != LinkMode.Off
        PagedList(rememberPagedState(), inset = false) {
            if (state.admin) SwitchRow(stringResource(R.string.group_link), on, { onMode(if (it) LinkMode.Anyone else LinkMode.Off) })
            val link = state.link
            if (on && link != null) {
                Paragraph(link, KitType.BodySmall)
                MenuRow(stringResource(R.string.share_link), { onShare(link) })
                ActionRow(stringResource(R.string.copy), { onCopy(link) })
                if (state.admin) {
                    SwitchRow(stringResource(R.string.require_admin_approval), state.mode == LinkMode.Approval, {
                        onMode(if (it) LinkMode.Approval else LinkMode.Anyone)
                    })
                    ActionRow(stringResource(R.string.reset_link), { ask(resetTitle, reset, onConfirm = onReset) })
                }
                Paragraph(stringResource(if (state.mode == LinkMode.Approval) R.string.group_link_hint_approval else R.string.group_link_hint), KitType.BodySmall)
            } else if (!state.admin) {
                Paragraph(stringResource(R.string.group_link_not_active))
            } else if (on) {
                Paragraph(stringResource(R.string.working))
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
    @Composable
    fun Person(person: ContactItem, onOpen: (ContactItem) -> Unit) = if (admin) MenuRow(person.name, { onOpen(person) }) else EntryRow(person.name)
    Screen(stringResource(R.string.requests_and_invites), onBack, label = group) {
        PagedList(rememberPagedState(), inset = false) {
            SectionHeading(stringResource(R.string.requests))
            if (requests.isEmpty()) Paragraph(stringResource(R.string.no_requests), KitType.BodySmall)
            requests.forEach { Person(it, onRequest) }
            SectionHeading(stringResource(R.string.invites))
            if (invited.isEmpty()) Paragraph(stringResource(R.string.no_invites), KitType.BodySmall)
            invited.forEach { Person(it, onInvite) }
        }
    }
}

/** Letting someone in who asked to join, or turning them away, which is asked about first. */
@Composable
fun JoinRequestScreen(name: String, onBack: () -> Unit, onApprove: () -> Unit, onDeny: () -> Unit) {
    val ask = rememberAsk()
    val title = stringResource(R.string.ask_deny_request)
    val deny = stringResource(R.string.deny_request)
    Screen(name, onBack, label = stringResource(R.string.requests)) {
        PagedList(rememberPagedState(), inset = false) {
            Paragraph(stringResource(R.string.join_request_line))
            ActionRow(stringResource(R.string.approve_request), onApprove)
            ActionRow(deny, { ask(title, deny, name, onDeny) })
        }
    }
}

/** Withdrawing someone's invitation, once asked. */
@Composable
fun InviteScreen(name: String, onBack: () -> Unit, onRevoke: () -> Unit) {
    val ask = rememberAsk()
    val title = stringResource(R.string.ask_revoke_invite)
    val revoke = stringResource(R.string.revoke)
    Screen(name, onBack, label = stringResource(R.string.invites)) {
        PagedList(rememberPagedState(), inset = false) {
            ActionRow(stringResource(R.string.revoke_invite), { ask(title, revoke, name, onRevoke) })
        }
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
    val ask = rememberAsk()
    val title = stringResource(R.string.ask_decline_invite)
    val decline = stringResource(R.string.decline)
    if (bar is GroupBar.Invited || bar == GroupBar.Requested) HoldMessages()
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (bar) {
            is GroupBar.Invited -> {
                TextMMD(
                    if (bar.by != null) stringResource(R.string.invited_you, bar.by) else stringResource(R.string.you_were_invited),
                    style = KitType.Name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                TextMMD(stringResource(R.string.invite_hint), style = KitType.BodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton(decline, { ask(title, decline) { onChoice(GroupBarChoice.Decline) } }, Modifier.weight(1f), ButtonSize.MEDIUM)
                    PrimaryButton(stringResource(R.string.join), { onChoice(GroupBarChoice.Accept) }, Modifier.weight(1f), ButtonSize.MEDIUM)
                }
            }
            GroupBar.Requested -> {
                TextMMD(stringResource(R.string.request_sent), style = KitType.BodySmall)
                SecondaryButton(stringResource(R.string.cancel_request), { onChoice(GroupBarChoice.CancelRequest) }, Modifier.fillMaxWidth(), ButtonSize.MEDIUM)
            }
            GroupBar.AdminsOnly -> TextMMD(stringResource(R.string.only_admins_send), Modifier.padding(vertical = 8.dp), style = KitType.BodySmall)
            GroupBar.Gone -> TextMMD(stringResource(R.string.not_a_member), Modifier.padding(vertical = 8.dp), style = KitType.BodySmall)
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
        PagedList(rememberPagedState()) {
            when (state) {
                JoinUi.Loading -> TextMMD(stringResource(R.string.working), style = KitType.Body)
                is JoinUi.Problem -> TextMMD(state.text, style = KitType.Body)
                is JoinUi.Ready -> {
                    TextMMD(state.title.ifBlank { stringResource(R.string.group) }, style = KitType.Title)
                    TextMMD(pluralStringResource(R.plurals.group_size, state.members, state.members), style = KitType.BodySmall)
                    state.description?.let { PageText(AnnotatedString(it), KitType.BodySmall) }
                    if (state.requested) {
                        PageText(AnnotatedString(stringResource(R.string.request_sent)), KitType.Body)
                    } else {
                        PageText(AnnotatedString(stringResource(if (state.approval) R.string.join_needs_approval else R.string.join_direct)), KitType.Body)
                        PrimaryButton(
                            if (state.busy) stringResource(R.string.working) else stringResource(if (state.approval) R.string.request_to_join else R.string.join),
                            onJoin, Modifier.fillMaxWidth(), enabled = !state.busy,
                        )
                    }
                }
            }
        }
    }
}
