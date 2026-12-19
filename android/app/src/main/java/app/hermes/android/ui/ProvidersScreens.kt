package app.hermes.android.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hermes.android.core.Haptics
import app.hermes.android.core.copyToClipboard
import app.hermes.android.core.openSecureWebUrl
import app.hermes.android.core.refusedUrlMessage
import app.hermes.android.core.urlHost
import app.hermes.android.model.ModelProvider
import app.hermes.android.vm.ApiKeyVar
import app.hermes.android.vm.CustomEndpointInfo
import app.hermes.android.vm.LocalJob
import app.hermes.android.vm.LocalModelRow
import app.hermes.android.vm.LocalStatus
import app.hermes.android.vm.Machine
import app.hermes.android.vm.OAuthProviderInfo
import app.hermes.android.vm.OAuthStart
import app.hermes.android.vm.ProviderEntry
import app.hermes.android.vm.ProviderMethod
import app.hermes.android.vm.activateLocal
import app.hermes.android.vm.cancelOAuth
import app.hermes.android.vm.deleteEndpoint
import app.hermes.android.vm.deleteKey
import app.hermes.android.vm.deleteLocal
import app.hermes.android.vm.disconnectProvider
import app.hermes.android.vm.localCatalog
import app.hermes.android.vm.localJob
import app.hermes.android.vm.localStatus
import app.hermes.android.vm.modelCatalog
import app.hermes.android.vm.pollOAuth
import app.hermes.android.vm.providerOverview
import app.hermes.android.vm.saveEndpoint
import app.hermes.android.vm.saveKey
import app.hermes.android.vm.setDefaultModel
import app.hermes.android.vm.signOutOAuth
import app.hermes.android.vm.startLocal
import app.hermes.android.vm.startOAuth
import app.hermes.android.vm.submitOAuthCode
import app.hermes.android.vm.validateEndpoint
import app.hermes.android.vm.validateKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun methodIcon(m: ProviderMethod): ImageVector = when (m) {
    ProviderMethod.API_KEY -> Icons.Default.Key
    ProviderMethod.ACCOUNT -> Icons.Default.AccountCircle
    ProviderMethod.CUSTOM -> Icons.Default.Dns
    ProviderMethod.LOCAL -> Icons.Default.Memory
}

// Default model

@Composable
fun DefaultModelScreen(machine: Machine, onChanged: (String) -> Unit = {}) {
    val scope = rememberCoroutineScope()
    var providers by remember { mutableStateOf<List<ModelProvider>>(emptyList()) }
    var current by remember { mutableStateOf("") }
    var currentProvider by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<Triple<String, String, String>?>(null) }
    val expanded = remember { mutableStateOf(setOf<String>()) }

    suspend fun load(refresh: Boolean = false) {
        loading = true
        try { val c = machine.modelCatalog(refresh = refresh); providers = c.providers; current = c.currentModel; currentProvider = c.currentProvider; error = null }
        catch (e: Exception) { error = e.message }
        loading = false
    }
    LaunchedEffect(machine.id) { load() }

    fun pick(provider: String, model: String, confirmed: Boolean = false) {
        scope.launch {
            try {
                val msg = machine.setDefaultModel(provider, model, confirmed)
                if (msg != null) { confirm = Triple(msg, provider, model); return@launch }
                current = model; currentProvider = provider; onChanged(model); Haptics.success()
            } catch (e: Exception) { error = e.message }
        }
    }

    val q = query.trim()
    val visible = providers.filter { it.authenticated }.mapNotNull { p ->
        val models = if (q.isEmpty() || p.name.contains(q, true)) p.models else p.models.filter { it.contains(q, true) }
        if (models.isEmpty()) null else p.copy(models = models)
    }

    OverlayScreen("Default model", actions = {
        IconButton({ scope.launch { load(refresh = true) } }) { Icon(Icons.Default.Refresh, "Refresh model lists", tint = Theme.textPrimary) }
    }) {
        SearchBar(query, { query = it }, "Search models or providers")
        LazyColumn {
            if (loading && providers.isEmpty()) item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { Spinner() } }
            if (!loading && visible.isEmpty()) item {
                Text(if (q.isEmpty()) "No connected providers yet. Add one under Providers." else "No models match “$q”.",
                    color = Theme.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 28.dp, vertical = 12.dp))
            }
            for (p in visible) {
                val collapse = q.isEmpty() && visible.size > 1 && p.slug !in expanded.value
                val shown = if (collapse) p.models.take(6) else p.models
                item(key = "h-${p.slug}") { SectionLabel(p.name) }
                items(shown, key = { "${p.slug}/$it" }) { m ->
                    Row(Modifier.fillMaxWidth().clickable { pick(p.slug, m) }.padding(horizontal = 28.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(m, color = Theme.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (m == current && (currentProvider.isEmpty() || currentProvider == p.slug)) Icon(Icons.Default.Check, null, tint = Theme.textPrimary)
                    }
                }
                if (q.isEmpty() && visible.size > 1 && p.models.size > 6) item(key = "more-${p.slug}") {
                    val open = p.slug in expanded.value
                    Text(if (open) "Show fewer" else "Show all ${p.models.size}", color = Theme.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.clickable { expanded.value = if (open) expanded.value - p.slug else expanded.value + p.slug }
                            .padding(horizontal = 28.dp, vertical = 8.dp))
                }
            }
            item { ErrorText(error); Spacer(Modifier.height(40.dp)) }
        }
    }
    confirm?.let { (msg, provider, model) ->
        ConfirmDialog("Switch model?", msg, "Switch anyway", destructive = false, dismiss = "Keep current",
            onConfirm = { pick(provider, model, true) }, onDismiss = { confirm = null })
    }
}

