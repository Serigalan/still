package com.kongeskog.still.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.rememberPagedState

data class CheckLine(val name: String, val ok: Boolean, val detail: String)

/** Runs the library self-checks and lists the results. Worth a run after a library bump. */
@Composable
fun SpikeScreen(lines: List<CheckLine>, running: Boolean, onBack: () -> Unit, onRun: () -> Unit) {
    Screen(stringResource(R.string.library_checks), onBack) {
        PagedList(rememberPagedState(), Modifier.weight(1f), gap = 16.dp) {
            if (lines.isEmpty() && !running) TextMMD(stringResource(R.string.the_checks_have_not_run_yet), style = KitType.Body)
            lines.forEach { line ->
                Column {
                    TextMMD((if (line.ok) "✓ " else "✗ ") + line.name, style = KitType.Name)
                    TextMMD(line.detail, style = KitType.BodySmall)
                }
            }
            if (running) TextMMD(stringResource(R.string.running), style = KitType.Body)
        }
        PrimaryButton(stringResource(R.string.run_checks), onRun, Modifier.fillMaxWidth().padding(16.dp), enabled = !running)
    }
}
