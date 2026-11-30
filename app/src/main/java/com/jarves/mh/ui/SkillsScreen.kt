package com.jarves.mh.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jarves.mh.R
import com.jarves.mh.model.AgentKind
import com.jarves.mh.network.DirectorySkill
import com.jarves.mh.network.SkillDirectory
import com.jarves.mh.runtime.AgentSkillSession
import com.jarves.mh.runtime.InstalledSkill
import com.jarves.mh.runtime.OnDeviceRea
import com.jarves.mh.runtime.REA_SKILL
import com.jarves.mh.runtime.RuntimeInstaller
import com.jarves.mh.runtime.SkillImport
import com.jarves.mh.runtime.SkillLibrary
import com.jarves.mh.runtime.featuredSkills
import com.jarves.mh.runtime.readSkill
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val CATALOG_BATCH_SIZE = 20

private val featuredDirectoryIds = featuredSkills.map { feature ->
    val path = feature.url.removePrefix("https://github.com/")
    val repository = path.split('/').take(2).joinToString("/")
    "$repository/${path.substringAfterLast('/')}".lowercase()
}.toSet()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SkillsScreen(
    projectId: String?,
    onBack: () -> Unit,
    onSkillUninstalled: (String) -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    val library = remember(context) { SkillLibrary(context) }
    val rea = remember(context) { OnDeviceRea(context) }
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val focusManager = LocalFocusManager.current
    var installed by remember { mutableStateOf(emptyList<InstalledSkill>()) }
    var runtimeAgents by remember { mutableStateOf(emptySet<AgentKind>()) }
    var reaAgents by remember { mutableStateOf(emptySet<AgentKind>()) }
    var reaReady by remember { mutableStateOf(false) }
    var discover by rememberSaveable { mutableStateOf(true) }
    var query by rememberSaveable { mutableStateOf("") }
    var onlineQuery by remember { mutableStateOf("") }
    var onlineAttempt by remember { mutableStateOf(0) }
    var onlineResults by remember { mutableStateOf<List<DirectorySkill>?>(null) }
    var onlineFailed by remember { mutableStateOf(false) }
    var catalogResults by remember { mutableStateOf(emptyList<DirectorySkill>()) }
    var visibleCatalogCount by remember { mutableStateOf(0) }
    var nextCatalogPage by remember { mutableStateOf<Int?>(0) }
    var catalogFailed by remember { mutableStateOf(false) }
    var expandedSkill by rememberSaveable { mutableStateOf<String?>(null) }
    var showAddMenu by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var projectOnly by rememberSaveable { mutableStateOf(false) }
    var github by rememberSaveable { mutableStateOf(false) }
    var address by rememberSaveable { mutableStateOf("") }
    var staged by remember { mutableStateOf<SkillImport?>(null) }
    var choices by remember { mutableStateOf(emptyList<Pair<File, String>>()) }
    var pendingRemoval by remember { mutableStateOf<InstalledSkill?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val failureMessage = stringResource(R.string.skills_failed)
    val searchTerms = query.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
    fun matchesSearch(vararg fields: String) =
        searchTerms.all { term -> fields.any { it.contains(term, ignoreCase = true) } }
    val discoveredResults = featuredSkills.filter {
        matchesSearch(it.title, it.name, it.description, it.publisher)
    }
    val installedResults = installed.filter { skill ->
        val feature = featuredSkills.find { it.name == skill.name }
        matchesSearch(feature?.title.orEmpty(), skill.name, skill.description, feature?.publisher.orEmpty(), skill.source)
    }

    suspend fun refresh() {
        val installer = RuntimeInstaller(context)
        val snapshot = withContext(Dispatchers.IO) {
            Triple(library.installed(), AgentKind.entries.filter { runCatching { installer.isAgentInstalled(it) }.getOrDefault(false) }.toSet(), rea.skillInstalled())
        }
        installed = snapshot.first
        runtimeAgents = snapshot.second
        reaReady = snapshot.third
        reaAgents = withContext(Dispatchers.IO) {
            AgentKind.entries.filter { AgentSkillSession.reaConnected(context, it) }.toSet()
        }
        loaded = true
    }

    fun operation(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                action()
                refresh()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.localizedMessage ?: failureMessage
            } finally {
                busy = false
            }
        }
    }

    val targetProject = projectId.takeIf { projectOnly }
    fun showInstalledSkill() {
        query = ""
        onlineQuery = ""
        discover = false
    }

    suspend fun import(source: SkillImport) {
        if (source.choices.size == 1) {
            withContext(Dispatchers.IO) {
                source.use { library.install(it.choices.single(), it.source, targetProject) }
            }
            showInstalledSkill()
        } else {
            val found = withContext(Dispatchers.IO) { source.choices.map { it to readSkill(it).first } }
            choices = found
            staged = source
        }
    }

    fun updateQuery(value: String) {
        query = value.take(160)
        if (query.trim() != onlineQuery) onlineQuery = ""
    }

    fun searchOnline() {
        focusManager.clearFocus()
        val submitted = query.trim()
        if (!discover || submitted.length < 2 || submitted == onlineQuery && !onlineFailed) return
        onlineResults = null
        onlineFailed = false
        onlineQuery = submitted
        onlineAttempt++
    }

    LaunchedEffect(library) { refresh() }
    LaunchedEffect(onlineQuery, onlineAttempt) {
        if (onlineQuery.isNotEmpty()) {
            val submitted = onlineQuery
            try {
                onlineResults = withContext(Dispatchers.IO) { SkillDirectory.search(submitted) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                onlineFailed = true
            }
        }
    }
    DisposableEffect(staged) {
        val pending = staged
        onDispose { pending?.close() }
    }

    val zip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) operation {
            import(withContext(Dispatchers.IO) {
                library.stageZip {
                    requireNotNull(context.contentResolver.openInputStream(uri)) { "Could not open the ZIP." }
                }
            })
        }
    }
    BackHandler { if (!busy) onBack() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.skills_title), fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(enabled = !busy, onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                    }
                },
                actions = {
                    Box {
                        TextButton(enabled = !busy, onClick = { showAddMenu = true }) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.skills_add))
                        }
                        DropdownMenu(expanded = showAddMenu, onDismissRequest = { showAddMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.skills_github)) },
                                onClick = { showAddMenu = false; github = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.skills_import_zip)) },
                                onClick = {
                                    showAddMenu = false
                                    zip.launch(arrayOf("application/zip", "application/octet-stream"))
                                },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).imePadding()) {
            TabRow(
                selectedTabIndex = if (discover) 0 else 1,
                containerColor = MaterialTheme.colorScheme.background,
            ) {
                Tab(
                    selected = discover,
                    onClick = { discover = true },
                    selectedContentColor = MaterialTheme.colorScheme.primary,
                    unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    text = { Text(stringResource(R.string.skills_discover)) },
                )
                Tab(
                    selected = !discover,
                    onClick = { discover = false },
                    selectedContentColor = MaterialTheme.colorScheme.primary,
                    unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    text = { Text(stringResource(R.string.skills_installed)) },
                )
            }
            OutlinedTextField(
                value = query,
                onValueChange = ::updateQuery,
                label = { Text(stringResource(R.string.skills_search)) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { updateQuery("") }) {
                            Icon(Icons.Default.Close, stringResource(R.string.skills_clear_search))
                        }
                    }
                } else null,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
                shape = RoundedCornerShape(14.dp),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { searchOnline() }),
            )
            Text(
                text = stringResource(R.string.skills_chat_tip),
                modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (busy || !loaded) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(18.dp))
            }
            val browsingCatalog = discover && searchTerms.isEmpty()
            key(discover, browsingCatalog) {
                val listState = rememberLazyListState()
                val hasMoreCatalog = visibleCatalogCount < catalogResults.size || nextCatalogPage != null
                if (browsingCatalog && hasMoreCatalog && !catalogFailed) {
                    val projectRows = if (projectId == null) 0 else 1
                    val prefetchIndex = (projectRows + discoveredResults.size + visibleCatalogCount - 3).coerceAtLeast(0)
                    LaunchedEffect(prefetchIndex, listState) {
                        snapshotFlow {
                            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
                            lastVisible != null && lastVisible >= prefetchIndex
                        }.first { it }
                        try {
                            val batchEnd = visibleCatalogCount + CATALOG_BATCH_SIZE
                            while (catalogResults.size < batchEnd) {
                                val page = nextCatalogPage ?: break
                                val result = withContext(Dispatchers.IO) { SkillDirectory.browse(page) }
                                catalogResults = (catalogResults + result.skills)
                                    .filterNot { it.id.lowercase() in featuredDirectoryIds }
                                    .distinctBy { it.id.lowercase() }
                                nextCatalogPage = result.nextPage
                            }
                            visibleCatalogCount = minOf(batchEnd, catalogResults.size)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            catalogFailed = true
                        }
                    }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (discover) {
                        if (projectId != null) item {
                            FilterChip(
                                selected = projectOnly,
                                enabled = !busy,
                                onClick = { projectOnly = !projectOnly },
                                label = {
                                    Text(stringResource(if (projectOnly) R.string.skills_this_project else R.string.skills_all_projects))
                                },
                            )
                        }
                        if (query.trim().length >= 2) item {
                            TextButton(onClick = ::searchOnline, enabled = !busy && (onlineQuery.isEmpty() || onlineFailed)) {
                                Text(stringResource(R.string.skills_search_online))
                            }
                        }
                        if (discoveredResults.isEmpty() && query.trim().length < 2) item {
                            SkillListEmpty(R.string.skills_no_matches)
                        }
                        items(discoveredResults, key = { it.name }) { feature ->
                            val known = installed.any { it.name == feature.name }
                            SkillTile(
                                title = feature.title,
                                description = feature.description,
                                detail = feature.requirement?.let {
                                    stringResource(R.string.skills_publisher_requirement, feature.publisher, it)
                                } ?: feature.publisher,
                                rea = feature.name == REA_SKILL,
                                action = {
                                    if (known) {
                                        Text(
                                            stringResource(R.string.skills_installed),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            style = MaterialTheme.typography.labelMedium,
                                        )
                                    } else OutlinedButton(enabled = loaded && !busy, onClick = {
                                        operation {
                                            if (feature.name == REA_SKILL) {
                                                val directory = rea.prepareSkill()
                                                withContext(Dispatchers.IO) {
                                                    library.install(directory, feature.url, targetProject)
                                                }
                                                showInstalledSkill()
                                            } else import(withContext(Dispatchers.IO) { library.stageGitHub(feature.url) })
                                        }
                                    }) { Text(stringResource(R.string.skills_install)) }
                                },
                            )
                        }
                        if (onlineQuery.isNotEmpty()) {
                            item {
                                Text(stringResource(R.string.skills_online_results), style = MaterialTheme.typography.titleMedium)
                            }
                            when {
                                onlineFailed -> item { SkillListEmpty(R.string.skills_online_failed) }
                                onlineResults == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                                onlineResults?.isEmpty() == true -> item { SkillListEmpty(R.string.skills_no_matches) }
                            }
                        }
                        val directoryResults = when {
                            browsingCatalog -> catalogResults.subList(0, visibleCatalogCount)
                            onlineQuery.isNotEmpty() && !onlineFailed -> onlineResults.orEmpty()
                            else -> emptyList()
                        }
                        items(directoryResults, key = { it.id }) { result ->
                            val known = installed.any { it.name == result.name || it.name == result.slug }
                            SkillTile(
                                title = result.name,
                                description = result.repository,
                                detail = "",
                                rea = false,
                                action = {
                                    if (known) Text(
                                        stringResource(R.string.skills_installed),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ) else OutlinedButton(enabled = loaded && !busy, onClick = {
                                        operation {
                                            import(withContext(Dispatchers.IO) {
                                                library.stageGitHub(result.githubUrl, result.slug)
                                            })
                                        }
                                    }) { Text(stringResource(R.string.skills_install)) }
                                },
                            )
                        }
                        if (browsingCatalog && hasMoreCatalog) item(key = "catalog-status") {
                            if (catalogFailed) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        stringResource(R.string.skills_catalog_failed),
                                        modifier = Modifier.weight(1f),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    TextButton(onClick = { catalogFailed = false }) {
                                        Text(stringResource(R.string.action_retry))
                                    }
                                }
                            } else {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                        }
                        if (browsingCatalog || onlineFailed) item(key = "catalog-link") {
                            TextButton(onClick = { uriHandler.openUri("https://www.skills.sh/") }) {
                                Text(stringResource(R.string.skills_catalog_link))
                            }
                        }
                    } else {
                        if (loaded && installedResults.isEmpty()) item {
                            Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                                SkillListEmpty(
                                    if (searchTerms.isEmpty()) R.string.skills_empty else R.string.skills_no_matches,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                        items(installedResults, key = { it.name }) { skill ->
                            val feature = featuredSkills.find { it.name == skill.name }
                            val isRea = skill.name == REA_SKILL
                            val expanded = expandedSkill == skill.name
                            val title = feature?.title ?: skill.name
                            val toggleDetails = { expandedSkill = if (expanded) null else skill.name }
                            val scopeLabel = stringResource(
                                when (skill.projectId) {
                                    null -> R.string.skills_all_projects
                                    projectId -> R.string.skills_this_project
                                    else -> R.string.skills_other_project
                                },
                            )
                            SkillTile(
                                title = title,
                                description = skill.description,
                                detail = if (skill.enabled) scopeLabel else stringResource(R.string.skills_disabled),
                                rea = isRea,
                                onExpand = toggleDetails,
                                expanded = expanded,
                                action = {
                                    InstalledSkillMenu(
                                        title = title,
                                        expanded = expanded,
                                        enabled = !busy,
                                        skillEnabled = skill.enabled,
                                        onToggleDetails = toggleDetails,
                                        onToggleEnabled = {
                                            operation {
                                                withContext(Dispatchers.IO) {
                                                    library.configure(skill, skill.projectId, !skill.enabled)
                                                }
                                            }
                                        },
                                        onUninstall = { pendingRemoval = skill },
                                    )
                                },
                            ) {
                                Text(
                                    stringResource(R.string.skills_source, skill.source),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                for (agent in AgentKind.entries) {
                                    val status = when {
                                        !skill.enabled -> R.string.skills_disabled
                                        agent !in runtimeAgents -> R.string.skills_agent_required
                                        isRea && !reaReady -> R.string.skills_setup_required
                                        isRea && agent !in reaAgents -> R.string.skills_agent_test_pending
                                        else -> R.string.skills_available
                                    }
                                    Text("${agent.title} · ${stringResource(status)}", style = MaterialTheme.typography.bodySmall)
                                }
                                if (isRea && !reaReady) TextButton(
                                    enabled = !busy, onClick = { operation { rea.prepareSkill() } },
                                ) { Text(stringResource(R.string.skills_setup_required)) }
                                if (projectId != null) TextButton(enabled = !busy, onClick = {
                                    operation {
                                        withContext(Dispatchers.IO) {
                                            library.configure(skill, if (skill.projectId == null) projectId else null, skill.enabled)
                                        }
                                    }
                                }) { Text(scopeLabel) }
                            }
                        }
                    }
                }
            }
        }
    }
    if (github) AlertDialog(
        onDismissRequest = { github = false },
        title = { Text(stringResource(R.string.skills_github)) },
        text = { OutlinedTextField(address, { address = it }, label = { Text(stringResource(R.string.skills_github_address)) }, singleLine = true) },
        confirmButton = {
            TextButton(enabled = address.isNotBlank(), onClick = {
                github = false
                operation { import(withContext(Dispatchers.IO) { library.stageGitHub(address) }) }
            }) { Text(stringResource(R.string.skills_find)) }
        },
        dismissButton = { TextButton(onClick = { github = false }) { Text(stringResource(R.string.action_cancel)) } },
    )
    staged?.let { source ->
        AlertDialog(
            onDismissRequest = { if (!busy) staged = null },
            title = { Text(stringResource(R.string.skills_choose)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(choices) { (directory, name) ->
                        TextButton(enabled = !busy, onClick = {
                            operation {
                                withContext(Dispatchers.IO) { library.install(directory, source.source, targetProject) }
                                staged = null
                                showInstalledSkill()
                            }
                        }) { Text(name) }
                    }
                }
            },
            confirmButton = { TextButton(enabled = !busy, onClick = { staged = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    pendingRemoval?.let { skill ->
        val title = featuredSkills.find { it.name == skill.name }?.title ?: skill.name
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text(stringResource(R.string.skills_uninstall)) },
            text = { Text(stringResource(R.string.skills_uninstall_confirm, title)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingRemoval = null
                    operation {
                        withContext(Dispatchers.IO) { library.uninstall(skill) }
                        if (expandedSkill == skill.name) expandedSkill = null
                        onSkillUninstalled(skill.name)
                    }
                }) { Text(stringResource(R.string.skills_uninstall)) }
            },
            dismissButton = { TextButton(onClick = { pendingRemoval = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun InstalledSkillMenu(
    title: String,
    expanded: Boolean,
    enabled: Boolean,
    skillEnabled: Boolean,
    onToggleDetails: () -> Unit,
    onToggleEnabled: () -> Unit,
    onUninstall: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        IconButton(enabled = enabled, onClick = { menuOpen = true }) {
            Icon(Icons.Default.MoreVert, stringResource(R.string.skills_actions, title))
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(if (expanded) R.string.skills_hide_details else R.string.skills_view_details)) },
                onClick = { menuOpen = false; onToggleDetails() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(if (skillEnabled) R.string.skills_disable else R.string.skills_enable)) },
                onClick = { menuOpen = false; onToggleEnabled() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.skills_uninstall), color = MaterialTheme.colorScheme.error) },
                onClick = { menuOpen = false; onUninstall() },
            )
        }
    }
}

