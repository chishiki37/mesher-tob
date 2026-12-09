package app.hermes.android.ui

import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.ui.graphics.Color
import app.hermes.android.core.get
import app.hermes.android.core.str
import app.hermes.android.model.parseColor
import app.hermes.android.model.AvatarShape
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hermes.android.core.Haptics
import app.hermes.android.core.ServerSettings
import app.hermes.android.model.Bot
import app.hermes.android.model.ChatRoute
import app.hermes.android.model.Room
import app.hermes.android.vm.AppStore
import app.hermes.android.vm.Machine
import app.hermes.android.vm.MachineStatus
import kotlinx.coroutines.launch
import java.util.Calendar

/** The default screen: Bot Mode's roster across every machine, one section per machine. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BotsHomeScreen() {
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        TopBar("Hermes", titleContent = {
            HermesMark(26.dp); Spacer(Modifier.width(8.dp))
            Text("Hermes", color = Theme.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }) {
            IconButton({ Nav.push("settings") { SettingsScreen() } }) { Icon(Icons.Default.Settings, "Settings", tint = Theme.textPrimary) }
        }
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = {
            scope.launch { refreshing = true; AppStore.wakeAll(); refreshing = false }
        }, modifier = Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                item {
                    Column(Modifier.widthIn(max = Theme.maxContentWidth).fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
                        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                        Text(if (h < 12) "Good morning" else if (h < 18) "Good afternoon" else "Good evening",
                            color = Theme.textPrimary, fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
                        Text(if (AppStore.allBots.isEmpty()) "Connect a Hermes machine to see your bots." else "Who do you want to talk to?",
                            color = Theme.textSecondary, fontSize = 15.sp)
                    }
                }
                if (!AppStore.hasMachines) item {
                    BannerView("Add your first Hermes machine to see its bots.", "Add") { Nav.push("settings") { SettingsScreen() } }
                }
                for (m in AppStore.machines) {
                    item(key = "m-${m.id}") { MachineSection(m) }
                }
                if (AppStore.machines.any { it.isShownConnected }) item {
                    Row(Modifier.widthIn(max = Theme.maxContentWidth).fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        HomeAction("New bot", Icons.Default.Add, Modifier.weight(1f)) { Nav.push("new-bot") { NewBotScreen() } }
                        HomeAction("New group", Icons.Default.Groups, Modifier.weight(1f)) { Nav.push("new-group") { NewGroupScreen(null) } }
                    }
                }
                item { Spacer(Modifier.height(96.dp)) }
            }
            // Grok-style grid+ button: apps and skills for a bot.
            if (AppStore.machines.any { it.isShownConnected }) {
                CapabilitiesButton(Modifier.align(Alignment.BottomStart).padding(start = 20.dp, bottom = 6.dp)) {
                    Nav.push("capabilities") { CapabilitiesScreen() }
                }
            }
        }
    }
}

@Composable
private fun HomeAction(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Row(modifier.height(44.dp).clip(CircleShape).border(1.dp, Theme.strokeStrong, CircleShape).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Icon(icon, null, tint = Theme.textPrimary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(title, color = Theme.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun MachineSection(machine: Machine) {
    var collapsed by remember(machine.id) { mutableStateOf(ServerSettings.isCollapsed(machine.id)) }
    Column(Modifier.widthIn(max = Theme.maxContentWidth).fillMaxWidth().padding(horizontal = 12.dp)) {
        if (AppStore.machines.size > 1 || !machine.isShownConnected) {
            Row(Modifier.fillMaxWidth().clickable { collapsed = !collapsed; ServerSettings.setCollapsed(machine.id, collapsed) }
                .padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Computer, null, tint = Theme.textTertiary, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(8.dp))
                Text(machine.label.uppercase(), color = Theme.textTertiary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp)
                Spacer(Modifier.width(8.dp))
                MachineStatusDot(machine.shownStatus)
                Spacer(Modifier.weight(1f))
                Icon(if (collapsed) Icons.Default.KeyboardArrowRight else Icons.Default.KeyboardArrowDown, null, tint = Theme.textTertiary)
            }
        }
        if (collapsed) return@Column
        when (val s = machine.shownStatus) {
            is MachineStatus.Failed -> BannerView(s.message, if (machine.isSignedIn) "Retry" else "Sign in") {
                if (machine.isSignedIn) app.hermes.android.core.AppScope.launch { machine.connect() }
                else Nav.push("settings") { SettingsScreen() }
            }
            MachineStatus.SignedOut -> BannerView("Signed out of ${machine.label}.", "Sign in") { Nav.push("settings") { SettingsScreen() } }
            else -> {}
        }
        for (room in machine.rooms) {
            GroupRow(room, machine) { Nav.openRoute(ChatRoute.Group(machine.id, room.id, room.name)) }
        }
        if (machine.isLoading && machine.bots.isEmpty()) {
            repeat(2) { BotRowSkeleton() }
        } else {
            for (bot in machine.bots) BotRow(bot) { Nav.openRoute(ChatRoute.BotChatRoute(bot)) }
        }
    }
}

@Composable
private fun GroupRow(room: Room, machine: Machine, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(52.dp)) {
            room.memberProfiles.take(3).forEachIndexed { i, p ->
                machine.bot(p)?.let { b ->
                    Box(Modifier.offset(x = (i * 9 + 4).dp, y = if (i == 1) 4.dp else 18.dp)
                        .border(2.dp, Theme.background, CircleShape)) { BotAvatar(b, 30.dp) }
                }
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(room.name, color = Theme.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(relativeTime(room.updatedAt), color = Theme.textTertiary, fontSize = 12.sp)
            }
            Text(room.memberProfiles.joinToString(", ") { machine.bot(it)?.displayName ?: it }, color = Theme.textSecondary,
                fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun BotRow(bot: Bot, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box {
            BotAvatar(bot, 52.dp)
            if (bot.isWorking) Box(Modifier.align(Alignment.BottomEnd).size(14.dp).clip(CircleShape).background(Theme.background).padding(2.5.dp)
                .clip(CircleShape).background(Theme.success))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(bot.displayName, color = Theme.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                if (bot.title.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(bot.title, color = Theme.textTertiary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.weight(1f))
                bot.lastActive?.let { Text(relativeTime(it), color = Theme.textTertiary, fontSize = 12.sp) }
            }
            Text(bot.preview.ifEmpty { bot.description.ifEmpty { "Say hello to ${bot.displayName}" } },
                color = Theme.textSecondary, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun BotRowSkeleton() {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(52.dp).clip(CircleShape).background(Theme.surface))
        Spacer(Modifier.width(14.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.width(120.dp).height(12.dp).clip(CircleShape).background(Theme.surface))
            Box(Modifier.width(200.dp).height(10.dp).clip(CircleShape).background(Theme.surface))
        }
    }
}

/** Picks which connected machine a new bot or group lives on. */
@Composable
fun MachinePicker(selection: String?, onSelect: (String) -> Unit) {
    val connected = AppStore.machines.filter { it.isConnected }
    if (connected.size <= 1) return
    FormSection("Create on") {
        connected.forEachIndexed { i, m ->
            if (i > 0) FormDivider()
            FormRow(m.label, onClick = { onSelect(m.id) }) {
                if (selection == m.id) Icon(Icons.Default.CheckCircle, null, tint = Theme.textPrimary)
            }
        }
    }
}

