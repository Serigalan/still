package com.kongeskog.still.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.EntryRow
import com.serigalan.kompakt.kit.Ink
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.ListRow
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.PagedRows
import com.serigalan.kompakt.kit.Rule
import com.serigalan.kompakt.kit.SectionHeading
import com.serigalan.kompakt.kit.rememberPagedState

/** How a part of a message's text looks, as Signal marks it. */
enum class TextMark { Bold, Italic, Spoiler, Strikethrough, Monospace }

/** A marked part of a message's text: from [start] up to [end], counted as Kotlin strings count. */
data class MarkUi(val start: Int, val end: Int, val mark: TextMark)

/** The preview of a link: its page's title and description, and the site it is on. */
data class PreviewUi(val url: String, val title: String?, val description: String?, val site: String)

/** A contact card. [canMessage] when Still knows someone on Signal with one of its numbers. */
data class ContactCardUi(val name: String, val numbers: List<String>, val canMessage: Boolean)

/** A photo or video that can be viewed once. */
enum class ViewOnceUi { Photo, Video, Viewed }

/**
 * A message's text with its styles and underlined links. Each spoiler takes a line of its own:
 * a button as wide as the message that unfolds what it hides below it, and folds it away
 * again. The button stays where it is, so a second tap lands on it too.
 */
@Composable
fun MessageText(
    body: String,
    marks: List<MarkUi>,
    style: TextStyle,
    fontWeight: FontWeight?,
    onLink: (String) -> Unit,
    /** Which message this is, so that a spoiler shown stays shown while the message is on screen. */
    key: Any,
) {
    val links = remember(body) { findLinks(body) }
    var revealed by remember(key) { mutableStateOf(emptySet<Int>()) }
    if (marks.isEmpty() && links.isEmpty()) {
        TextMMD(body, style = style, fontWeight = fontWeight)
        return
    }
    val full = remember(body, marks, links) {
        buildAnnotatedString {
            append(body)
            marks.forEach { m ->
                val span = when (m.mark) {
                    TextMark.Bold -> SpanStyle(fontWeight = FontWeight.Bold)
                    TextMark.Italic -> SpanStyle(fontStyle = FontStyle.Italic)
                    TextMark.Strikethrough -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                    TextMark.Monospace -> SpanStyle(fontFamily = FontFamily.Monospace)
                    TextMark.Spoiler -> null
                }
                if (span != null) addStyle(span, m.start.coerceIn(0, body.length), m.end.coerceIn(0, body.length))
            }
            // Underlined, as links are on paper; a tap opens the page inside Still.
            links.forEach { (range, url) ->
                addLink(
                    LinkAnnotation.Clickable(url, TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline))) { onLink(url) },
                    range.first, range.last + 1,
                )
            }
        }
    }
    val spoilers = remember(body, marks) { spoilerRanges(marks, body) }
    if (spoilers.isEmpty()) {
        TextMMD(full, style = style, fontWeight = fontWeight)
        return
    }
    // As wide as the widest line of text, so that a button fills the message without widening it.
    Column(Modifier.width(IntrinsicSize.Max)) {
        var at = 0
        spoilers.forEachIndexed { i, range ->
            full.trimmed(at, range.first)?.let { TextMMD(it, style = style, fontWeight = fontWeight) }
            val open = i in revealed
            InlineButton(
                stringResource(if (open) R.string.spoiler_collapse else R.string.spoiler_expand),
                { revealed = if (open) revealed - i else revealed + i },
                Modifier.padding(vertical = 6.dp).fillMaxWidth(),
            )
            if (open) {
                full.trimmed(range.first, range.last + 1)?.let { hidden ->
                    // Set off by a line at its side, as a quote is, so it reads apart from the rest.
                    Row(Modifier.padding(bottom = 6.dp).height(IntrinsicSize.Min)) {
                        Box(Modifier.width(2.dp).fillMaxHeight().background(Ink))
                        TextMMD(hidden, Modifier.padding(start = 8.dp), style = style, fontWeight = fontWeight)
                    }
                }
            }
            at = range.last + 1
        }
        full.trimmed(at, full.length)?.let { TextMMD(it, style = style, fontWeight = fontWeight) }
    }
}

/** The part from [start] to [end] without the spaces and line breaks around it; null if nothing is left. */
private fun AnnotatedString.trimmed(start: Int, end: Int): AnnotatedString? {
    var from = start
    var to = end
    while (from < to && text[from].isWhitespace()) from++
    while (to > from && text[to - 1].isWhitespace()) to--
    return if (from < to) subSequence(from, to) else null
}

/**
 * The parts marked as spoilers, overlapping ones joined, in order. Punctuation right after one
 * goes with it, so that no line holds a lone full stop.
 */
private fun spoilerRanges(marks: List<MarkUi>, body: String): List<IntRange> =
    joinedSpoilers(marks, body.length).let { ranges ->
        ranges.mapIndexed { i, r ->
            val limit = ranges.getOrNull(i + 1)?.first ?: body.length
            var end = r.last + 1
            while (end < limit && !body[end].isWhitespace() && !body[end].isLetterOrDigit()) end++
            r.first until end
        }
    }

