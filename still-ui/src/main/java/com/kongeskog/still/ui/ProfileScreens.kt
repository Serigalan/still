package com.kongeskog.still.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.InputField
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.SecondaryButton
import com.serigalan.kompakt.kit.rememberPagedState

/** The longest given or family name Signal's apps take. */
const val NAME_LIMIT = 26
/** The longest "About" Signal's apps take. */
const val ABOUT_LIMIT = 140

/** The profile screen: still loading, read, or not readable just now. */
sealed interface ProfileUi {
    data object Loading : ProfileUi
    data class Ready(val given: String, val family: String, val about: String, val username: String?) : ProfileUi {
        val name: String get() = listOf(given, family).filter { it.isNotBlank() }.joinToString(" ")
    }
    data object Offline : ProfileUi
}

/** Name, "About" and username, each opening a screen of its own. */
@Composable
fun ProfileScreen(state: ProfileUi, onBack: () -> Unit, onName: () -> Unit, onAbout: () -> Unit, onUsername: () -> Unit) {
    Screen(stringResource(R.string.profile), onBack) {
        PagedList(rememberPagedState(), inset = false) {
            when (state) {
                ProfileUi.Loading -> Paragraph(stringResource(R.string.working))
                ProfileUi.Offline -> Paragraph(stringResource(R.string.profile_offline))
                is ProfileUi.Ready -> {
                    MenuRow(stringResource(R.string.profile_name), onName, state.name)
                    MenuRow(stringResource(R.string.about_me), onAbout, state.about.ifBlank { stringResource(R.string.about_hint) })
                    MenuRow(stringResource(R.string.profile_username), onUsername, state.username ?: stringResource(R.string.set_up_username))
                }
            }
        }
    }
}

/** What saving says: nothing yet, busy, or why it did not work. */
data class SaveUi(val busy: Boolean = false, val error: String? = null)

@Composable
private fun SaveButton(save: SaveUi, enabled: Boolean, onClick: () -> Unit) {
    save.error?.let { Problem(it) }
    PrimaryButton(
        stringResource(if (save.busy) R.string.working else R.string.save), onClick,
        Modifier.acrossPage(), enabled = enabled && !save.busy,
    )
}

/** Given name, which Signal needs, and family name, which it does not. */
@Composable
fun ProfileNameScreen(given: String, family: String, save: SaveUi, onBack: () -> Unit, onSave: (String, String) -> Unit) {
    var first by remember { mutableStateOf(given) }
    var last by remember { mutableStateOf(family) }
    Screen(stringResource(R.string.profile_name), onBack) {
        PagedList(rememberPagedState(), inset = false) {
            InputField(stringResource(R.string.first_name), first, { first = it.take(NAME_LIMIT) }, capitalization = KeyboardCapitalization.Words)
            InputField(stringResource(R.string.last_name), last, { last = it.take(NAME_LIMIT) }, capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done)
            val changed = first.trim() != given.trim() || last.trim() != family.trim()
            SaveButton(save, enabled = first.isNotBlank() && changed) { onSave(first.trim(), last.trim()) }
        }
    }
}

/** A few words about oneself, shown with the profile. */
@Composable
fun AboutScreen(current: String, save: SaveUi, onBack: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(current) }
    Screen(stringResource(R.string.about_me), onBack) {
        PagedList(rememberPagedState(), inset = false) {
            InputField(
                null, text, { text = it.replace('\n', ' ').take(ABOUT_LIMIT) }, hint = stringResource(R.string.about_hint),
                singleLine = false, capitalization = KeyboardCapitalization.Sentences,
            )
            TextMMD("${text.length}/$ABOUT_LIMIT", Modifier.padding(horizontal = 16.dp), style = KitType.Caption)
            SaveButton(save, enabled = text.trim() != current.trim()) { onSave(text.trim()) }
        }
    }
}

/**
 * The username: a name and, after the dot, a number of at least two digits. Left empty, the
 * number is picked as Signal's apps pick it. Removing the username is asked about first.
 */
@Composable
fun UsernameScreen(current: String?, save: SaveUi, onBack: () -> Unit, onSave: (String, String) -> Unit, onDelete: () -> Unit) {
    var nickname by remember { mutableStateOf(current?.substringBeforeLast('.').orEmpty()) }
    var number by remember { mutableStateOf(current?.substringAfterLast('.', "").orEmpty()) }
    val ask = rememberAsk()
    val title = stringResource(R.string.ask_delete_username)
    val delete = stringResource(R.string.delete)
    Screen(stringResource(R.string.profile_username), onBack, label = current) {
        PagedList(rememberPagedState(), inset = false) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                InputField(
                    null, nickname, { nickname = it.filter { c -> c.isLetterOrDigit() || c == '_' }.take(32) }, Modifier.weight(1f),
                    hint = stringResource(R.string.username_name), capitalization = KeyboardCapitalization.None,
                    autoCorrect = false, keyboardType = KeyboardType.Ascii,
                )
                TextMMD(".", Modifier.padding(bottom = 18.dp), style = KitType.Title)
                InputField(
                    null, number, { number = it.filter(Char::isDigit).take(9) }, Modifier.width(112.dp), hint = "00",
                    keyboardType = KeyboardType.Number, imeAction = ImeAction.Done,
                )
            }
            Paragraph(stringResource(R.string.username_rules), KitType.BodySmall)
            val next = if (number.isBlank()) nickname else "$nickname.$number"
            SaveButton(save, enabled = nickname.length >= 3 && next != current) { onSave(nickname, number) }
            if (current != null) {
                SecondaryButton(stringResource(R.string.delete_username), { ask(title, delete, current, onDelete) }, Modifier.acrossPage(), enabled = !save.busy)
            }
        }
    }
}
