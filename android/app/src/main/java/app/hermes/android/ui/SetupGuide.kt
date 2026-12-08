package app.hermes.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hermes.android.core.AppContext
import app.hermes.android.core.Haptics
import kotlinx.coroutines.delay

private enum class SetupWay(val title: String) { DESKTOP("Desktop app"), TERMINAL("Terminal"), CHAT("Ask Hermes") }

/**
 * How to turn on web access on a Hermes machine and sign in from the phone: from Hermes Desktop,
 * from a terminal (SSH, no screen), or by asking Hermes in chat. Same text as the iOS app and the
 * support site's setup page.
 */
@Composable
fun SetupGuideScreen() {
    var way by remember { mutableStateOf(SetupWay.DESKTOP) }
    OverlayScreen("Connect a machine") {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Your phone talks to the Hermes web app on your computer or server. Turn it on there, then come back with its address.",
                color = Theme.textSecondary, fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (w in SetupWay.entries) Pill(w.title, if (w == way) PillStyle.PRIMARY else PillStyle.OUTLINE) { way = w }
            }
            when (way) {
                SetupWay.DESKTOP -> {
                    Step(1, "Turn on web access", "In Hermes Desktop on that computer: **Settings → Gateways → Web access → Start**. Sign in to your Nous account under **Providers** first. The first start can take a few minutes.")
                    Step(2, "Pick how your phone reaches it", "**This network**: Hermes shows an address like `http://192.168.1.20:9120`. Your phone must be on the same Wi-Fi, and it isn't encrypted.\n\n**My own URL**: an https address you run, such as Tailscale Serve or a tunnel, pointing at `http://127.0.0.1:9120`. Works anywhere and is encrypted.")
                    Step(3, "Sign in from here", "Enter the address on the previous screen and tap **Sign in**. Use your **Nous account**: the one Hermes Desktop uses.")
                }
                SetupWay.TERMINAL -> {
                    Step(1, "Set a sign-in password", "Run this yourself. It asks for a username (default `admin`) and a hidden password; you'll type them on the phone.")
                    CopyBlock("hermes dashboard password")
                    Step(2, "Same Wi-Fi (quick, not encrypted)", "Serve the web app on your network, then find the machine's address (Linux, then Mac):")
                    CopyBlock("hermes webapp --host 0.0.0.0 --no-open")
                    CopyBlock("hostname -I")
                    CopyBlock("ipconfig getifaddr en0")
                    MarkdownText("Your address is `http://<that address>:9120`.")
                    Step(3, "Or anywhere, encrypted (recommended)", "Install Tailscale on the machine and the phone, then run these. `tailscale serve status` shows your `https://….ts.net` address: use it in the third command and in the app.")
                    CopyBlock("tailscale serve --bg 9120")
                    CopyBlock("tailscale serve status")
                    CopyBlock("hermes config set webapp.public_url https://NAME.TAILNET.ts.net")
                    CopyBlock("hermes webapp --no-open")
                    Step(4, "Check it", "It should say **Serving at …**. If it doesn't after a settings change, restart the gateway.")
                    CopyBlock("hermes webapp --status")
                    CopyBlock("hermes gateway restart")
                    Step(5, "Sign in from here", "Enter the address, tap **Sign in**, and use the username and password from step 1.")
                }
                SetupWay.CHAT -> {
                    Text("If you talk to Hermes over Telegram, Discord or similar, it can do the setup for you. First set the password yourself over SSH, never in chat:",
                        color = Theme.textSecondary, fontSize = 14.sp)
                    CopyBlock("hermes dashboard password")
                    Step(1, "Same Wi-Fi", "Send this to Hermes:")
                    CopyBlock("Set up web access so I can use the Hermes mobile app. Run `hermes webapp --host 0.0.0.0 --no-open`, then `hermes webapp --status`, and tell me this machine's LAN address with port 9120. Don't set a password: I'll run `hermes dashboard password` myself.", isPrompt = true)
                    Step(2, "Anywhere, with Tailscale", "Or send this one:")
                    CopyBlock("Set up web access for the Hermes mobile app over Tailscale. Run `tailscale serve --bg 9120` and `tailscale serve status`, set webapp.public_url to the https address it shows with `hermes config set`, then run `hermes webapp --no-open` and `hermes webapp --status`, and tell me the https address. Don't set a password: I'll do that myself.", isPrompt = true)
                    Text("Anything you type to Hermes goes through the AI model and stays in the chat, which is why the password step is yours.",
                        color = Theme.textTertiary, fontSize = 12.sp)
                }
            }
            Warning(Icons.Default.Security, "Whoever signs in can run commands on that machine. Only connect machines you own.")
            Warning(Icons.Default.Lock, "Use an https address (Tailscale) if you'll enter passwords or cards. Plain http isn't encrypted on the network.")
            Spacer(Modifier.size(24.dp))
        }
    }
}

@Composable
private fun Step(n: Int, title: String, body: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.size(22.dp).clip(CircleShape).background(Theme.textPrimary), contentAlignment = Alignment.Center) {
            Text("$n", color = Theme.onPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = Theme.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            MarkdownText(body)
        }
    }
}

/** A command or prompt with a copy button. */
@Composable
private fun CopyBlock(text: String, isPrompt: Boolean = false) {
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1500); copied = false } }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Theme.codeBackground)
        .border(1.dp, Theme.stroke, RoundedCornerShape(12.dp)).padding(12.dp), verticalAlignment = Alignment.Top) {
        SelectionContainer(Modifier.weight(1f)) {
            Text(text, color = Theme.textPrimary, fontSize = 13.sp, fontFamily = if (isPrompt) FontFamily.Default else FontFamily.Monospace)
        }
        Spacer(Modifier.width(10.dp))
        Icon(if (copied) Icons.Default.Check else Icons.Default.ContentCopy, if (copied) "Copied" else "Copy", tint = Theme.textSecondary,
            modifier = Modifier.size(18.dp).clickable {
                val cm = AppContext.app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(if (isPrompt) "Hermes prompt" else "Command", text))
                Haptics.tap(); copied = true
            })
    }
}

@Composable
private fun Warning(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(icon, null, tint = Theme.textTertiary, modifier = Modifier.size(16.dp).padding(top = 2.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, color = Theme.textSecondary, fontSize = 13.sp)
    }
}
