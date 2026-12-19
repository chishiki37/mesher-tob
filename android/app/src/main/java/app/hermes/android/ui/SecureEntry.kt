package app.hermes.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hermes.android.core.DeviceAuth
import app.hermes.android.core.Haptics
import app.hermes.android.core.SecureWindow
import app.hermes.android.core.toJson
import app.hermes.android.model.Bot
import app.hermes.android.model.PendingApproval
import app.hermes.android.model.SecureKind
import app.hermes.android.model.SecureRequest
import app.hermes.android.vm.Machine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The masked box for a mid-task prompt, shown full-screen over the chat. Values live only in this screen's
 * state until they're sent in the JSON-RPC response, then the state is cleared. Nothing is stored on the
 * phone, and the screen is kept out of screenshots and the recent-apps preview.
 */
@Composable
fun SecureEntryScreen(request: SecureRequest, bot: Bot, machine: Machine?, onAnswer: (String?) -> Unit) {
    SecureWindow()
    var value by remember { mutableStateOf("") }
    var identifier by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var answered by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val remaining = maxOf(0L, (request.timeoutMs - (now - request.receivedAt)) / 1000)

    fun clear() { value = ""; identifier = ""; password = "" }
    fun finish(answer: String?) {
        if (answered) return
        answered = true
        onAnswer(answer)
        clear()
        Nav.pop()
    }

    LaunchedEffect(request.id) {
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
            if (remaining == 0L) clear()
        }
    }
    // Leaving the screen any other way (system back) counts as declining.
    DisposableEffect(request.id) { onDispose { if (!answered) { answered = true; onAnswer(null) } } }

    val k = request.kind
    val machineLabel = machine?.label ?: "the machine"
    val heading = when (k) {
        is SecureKind.Secret -> if (k.envVar.isEmpty()) "A skill needs a key" else "Enter ${k.envVar}"
        is SecureKind.Sudo -> "Computer password needed"
        is SecureKind.SaveLogin -> "Save a login for ${k.site}"
        is SecureKind.Code -> if (k.site.isEmpty()) "Enter the code" else "Code for ${k.site}"
        is SecureKind.Unlock -> "Unlock ${k.name}"
    }
    val detail = when (k) {
        is SecureKind.Secret -> k.prompt
        is SecureKind.Sudo -> if (k.command.isEmpty()) "A terminal command needs administrator rights." else "To run: ${k.command}"
        is SecureKind.SaveLogin -> "Hermes will sign in at ${k.origin} and only ever fill this login on that site."
        is SecureKind.Code -> k.hint.ifEmpty { "Enter the one-time code the site sent you." }
        is SecureKind.Unlock -> "Lets ${bot.displayName} use logins from ${k.name} for this session."
    }
    val storage = when (k) {
        is SecureKind.Secret -> "Saved in ${bot.displayName}'s settings on $machineLabel. The model never sees it."
        is SecureKind.Sudo -> "Used for this one command. Not saved anywhere."
        is SecureKind.SaveLogin -> "Saved to ${bot.displayName}'s vault on $machineLabel. The model never sees the password."
        is SecureKind.Code -> "Used once. Not saved."
        is SecureKind.Unlock -> "Kept on the machine for this session only. Not saved on this phone."
    }
    val unencrypted = machine?.url?.let { u ->
        u.startsWith("http://") && listOf("localhost", "127.0.0.1", "[::1]").none { u.startsWith("http://$it") }
    } ?: false
    val canSubmit = if (k is SecureKind.SaveLogin) identifier.isNotBlank() && password.isNotEmpty() else value.isNotEmpty()

    OverlayScreen("", closeIsBack = false, onClose = { finish(null) }, actions = {
        TextButton(enabled = canSubmit && remaining > 0, onClick = {
            if (k is SecureKind.SaveLogin) {
                finish(toJson(mapOf("identifier" to identifier.trim(), "password" to password)).toString())
            } else {
                finish(if (k is SecureKind.Code) value.trim() else value.trimEnd('\n'))
            }
            Haptics.success()
        }) { Text(if (k is SecureKind.SaveLogin) "Save" else "Send", color = Theme.textPrimary, fontWeight = FontWeight.SemiBold) }
    }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BotAvatar(bot, 40.dp)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(heading, color = Theme.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text("${bot.displayName} · $machineLabel", color = Theme.textSecondary, fontSize = 12.sp)
                }
            }
            if (detail.isNotEmpty()) Text(detail, color = Theme.textSecondary, fontSize = 14.sp)

            when (k) {
                is SecureKind.SaveLogin -> {
                    Field(identifier, { identifier = it }, "Email, phone or username", keyboardType = KeyboardType.Email)
                    Field(password, { password = it }, "Password", secure = true)
                }
                is SecureKind.Code -> Field(value, { value = it }, "Code", keyboardType = KeyboardType.Ascii, monospace = true)
                else -> Field(value, { value = it }, when (k) {
                    is SecureKind.Sudo -> "Password for your computer"
                    is SecureKind.Unlock -> "Master password"
                    else -> "Value"
                }, secure = true)
            }

            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Default.Lock, null, tint = Theme.textTertiary, modifier = Modifier.size(16.dp).padding(top = 2.dp))
                Spacer(Modifier.width(8.dp))
                Text(storage, color = Theme.textSecondary, fontSize = 13.sp)
            }
            if (unencrypted) {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Default.Warning, null, tint = Theme.danger, modifier = Modifier.size(16.dp).padding(top = 2.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("This machine is connected over plain HTTP, so what you type isn't encrypted on the network. Use an HTTPS address (e.g. Tailscale) for secrets.",
                        color = Theme.danger, fontSize = 13.sp)
                }
            }
            Text(if (remaining > 0) "Hermes waits ${remaining}s for an answer. Tap ✕ to decline." else "This request has timed out.",
                color = Theme.textTertiary, fontSize = 12.sp)
        }
    }
}

