package com.kongeskog.still.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.ButtonSize
import com.serigalan.kompakt.kit.ConfirmSheet
import com.serigalan.kompakt.kit.Glyphs
import com.serigalan.kompakt.kit.Header
import com.serigalan.kompakt.kit.HeaderAction
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.LocalBesideBar
import com.serigalan.kompakt.kit.LocalOverlays
import com.serigalan.kompakt.kit.Overlays
import com.serigalan.kompakt.kit.PagedRows
import com.serigalan.kompakt.kit.Paper
import com.serigalan.kompakt.kit.SecondaryButton
import com.serigalan.kompakt.kit.backAction
import com.serigalan.kompakt.kit.pagedItem

/*
 * What every screen is made of comes from the Kompakt Kit (the submodule `kompakt-kit`): the
 * header, rows, pages, buttons, fields, sheets, type and icons. Here is only how Sotto puts
 * them together.
 */

/** A page of the app: the kit's header, and the content below it. */
@Composable
fun Screen(
    title: String,
    onBack: (() -> Unit)? = null,
    /** The small line below the title. */
    label: String? = null,
    onTitle: (() -> Unit)? = null,
    actions: List<HeaderAction> = emptyList(),
    /** The way back is a cross, where the screen is a form or a picker that is closed unchanged. */
    close: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().background(Paper)) {
        val left = when {
            onBack == null -> null
            close -> HeaderAction(Glyphs.Close, stringResource(R.string.close), onClick = onBack)
            else -> backAction(onBack)
        }
        Header(title, label, left, actions, onTitle)
        content()
    }
}

/** A paragraph between the rows of a page, with their margins. */
@Composable
fun Paragraph(text: String, style: TextStyle = KitType.Body) =
    TextMMD(text, Modifier.pagedItem(before = 0.dp).fillMaxWidth().padding(16.dp), style = style)

/** Why something did not work, below the field or above the button it is about. */
@Composable
fun Problem(text: String) =
    TextMMD(
        text, Modifier.pagedItem(before = 0.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        style = KitType.BodySmall, fontWeight = FontWeight.Bold,
    )

/** A button across a page of rows, with their margins, and room above it also where it starts a page. */
@Composable
fun Modifier.acrossPage(): Modifier =
    pagedItem(before = 0.dp).fillMaxWidth().padding(start = 16.dp, end = if (LocalBesideBar.current) 0.dp else 16.dp, top = 12.dp)

/** A button inside a message or a row: the kit's small one, as high as a finger needs. */
@Composable
fun InlineButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, description: String? = null) =
    SecondaryButton(label, onClick, modifier.heightIn(min = 44.dp), ButtonSize.SMALL, icon, description = description)

/** One row of an [EntryList]. */
class Entry(val key: Any, val heading: Boolean = false, val row: @Composable () -> Unit)

/**
 * A list that can be long, such as the contacts, a page at a time: only the rows shown are
 * built. With another [query] it starts at its first page again. All rows are equally high, at
 * least [rowHeight], whether they have a switch, a second line or neither.
 */
@Composable
fun EntryList(entries: List<Entry>, query: String = "", modifier: Modifier = Modifier, rowHeight: Dp = 72.dp) = key(query) {
    PagedRows(entries.size, modifier, rowHeight, key = { entries[it].key }, heading = { entries[it].heading }) { entries[it].row() }
}

/** Asks before something that cannot be taken back, in the kit's sheet. */
class Ask internal constructor(private val overlays: Overlays, private val cancel: String) {
    /** [confirm] names what is done, such as "Delete"; [text] what it is done to, if the title does not. */
    operator fun invoke(title: String, confirm: String, text: String? = null, onConfirm: () -> Unit) = overlays.show {
        ConfirmSheet(
            title = title, text = text, confirm = confirm,
            onConfirm = {
                overlays.dismiss()
                onConfirm()
            },
            dismiss = cancel, onDismiss = overlays::dismiss,
        )
    }
}

/** An [Ask] whose question goes away with the screen that asked it, as when a call comes in. */
@Composable
fun rememberAsk(): Ask {
    val overlays = LocalOverlays.current
    val cancel = stringResource(R.string.cancel)
    DisposableEffect(overlays) { onDispose { overlays.dismiss() } }
    return remember(overlays, cancel) { Ask(overlays, cancel) }
}
