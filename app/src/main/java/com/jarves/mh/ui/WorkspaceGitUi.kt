package com.jarves.mh.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.jarves.mh.R
import com.jarves.mh.runtime.WorkspaceGitDiff
import com.jarves.mh.runtime.WorkspaceGitStatus

@Composable
internal fun WorkspaceGitBadge(status: WorkspaceGitStatus) {
    val labels = when {
        status.conflicted -> listOf(stringResource(R.string.ws_git_conflicted))
        status.untracked -> listOf(stringResource(R.string.ws_git_untracked))
        else -> listOfNotNull(
            if (status.staged) stringResource(R.string.ws_git_staged) else null,
            if (status.modified) stringResource(R.string.ws_git_modified) else null,
        )
    }
    Row(Modifier.padding(start = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        labels.forEach { label ->
            Text(label, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkspaceGitDiffDialog(diff: WorkspaceGitDiff, onClose: () -> Unit) {
    val staged = remember(diff.staged) { diff.staged.lines() }
    val working = remember(diff.working) { diff.working.lines() }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(topBar = {
            TopAppBar(
                title = { Text(diff.path, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.cancel))
                    }
                },
            )
        }) { insets ->
            SelectionContainer(Modifier.padding(insets)) {
                LazyColumn(contentPadding = PaddingValues(16.dp)) {
                    when {
                        diff.loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                        diff.failed -> item { Text(stringResource(R.string.ws_git_diff_failed)) }
                        diff.staged.isBlank() && diff.working.isBlank() ->
                            item { Text(stringResource(R.string.ws_git_no_diff)) }
                        else -> {
                            if (diff.staged.isNotBlank()) {
                                item { GitDiffHeading(stringResource(R.string.ws_git_staged)) }
                                items(staged) { GitDiffText(it) }
                            }
                            if (diff.working.isNotBlank()) {
                                item { GitDiffHeading(stringResource(R.string.ws_git_working)) }
                                items(working) { GitDiffText(it) }
                            }
                            if (diff.truncated) item { Text(stringResource(R.string.ws_git_diff_truncated)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GitDiffHeading(title: String) {
    Text(title, Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun GitDiffText(line: String) {
    val color = when {
        line.startsWith("+++") || line.startsWith("---") || line.startsWith("@@") ->
            MaterialTheme.colorScheme.onSurfaceVariant
        line.startsWith("+") -> MaterialTheme.colorScheme.primary
        line.startsWith("-") -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    Text(line, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = color)
}