@Composable
private fun SkillListEmpty(message: Int, textAlign: TextAlign = TextAlign.Start) {
    Text(
        stringResource(message),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 8.dp),
        textAlign = textAlign,
    )
}

@Composable
private fun SkillTile(
    title: String,
    description: String,
    detail: String,
    rea: Boolean,
    action: @Composable () -> Unit,
    onExpand: (() -> Unit)? = null,
    expanded: Boolean = false,
    content: @Composable () -> Unit = {},
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth()
                    .then(if (onExpand != null) Modifier.clickable(onClick = onExpand) else Modifier)
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(11.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            if (rea) Icons.Default.Search else Icons.Default.Extension,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (expanded) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (detail.isNotEmpty()) {
                        Text(detail, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                action()
            }
            if (expanded) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
            }
        }
    }
}

internal fun slashSkillQuery(draft: String): String? {
    if (!draft.startsWith('/')) return null
    val query = draft.substring(1)
    return query.takeIf { it.all { char -> char.isLetterOrDigit() || char == '-' || char == '_' } }
}

@Composable
internal fun ChatSkillPicker(projectId: String, query: String, onChoose: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    var skills by remember(projectId) { mutableStateOf<List<InstalledSkill>?>(null) }
    var failed by remember(projectId) { mutableStateOf(false) }
    LaunchedEffect(context, projectId) {
        try {
            skills = withContext(Dispatchers.IO) { SkillLibrary(context).installed() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    val matches = skills.orEmpty().filter { skill ->
        val title = featuredSkills.find { it.name == skill.name }?.title.orEmpty()
        skill.name.contains(query, ignoreCase = true) || title.contains(query, ignoreCase = true)
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column {
            Text(
                stringResource(R.string.skills_choose),
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                style = MaterialTheme.typography.labelLarge,
            )
            when {
                failed -> Text(
                    stringResource(R.string.skills_failed),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.error,
                )
                skills == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                matches.isEmpty() -> Text(
                    stringResource(if (query.isEmpty()) R.string.skills_empty else R.string.skills_no_matches),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
                else -> LazyColumn(Modifier.heightIn(max = 168.dp)) {
                    items(matches, key = { it.name }) { skill ->
                        val enabled = skill.enabled && (skill.projectId == null || skill.projectId == projectId)
                        val title = featuredSkills.find { it.name == skill.name }?.title ?: skill.name
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .clickable(enabled = enabled) { onChoose(skill.name) }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.Extension,
                                contentDescription = null,
                                tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val detail = when {
                                    !skill.enabled -> stringResource(R.string.skills_disabled)
                                    !enabled -> stringResource(R.string.skills_other_project)
                                    else -> skill.description
                                }
                                Text(
                                    detail,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
