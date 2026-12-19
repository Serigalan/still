package com.kongeskog.still.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.mudita.mmd.components.text_field.TextFieldMMD

/** A message that can be forwarded: what it says, who wrote it and when. */
data class ForwardMessageUi(val id: Long, val text: String, val from: String, val time: String)

/**
 * Picks the messages of a conversation to forward, oldest at the top as in the conversation.
 * Opens at [initial], already ticked.
 */
@Composable
fun ForwardPickScreen(messages: List<ForwardMessageUi>, initial: Long, onBack: () -> Unit, onNext: (List<Long>) -> Unit) {
    var picked by remember(initial) { mutableStateOf(setOf(initial)) }
    val list = rememberLazyListState()
    PagedByKeys(list)
    LaunchedEffect(initial) {
        val at = messages.indexOfFirst { it.id == initial }
        if (at > 0) list.scrollToItem(at)
    }
    Screen(stringResource(R.string.forward), onBack, label = pluralStringResource(R.plurals.forward_picked, picked.size, picked.size)) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().pagedSwipe(list), state = list, contentPadding = pageRoom()) {
            items(messages.size, key = { messages[it].id }) { i ->
                val m = messages[i]
                val chosen = m.id in picked
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 72.dp)
                        .clickable { picked = if (chosen) picked - m.id else picked + m.id }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(if (chosen) Icons.Chosen else Icons.Choice, stringResource(if (chosen) R.string.selected else R.string.not_selected), Modifier.size(28.dp))
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        TextMMD("${m.from} · ${m.time}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextMMD(
                            m.text, style = MaterialTheme.typography.bodyLarge, fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                DottedDivider()
            }
        }
        PrimaryButton(
            stringResource(R.string.forward_next), Modifier.fillMaxWidth().padding(16.dp, 8.dp),
            enabled = picked.isNotEmpty(),
        ) { onNext(messages.map { it.id }.filter { it in picked }) }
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
        TextFieldMMD(
            value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            textStyle = MaterialTheme.typography.bodyLarge, singleLine = true,
            placeholder = { TextMMD(stringResource(R.string.search), style = MaterialTheme.typography.bodyLarge) },
        )
        val list = rememberLazyListState()
        PagedByKeys(list)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().pagedSwipe(list), state = list, contentPadding = pageRoom()) {
            items(shown.size, key = { shown[it].id }) { i ->
                val target = shown[i]
                ChoiceRow(target.title, target.id in picked) {
                    picked = if (target.id in picked) picked - target.id else picked + target.id
                }
            }
        }
        PrimaryButton(
            if (picked.isEmpty()) stringResource(R.string.send) else pluralStringResource(R.plurals.forward_send_to, picked.size, picked.size),
            Modifier.fillMaxWidth().padding(16.dp, 8.dp),
            enabled = picked.isNotEmpty(),
        ) { onSend(targets.map { it.id }.filter { it in picked }) }
    }
}
