package app.hermes.android.ui

import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Computer
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.hermes.android.core.AppContext
import app.hermes.android.core.Haptics
import app.hermes.android.model.Bot
import app.hermes.android.net.Http
import app.hermes.android.vm.AppStore
import app.hermes.android.vm.ConnectorApp
import app.hermes.android.vm.HubSkill
import app.hermes.android.vm.Machine
import app.hermes.android.vm.browseSkills
import app.hermes.android.vm.connectApp
import app.hermes.android.vm.connectStatus
import app.hermes.android.vm.connectorCatalog
import app.hermes.android.vm.connectorStates
import app.hermes.android.vm.searchSkills
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

/** The home screen's grid+ button (Grok's "Connect apps"). */
@Composable
fun CapabilitiesButton(modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.size(56.dp).shadow(10.dp, CircleShape).clip(CircleShape).background(Theme.surfaceRaised)
        .border(1.dp, Theme.strokeStrong, CircleShape).clickable { Haptics.tap(); onClick() }, contentAlignment = Alignment.Center) {
        Icon(Icons.Default.GridView, "Add capabilities", tint = Theme.textPrimary, modifier = Modifier.size(22.dp))
        Icon(Icons.Default.Add, null, tint = Theme.textPrimary, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 12.dp).size(14.dp))
    }
}

private sealed class CapFilter {
    data object All : CapFilter()
    data object Apps : CapFilter()
    data object Skills : CapFilter()
    data class Category(val name: String) : CapFilter()
}

/**
 * "Add capabilities": apps (Hermes's hosted connectors: Gmail, Notion, Google Calendar…) and Skills Hub
 * skills, added to the chosen bot. Connecting an app opens the provider's sign-in in the browser; the
 * machine finishes the link and this screen follows it until it's connected.
 */
