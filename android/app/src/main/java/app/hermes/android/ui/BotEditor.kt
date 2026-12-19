package app.hermes.android.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Pets
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hermes.android.core.AppContext
import app.hermes.android.core.Haptics
import app.hermes.android.core.arr
import app.hermes.android.core.get
import app.hermes.android.core.str
import app.hermes.android.model.Bot
import app.hermes.android.model.parseColor
import app.hermes.android.model.AVATAR_SWATCHES
import app.hermes.android.model.nameHash
import app.hermes.android.vm.AppStore
import app.hermes.android.vm.Machine
import app.hermes.android.vm.PetInfo
import app.hermes.android.vm.SkillInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Everything about one bot: look, identity, SOUL, model, skills, memory and routines. */
@Composable
fun BotEditorScreen(bot: Bot) {
    val scope = rememberCoroutineScope()
    val machine = AppStore.machine(bot.machineID)
    val current = AppStore.bot(bot)
    var title by remember { mutableStateOf(current.title) }
    var description by remember { mutableStateOf(current.description) }
    var soul by remember { mutableStateOf("") }
    var loadedDescription by remember { mutableStateOf("") }
    var loadedSoul by remember { mutableStateOf("") }
    // The personality on the machine differs from the one this phone last saved or showed for this bot.
    var soulChangedOnMachine by remember { mutableStateOf(false) }
    val seenPrefs = remember { AppContext.app.getSharedPreferences("hermes", android.content.Context.MODE_PRIVATE) }
    val soulSeenKey = "soulSeen." + bot.id
    fun digest(s: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    var shape by remember { mutableStateOf(current.shape) }
    var color by remember { mutableStateOf(current.colorHex?.takeIf { parseColor(it) != null } ?: AVATAR_SWATCHES[(nameHash(current.name) % 12).toInt()]) }
    var loaded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(bot.id) {
        val m = machine ?: return@LaunchedEffect
        try {
            val d = m.describe(current)
            description = d["description"].str ?: current.description
            soul = d["soul"].str ?: ""
            loadedDescription = description
            loadedSoul = soul
            val seen = seenPrefs.getString(soulSeenKey, null)
            if (seen != null) soulChangedOnMachine = seen != digest(soul)
            else seenPrefs.edit().putString(soulSeenKey, digest(soul)).apply()
            loaded = true
        } catch (e: Exception) { error = e.message }
    }

    val photo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                try { AppContext.app.contentResolver.openInputStream(uri)?.use { it.readBytes() } } catch (_: Exception) { null }
            }
            val jpeg = bytes?.let { Machine.squareJpeg(it, 512) } ?: return@launch
            try { machine?.setAvatar(current, jpeg); Haptics.success() } catch (e: Exception) { error = e.message }
        }
    }

    OverlayScreen(current.displayName, closeIsBack = false, actions = {
        TextButton(enabled = loaded && !saving, onClick = {
            val m = machine ?: return@TextButton
            scope.launch {
                saving = true
                try {
                    // Send only what the user changed, so saving a title never re-writes a personality the agent may have edited.
                    val fields = mutableMapOf<String, Any?>()
                    if (description != loadedDescription) fields["description"] = description
                    if (soul != loadedSoul) {
                        if (!app.hermes.android.core.DeviceAuth.authenticate("Change the personality of " + current.displayName)) return@launch
                        fields["soul"] = soul
                    }
                    if (fields.isNotEmpty()) {
                        val ask = m.configure(current, fields)
                        if (ask != null) { error = "Not saved. Hermes asked before applying this change: " + ask; Haptics.warning(); return@launch }
                    }
                    if (title != current.title) m.saveBotMeta(current.name, mapOf("title" to title))
                    seenPrefs.edit().putString(soulSeenKey, digest(soul)).apply()
                    Haptics.success()
                    Nav.pop()
                } catch (e: Exception) { error = e.message } finally { saving = false }
            }
        }) { if (saving) Spinner(18.dp) else Text("Save", color = Theme.textPrimary, fontWeight = FontWeight.SemiBold) }
    }) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                BotAvatar(current, 96.dp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Chip("Photo", Icons.Default.Photo) { photo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                    Chip("AI portrait", Icons.Default.AutoAwesome) { Nav.push("portrait") { PortraitScreen(current) } }
                    Chip("Pet", Icons.Default.Pets) { Nav.push("pets") { PetPickerScreen(current) } }
                }
            }
            AvatarStylePicker(shape, color) { sh, c ->
                val m = machine ?: return@AvatarStylePicker
                shape = sh; color = c
                scope.launch { try { m.setLook(current, sh, c); Haptics.tap() } catch (e: Exception) { error = e.message } }
            }
            Text("Picking a shape or colour replaces any photo or pet.", color = Theme.textTertiary, fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            FormSection("About") {
                FormRow("Handle", "@${bot.name}")
            }
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(title, { title = it }, "Title (e.g. Research analyst)")
                Field(description, { description = it }, "What this bot is for", singleLine = false, minLines = 2)
            }
            SectionLabel("Personality (SOUL.md)")
            Column(Modifier.padding(horizontal = 16.dp)) {
                Field(soul, { soul = it }, "Who the bot is and how it speaks", singleLine = false, minLines = 6, maxLines = 20, monospace = true)
                if (soulChangedOnMachine) Text(
                    "This personality changed on the machine since you last saved it here. Check it before saving; the agent itself may have edited it.",
                    color = Theme.danger, fontSize = 12.sp, modifier = Modifier.padding(start = 12.dp, top = 6.dp))
                Text("Who the bot is and how it speaks. It applies to every new turn.", color = Theme.textTertiary, fontSize = 12.sp,
                    modifier = Modifier.padding(start = 12.dp, top = 6.dp))
            }
            FormSection("Brains") {
                FormRow("Model", current.model ?: "Profile default", onClick = { Nav.push("model-picker") { ModelPickerScreen(current) } })
                FormDivider()
                FormRow("Skills", icon = Icons.Default.Extension, chevron = true, onClick = { Nav.push("skills") { SkillsScreen(current) } })
                FormDivider()
                FormRow("Memory", icon = Icons.Default.Psychology, chevron = true, onClick = { Nav.push("memory") { MemoryScreen(current) } })
                FormDivider()
                FormRow("Routines", icon = Icons.Default.Schedule, chevron = true, onClick = { Nav.push("routines") { RoutinesScreen(current) } })
            }
            ErrorText(error)
            Spacer(Modifier.height(40.dp))
        }
    }
}

