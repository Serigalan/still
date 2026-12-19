package com.kongeskog.still.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.mudita.mmd.components.text_field.TextFieldMMD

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
        when (state) {
            ProfileUi.Loading -> TextMMD(stringResource(R.string.working), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
            ProfileUi.Offline -> TextMMD(stringResource(R.string.profile_offline), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
            is ProfileUi.Ready -> Column(Modifier.fillMaxSize().pagedScroll(rememberScrollState())) {
                NavRow(stringResource(R.string.profile_name), state.name, onName)
                NavRow(stringResource(R.string.about_me), state.about.ifBlank { stringResource(R.string.about_hint) }, onAbout)
                NavRow(stringResource(R.string.profile_username), state.username ?: stringResource(R.string.set_up_username), onUsername)
            }
        }
    }
}

/** What saving says: nothing yet, busy, or why it did not work. */
data class SaveUi(val busy: Boolean = false, val error: String? = null)

@Composable
private fun SaveButton(save: SaveUi, enabled: Boolean, onClick: () -> Unit) {
    save.error?.let { TextMMD(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium) }
    PrimaryButton(
        if (save.busy) stringResource(R.string.working) else stringResource(R.string.save),
        Modifier.fillMaxWidth().padding(horizontal = 16.dp), enabled = enabled && !save.busy, onClick = onClick,
    )
}

/** Given name, which Signal needs, and family name, which it does not. */
@Composable
fun ProfileNameScreen(given: String, family: String, save: SaveUi, onBack: () -> Unit, onSave: (String, String) -> Unit) {
    var first by remember { mutableStateOf(given) }
    var last by remember { mutableStateOf(family) }
    Screen(stringResource(R.string.profile_name), onBack) {
        Column(Modifier.fillMaxSize().pagedScroll(rememberScrollState())) {
            TextFieldMMD(
                value = first, onValueChange = { first = it.take(NAME_LIMIT) }, modifier = Modifier.fillMaxWidth().padding(16.dp),
                textStyle = MaterialTheme.typography.bodyLarge, singleLine = true,
                placeholder = { TextMMD(stringResource(R.string.first_name), style = MaterialTheme.typography.bodyLarge) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            )
            TextFieldMMD(
                value = last, onValueChange = { last = it.take(NAME_LIMIT) }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
                textStyle = MaterialTheme.typography.bodyLarge, singleLine = true,
                placeholder = { TextMMD(stringResource(R.string.last_name), style = MaterialTheme.typography.bodyLarge) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            )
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
        Column(Modifier.fillMaxSize().pagedScroll(rememberScrollState())) {
            TextFieldMMD(
                value = text, onValueChange = { text = it.replace('\n', ' ').take(ABOUT_LIMIT) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp).padding(16.dp),
                textStyle = MaterialTheme.typography.bodyLarge,
                placeholder = { TextMMD(stringResource(R.string.about_hint), style = MaterialTheme.typography.bodyLarge) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            TextMMD("${text.length}/$ABOUT_LIMIT", Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp), style = MaterialTheme.typography.bodySmall)
            SaveButton(save, enabled = text.trim() != current.trim()) { onSave(text.trim()) }
        }
    }
}

/**
 * The username: a name and, after the dot, a number of at least two digits. Left empty, the
 * number is picked as Signal's apps pick it. Removing the username takes a second tap.
 */
@Composable
fun UsernameScreen(current: String?, save: SaveUi, onBack: () -> Unit, onSave: (String, String) -> Unit, onDelete: () -> Unit) {
    val parts = current?.substringBeforeLast('.') to current?.substringAfterLast('.', "")
    var nickname by remember { mutableStateOf(parts.first.orEmpty()) }
    var number by remember { mutableStateOf(parts.second.orEmpty()) }
    var deleting by remember { mutableStateOf(false) }
    Screen(stringResource(R.string.profile_username), onBack, label = current) {
        Column(Modifier.fillMaxSize().pagedScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextFieldMMD(
                    value = nickname, onValueChange = { nickname = it.filter { c -> c.isLetterOrDigit() || c == '_' }.take(32) },
                    modifier = Modifier.weight(1f), textStyle = MaterialTheme.typography.bodyLarge, singleLine = true,
                    placeholder = { TextMMD(stringResource(R.string.username_name), style = MaterialTheme.typography.bodyLarge) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, keyboardType = KeyboardType.Ascii),
                )
                TextMMD(".", style = MaterialTheme.typography.titleLarge)
                TextFieldMMD(
                    value = number, onValueChange = { number = it.filter(Char::isDigit).take(9) },
                    modifier = Modifier.width(88.dp), textStyle = MaterialTheme.typography.bodyLarge, singleLine = true,
                    placeholder = { TextMMD("00", style = MaterialTheme.typography.bodyLarge) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            TextMMD(stringResource(R.string.username_rules), Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp), style = MaterialTheme.typography.bodyMedium)
            val next = if (number.isBlank()) nickname else "$nickname.$number"
            SaveButton(save, enabled = nickname.length >= 3 && next != current) { onSave(nickname, number) }
            if (current != null) {
                TextMMD("", Modifier.padding(8.dp))
                ListRow(
                    stringResource(if (deleting) R.string.tap_again_to_delete_username else R.string.delete_username),
                    onClick = { if (deleting) { deleting = false; onDelete() } else deleting = true },
                )
            }
        }
    }
}
