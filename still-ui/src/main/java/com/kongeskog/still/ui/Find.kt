package com.kongeskog.still.ui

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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.mudita.mmd.components.text_field.TextFieldMMD

/** What someone not among the contacts is looked up by, as in Signal's "Find by". */
enum class FindMode { PhoneNumber, Username }

/** Where looking someone up on Signal has got. */
enum class FindUi { Idle, Busy, Invalid, NotFound, NetworkError }

/** True when [text] can be a phone number: digits and the signs numbers are written with, five digits or more. */
fun looksLikePhoneNumber(text: String): Boolean {
    val t = text.trim()
    return t.isNotEmpty() && t.all { it.isDigit() || it in " +-/()." } && t.count(Char::isDigit) in 5..15
}

/** True when [text] has the shape of a Signal username, such as "ada.42". */
fun looksLikeUsername(text: String): Boolean = USERNAME.matches(text.trim().removePrefix("@"))

private val USERNAME = Regex("[A-Za-z_][A-Za-z0-9_]{2,31}\\.[0-9]{2,}")

/** Finds someone on Signal by phone number or by username, to write to them. */
@Composable
fun FindScreen(mode: FindMode, initial: String, state: FindUi, onBack: () -> Unit, onFind: (String) -> Unit) {
    var field by remember(mode) { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
    // An error is about what was looked up; once the text changes it no longer applies.
    var asked by remember(mode) { mutableStateOf(initial.trim()) }
    val text = field.text.trim()
    val busy = state == FindUi.Busy
    val find = { if (text.isNotEmpty() && !busy) { asked = text; onFind(text) } }
    val phone = mode == FindMode.PhoneNumber
    val name = stringResource(if (phone) R.string.find_phone_number else R.string.find_username)
    Screen(name, onBack, label = stringResource(R.string.new_message)) {
        Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp)) {
            TextFieldMMD(
                value = field, onValueChange = { field = it }, modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodyLarge, singleLine = true, enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = if (phone) KeyboardType.Phone else KeyboardType.Text, imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { find() }),
                placeholder = { TextMMD(name, style = MaterialTheme.typography.bodyLarge) },
            )
            if (!phone) TextMMD(stringResource(R.string.find_username_hint), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
            val problem = when {
                text != asked -> null
                state == FindUi.Invalid -> stringResource(if (phone) R.string.find_invalid_phone_number else R.string.find_invalid_username)
                state == FindUi.NotFound -> if (phone) stringResource(R.string.find_not_signal_user, asked) else stringResource(R.string.find_username_not_found)
                state == FindUi.NetworkError -> stringResource(R.string.find_network_error)
                else -> null
            }
            if (problem != null) TextMMD(problem, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
        }
        PrimaryButton(
            stringResource(if (busy) R.string.find_busy else R.string.find_next), Modifier.fillMaxWidth().padding(16.dp, 8.dp),
            enabled = text.isNotEmpty() && !busy, onClick = find,
        )
    }
}
