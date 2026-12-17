package app.hermes.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import app.hermes.android.model.ChatRoute
import app.hermes.android.vm.AppStore

/** Two tabs: Bots (the default, Bot Mode across every machine) and Chats (every ordinary conversation). */
@Composable
fun RootScreen() {
    BackHandler(enabled = Nav.overlays.isNotEmpty() || (if (Nav.tab == Nav.Tab.BOTS) Nav.botsStack else Nav.chatsStack).isNotEmpty()) {
        Nav.back()
    }
    val signedIn = AppStore.machines.filter { it.isSignedIn }.map { it.id }.toSet()
    LaunchedEffect(signedIn) {
        fun signedOut(route: ChatRoute): Boolean = when (route) {
            is ChatRoute.BotChatRoute -> route.bot.machineID !in signedIn
            is ChatRoute.Side -> route.bot.machineID !in signedIn
            is ChatRoute.Group -> route.machineID !in signedIn
        }
        Nav.botsStack.removeAll(::signedOut)
        Nav.chatsStack.removeAll(::signedOut)
    }
    LaunchedEffect(Unit) { if (!AppStore.anySignedIn && Nav.overlays.isEmpty()) Nav.push("settings") { SettingsScreen() } }

    Box(Modifier.fillMaxSize().background(Theme.background)) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                when (Nav.tab) {
                    Nav.Tab.BOTS -> TabStack(Nav.botsStack) { BotsHomeScreen() }
                    Nav.Tab.CHATS -> TabStack(Nav.chatsStack) { ChatsScreen() }
                }
            }
            val inChat = (if (Nav.tab == Nav.Tab.BOTS) Nav.botsStack else Nav.chatsStack).isNotEmpty()
            if (!inChat) {
                NavigationBar(containerColor = Theme.background, tonalElevation = androidx.compose.ui.unit.Dp(0f)) {
                    val colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = Theme.textPrimary, selectedTextColor = Theme.textPrimary,
                        unselectedIconColor = Theme.textTertiary, unselectedTextColor = Theme.textTertiary,
                        indicatorColor = Theme.surface)
                    NavigationBarItem(selected = Nav.tab == Nav.Tab.BOTS, onClick = { Nav.selectTab(Nav.Tab.BOTS) },
                        icon = { Icon(Icons.Default.Groups, null) }, label = { Text("Bots") }, colors = colors)
                    NavigationBarItem(selected = Nav.tab == Nav.Tab.CHATS, onClick = { Nav.selectTab(Nav.Tab.CHATS) },
                        icon = { Icon(Icons.Default.Forum, null) }, label = { Text("Chats") }, colors = colors)
                }
            }
        }

        // Overlays (Settings, editors, pickers) above everything.
        for (o in Nav.overlays) {
            Box(Modifier.fillMaxSize().background(Theme.background).navigationBarsPadding().imePadding()) {
                androidx.compose.runtime.key(o.key) { o.content() }
            }
        }
    }
}

@Composable
private fun TabStack(stack: List<ChatRoute>, root: @Composable () -> Unit) {
    val top = stack.lastOrNull()
    AnimatedContent(
        targetState = top,
        transitionSpec = {
            if (targetState != null && (initialState == null || stack.size > 1)) slideInHorizontally { it / 4 } + fadeIn() togetherWith fadeOut()
            else fadeIn() togetherWith slideOutHorizontally { it / 4 } + fadeOut()
        },
        label = "tab-stack",
    ) { route ->
        Box(Modifier.fillMaxSize().background(Theme.background)) {
            when (route) {
                null -> root()
                is ChatRoute.BotChatRoute -> BotChatScreen(route.bot, null, false, null)
                is ChatRoute.Side -> BotChatScreen(route.bot, route.sessionID, true, route.title)
                is ChatRoute.Group -> GroupChatScreen(route.machineID, route.roomID, route.name)
            }
        }
    }
}