// Providers list

@Composable
fun ProvidersScreen(machine: Machine) {
    var entries by remember { mutableStateOf<List<ProviderEntry>>(emptyList()) }
    var keys by remember { mutableStateOf<List<ApiKeyVar>>(emptyList()) }
    var oauth by remember { mutableStateOf<List<OAuthProviderInfo>>(emptyList()) }
    var endpoints by remember { mutableStateOf<List<CustomEndpointInfo>>(emptyList()) }
    var local by remember { mutableStateOf<LocalStatus?>(null) }
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }

    val reload: suspend () -> Unit = {
        loading = true
        val r = machine.providerOverview()
        entries = r.entries; keys = r.keys; oauth = r.oauth; endpoints = r.endpoints; local = r.local
        loading = false
    }
    LaunchedEffect(machine.id) { reload() }

    fun openProvider(e: ProviderEntry) = Nav.push("provider-${e.slug}") {
        ProviderDetailScreen(machine, e, keys.filter { it.provider == e.slug }, oauth.firstOrNull { it.id == e.slug }) { reload() }
    }

    val connected = entries.filter { it.connected }
    val q = query.trim()
    val hits = entries.filter { it.name.contains(q, true) || it.slug.contains(q, true) }

    OverlayScreen("Providers") {
        SearchBar(query, { query = it }, "Search ${entries.size} providers")
        LazyColumn {
            if (q.isEmpty()) {
                item {
                    FormSection {
                        FormRow("Add a provider", icon = Icons.Default.AddCircle, onClick = {
                            Nav.push("add-provider") { AddProviderScreen(machine, oauth, keys) { reload() } }
                        })
                    }
                    SectionLabel("Connected")
                    if (loading && entries.isEmpty()) Box(Modifier.padding(start = 28.dp)) { Spinner() }
                    if (!loading && connected.isEmpty() && endpoints.isEmpty() && local?.downloaded.isNullOrEmpty()) {
                        Text("Nothing connected yet.", color = Theme.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 28.dp))
                    }
                }
                items(connected, key = { "c-${it.slug}" }) { e ->
                    ProviderRow(e.name, e.detail.ifEmpty { "${e.models.size} models" }, e.methods, null) { openProvider(e) }
                }
                items(endpoints, key = { "ep-${it.id}" }) { ep ->
                    ProviderRow(ep.name, ep.baseURL, setOf(ProviderMethod.CUSTOM), if (ep.isCurrent) "Default" else null) {
                        Nav.push("endpoint-${ep.id}") { CustomEndpointScreen(machine, ep) { reload() } }
                    }
                }
                local?.takeIf { it.downloaded.isNotEmpty() }?.let { l ->
                    item(key = "local") {
                        ProviderRow("Local models", "${l.downloaded.size} on this machine", setOf(ProviderMethod.LOCAL),
                            if (l.activeModel != null) "Running" else null) { Nav.push("local-models") { LocalModelsScreen(machine) } }
                    }
                }
            } else {
                item { SectionLabel("All providers") }
                items(hits, key = { "s-${it.slug}" }) { e ->
                    ProviderRow(e.name, if (e.connected) e.detail.ifEmpty { "${e.models.size} models" } else "Not connected", e.methods, null) { openProvider(e) }
                }
                if (hits.isEmpty()) item {
                    Text("No provider matches “$q”. Try Add a provider → Custom endpoint.", color = Theme.textSecondary, fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 28.dp))
                }
            }
            item { Spacer(Modifier.height(40.dp)) }
        }
    }
}