/** Hermes asking before it fills a saved card into a checkout page. Allowing needs fingerprint / face / PIN. */
@Composable
fun PaymentConfirmCard(approval: PendingApproval, onChoice: (String) -> Unit) {
    // Card label and shop stay out of screenshots, recordings and the recent-apps preview, like Secure Entry.
    SecureWindow()
    val scope = rememberCoroutineScope()
    var authFailed by remember { mutableStateOf(false) }
    val (card, site) = approval.paymentParts
    val host = site.removePrefix("https://").removePrefix("http://").substringBefore('/')
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Theme.surface)
        .border(1.dp, Theme.strokeStrong, RoundedCornerShape(22.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.CreditCard, null, tint = Theme.textPrimary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Confirm card payment", color = Theme.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Theme.codeBackground).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row { Text("Card", color = Theme.textTertiary, fontSize = 12.sp, modifier = Modifier.width(44.dp)); Text(card, color = Theme.textPrimary, fontWeight = FontWeight.Medium) }
            if (host.isNotEmpty()) Row { Text("Site", color = Theme.textTertiary, fontSize = 12.sp, modifier = Modifier.width(44.dp)); Text(host, color = Theme.textPrimary, fontWeight = FontWeight.Medium) }
        }
        Text("Hermes will enter the saved card into this checkout page. The card number and CVC never enter the chat. Allow only if you mean to pay here.",
            color = Theme.textSecondary, fontSize = 13.sp)
        if (authFailed) Text("Confirmation didn't succeed, so nothing was filled.", color = Theme.danger, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill("Don't fill", PillStyle.SECONDARY) { onChoice("deny") }
            Spacer(Modifier.weight(1f))
            Pill("Allow") {
                scope.launch {
                    if (DeviceAuth.authenticate("Allow card payment", "$card on $host")) { Haptics.success(); onChoice("once") }
                    else { authFailed = true; Haptics.warning() }
                }
            }
        }
    }
}