private fun joinedSpoilers(marks: List<MarkUi>, length: Int): List<IntRange> {
    val sorted = marks.filter { it.mark == TextMark.Spoiler }
        .map { it.start.coerceIn(0, length) until it.end.coerceIn(0, length) }
        .filter { !it.isEmpty() }
        .sortedBy { it.first }
    val joined = mutableListOf<IntRange>()
    for (r in sorted) {
        val last = joined.lastOrNull()
        if (last != null && r.first <= last.last + 1) {
            joined[joined.lastIndex] = last.first..maxOf(last.last, r.last)
        } else {
            joined += r
        }
    }
    return joined
}

/** The title and description of a linked page, framed below the text; a tap opens the page. */
@Composable
fun LinkPreviewBox(preview: PreviewUi, onOpen: () -> Unit) {
    Column(
        Modifier
            .padding(top = 8.dp)
            .widthIn(max = 280.dp)
            .border(1.dp, Ink, RoundedCornerShape(8.dp))
            .clickable(onClick = onOpen)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        if (preview.title != null) TextMMD(preview.title, style = KitType.Name, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (preview.description != null) TextMMD(preview.description, style = KitType.BodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
        TextMMD(preview.site, Modifier.padding(top = 4.dp), style = KitType.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A contact card: name and numbers, and what can be done with them. */
@Composable
fun ContactCard(card: ContactCardUi, onMessage: () -> Unit, onSave: () -> Unit) {
    Column(Modifier.widthIn(min = 200.dp, max = 280.dp)) {
        TextMMD(stringResource(R.string.shared_contact), style = KitType.Caption)
        TextMMD(card.name, Modifier.padding(top = 4.dp), style = KitType.Name, maxLines = 2, overflow = TextOverflow.Ellipsis)
        card.numbers.forEach { TextMMD(it, style = KitType.Body, maxLines = 1) }
        // One button under the other, each as wide as the card: long labels stay whole.
        if (card.canMessage) InlineButton(stringResource(R.string.write_message), onMessage, Modifier.padding(top = 8.dp).fillMaxWidth())
        if (card.numbers.isNotEmpty()) InlineButton(stringResource(R.string.add_to_contacts), onSave, Modifier.padding(top = 8.dp).fillMaxWidth())
    }
}

/** A photo that can be viewed once: a button until it is, then a plain line saying so. */
@Composable
fun ViewOnceItem(state: ViewOnceUi, onView: () -> Unit) {
    when (state) {
        ViewOnceUi.Photo -> Column {
            TextMMD(stringResource(R.string.view_once_photo), style = KitType.Caption)
            InlineButton(stringResource(R.string.view_once_view), onView, Modifier.padding(top = 6.dp))
        }
        ViewOnceUi.Video -> TextMMD(stringResource(R.string.view_once_video), style = KitType.Body)
        ViewOnceUi.Viewed -> TextMMD(stringResource(R.string.view_once_viewed), style = KitType.Body, fontStyle = FontStyle.Italic)
    }
}

/** The line above the first message that was not read yet. */
@Composable
fun UnreadDivider() {
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Rule(Modifier.weight(1f), thickness = 2.dp)
        TextMMD(stringResource(R.string.new_messages), Modifier.padding(horizontal = 10.dp), style = SmallBold)
        Rule(Modifier.weight(1f), thickness = 2.dp)
    }
}

/** Who reacted to a message, one row each. */
data class ReactionUi(val name: String, val emoji: String)

@Composable
fun ReactionsScreen(reactions: List<ReactionUi>, onBack: () -> Unit) {
    Screen(stringResource(R.string.reactions), onBack) {
        PagedRows(reactions.size, rowHeight = 60.dp) { i ->
            ListRow {
                TextMMD(reactions[i].name, Modifier.weight(1f), style = KitType.Name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextMMD(reactions[i].emoji, Modifier.padding(start = 8.dp), style = KitType.BodyLarge)
            }
        }
    }
}

/** When a message was sent, received and edited, and who got and read it. */
data class MessageInfoUi(
    /** Label and time, such as "Sent" and "18 Dec, 14:02". */
    val times: List<Pair<String, String>>,
    /** For an outgoing message: each recipient with what is known, such as "Read 14:05". */
    val recipients: List<Pair<String, String>>,
)

@Composable
fun MessageInfoScreen(state: MessageInfoUi, onBack: () -> Unit) {
    Screen(stringResource(R.string.message_info), onBack) {
        PagedList(rememberPagedState(), inset = false) {
            state.times.forEach { (label, time) -> EntryRow(label, time, bold = false) }
            if (state.recipients.isNotEmpty()) SectionHeading(stringResource(R.string.info_recipients))
            state.recipients.forEach { (name, status) -> EntryRow(name, status) }
        }
    }
}

/** The bar of the photo of a view-once message: says that closing deletes it. */
@Composable
fun ViewOnceNote() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        TextMMD(stringResource(R.string.view_once_hint), style = KitType.BodySmall)
    }
}
