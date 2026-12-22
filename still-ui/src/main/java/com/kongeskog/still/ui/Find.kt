package com.kongeskog.still.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.serigalan.kompakt.kit.InputField
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.rememberPagedState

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

/**
 * Finds someone on Signal by phone number or by username, to write to them. A phone number goes
 * with the calling code of a country, at first the one of the phone's language. Something given
 * as [initial] is looked up at once.
 */
@Composable
fun FindScreen(mode: FindMode, initial: String, state: FindUi, onBack: () -> Unit, onFind: (String) -> Unit) {
    var field by remember(mode) { mutableStateOf(initial) }
    var picked by remember { mutableStateOf(systemCountry()) }
    var picking by remember { mutableStateOf(false) }
    // An error is about what was looked up; once that changes it no longer applies.
    var asked by remember(mode) { mutableStateOf("") }
    val phone = mode == FindMode.PhoneNumber
    val text = field.trim()
    val country = countryOf(text, picked) ?: picked
    val wanted = if (phone) internationalNumber(text, country) else text
    val busy = state == FindUi.Busy
    val find = { if (text.isNotEmpty() && !busy) { asked = wanted; onFind(wanted) } }
    LaunchedEffect(mode, initial) { if (initial.isNotBlank()) find() }
    if (picking) {
        BackHandler { picking = false }
        CountryScreen(country, onBack = { picking = false }) {
            // A code typed with the number gives way to the one picked.
            field = withoutCallingCode(field)
            picked = it
            picking = false
        }
        return
    }
    val name = stringResource(if (phone) R.string.find_phone_number else R.string.find_username)
    Screen(stringResource(if (phone) R.string.find_by_phone_number else R.string.find_by_username), onBack) {
        PagedList(rememberPagedState(), Modifier.weight(1f), inset = false) {
            if (phone) MenuRow(stringResource(R.string.country_code), { if (!busy) picking = true }, country.label())
            InputField(
                null, field, { field = it }, hint = name, enabled = !busy,
                keyboardType = if (phone) KeyboardType.Phone else KeyboardType.Text, autoCorrect = false, onImeAction = find,
            )
            if (!phone) Paragraph(stringResource(R.string.find_username_hint), KitType.BodySmall)
            val problem = when {
                wanted != asked -> null
                state == FindUi.Invalid -> stringResource(if (phone) R.string.find_invalid_phone_number else R.string.find_invalid_username)
                state == FindUi.NotFound -> if (phone) stringResource(R.string.find_not_signal_user, asked) else stringResource(R.string.find_username_not_found)
                state == FindUi.NetworkError -> stringResource(R.string.find_network_error)
                else -> null
            }
            if (problem != null) Problem(problem)
        }
        PrimaryButton(
            stringResource(if (busy) R.string.find_busy else R.string.find_next), find, Modifier.fillMaxWidth().padding(16.dp, 8.dp),
            enabled = text.isNotEmpty() && !busy,
        )
    }
}
