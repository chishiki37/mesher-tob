package app.hermes.android.vm

import app.hermes.android.core.arr
import app.hermes.android.core.bool
import app.hermes.android.core.get
import app.hermes.android.core.str
import app.hermes.android.model.Bot

// The Hermes credential vault (`agent/vault_store.py`, `tui_gateway/methods_vault.py`): encrypted on the
// machine and model-blind. Each bot (profile) has its own. Listings carry metadata only: passwords, card
// numbers and CVCs never come back to the phone. Secrets go one way, inside `vault.add`.

data class VaultItem(
    val id: String, val kind: String, val label: String, val origin: String?, val identifier: String?,
    val backend: String, val hasOTP: Boolean,
) { val isLocal: Boolean get() = backend == "local" }

data class VaultSource(
    val name: String, val displayName: String, val enabled: Boolean, val needsUnlock: Boolean,
    val unlocked: Boolean, val installed: Boolean,
)

enum class VaultKind(val key: String, val title: String, val singular: String) {
    LOGIN("login", "Logins", "Login"), PAYMENT("payment", "Cards", "Card"), ADDRESS("address", "Addresses", "Address")
}

suspend fun Machine.vaultItems(bot: Bot): List<VaultItem> =
    gateway.request("vault.list", mapOf("profile" to bot.name))["items"].arr.orEmpty().mapNotNull { i ->
        val id = i["id"].str ?: return@mapNotNull null
        VaultItem(id, i["kind"].str ?: "login", i["label"].str ?: "Item", i["origin"].str, i["identifier"].str,
            i["backend"].str ?: "local", i["has_otp"].bool ?: false)
    }

suspend fun Machine.vaultSources(bot: Bot): List<VaultSource> =
    gateway.request("vault.sources", mapOf("profile" to bot.name))["sources"].arr.orEmpty().mapNotNull { s ->
        val n = s["name"].str ?: return@mapNotNull null
        VaultSource(n, s["display_name"].str ?: n, s["enabled"].bool ?: false, s["needs_unlock"].bool ?: false,
            s["unlocked"].bool ?: false, s["installed"].bool ?: false)
    }

suspend fun Machine.vaultSetSource(name: String, enabled: Boolean, bot: Bot) {
    gateway.request("vault.source.set", mapOf("name" to name, "enabled" to enabled, "profile" to bot.name))
}

suspend fun Machine.vaultUnlock(name: String, password: String, bot: Bot) {
    gateway.request("vault.unlock", mapOf("name" to name, "password" to password, "profile" to bot.name), timeoutMs = 60_000)
}

suspend fun Machine.vaultLock(name: String, bot: Bot) {
    gateway.request("vault.lock", mapOf("name" to name, "profile" to bot.name))
}

/** Saves an item. `secret` goes straight into the encrypted store; the reply is just its id. */
suspend fun Machine.vaultAdd(kind: VaultKind, label: String, origin: String?, secret: Map<String, String>, bot: Bot) {
    val params = HashMap<String, Any?>(mapOf("kind" to kind.key, "label" to label, "secret" to secret, "profile" to bot.name))
    if (!origin.isNullOrEmpty()) params["origin"] = origin
    gateway.request("vault.add", params)
}

suspend fun Machine.vaultRemove(item: VaultItem, bot: Bot) {
    gateway.request("vault.remove", mapOf("id" to item.id, "profile" to bot.name))
}
