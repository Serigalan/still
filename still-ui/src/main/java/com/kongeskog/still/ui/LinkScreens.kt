package com.kongeskog.still.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.ButtonSize
import com.serigalan.kompakt.kit.Ink
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.SecondaryButton
import com.serigalan.kompakt.kit.rememberPagedState

/** First run: nothing is linked yet. */
@Composable
fun WelcomeScreen(onLink: () -> Unit, onRestore: () -> Unit = {}) {
    Screen("Sotto") {
        PagedList(rememberPagedState(), Modifier.weight(1f)) {
            TextMMD(stringResource(R.string.signal_messages_on_your_kompakt), style = KitType.Name)
            TextMMD(stringResource(R.string.still_joins_your_signal_account_as_a_lin), style = KitType.Body)
            TextMMD(stringResource(R.string.no_signal_account_yet_create_one_in_the_), style = KitType.BodySmall)
            TextMMD(stringResource(R.string.still_is_not_made_by_signal_or_mudita), style = KitType.BodySmall)
        }
        Column(Modifier.padding(16.dp)) {
            PrimaryButton(stringResource(R.string.link_to_signal), onLink, Modifier.fillMaxWidth())
            SecondaryButton(stringResource(R.string.restore_backup), onRestore, Modifier.fillMaxWidth().padding(top = 8.dp), ButtonSize.MEDIUM)
        }
    }
}

sealed interface LinkUi {
    data object Connecting : LinkUi
    data class Code(val url: String) : LinkUi
    data object Registering : LinkUi
    data class Failed(val reason: String) : LinkUi
}

@Composable
fun LinkScreen(state: LinkUi, onBack: () -> Unit, onRetry: () -> Unit) {
    Screen(stringResource(R.string.link_to_signal), onBack) {
        PagedList(rememberPagedState(state::class), Modifier.weight(1f), gap = 8.dp) {
            when (state) {
                LinkUi.Connecting -> TextMMD(stringResource(R.string.connecting_to_signal), style = KitType.Body)
                LinkUi.Registering -> TextMMD(stringResource(R.string.linked_setting_up), style = KitType.Body)
                is LinkUi.Failed -> {
                    TextMMD(stringResource(R.string.linking_did_not_finish), style = KitType.Body)
                    TextMMD(state.reason, style = KitType.BodySmall)
                }
                is LinkUi.Code -> {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { QrCode(state.url, Modifier.size(200.dp)) }
                    Step("1", stringResource(R.string.in_signal_settings_linked_devices_link_a))
                    Step("2", stringResource(R.string.scan_this_code_signal_on_this_phone_phot))
                    Step("3", stringResource(R.string.choose_transfer_message_history))
                }
            }
        }
        val button = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
        when (state) {
            is LinkUi.Failed -> PrimaryButton(stringResource(R.string.try_again), onRetry, button)
            // A code lasts 90 seconds; a fresh one gives the full time for the photo.
            is LinkUi.Code -> SecondaryButton(stringResource(R.string.new_code), onRetry, button)
            else -> Unit
        }
    }
}

@Composable
private fun Step(number: String, text: String) {
    Row(Modifier.fillMaxWidth()) {
        TextMMD(number, Modifier.width(24.dp), style = KitType.Heading)
        TextMMD(text, style = KitType.BodySmall)
    }
}

/** Pure black and white, with whole-pixel modules so the e-ink panel shows no grey edges. */
@Composable
fun QrCode(text: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) {
        QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2))
    }
    Canvas(modifier) {
        val cell = (size.minDimension / matrix.width).toInt().coerceAtLeast(1).toFloat()
        val origin = ((size.minDimension - cell * matrix.width) / 2).toInt().toFloat()
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                if (matrix[x, y]) {
                    drawRect(Ink, Offset(origin + x * cell, origin + y * cell), Size(cell, cell))
                }
            }
        }
    }
}