@Composable
private fun Chip(title: String, icon: ImageVector, onClick: () -> Unit) {
    Row(Modifier.height(32.dp).clip(CircleShape).border(1.dp, Theme.strokeStrong, CircleShape).clickable(onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = Theme.textPrimary, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(6.dp))
        Text(title, color = Theme.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun PortraitScreen(bot: Bot) {
    val scope = rememberCoroutineScope()
    val machine = AppStore.machine(bot.machineID)
    var prompt by remember { mutableStateOf("Portrait avatar of ${bot.displayName}${if (bot.title.isEmpty()) "" else ", ${bot.title}"}, friendly, simple background") }
    var data by remember { mutableStateOf<ByteArray?>(null) }
    var image by remember { mutableStateOf<ImageBitmap?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    OverlayScreen("AI portrait", closeIsBack = false, actions = {
        TextButton(enabled = data != null && !busy, onClick = {
            val m = machine ?: return@TextButton
            val d = data ?: return@TextButton
            scope.launch {
                busy = true
                try { m.setAvatar(bot, d); Haptics.success(); Nav.pop() } catch (e: Exception) { error = e.message } finally { busy = false }
            }
        }) { Text("Use", color = Theme.textPrimary, fontWeight = FontWeight.SemiBold) }
    }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Field(prompt, { prompt = it }, "A friendly owl librarian, soft studio light", singleLine = false, minLines = 2)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pill(if (image == null) "Generate" else "Try again", enabled = prompt.isNotEmpty() && !busy) {
                    val m = machine ?: return@Pill
                    scope.launch {
                        busy = true; error = null
                        try {
                            val jpeg = m.generatePortrait(prompt)
                            data = jpeg
                            image = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.asImageBitmap()
                        } catch (e: Exception) { error = e.message } finally { busy = false }
                    }
                }
                Spacer(Modifier.width(12.dp))
                if (busy) Spinner()
            }
            Text("Uses the image generator configured on ${machine?.label ?: "your machine"}.", color = Theme.textTertiary, fontSize = 12.sp)
            image?.let { Image(it, null, modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp))) }
            ErrorText(error)
        }
    }
}