@Composable
private fun ProviderRow(name: String, subtitle: String, methods: Set<ProviderMethod>, badge: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(8.dp)).background(Theme.surfaceRaised), contentAlignment = Alignment.Center) {
            Text(name.take(1).uppercase(), color = Theme.textPrimary, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, color = Theme.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (badge != null) {
                    Spacer(Modifier.width(6.dp))
                    Text(badge, color = Theme.textSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(CircleShape).background(Theme.surfaceRaised).padding(horizontal = 6.dp, vertical = 2.dp))
                }
            }
            Text(subtitle, color = Theme.textTertiary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        for (m in methods.sortedBy { it.label }) Icon(methodIcon(m), m.label, tint = Theme.textTertiary, modifier = Modifier.padding(start = 4.dp).size(14.dp))
    }
}

// One provider

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProviderDetailScreen(machine: Machine, entry: ProviderEntry, keys: List<ApiKeyVar>, account: OAuthProviderInfo?, onChange: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf("") }
    var modelQuery by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var confirmKey by remember { mutableStateOf<ApiKeyVar?>(null) }
    var confirmModel by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(entry.slug) { try { current = machine.modelCatalog().currentModel } catch (_: Exception) {} }

    fun makeDefault(m: String, confirmed: Boolean = false) = scope.launch {
        try {
            val msg = machine.setDefaultModel(entry.slug, m, confirmed)
            if (msg != null) { confirmModel = msg to m; return@launch }
            current = m; Haptics.success()
        } catch (e: Exception) { error = e.message }
    }
    fun done() = scope.launch { onChange(); Nav.pop() }

    val models = if (modelQuery.isEmpty()) entry.models else entry.models.filter { it.contains(modelQuery, true) }

    OverlayScreen(entry.name) {
        LazyColumn {
            item {
                FormSection {
                    FormRow("Status", if (entry.connected) "Connected" else "Not connected")
                    if (entry.detail.isNotEmpty()) { FormDivider(); FormRow("Using", entry.detail) }
                    entry.docsURL?.let { u -> FormDivider(); FormRow("Get a key or learn more", chevron = true, onClick = { openSecureWebUrl(u) }) }
                }
            }
            account?.let { a ->
                item {
                    FormSection("Account") {
                        when {
                            a.flow == "external" -> Column(Modifier.padding(16.dp)) {
                                Text("Sign in on ${machine.label} by running:", color = Theme.textSecondary, fontSize = 13.sp)
                                Text(a.cliCommand, color = Theme.textPrimary, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                                    modifier = Modifier.clickable { copyToClipboard(a.cliCommand); Haptics.tap() }.padding(top = 6.dp))
                            }
                            a.loggedIn -> {
                                FormRow("Account", a.account ?: "Signed in")
                                FormDivider()
                                FormRow("Sign in again", onClick = { Nav.push("oauth-${a.id}") { OAuthSignInScreen(machine, a, onChange) } })
                                if (!a.inherited) {
                                    FormDivider()
                                    FormRow("Sign out", titleColor = Theme.danger, onClick = {
                                        scope.launch {
                                            try { machine.signOutOAuth(a.id, if (a.splitSignOut) "sign_out" else null); done() } catch (e: Exception) { error = e.message }
                                        }
                                    })
                                }
                            }
                            else -> FormRow("Sign in with ${a.name}", icon = Icons.Default.AccountCircle,
                                onClick = { Nav.push("oauth-${a.id}") { OAuthSignInScreen(machine, a, onChange) } })
                        }
                    }
                }
            }
            if (keys.isNotEmpty()) item {
                FormSection("API keys", footer = "Long-press a key to remove it.") {
                    keys.forEachIndexed { i, k ->
                        if (i > 0) FormDivider()
                        Row(Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = { if (k.isSet) confirmKey = k })
                            .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(k.key, color = Theme.textPrimary, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                                Text(if (k.isSet) k.redacted ?: "Set" else "Not set", color = Theme.textTertiary, fontSize = 12.sp)
                            }
                            OutlinedButton({ Nav.push("key-${k.id}") { ApiKeyScreen(machine, k, onChange) } }) {
                                Text(if (k.isSet) "Replace" else "Add", color = Theme.textPrimary)
                            }
                        }
                    }
                }
            }
            if (entry.connected && entry.models.isNotEmpty()) {
                item {
                    SectionLabel("Models")
                    if (entry.models.size > 12) SearchBar(modelQuery, { modelQuery = it }, "Filter ${entry.models.size} models")
                }
                items(models.take(200), key = { "m-$it" }) { m ->
                    Row(Modifier.fillMaxWidth().clickable { makeDefault(m) }.padding(horizontal = 28.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(m, color = Theme.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (m == current) Text("Default", color = Theme.textTertiary, fontSize = 12.sp)
                    }
                }
                item {
                    Text("Tap a model to make it ${machine.label}'s default.", color = Theme.textTertiary, fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 6.dp))
                }
            }
            if (entry.connected) item {
                FormSection(footer = "Removes every key and sign-in Hermes holds for ${entry.name} on ${machine.label}.") {
                    FormRow("Remove ${entry.name}", titleColor = Theme.danger, onClick = { confirmRemove = true }) { if (busy) Spinner(16.dp) }
                }
            }
            item { ErrorText(error); Spacer(Modifier.height(40.dp)) }
        }
    }

    if (confirmRemove) ConfirmDialog("Remove ${entry.name}?", "Bots using its models will need another model.", "Remove", onConfirm = {
        scope.launch {
            busy = true
            try { machine.disconnectProvider(entry.slug); Haptics.success(); done() } catch (e: Exception) { error = e.message } finally { busy = false }
        }
    }, onDismiss = { confirmRemove = false })
    confirmKey?.let { k ->
        ConfirmDialog("Remove ${k.key}?", null, "Remove", onConfirm = {
            scope.launch { try { machine.deleteKey(k.key); done() } catch (e: Exception) { error = e.message } }
        }, onDismiss = { confirmKey = null })
    }
    confirmModel?.let { (msg, m) ->
        ConfirmDialog("Switch model?", msg, "Switch anyway", destructive = false, dismiss = "Keep current",
            onConfirm = { makeDefault(m, true) }, onDismiss = { confirmModel = null })
    }
}

