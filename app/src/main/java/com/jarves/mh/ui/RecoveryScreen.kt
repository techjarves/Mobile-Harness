package com.jarves.mh.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jarves.mh.CrashGuard
import com.jarves.mh.R

/**
 * Shown instead of the normal UI after repeated start-up crashes or launches that never became
 * usable. It deliberately avoids MainViewModel so it can open even when loading saved state fails.
 */
@Composable
fun RecoveryScreen(onTryAgain: () -> Unit) {
    val context = LocalContext.current
    val crashReport = remember { CrashGuard.lastCrashReport(context) }
    var chatsMoved by remember { mutableStateOf(false) }
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                stringResource(R.string.recovery_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(stringResource(R.string.recovery_body), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onTryAgain, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.recovery_try_again))
            }
            OutlinedButton(
                onClick = {
                    val moved = CrashGuard.quarantineChats(context)
                    chatsMoved = true
                    Toast.makeText(
                        context,
                        if (moved != null) context.getString(R.string.recovery_chats_moved, moved.name)
                        else context.getString(R.string.recovery_chats_nothing),
                        Toast.LENGTH_LONG,
                    ).show()
                },
                enabled = !chatsMoved,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.recovery_hide_chats))
            }
            Text(stringResource(R.string.recovery_hide_chats_help), style = MaterialTheme.typography.bodySmall)
            if (crashReport != null) {
                TextButton(
                    onClick = { copyToClipboard(context, crashReport) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.recovery_copy_details))
                }
                Text(
                    crashReport.lineSequence().take(8).joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("Mobile Harness crash report", text))
    Toast.makeText(context, context.getString(R.string.recovery_copied), Toast.LENGTH_SHORT).show()
}
