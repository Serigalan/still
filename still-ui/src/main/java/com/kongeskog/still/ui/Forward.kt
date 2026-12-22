package com.kongeskog.still.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.CheckMark
import com.serigalan.kompakt.kit.CheckRow
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.ListRow
import com.serigalan.kompakt.kit.PagedRows
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.SearchPill
import com.serigalan.kompakt.kit.rememberRowPagerState

/** A message that can be forwarded: what it says, who wrote it and when. */
data class ForwardMessageUi(val id: Long, val text: String, val from: String, val time: String)

/**
 * Picks the messages of a conversation to forward, oldest at the top as in the conversation.
 * Opens at [initial], already ticked.
 */
@Composable
fun ForwardPickScreen(messages: List<ForwardMessageUi>, initial: Long, onBack: () -> Unit, onNext: (List<Long>) -> Unit) {
    var picked by remember(initial) { mutableStateOf(setOf(initial)) }
    val pages = rememberRowPagerState(start = messages.indexOfFirst { it.id == initial })
    Screen(stringResource(R.string.forward), onBack, label = pluralStringResource(R.plurals.forward_picked, picked.size, picked.size)) {
        PagedRows(messages.size, Modifier.weight(1f), rowHeight = 88.dp, state = pages, key = { messages[it].id }) { i ->
            val m = messages[i]
            val chosen = m.id in picked
            ListRow(Modifier.toggleable(chosen, role = Role.Checkbox) { picked = if (it) picked + m.id else picked - m.id }) {
                Box(Modifier.width(44.dp)) { CheckMark(chosen) }
                Column(Modifier.weight(1f)) {
                    TextMMD("${m.from} · ${m.time}", Modifier.padding(bottom = 2.dp), style = KitType.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextMMD(m.text, style = if (chosen) KitType.Name else KitType.Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        PrimaryButton(
            stringResource(R.string.forward_next), { onNext(messages.map { it.id }.filter { it in picked }) },
            Modifier.fillMaxWidth().padding(16.dp, 8.dp), enabled = picked.isNotEmpty(),
        )
    }
}

/** A conversation to forward to. */
data class ForwardTargetUi(val id: Long, val title: String)

/** Picks the conversations to send the messages to, narrowed as a name is typed. */
@Composable
fun ForwardTargetsScreen(targets: List<ForwardTargetUi>, count: Int, onBack: () -> Unit, onSend: (List<Long>) -> Unit) {
    var query by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf(emptySet<Long>()) }
    val shown = if (query.isBlank()) targets else targets.filter { it.title.contains(query.trim(), ignoreCase = true) }
    Screen(stringResource(R.string.forward_to), onBack, label = pluralStringResource(R.plurals.forward_count, count, count)) {
        SearchPill(query, { query = it }, stringResource(R.string.search), Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
        key(query) {
            PagedRows(shown.size, Modifier.weight(1f), rowHeight = 60.dp, key = { shown[it].id }) { i ->
                val target = shown[i]
                CheckRow(target.title, target.id in picked, { picked = if (it) picked + target.id else picked - target.id })
            }
        }
        PrimaryButton(
            if (picked.isEmpty()) stringResource(R.string.send) else pluralStringResource(R.plurals.forward_send_to, picked.size, picked.size),
            { onSend(targets.map { it.id }.filter { it in picked }) },
            Modifier.fillMaxWidth().padding(16.dp, 8.dp), enabled = picked.isNotEmpty(),
        )
    }
}