// Add a provider

@Composable
private fun AddProviderScreen(machine: Machine, oauth: List<OAuthProviderInfo>, keys: List<ApiKeyVar>, onChange: suspend () -> Unit) {
    var query by remember { mutableStateOf("") }
    val q = query.trim()
    val seen = HashSet<String>()
    val keyProviders = keys.filter { it.isSecret && seen.add(it.provider) }
        .filter { q.isEmpty() || it.providerLabel.contains(q, true) || it.key.contains(q, true) }
    val accounts = oauth.filter { q.isEmpty() || it.name.contains(q, true) }

    OverlayScreen("Add a provider") {
        SearchBar(query, { query = it }, "Search providers")
        LazyColumn {
            item {
                FormSection {
                    FormRow("Custom endpoint", icon = Icons.Default.Dns, chevron = true,
                        subtitle = "OpenAI, Anthropic or Codex-compatible server, LM Studio, Ollama, vLLM…",
                        onClick = { Nav.push("endpoint-new") { CustomEndpointScreen(machine, null, onChange) } })
                    FormDivider()
                    FormRow("Local models", icon = Icons.Default.Memory, chevron = true, subtitle = "Download and run open models on ${machine.label}",
                        onClick = { Nav.push("local-models") { LocalModelsScreen(machine) } })
                }
            }
            if (accounts.isNotEmpty()) {
                item { SectionLabel("Sign in with an account") }
                items(accounts, key = { "a-${it.id}" }) { a ->
                    Row(Modifier.fillMaxWidth().clickable { Nav.push("oauth-${a.id}") { OAuthSignInScreen(machine, a, onChange) } }
                        .padding(horizontal = 28.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(a.name, color = Theme.textPrimary)
                            Text(if (a.loggedIn) a.account ?: "Signed in" else a.subtitle ?: if (a.flow == "external") "Signs in on the machine" else "Sign in with your account",
                                color = Theme.textTertiary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (a.loggedIn) Icon(Icons.Default.CheckCircle, null, tint = Theme.success)
                    }
                }
            }
            item { SectionLabel("API key (${keyProviders.size})") }
            items(keyProviders, key = { "k-${it.id}" }) { k ->
                Row(Modifier.fillMaxWidth().clickable { Nav.push("key-${k.id}") { ApiKeyScreen(machine, k, onChange) } }
                    .padding(horizontal = 28.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(k.providerLabel, color = Theme.textPrimary, modifier = Modifier.weight(1f))
                    if (k.isSet) Icon(Icons.Default.CheckCircle, null, tint = Theme.success)
                    else Text("Add key", color = Theme.textTertiary, fontSize = 12.sp)
                }
            }
            item { Spacer(Modifier.height(40.dp)) }
        }
    }
}

// API key entry

@Composable
private fun ApiKeyScreen(machine: Machine, variable: ApiKeyVar, onChange: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    var value by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }

    OverlayScreen(variable.providerLabel, closeIsBack = false, actions = {
        TextButton(enabled = value.isNotBlank() && !busy, onClick = {
            val v = value.trim()
            scope.launch {
                busy = true; failed = false; message = "Checking…"
                val (ok, msg) = machine.validateKey(variable.key, v)
                if (!ok) { failed = true; message = msg.ifEmpty { "That key was rejected." }; busy = false; return@launch }
                try { machine.saveKey(variable.key, v); Haptics.success(); onChange(); Nav.pop() }
                catch (e: Exception) { failed = true; message = e.message } finally { busy = false }
            }
        }) { if (busy) Spinner(18.dp) else Text("Save", color = Theme.textPrimary, fontWeight = FontWeight.SemiBold) }
    }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(variable.key, color = Theme.textTertiary, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            Field(value, { value = it }, if (variable.isSecret) "Paste your key" else "Value", secure = variable.isSecret)
            if (variable.description.isNotEmpty()) Text(variable.description, color = Theme.textTertiary, fontSize = 12.sp)
            variable.url?.let { u ->
                Text("Get a ${variable.providerLabel} key", color = Theme.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.clickable { openSecureWebUrl(u) })
            }
            Text("Hermes checks the key with ${variable.providerLabel} before saving it on ${machine.label}.", color = Theme.textTertiary, fontSize = 12.sp)
            message?.let { Text(it, color = if (failed) Theme.danger else Theme.textSecondary, fontSize = 13.sp) }
        }
    }
}

// Account sign-in

@Composable
private fun OAuthSignInScreen(machine: Machine, provider: OAuthProviderInfo, onChange: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    var start by remember { mutableStateOf<OAuthStart?>(null) }
    var session by remember { mutableStateOf<String?>(null) }
    var code by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Starting…") }
    var error by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(false) }

    LaunchedEffect(provider.id) {
        if (provider.flow == "external") return@LaunchedEffect
        try {
            val s = machine.startOAuth(provider.id)
            start = s
            when (s) {
                is OAuthStart.DeviceCode -> { session = s.session; status = "Waiting for you to approve…" }
                is OAuthStart.Browser -> { session = s.session; status = "" }
            }
            val sid = session ?: return@LaunchedEffect
            while (!done) {
                val r = try { machine.pollOAuth(provider.id, sid) } catch (_: Exception) { delay(3000); continue }
                when (r.status) {
                    "approved" -> {
                        done = true
                        status = r.model?.let { "Signed in. Default model: $it" } ?: "Signed in."
                        Haptics.success(); onChange()
                    }
                    "pending" -> delay(1000)
                    else -> { error = r.message ?: "Sign-in ${r.status}."; return@LaunchedEffect }
                }
            }
        } catch (e: Exception) { error = e.message }
    }

    OverlayScreen(provider.name, closeIsBack = false, onClose = {
        if (!done) session?.let { sid -> scope.launch { machine.cancelOAuth(sid) } }
        Nav.pop()
    }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (provider.flow == "external") {
                Text("${provider.name} signs in through its own command-line tool. On ${machine.label}, run:", color = Theme.textPrimary)
                Text(provider.cliCommand, color = Theme.textPrimary, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Theme.codeBackground).padding(12.dp))
                Pill("Copy command", PillStyle.SECONDARY) { copyToClipboard(provider.cliCommand) }
                Text("Then come back and pull down on Providers to refresh.", color = Theme.textTertiary, fontSize = 12.sp)
            } else when (val s = start) {
                null -> Row(verticalAlignment = Alignment.CenterVertically) { Spinner(); Spacer(Modifier.width(10.dp)); Text(status, color = Theme.textSecondary) }
                is OAuthStart.DeviceCode -> {
                    Text("1. Open the sign-in page", color = Theme.textPrimary)
                    Pill("Open ${urlHost(s.verifyURL) ?: "page"}", PillStyle.OUTLINE) { if (!openSecureWebUrl(s.verifyURL)) error = refusedUrlMessage(s.verifyURL) }
                    Text("2. Enter this code", color = Theme.textPrimary)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(s.userCode, color = Theme.textPrimary, fontFamily = FontFamily.Monospace, fontSize = 26.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f))
                        Pill("Copy", PillStyle.SECONDARY) { copyToClipboard(s.userCode) }
                    }
                    Text(status, color = Theme.textTertiary, fontSize = 12.sp)
                }
                is OAuthStart.Browser -> {
                    Pill("Open ${urlHost(s.authURL) ?: provider.name + " sign-in"}", PillStyle.OUTLINE) { if (!openSecureWebUrl(s.authURL)) error = refusedUrlMessage(s.authURL) }
                    Field(code, { code = it }, "Paste the code shown after signing in")
                    Pill("Finish sign-in", enabled = code.isNotBlank()) {
                        val sid = session ?: return@Pill
                        scope.launch {
                            try {
                                val (ok, msg) = machine.submitOAuthCode(provider.id, sid, code.trim())
                                if (ok) { done = true; Haptics.success(); onChange() } else error = msg ?: "That code didn't work."
                            } catch (e: Exception) { error = e.message }
                        }
                    }
                    Text("Some providers finish on their own once you approve; others show a code to paste here. $status",
                        color = Theme.textTertiary, fontSize = 12.sp)
                }
            }
            if (done) Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.CheckCircle, null, tint = Theme.success); Spacer(Modifier.width(8.dp)); Text("Signed in", color = Theme.success)
            }
            ErrorText(error)
        }
    }
}

