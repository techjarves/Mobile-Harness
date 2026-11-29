package com.jarves.mh.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.jarves.mh.R
import com.jarves.mh.network.ReaCapabilities
import com.jarves.mh.network.ReaCompanionClient
import com.jarves.mh.network.ReaMode
import com.jarves.mh.network.ReaTarget
import com.jarves.mh.runtime.OnDeviceRea
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaWorkspace(initialTarget: ReaTarget?, onClose: () -> Unit) {
    val context = LocalContext.current
    val client = remember(context) { ReaCompanionClient(context.applicationContext) }
    val onDevice = remember(context) { OnDeviceRea(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var endpoint by remember { mutableStateOf("http://127.0.0.1:8765") }
    var token by remember { mutableStateOf("") }
    var target by remember { mutableStateOf(initialTarget) }
    var useCompanion by remember { mutableStateOf(false) }
    var companionCapabilities by remember { mutableStateOf<ReaCapabilities?>(null) }
    val capabilities = if (useCompanion) companionCapabilities else OnDeviceRea.capabilities
    var mode by remember { mutableStateOf(preferredReaMode(initialTarget, capabilities)) }
    var expanded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<JSONObject?>(null) }

    fun operation(block: suspend () -> Unit) {
        scope.launch {
            busy = true
            error = null
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.localizedMessage ?: context.getString(R.string.rea_failed)
            } finally {
                busy = false
            }
        }
    }

    val pickTarget = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) operation {
            target = withContext(Dispatchers.IO) { client.target(uri) }
            mode = preferredReaMode(target, capabilities)
            report = null
        }
    }
    val saveReport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val result = report
        if (uri != null && result != null) operation {
            withContext(Dispatchers.IO) {
                checkNotNull(context.contentResolver.openOutputStream(uri)).use { stream ->
                    stream.write(result.toString().toByteArray())
                }
            }
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.rea_analyze)) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.cancel))
                    }
                },
            )
        }) { insets ->
            Column(
                Modifier.fillMaxSize().padding(insets).imePadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !useCompanion, enabled = !busy,
                        onClick = {
                            useCompanion = false
                            mode = preferredReaMode(target, OnDeviceRea.capabilities)
                            error = null
                            report = null
                        },
                        label = { Text(stringResource(R.string.rea_on_phone)) },
                    )
                    FilterChip(
                        selected = useCompanion, enabled = !busy,
                        onClick = {
                            useCompanion = true
                            mode = preferredReaMode(target, companionCapabilities)
                            error = null
                            report = null
                        },
                        label = { Text(stringResource(R.string.rea_companion)) },
                    )
                }
                if (!useCompanion) {
                    Text(stringResource(R.string.rea_on_phone_help), style = MaterialTheme.typography.bodyMedium)
                }
                if (useCompanion) {
                    Text(stringResource(R.string.rea_companion_help), style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = endpoint,
                        onValueChange = { endpoint = it; companionCapabilities = null; mode = null },
                        label = { Text(stringResource(R.string.rea_address)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        enabled = !busy,
                    )
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it; companionCapabilities = null; mode = null },
                        label = { Text(stringResource(R.string.rea_pairing_token)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        enabled = !busy,
                    )
                    OutlinedButton(enabled = !busy && token.isNotBlank(), onClick = {
                        operation {
                            val connected = client.capabilities(endpoint, token.trim())
                            companionCapabilities = connected
                            mode = preferredReaMode(target, connected)
                        }
                    }) { Text(stringResource(R.string.rea_connect)) }

                    capabilities?.let { connected ->
                        Text(stringResource(R.string.rea_connected, connected.version), style = MaterialTheme.typography.labelLarge)
                        if (connected.modes.isEmpty()) Text(stringResource(R.string.rea_no_modes))
                    }
                }
                OutlinedButton(onClick = { pickTarget.launch(arrayOf("*/*")) }, enabled = !busy) {
                    Text(stringResource(R.string.rea_choose_file))
                }
                target?.let { Text(it.name, style = MaterialTheme.typography.bodyMedium) }
                if (capabilities?.modes?.isNotEmpty() == true) {
                    OutlinedButton(onClick = { expanded = true }, enabled = !busy) {
                        Text(mode?.label ?: stringResource(R.string.rea_choose_mode))
                    }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        capabilities?.modes.orEmpty().forEach { option ->
                            DropdownMenuItem(text = { Text(option.label) }, onClick = {
                                mode = option
                                expanded = false
                            })
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !busy && capabilities != null && target != null && mode != null,
                        onClick = {
                            val selected = target ?: return@Button
                            val inspection = mode ?: return@Button
                            val limit = capabilities?.maxInputBytes ?: return@Button
                            report = null
                            operation {
                                report = if (useCompanion) {
                                    client.analyze(endpoint, token.trim(), selected, inspection, limit)
                                } else {
                                    onDevice.analyze(selected, inspection)
                                }
                            }
                        },
                    ) { Text(stringResource(R.string.rea_run)) }
                    if (report != null) OutlinedButton(
                        enabled = !busy,
                        onClick = { saveReport.launch("rea-evidence.json") },
                    ) { Text(stringResource(R.string.rea_save_evidence)) }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                report?.let { result ->
                    val summary = remember(result) { evidenceSummary(result) }
                    Text(stringResource(R.string.rea_evidence), style = MaterialTheme.typography.titleMedium)
                    SelectionContainer {
                        Text(summary, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

private fun preferredReaMode(target: ReaTarget?, capabilities: ReaCapabilities?): ReaMode? {
    val extension = target?.name?.substringAfterLast('.', "")?.lowercase()
    val candidate = when (extension) {
        "apk" -> "android"
        "asar", "js", "mjs", "cjs", "jsx", "ts", "tsx" -> "javascript"
        "macho", "dylib" -> "macho"
        "dll" -> "managed"
        "exe" -> "pe"
        "wasm" -> "wasm"
        "db", "sqlite", "sqlite3" -> "sqlite"
        "pcap", "pcapng" -> "pcap"
        "har" -> "har"
        "saz" -> "saz"
        "qlog" -> "qlog"
        else -> "inventory"
    }
    val modes = capabilities?.modes.orEmpty()
    return modes.firstOrNull { it.id == candidate } ?: modes.firstOrNull { it.id == "inventory" }
}

private fun evidenceSummary(report: JSONObject): String {
    val envelope = report.optJSONObject("evidence")
    val evidence = envelope?.optJSONObject("data") ?: envelope
    val facts = evidence?.opt("normalized_result")
    return buildString {
        appendLine("SHA-256: ${report.optString("uploadSha256")}")
        val evidenceId = evidence?.optString("evidence_id").orEmpty()
        if (evidenceId.isNotBlank()) appendLine("Evidence: $evidenceId")
        val limitations = evidence?.optJSONArray("limitations")
        if (limitations != null) {
            for (index in 0 until limitations.length()) appendLine("• ${limitations.optString(index)}")
        }
        val preview = when (facts) {
            is JSONObject -> facts.toString(2)
            else -> (facts ?: evidence ?: report).toString()
        }
        append(preview.take(10_000))
        if (preview.length > 10_000) append("\n…")
    }
}