/** Bot Mode's "New bot": a new Hermes profile on the chosen machine. */
@Composable
fun NewBotScreen() {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var soul by remember { mutableStateOf("") }
    var machineID by remember { mutableStateOf(AppStore.machines.firstOrNull { it.isConnected }?.id) }
    // Every new bot starts with a random face; the user can change it before creating.
    var look by remember { mutableStateOf(AvatarShape.random()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val slug = name.lowercase().replace(Regex("[^a-z0-9_-]+"), "-").trim('-')

    OverlayScreen("New bot", closeIsBack = false, actions = {
        TextButton(enabled = slug.isNotEmpty() && !busy, onClick = {
            val m = machineID?.let { AppStore.machine(it) } ?: run { error = "Connect a machine first."; return@TextButton }
            scope.launch {
                busy = true
                try {
                    val params = HashMap<String, Any?>(mapOf("name" to slug, "share_auth" to true, "mirror_credentials" to true))
                    if (description.isNotEmpty()) params["description"] = description
                    if (soul.isNotEmpty()) params["soul"] = soul
                    val res = m.gateway.request("profiles.create", params, timeoutMs = 180_000)
                    val created = res["name"].str ?: res["profile"]["name"].str ?: slug
                    // The bot exists now; a failed look write just leaves it on its default face.
                    try { m.saveBotMeta(created, mapOf("shape" to look.first.key, "color" to look.second, "custom" to true)) } catch (_: Exception) {}
                    m.loadBots()
                    Haptics.success()
                    Nav.pop()
                } catch (e: Exception) { error = e.message } finally { busy = false }
            }
        }) { if (busy) Spinner(18.dp) else Text("Create", color = Theme.textPrimary, fontWeight = FontWeight.SemiBold) }
    }) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
                BotFace(look.first, Color(parseColor(look.second) ?: 0xFF888888), 84.dp)
            }
            AvatarStylePicker(look.first, look.second) { sh, c -> look = sh to c }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Field(name, { name = it }, "Name (e.g. researcher)")
                Field(description, { description = it }, "What is this bot for?", singleLine = false, minLines = 2)
                Text("Creates a Hermes profile with its own memory, skills, routines and Bot Chat.", color = Theme.textTertiary, fontSize = 12.sp)
            }
            MachinePicker(machineID) { machineID = it }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("PERSONALITY (SOUL.md, OPTIONAL)", color = Theme.textTertiary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
                Field(soul, { soul = it }, "You are a meticulous research analyst…", singleLine = false, minLines = 4, maxLines = 12)
            }
            ErrorText(error)
        }
    }
}