// Custom endpoint

@Composable
private fun CustomEndpointScreen(machine: Machine, existing: CustomEndpointInfo?, onChange: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var baseURL by remember { mutableStateOf(existing?.baseURL ?: "") }
    var apiKey by remember { mutableStateOf("") }
    var apiMode by remember { mutableStateOf(existing?.apiMode ?: "") }
    var models by remember { mutableStateOf(existing?.models.orEmpty()) }
    var model by remember { mutableStateOf(existing?.model ?: "") }
    var makeDefault by remember { mutableStateOf(existing?.isCurrent ?: true) }
    var checking by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var modeMenu by remember { mutableStateOf(false) }
    var modelMenu by remember { mutableStateOf(false) }
    val modes = listOf("" to "Auto-detect", "chat_completions" to "OpenAI chat completions",
        "anthropic_messages" to "Anthropic messages", "codex_responses" to "OpenAI responses (Codex)")

    OverlayScreen(existing?.name ?: "Custom endpoint", closeIsBack = false, actions = {
        TextButton(enabled = name.isNotBlank() && baseURL.isNotBlank() && model.isNotBlank() && !saving, onClick = {
            scope.launch {
                saving = true
                try {
                    machine.saveEndpoint(existing?.id, name.trim(), baseURL.trim(), apiKey, apiMode, model, models, makeDefault)
                    Haptics.success(); onChange(); Nav.pop()
                } catch (e: Exception) { failed = true; message = e.message } finally { saving = false }
            }
        }) { if (saving) Spinner(18.dp) else Text("Save", color = Theme.textPrimary, fontWeight = FontWeight.SemiBold) }
    }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Field(name, { name = it }, "Name (e.g. Home Ollama)")
            Field(baseURL, { baseURL = it }, "Base URL (http://host:11434/v1)", keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri)
            Field(apiKey, { apiKey = it }, if (existing?.hasKey == true) "API key (leave empty to keep)" else "API key (if needed)", secure = true)
            Box {
                FormSection { FormRow("API type", modes.firstOrNull { it.first == apiMode }?.second ?: apiMode, chevron = true, onClick = { modeMenu = true }) }
                DropdownMenu(modeMenu, { modeMenu = false }, containerColor = Theme.surface) {
                    for ((k, label) in modes) DropdownMenuItem({ Text(label) }, { apiMode = k; modeMenu = false })
                }
            }
            Text("Works with LM Studio, Ollama, vLLM, llama.cpp, LiteLLM, OpenRouter-style gateways and other compatible servers.",
                color = Theme.textTertiary, fontSize = 12.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pill(if (models.isEmpty()) "Check and load models" else "Reload models", PillStyle.SECONDARY, enabled = baseURL.isNotBlank() && !checking) {
                    scope.launch {
                        checking = true; failed = false; message = null
                        try {
                            val r = machine.validateEndpoint(baseURL.trim(), apiKey, apiMode)
                            failed = !r.ok
                            message = r.message.ifEmpty { if (r.ok) "Connected — ${r.models.size} models." else "Couldn't reach it." }
                            if (r.ok) { baseURL = r.baseURL; models = r.models; if (model !in models) model = models.firstOrNull() ?: model }
                        } catch (e: Exception) { failed = true; message = e.message } finally { checking = false }
                    }
                }
                Spacer(Modifier.width(10.dp))
                if (checking) Spinner()
            }
            if (models.isNotEmpty()) Box {
                FormSection { FormRow("Model", model, chevron = true, onClick = { modelMenu = true }) }
                DropdownMenu(modelMenu, { modelMenu = false }, containerColor = Theme.surface) {
                    for (m in models) DropdownMenuItem({ Text(m) }, { model = m; modelMenu = false })
                }
            } else Field(model, { model = it }, "Model id (if the server doesn't list models)")
            FormSection { FormToggle("Make it the default model", makeDefault) { makeDefault = it } }
            message?.let { Text(it, color = if (failed) Theme.danger else Theme.textSecondary, fontSize = 13.sp) }
            if (existing != null) FormSection { FormRow("Remove endpoint", titleColor = Theme.danger, onClick = { confirmDelete = true }) }
        }
    }
    if (confirmDelete && existing != null) ConfirmDialog("Remove this endpoint?", null, "Remove", onConfirm = {
        scope.launch { try { machine.deleteEndpoint(existing.id); onChange(); Nav.pop() } catch (e: Exception) { failed = true; message = e.message } }
    }, onDismiss = { confirmDelete = false })
}