@Composable
fun CapabilitiesScreen() {
    val scope = rememberCoroutineScope()
    val machines = AppStore.machines.filter { it.isConnected && it.bots.isNotEmpty() }
    var machineId by remember { mutableStateOf<String?>(null) }
    val machine = machines.firstOrNull { it.id == machineId } ?: machines.firstOrNull()
    // The machine's default bot answers machine-wide questions (apps, the featured list).
    val pair = machine?.let { m -> (m.bots.firstOrNull { it.isDefault } ?: m.bots.first()).let { m to it } }
    var filter by remember { mutableStateOf<CapFilter>(CapFilter.All) }
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<ConnectorApp>>(emptyList()) }
    var appsAvailable by remember { mutableStateOf(true) }
    var appsReason by remember { mutableStateOf<String?>(null) }
    var machineMenu by remember { mutableStateOf(false) }
    var connected by remember { mutableStateOf<Set<String>>(emptySet()) }
    val connecting = remember { mutableStateMapOf<String, String>() }
    var featured by remember { mutableStateOf<List<HubSkill>>(emptyList()) }
    var found by remember { mutableStateOf<List<HubSkill>>(emptyList()) }
    /** Skill names each bot on the machine already has. */
    var installedByBot by remember { mutableStateOf<Map<String, Set<String>>>(emptyMap()) }
    fun isInstalled(s: HubSkill) = machine?.bots?.let { bs -> bs.isNotEmpty() && bs.all { installedByBot[it.name]?.contains(s.name) == true } } ?: false
    val installing = remember { mutableStateMapOf<String, Boolean>() }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun refreshConnected() {
        val (m, b) = pair ?: return
        try { val (avail, set) = m.connectorStates(b); if (avail) connected = set } catch (_: Exception) {}
    }

    LaunchedEffect(machine?.id) {
        val (m, b) = pair ?: return@LaunchedEffect
        // Start clean: nothing from the previous machine may linger while this one loads.
        apps = emptyList(); connected = emptySet(); featured = emptyList(); found = emptyList(); installedByBot = emptyMap()
        appsAvailable = true; appsReason = null; error = null
        loading = true
        // A result or the machine's error message. Cancellation (switching machines) is never caught,
        // so a cancelled load stops here instead of writing the old machine's results.
        suspend fun <T> attempt(block: suspend () -> T): Pair<T?, String?> =
            try { block() to null } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null to (e.message ?: "error") }
        coroutineScope {
            val c = async { attempt { m.connectorCatalog(b) } }
            val s = async { attempt { m.connectorStates(b) } }
            val f = async { attempt { m.browseSkills(b) } }
            val (cat, catErr) = c.await(); val (st, stErr) = s.await(); val (fe, feErr) = f.await()
            val have = m.bots.associate { bot -> bot.name to (attempt { m.installedSkills(bot).map { it.name }.toSet() }.first ?: emptySet()) }
            apps = cat.orEmpty()
            val available = st?.first ?: false
            appsAvailable = available || apps.isNotEmpty()
            appsReason = if (appsAvailable) null else (catErr ?: stErr)
            connected = if (available) st?.second.orEmpty() else emptySet()
            featured = fe.orEmpty()
            installedByBot = have
            if (feErr != null && featured.isEmpty()) error = "Couldn't load skills from ${m.label}: $feErr"
        }
        loading = false
    }
    // Coming back from the browser: pick up a connection the machine just finished.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) scope.launch { refreshConnected() } }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    fun connect(app: ConnectorApp, m: Machine, b: Bot) = scope.launch {
        error = null
        connecting[app.slug] = "Starting sign-in…"
        try {
            var op = m.connectApp(app.slug, b)
            var opened = false
            for (i in 0 until 150) {
                if (op.state == "connected") { connected = connected + app.slug; Haptics.success(); return@launch }
                if (op.state in setOf("failed", "expired", "skipped")) { error = op.detail ?: "${app.name} didn't connect. Try again."; return@launch }
                val url = op.connectUrl
                if (url != null && !opened) {
                    opened = true
                    connecting[app.slug] = "Finish signing in to ${app.name} in the browser…"
                    AppContext.activity?.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                }
                if (op.settled || op.opId.isEmpty()) break
                delay(2000)
                op = m.connectStatus(op.opId, app.slug, b)
            }
            refreshConnected()
            if (app.slug !in connected && !opened) error = op.detail ?: "${app.name} needs setting up in Hermes on ${m.label}."
        } catch (e: Exception) {
            error = e.message
        } finally {
            connecting.remove(app.slug)
        }
    }

    /** Adds the skill to every bot on the machine that doesn't have it yet. */
    fun install(s: HubSkill, m: Machine) = scope.launch {
        installing[s.id] = true
        val failed = mutableListOf<String>()
        for (bot in m.bots) {
            if (installedByBot[bot.name]?.contains(s.name) == true) continue
            try {
                m.installSkill(s.identifier ?: s.name, bot)
                installedByBot = installedByBot + (bot.name to (installedByBot[bot.name].orEmpty() + s.name))
            } catch (_: Exception) { failed += bot.displayName }
        }
        if (failed.isEmpty()) Haptics.success() else error = "Couldn't add ${s.name} to ${failed.joinToString(", ")}."
        installing.remove(s.id)
    }

    val categories = apps.map { it.category }.filter { it.isNotEmpty() }.distinct().sorted()
    val q = query.trim()
    val shownApps = if (filter == CapFilter.Skills) emptyList() else apps
        .filter { f -> (filter as? CapFilter.Category)?.let { f.category == it.name } ?: true }
        .filter { q.isEmpty() || it.name.contains(q, true) || it.description.contains(q, true) }
        .sortedWith(compareBy({ it.slug !in connected }, { it.name.lowercase() }))
    val shownSkills = when (filter) { CapFilter.All, CapFilter.Skills -> if (q.isEmpty()) featured else found; else -> emptyList() }

    OverlayScreen("Add capabilities", closeIsBack = false, actions = {
        if (connected.isNotEmpty()) Text("${connected.size} connected", color = Theme.textSecondary, fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(end = 12.dp))
    }) {
        val (m, b) = pair ?: run {
            Text("Connect a machine first.", color = Theme.textSecondary, modifier = Modifier.padding(24.dp)); return@OverlayScreen
        }
        LazyColumn {
            if (machines.size > 1) item {
                Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Theme.surface).clickable { machineMenu = true }
                        .padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Computer, null, tint = Theme.textSecondary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(m.label, color = Theme.textPrimary, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Icon(Icons.Default.UnfoldMore, null, tint = Theme.textSecondary)
                    }
                    DropdownMenu(machineMenu, { machineMenu = false }, containerColor = Theme.surface) {
                        for (mm in machines) DropdownMenuItem({ Text(mm.label) }, { machineId = mm.id; machineMenu = false },
                            trailingIcon = { if (mm.id == m.id) Icon(Icons.Default.Check, null, tint = Theme.textPrimary) })
                    }
                }
            }
            item {
                SearchBar(query, { query = it; if (it.isBlank()) found = emptyList() }, "Search apps and skills",
                    modifier = Modifier.padding(horizontal = 4.dp))
                if (q.isNotEmpty() && filter != CapFilter.Apps) {
                    Text("Search the Skills Hub for “$q”", color = Theme.textPrimary, fontWeight = FontWeight.Medium, fontSize = 14.sp,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp).clickable {
                            scope.launch { try { found = m.searchSkills(q, b) } catch (e: Exception) { error = e.message } }
                        })
                }
            }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("All", filter == CapFilter.All) { filter = CapFilter.All }
                    Chip("Apps", filter == CapFilter.Apps) { filter = CapFilter.Apps }
                    Chip("Skills", filter == CapFilter.Skills) { filter = CapFilter.Skills }
                    for (c in categories) Chip(c.replaceFirstChar { it.uppercase() }, filter == CapFilter.Category(c)) { filter = CapFilter.Category(c) }
                }
            }
            error?.let { e -> item { Text(e, color = Theme.danger, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp)) } }

            if (filter != CapFilter.Skills) {
                item { SectionHeader("Apps", shownApps.size) }
                if (!appsAvailable) item {
                    Column(Modifier.padding(horizontal = 24.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Apps aren't turned on for ${m.label}.", color = Theme.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("Hermes offers apps only when the machine is signed in to a Nous account that has apps, and apps aren't switched off in its settings. Check Hermes on that machine (Settings → Providers).",
                            color = Theme.textSecondary, fontSize = 12.sp)
                        appsReason?.let { Text("${m.label} says: $it", color = Theme.textTertiary, fontSize = 11.sp) }
                    }
                } else if (loading && apps.isEmpty()) item { Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { Spinner() } }
                else if (shownApps.isEmpty()) item { Note(if (q.isEmpty()) "No apps here." else "No apps match.") }
                items(shownApps, key = { "a-" + it.slug }) { app ->
                    CapRow(
                        leading = { AppLogo(app) },
                        title = app.name, badge = null,
                        subtitle = connecting[app.slug] ?: app.description,
                        trailing = {
                            when {
                                app.slug in connected -> SmallPill("Connected", filled = false) {}
                                connecting.containsKey(app.slug) -> Spinner(18.dp)
                                else -> SmallPill("Connect", filled = true) { connect(app, m, b) }
                            }
                        })
                }
                if (appsAvailable && apps.isNotEmpty()) item { Note("Apps connected here are available to the bots on ${m.label}.") }
            }
            if (filter == CapFilter.All || filter == CapFilter.Skills) {
                item { SectionHeader(if (q.isEmpty()) "Featured skills" else "Skills", shownSkills.size) }
                if (shownSkills.isEmpty()) item {
                    Note(if (loading) "Loading…" else if (q.isEmpty()) "No featured skills right now." else "Tap “Search the Skills Hub” above.")
                }
                items(shownSkills, key = { "s-" + it.id }) { s ->
                    CapRow(
                        leading = {
                            Box(Modifier.size(44.dp).clip(RoundedCornerShape(11.dp)).background(Theme.surfaceRaised), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Extension, null, tint = Theme.textSecondary)
                            }
                        },
                        title = s.name, badge = s.source.ifEmpty { null }, subtitle = s.description,
                        trailing = {
                            when {
                                isInstalled(s) -> SmallPill("Added", filled = false) {}
                                installing[s.id] == true -> Spinner(18.dp)
                                else -> SmallPill("Add", filled = true) { install(s, m) }
                            }
                        })
                }
                item { Note("Skills are added to every bot on ${m.label}. To remove one from a single bot, open that bot's Skills.") }
            }
            item { Spacer(Modifier.height(40.dp)) }
        }
    }
}