@Composable
private fun PetPickerScreen(bot: Bot) {
    val scope = rememberCoroutineScope()
    val machine = AppStore.machine(bot.machineID)
    var pets by remember { mutableStateOf<List<PetInfo>>(emptyList()) }
    var active by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    val thumbs = remember { mutableStateMapOf<String, ImageBitmap>() }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(bot.id) {
        try { val g = machine?.petGallery(bot); pets = g?.second.orEmpty(); active = g?.first ?: "" } catch (e: Exception) { error = e.message }
    }
    val filtered = (if (query.isEmpty()) pets else pets.filter { it.name.contains(query, true) || it.slug.contains(query.lowercase()) })
        .sortedBy { if (it.installed) 0 else 1 }.take(300)

    OverlayScreen("Pick a pet", closeIsBack = false, actions = {
        if (active.isNotEmpty()) TextButton({ scope.launch { try { machine?.selectPet(null, bot) } catch (_: Exception) {}; active = "" } }) {
            Text("Remove pet", color = Theme.textPrimary)
        }
    }) {
        SearchBar(query, { query = it }, "Search pets")
        ErrorText(error)
        LazyVerticalGrid(GridCells.Adaptive(88.dp), Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            items(filtered, key = { it.slug }) { p ->
                LaunchedEffect(p.slug) { if (thumbs[p.slug] == null) machine?.petThumb(p.slug, bot)?.let { thumbs[p.slug] = it } }
                Column(Modifier.padding(6.dp).clickable {
                    scope.launch {
                        busy = p.slug
                        try {
                            if (bot.hasAvatar) machine?.setAvatar(bot, null)
                            machine?.selectPet(p.slug, bot)
                            active = p.slug
                            Haptics.success()
                        } catch (e: Exception) { error = e.message } finally { busy = null }
                    }
                }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(80.dp).clip(RoundedCornerShape(16.dp)).background(Theme.surface)
                        .border(BorderStroke(2.dp, if (active == p.slug) Theme.textPrimary else Color.Transparent), RoundedCornerShape(16.dp)),
                        contentAlignment = Alignment.Center) {
                        val img = thumbs[p.slug]
                        if (img != null) Image(img, null, filterQuality = FilterQuality.None, contentScale = ContentScale.Fit, modifier = Modifier.padding(10.dp).fillMaxSize())
                        else Icon(Icons.Default.Pets, null, tint = Theme.textTertiary)
                        if (busy == p.slug) Spinner()
                    }
                    Text(p.name, color = Theme.textSecondary, fontSize = 11.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
fun SkillsScreen(bot: Bot) {
    val scope = rememberCoroutineScope()
    val machine = AppStore.machine(bot.machineID)
    var skills by remember { mutableStateOf<List<SkillInfo>>(emptyList()) }
    var hubQuery by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<SkillInfo>>(emptyList()) }
    var installing by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        try { skills = machine?.installedSkills(bot).orEmpty() } catch (e: Exception) { error = e.message }
        loading = false
    }
    LaunchedEffect(bot.id) { load() }

    OverlayScreen("Skills") {
        LazyColumn {
            item {
                SectionLabel("Add skills")
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Field(hubQuery, { hubQuery = it }, "Search the Skills Hub") }
                    Spacer(Modifier.width(8.dp))
                    Pill("Search", PillStyle.SECONDARY, enabled = hubQuery.isNotEmpty()) {
                        scope.launch { try { hits = machine?.searchSkillHub(hubQuery, bot).orEmpty() } catch (e: Exception) { error = e.message } }
                    }
                }
            }
            items(hits, key = { "hit-${it.name}" }) { h ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(h.name, color = Theme.textPrimary)
                        if (h.description.isNotEmpty()) Text(h.description, color = Theme.textSecondary, fontSize = 12.sp, maxLines = 2)
                    }
                    when {
                        installing == h.name -> Spinner()
                        skills.any { it.name == h.name } -> Icon(Icons.Default.Check, null, tint = Theme.success)
                        else -> OutlinedButton({
                            scope.launch {
                                installing = h.name
                                try { machine?.installSkill(h.name, bot); load(); Haptics.success() } catch (e: Exception) { error = e.message } finally { installing = null }
                            }
                        }) { Text("Install", color = Theme.textPrimary) }
                    }
                }
            }
            item { SectionLabel("Installed (${skills.size})"); if (loading) Box(Modifier.padding(start = 28.dp)) { Spinner() } }
            item {
                if (skills.isNotEmpty()) FormSection(footer = "Turned-off skills stay installed but ${bot.displayName} won't use them.") {
                    skills.forEachIndexed { i, s ->
                        if (i > 0) FormDivider()
                        FormToggle(s.name, s.enabled) { on ->
                            skills = skills.map { if (it.name == s.name) it.copy(enabled = on) else it }
                            val m = machine ?: return@FormToggle
                            scope.launch {
                                try { m.configure(bot, mapOf("disabled_skills" to skills.filter { !it.enabled }.map { it.name })) }
                                catch (e: Exception) { error = e.message }
                            }
                        }
                    }
                }
            }
            item { ErrorText(error) }
        }
    }
}