// Local models

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LocalModelsScreen(machine: Machine) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<LocalStatus?>(null) }
    var catalog by remember { mutableStateOf<List<LocalModelRow>>(emptyList()) }
    var job by remember { mutableStateOf<LocalJob?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        try { status = machine.localStatus(); catalog = machine.localCatalog(); error = null }
        catch (e: Exception) { error = "Local models aren't available on ${machine.label}: ${e.message}" }
    }
    LaunchedEffect(machine.id) { load() }

    fun startJob(id: String?, quickstart: Boolean) = scope.launch {
        try {
            val jid = machine.startLocal(id, quickstart) ?: run { load(); return@launch }
            job = LocalJob(jid, "running", "Starting…", null, null)
            while (job?.finished == false) {
                delay(2000)
                try { job = machine.localJob(jid) } catch (_: Exception) {}
            }
            if (job?.error == null) { job = null; Haptics.success() }
            load()
        } catch (e: Exception) { error = e.message }
    }

    val filtered = if (query.isEmpty()) catalog else catalog.filter { it.name.contains(query, true) || it.id.contains(query, true) }

    OverlayScreen("Local models") {
        LazyColumn {
            job?.let { j ->
                item {
                    FormSection("In progress") {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(j.label.ifEmpty { "Working…" }, color = Theme.textPrimary, fontSize = 14.sp)
                            val pct = j.percent
                            if (pct != null) LinearProgressIndicator(progress = { pct / 100f }, modifier = Modifier.fillMaxWidth(), color = Theme.textPrimary, trackColor = Theme.surfaceRaised)
                            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Theme.textPrimary, trackColor = Theme.surfaceRaised)
                            j.error?.let { Text(it, color = Theme.danger, fontSize = 12.sp) }
                        }
                    }
                }
            }
            item {
                val s = status
                FormSection("On ${machine.label}", footer = "Tap a downloaded model to make it the default. Long-press to delete it.") {
                    if (s == null) Box(Modifier.padding(16.dp)) { Spinner() }
                    else {
                        FormRow("Engine", if (s.runtimeInstalled) (if (s.serverRunning) "Running" else "Installed") else "Not installed")
                        s.activeModel?.let { FormDivider(); FormRow("Default", it) }
                        for (m in s.downloaded) {
                            FormDivider()
                            Row(Modifier.fillMaxWidth().combinedClickable(onClick = {
                                scope.launch { try { machine.activateLocal(m.id); Haptics.success(); delay(1000); load() } catch (e: Exception) { error = e.message } }
                            }, onLongClick = { confirmDelete = m.id }).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(m.id, color = Theme.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(m.size, color = Theme.textTertiary, fontSize = 12.sp)
                                }
                                if (s.activeModel == m.id) Icon(Icons.Default.Check, null, tint = Theme.textPrimary)
                            }
                        }
                        if (s.downloaded.isEmpty()) {
                            FormDivider()
                            FormRow("Set up the recommended model", icon = Icons.Default.AutoAwesome, onClick = { if (job == null) startJob(null, true) })
                        }
                    }
                }
                SectionLabel("Available")
                SearchBar(query, { query = it }, "Search models")
            }
            items(filtered, key = { it.id }) { m ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(m.name, color = Theme.textPrimary)
                            if (m.recommended) {
                                Spacer(Modifier.width(6.dp))
                                Text("Recommended", color = Theme.textSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.clip(CircleShape).background(Theme.surfaceRaised).padding(horizontal = 6.dp, vertical = 2.dp))
                            }
                        }
                        Text(listOf(m.sizeLabel, m.fitSummary).filter { it.isNotEmpty() }.joinToString(" · "),
                            color = if (m.fits) Theme.textTertiary else Theme.danger, fontSize = 12.sp)
                    }
                    if (m.downloaded) Icon(Icons.Default.CheckCircle, null, tint = Theme.success)
                    else OutlinedButton({ startJob(m.id, false) }, enabled = job == null && m.fits) { Text("Get", color = Theme.textPrimary) }
                }
            }
            item { ErrorText(error); Spacer(Modifier.height(40.dp)) }
        }
    }
    confirmDelete?.let { id ->
        ConfirmDialog("Delete this model from ${machine.label}?", id, "Delete", onConfirm = {
            scope.launch { try { machine.deleteLocal(id); load() } catch (e: Exception) { error = e.message } }
        }, onDismiss = { confirmDelete = null })
    }
}
