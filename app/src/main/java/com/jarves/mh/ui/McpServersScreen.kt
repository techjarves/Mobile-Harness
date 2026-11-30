package com.jarves.mh.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.jarves.mh.R
import com.jarves.mh.model.AgentKind
import com.jarves.mh.runtime.ManagedMcpServer
import com.jarves.mh.runtime.ManagedMcpServers
import com.jarves.mh.runtime.McpTransport
import com.jarves.mh.runtime.importMcpServers
import com.jarves.mh.runtime.mcpTransport
import com.jarves.mh.runtime.testMcpConnection
import com.jarves.mh.runtime.validateMcpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private data class McpEditor(val server: ManagedMcpServer? = null, val importJson: Boolean = false)

private sealed interface McpTestStatus {
    data object Running : McpTestStatus
    data class Connected(val tools: List<String>) : McpTestStatus
    data class Failed(val message: String) : McpTestStatus
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun McpServersScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { ManagedMcpServers(context) }
    val scope = rememberCoroutineScope()
    var servers by remember { mutableStateOf<List<ManagedMcpServer>?>(null) }
    var editor by remember { mutableStateOf<McpEditor?>(null) }
    var remove by remember { mutableStateOf<ManagedMcpServer?>(null) }
    val testStatuses = remember { mutableStateMapOf<String, McpTestStatus>() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var editorError by remember { mutableStateOf<String?>(null) }
    var addMenu by remember { mutableStateOf(false) }
    val failure = stringResource(R.string.mcp_operation_failed)

    fun test(server: ManagedMcpServer) {
        if (testStatuses[server.name] == McpTestStatus.Running) return
        testStatuses[server.name] = McpTestStatus.Running
        scope.launch {
            try {
                testStatuses[server.name] = McpTestStatus.Connected(testMcpConnection(context, server))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                testStatuses[server.name] = McpTestStatus.Failed(failed.localizedMessage ?: failure)
            }
        }
    }

    fun operation(inEditor: Boolean = false, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        editorError = null
        scope.launch {
            try {
                action()
                servers = withContext(Dispatchers.IO) { store.list() }
                if (inEditor) editor = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                if (inEditor) editorError = failed.localizedMessage ?: failure
                else error = failed.localizedMessage ?: failure
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(store) { operation {} }
    BackHandler { if (!busy) onBack() }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.mcp_title), fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(enabled = !busy, onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                    }
                },
                actions = {
                    Box {
                        TextButton(enabled = !busy, onClick = { addMenu = true }) {
                            Icon(Icons.Default.Add, contentDescription = null)
                            Text(stringResource(R.string.mcp_add_server))
                        }
                        DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.mcp_add_server)) },
                                onClick = { addMenu = false; editor = McpEditor(); editorError = null },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.mcp_import_json)) },
                                onClick = { addMenu = false; editor = McpEditor(importJson = true); editorError = null },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets)) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (servers?.isEmpty() == true && error == null) {
                Box(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.mcp_empty_list),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    error?.let { message ->
                        item { Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                    }
                    items(servers.orEmpty(), key = { it.name }) { server ->
                        McpServerCard(
                            server = server,
                            busy = busy,
                            testStatus = testStatuses[server.name],
                            onTest = { test(server) },
                            onEdit = { editor = McpEditor(server); editorError = null },
                            onToggle = { operation { withContext(Dispatchers.IO) { store.toggle(server.name) } } },
                            onRemove = { remove = server },
                        )
                    }
                }
            }
        }
    }
    editor?.let { form ->
        McpEditorDialog(form, busy, editorError, onDismiss = { if (!busy) editor = null }) { entries ->
            operation(inEditor = true) {
                withContext(Dispatchers.IO) { store.put(entries, replacing = form.server?.name) }
                form.server?.name?.let(testStatuses::remove)
            }
        }
    }
    remove?.let { server ->
        AlertDialog(
            onDismissRequest = { remove = null },
            title = { Text(stringResource(R.string.mcp_remove_server)) },
            text = { Text(stringResource(R.string.mcp_remove_confirm, server.name)) },
            confirmButton = {
                TextButton(onClick = {
                    remove = null
                    operation {
                        withContext(Dispatchers.IO) { store.remove(server.name) }
                        testStatuses.remove(server.name)
                    }
                }) { Text(stringResource(R.string.action_remove), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { remove = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun McpServerCard(
    server: ManagedMcpServer,
    busy: Boolean,
    testStatus: McpTestStatus?,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onToggle: () -> Unit,
    onRemove: () -> Unit,
) {
    val transport = mcpTransport(server.config)
    val testing = testStatus == McpTestStatus.Running
    var menu by remember { mutableStateOf(false) }
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(server.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(when (transport) {
                            McpTransport.HTTP -> R.string.mcp_remote_http
                            McpTransport.STDIO -> R.string.mcp_local_stdio
                            null -> R.string.mcp_legacy_transport
                        }),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        if (server.enabled) server.agents.joinToString(", ") { it.title } else stringResource(R.string.skills_disabled),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Box {
                    IconButton(enabled = !busy && !testing, onClick = { menu = true }) {
                        Icon(Icons.Default.MoreVert, stringResource(R.string.mcp_server_options, server.name))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            enabled = transport != null,
                            text = { Text(stringResource(R.string.mcp_edit_server)) },
                            onClick = { menu = false; onEdit() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(if (server.enabled) R.string.skills_disable else R.string.skills_enable)) },
                            onClick = { menu = false; onToggle() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.mcp_remove_server), color = MaterialTheme.colorScheme.error) },
                            onClick = { menu = false; onRemove() },
                        )
                    }
                }
            }
            if (transport != null) {
                OutlinedButton(enabled = !busy && !testing, onClick = onTest) {
                    if (testing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(stringResource(if (testing) R.string.mcp_testing else R.string.mcp_connection_test))
                }
            }
            when (testStatus) {
                is McpTestStatus.Connected -> {
                    val tools = testStatus.tools
                    Text(stringResource(R.string.mcp_tools_found, tools.size), style = MaterialTheme.typography.labelLarge)
                    if (tools.isNotEmpty()) Text(tools.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                }
                is McpTestStatus.Failed -> Text(
                    testStatus.message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
                else -> Unit
            }
        }
    }
}

@Composable
private fun McpEditorDialog(
    form: McpEditor,
    busy: Boolean,
    saveError: String?,
    onDismiss: () -> Unit,
    onSave: (List<ManagedMcpServer>) -> Unit,
) {
    val previous = form.server
    var agents by remember(form) { mutableStateOf(previous?.agents ?: AgentKind.entries.toSet()) }
    var transport by remember(form) { mutableStateOf(previous?.let { mcpTransport(it.config) } ?: McpTransport.HTTP) }
    var name by remember(form) { mutableStateOf(previous?.name.orEmpty()) }
    var json by remember(form) { mutableStateOf("") }
    var url by remember(form) {
        mutableStateOf(previous?.config?.optString("url").orEmpty().ifBlank {
            previous?.config?.optString("serverUrl").orEmpty()
        })
    }
    var command by remember(form) { mutableStateOf(previous?.config?.optString("command").orEmpty()) }
    val originalArgs = previous?.config?.optJSONArray("args")
    val originalArgsText = remember(form) {
        originalArgs?.let { array -> (0 until array.length()).joinToString("\n", transform = array::getString) }.orEmpty()
    }
    var args by remember(form) { mutableStateOf(originalArgsText) }
    val priorHeaders = remember(form) { JSONObject(previous?.config?.optJSONObject("headers")?.toString() ?: "{}") }
    val bearerHeader = remember(form) {
        priorHeaders.keys().asSequence().firstOrNull { it.equals("Authorization", true) &&
            priorHeaders.optString(it).startsWith("Bearer ", true) }
    }
    var bearer by remember(form) {
        mutableStateOf(bearerHeader?.let { priorHeaders.optString(it).substringAfter(' ') }.orEmpty())
    }
    var advanced by remember(form) { mutableStateOf(false) }
    var headers by remember(form) {
        val copy = JSONObject(priorHeaders.toString())
        bearerHeader?.let(copy::remove)
        mutableStateOf(if (copy.length() > 0) copy.toString(2) else "")
    }
    var environment by remember(form) { mutableStateOf(previous?.config?.optJSONObject("env")?.toString(2).orEmpty()) }
    var localError by remember(form) { mutableStateOf<String?>(null) }

    fun buildEntries(): List<ManagedMcpServer> {
        if (form.importJson) return importMcpServers(json, agents)
        val config = JSONObject(previous?.config?.toString() ?: "{}")
        listOf("type", "url", "serverUrl", "command", "args", "headers", "env").forEach(config::remove)
        if (transport == McpTransport.HTTP) {
            val customHeaders = if (headers.isBlank()) JSONObject() else JSONObject(headers)
            if (bearer.isNotBlank()) {
                customHeaders.keys().asSequence().filter { it.equals("Authorization", true) }
                    .toList().forEach(customHeaders::remove)
                customHeaders.put("Authorization", "Bearer ${bearer.trim()}")
            }
            config.remove("cwd")
            config.put("type", "http").put("url", url.trim()).put("headers", customHeaders)
        } else {
            config.put("type", "stdio").put("command", command.trim())
            val values = if (args == originalArgsText && originalArgs != null) originalArgs
                else JSONArray(if (args.isEmpty()) emptyList() else args.lines())
            config.put("args", values)
            if (environment.isNotBlank()) config.put("env", JSONObject(environment))
        }
        val server = ManagedMcpServer(name.trim(), config, agents, previous?.enabled ?: true)
        validateMcpServer(server)
        return listOf(server)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(when {
                form.importJson -> R.string.mcp_import_json
                previous != null -> R.string.mcp_edit_server
                else -> R.string.mcp_add_server
            }))
        },
        text = {
            Column(
                Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()).imePadding(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (form.importJson) {
                    OutlinedTextField(
                        json, { json = it }, label = { Text(stringResource(R.string.mcp_json_label)) },
                        minLines = 4, maxLines = 8, modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = transport == McpTransport.HTTP,
                            onClick = { transport = McpTransport.HTTP },
                            label = { Text(stringResource(R.string.mcp_remote_http)) },
                        )
                        FilterChip(
                            selected = transport == McpTransport.STDIO,
                            onClick = { transport = McpTransport.STDIO },
                            label = { Text(stringResource(R.string.mcp_local_stdio)) },
                        )
                    }
                    OutlinedTextField(
                        name, { name = it }, label = { Text(stringResource(R.string.mcp_server_name)) },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    if (transport == McpTransport.HTTP) {
                        OutlinedTextField(
                            url, { url = it }, label = { Text(stringResource(R.string.mcp_endpoint)) },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            bearer, { bearer = it }, label = { Text(stringResource(R.string.mcp_bearer)) },
                            singleLine = true, visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        OutlinedTextField(
                            command, { command = it }, label = { Text(stringResource(R.string.mcp_command)) },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            args, { args = it }, label = { Text(stringResource(R.string.mcp_args)) },
                            maxLines = 4, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    TextButton(onClick = { advanced = !advanced }) { Text(stringResource(R.string.mcp_advanced)) }
                    if (advanced && transport == McpTransport.HTTP) {
                        OutlinedTextField(
                            headers, { headers = it }, label = { Text(stringResource(R.string.mcp_headers)) },
                            maxLines = 4, modifier = Modifier.fillMaxWidth(),
                        )
                    } else if (advanced) {
                        OutlinedTextField(
                            environment, { environment = it }, label = { Text(stringResource(R.string.mcp_environment)) },
                            maxLines = 4, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                Text(stringResource(R.string.mcp_enable_for), style = MaterialTheme.typography.titleSmall)
                for (agent in AgentKind.entries) {
                    val selected = agent in agents
                    Row(
                        Modifier.fillMaxWidth().toggleable(selected, role = Role.Checkbox) { checked ->
                            agents = if (checked) agents + agent else agents - agent
                        }.padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = selected, onCheckedChange = null)
                        Text(agent.title)
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                (localError ?: saveError)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = !busy, onClick = {
                localError = null
                runCatching { buildEntries() }.onSuccess(onSave).onFailure {
                    localError = if (it is org.json.JSONException) "Enter valid JSON." else it.localizedMessage
                }
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
