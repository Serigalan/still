package com.kongeskog.still.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.mudita.mmd.components.text_field.TextFieldMMD

/** Where looking someone up on Signal has got. */
enum class FindUi { Idle, Busy, NumberNotFound, UsernameNotFound, Invalid, Offline, Failed }

/** True when [text] reads as a username rather than a phone number: it has a letter in it. */
fun looksLikeUsername(text: String): Boolean = text.any { it.isLetter() }

/**
 * Starts a conversation with someone not among the contacts, by phone number or by username.
 * Which of the two is told from what is typed.
 */
@Composable
fun FindScreen(initial: String, state: FindUi, onBack: () -> Unit, onFind: (String) -> Unit) {
    var field by remember { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
    val text = field.text.trim()
    val busy = state == FindUi.Busy
    val find = { if (text.isNotEmpty() && !busy) onFind(text) }
    Screen(stringResource(R.string.find_title), onBack) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextFieldMMD(
                value = field, onValueChange = { field = it }, modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodyLarge, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { find() }),
                placeholder = { TextMMD(stringResource(R.string.find_placeholder), style = MaterialTheme.typography.bodyLarge) },
            )
            TextMMD(stringResource(R.string.find_hint), style = MaterialTheme.typography.bodyMedium)
            val problem = when (state) {
                FindUi.NumberNotFound -> R.string.find_number_not_found
                FindUi.UsernameNotFound -> R.string.find_username_not_found
                FindUi.Invalid -> R.string.find_invalid
                FindUi.Offline -> R.string.find_offline
                FindUi.Failed -> R.string.find_failed
                else -> null
            }
            if (problem != null) TextMMD(stringResource(problem), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
            PrimaryButton(
                stringResource(if (busy) R.string.find_busy else R.string.find_button), Modifier.fillMaxWidth(),
                enabled = text.isNotEmpty() && !busy, onClick = find,
            )
        }
    }
}