@Composable
private fun Chip(title: String, selected: Boolean, onClick: () -> Unit) {
    Box(Modifier.height(34.dp).clip(CircleShape).background(if (selected) Theme.textPrimary else Theme.surfaceRaised)
        .clickable { Haptics.tap(); onClick() }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
        Text(title, color = if (selected) Theme.onPrimary else Theme.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun SectionHeader(title: String, count: Int) {
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp)) {
        Text(title.uppercase(), color = Theme.textTertiary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        if (count > 0) Text("$count", color = Theme.textTertiary, fontSize = 12.sp)
    }
}

@Composable
private fun Note(text: String) {
    Text(text, color = Theme.textTertiary, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
}

@Composable
private fun CapRow(leading: @Composable () -> Unit, title: String, badge: String?, subtitle: String, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        leading()
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = Theme.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (badge != null) {
                    Spacer(Modifier.width(6.dp))
                    Text(badge, color = Theme.textSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(CircleShape).background(Theme.surfaceRaised).padding(horizontal = 6.dp, vertical = 2.dp))
                }
            }
            if (subtitle.isNotEmpty()) Text(subtitle, color = Theme.textSecondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        trailing()
    }
}

@Composable
private fun SmallPill(title: String, filled: Boolean, onClick: () -> Unit) {
    Box(Modifier.height(32.dp).clip(CircleShape).background(if (filled) Theme.textPrimary else Theme.surfaceRaised)
        .clickable(enabled = filled) { Haptics.tap(); onClick() }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
        Text(title, color = if (filled) Theme.onPrimary else Theme.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

private val logoCache = HashMap<String, ImageBitmap?>()

/** The app's logo from the catalog (PNG/JPEG); its first letter when there's none or it won't decode. */
@Composable
private fun AppLogo(app: ConnectorApp) {
    var img by remember(app.logoUrl) { mutableStateOf(app.logoUrl?.let { logoCache[it] }) }
    LaunchedEffect(app.logoUrl) {
        val url = app.logoUrl ?: return@LaunchedEffect
        if (logoCache.containsKey(url)) { img = logoCache[url]; return@LaunchedEffect }
        val bmp = withContext(Dispatchers.IO) {
            try {
                Http.client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    r.body?.bytes()?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
                }
            } catch (_: Exception) { null }
        }
        logoCache[url] = bmp
        img = bmp
    }
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(11.dp)).background(Color.White).border(1.dp, Theme.stroke, RoundedCornerShape(11.dp)),
        contentAlignment = Alignment.Center) {
        val i = img
        if (i != null) Image(i, null, modifier = Modifier.size(30.dp))
        else Text(app.name.take(1), color = Color(0xFF555555), fontWeight = FontWeight.SemiBold)
    }
}