/** A group chat where several bots on one machine deliberate together. */
@Composable
fun NewGroupScreen(preselected: Bot?) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var machineID by remember { mutableStateOf(preselected?.machineID ?: AppStore.machines.firstOrNull { it.isConnected }?.id) }
    var picked by remember { mutableStateOf(setOfNotNull(preselected?.name)) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val machine = machineID?.let { AppStore.machine(it) }

    OverlayScreen("New group", closeIsBack = false, actions = {
        TextButton(enabled = picked.size >= 2 && name.isNotBlank() && !busy, onClick = {
            val m = machine ?: return@TextButton
            scope.launch {
                busy = true
                try {
                    m.createRoom(name.trim(), m.bots.filter { it.name in picked })
                    Haptics.success()
                    Nav.pop()
                } catch (e: Exception) { error = e.message } finally { busy = false }
            }
        }) { if (busy) Spinner(18.dp) else Text("Create", color = Theme.textPrimary, fontWeight = FontWeight.SemiBold) }
    }) {
        LazyColumn {
            item { Column(Modifier.padding(16.dp)) { Field(name, { name = it }, "Group name") } }
            item { MachinePicker(machineID) { machineID = it; if (preselected == null) picked = emptySet() } }
            item {
                Text("MEMBERS", color = Theme.textTertiary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 28.dp, top = 8.dp, bottom = 6.dp))
            }
            items(machine?.bots.orEmpty(), key = { it.id }) { b ->
                Row(Modifier.fillMaxWidth().clickable { picked = if (b.name in picked) picked - b.name else picked + b.name }
                    .padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    BotAvatar(b, 34.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(b.displayName, color = Theme.textPrimary)
                        if (b.title.isNotEmpty()) Text(b.title, color = Theme.textTertiary, fontSize = 12.sp)
                    }
                    Icon(if (b.name in picked) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked, null,
                        tint = if (b.name in picked) Theme.textPrimary else Theme.textTertiary)
                }
            }
            item {
                Text("Pick two or more bots. Mention one with @name to ask it directly, or @all to ask everyone.",
                    color = Theme.textTertiary, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp))
                ErrorText(error)
            }
        }
    }
}