@Composable
fun MemoryScreen(bot: Bot) {
    val scope = rememberCoroutineScope()
    val machine = AppStore.machine(bot.machineID)
    var file by remember { mutableStateOf("MEMORY.md") }
    val texts = remember { mutableStateMapOf<String, String>() }
    val original = remember { mutableStateMapOf<String, String>() }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(bot.id) {
        val m = machine ?: return@LaunchedEffect
        for (f in listOf("MEMORY.md", "USER.md")) {
            try { val t = m.readMemory(f, bot); texts[f] = t; original[f] = t } catch (e: Exception) { error = e.message }
        }
        loading = false
    }
    val dirty = texts[file] != original[file]

    OverlayScreen("Memory", actions = {
        TextButton(enabled = dirty && !saving, onClick = {
            val m = machine ?: return@TextButton
            scope.launch {
                saving = true
                try { m.writeMemory(file, texts[file] ?: "", bot); original[file] = texts[file] ?: ""; Haptics.success() }
                catch (e: Exception) { error = e.message } finally { saving = false }
            }
        }) { if (saving) Spinner(18.dp) else Text("Save", color = if (dirty) Theme.textPrimary else Theme.textTertiary, fontWeight = FontWeight.SemiBold) }
    }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("MEMORY.md" to "What it knows", "USER.md" to "About you").forEachIndexed { i, (f, label) ->
                    SegmentedButton(selected = file == f, onClick = { file = f }, shape = SegmentedButtonDefaults.itemShape(i, 2),
                        colors = SegmentedButtonDefaults.colors(activeContainerColor = Theme.surfaceRaised, activeContentColor = Theme.textPrimary,
                            inactiveContainerColor = Theme.surface, inactiveContentColor = Theme.textSecondary)) { Text(label) }
                }
            }
            if (loading) Spinner()
            Field(texts[file] ?: "", { texts[file] = it }, "Nothing remembered here yet.", singleLine = false, minLines = 14, maxLines = 40, monospace = true)
            ErrorText(error)
            Text(if (file == "MEMORY.md") "Notes ${bot.displayName} has saved about its work and environment."
                 else "What ${bot.displayName} has learned about you.", color = Theme.textTertiary, fontSize = 12.sp)
        }
    }
}
