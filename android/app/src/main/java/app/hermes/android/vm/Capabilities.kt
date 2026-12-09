package app.hermes.android.vm

import app.hermes.android.core.arr
import app.hermes.android.core.bool
import app.hermes.android.core.get
import app.hermes.android.core.str
import app.hermes.android.model.Bot
import kotlinx.serialization.json.JsonElement

// "Add capabilities" data. Apps are Hermes's hosted connectors (the Webapp's Capabilities → Apps tab);
// skills come from the Skills Hub. Both are added per bot (profile).

data class ConnectorApp(val slug: String, val name: String, val description: String, val category: String, val logoUrl: String?)

data class HubSkill(val name: String, val description: String, val source: String, val identifier: String?) {
    val id: String get() = identifier ?: name
}

/** One app's sign-in as the machine tracks it. */
data class ConnectOperation(val opId: String, val settled: Boolean, val state: String, val connectUrl: String?, val detail: String?)

private val ACCOUNT = mapOf("type" to "account")

suspend fun Machine.connectorCatalog(bot: Bot): List<ConnectorApp> =
    gateway.request("connectors.catalog", mapOf("profile" to bot.name), timeoutMs = 60_000)["connectors"].arr.orEmpty().mapNotNull { c ->
        val slug = c["slug"].str ?: return@mapNotNull null
        ConnectorApp(slug, c["name"].str ?: slug, c["description"].str ?: "", c["category"].str ?: "", c["logo_url"].str)
    }

/** Which apps this bot's machine has connected; `first` is false when the machine can't offer apps. */
suspend fun Machine.connectorStates(bot: Bot): Pair<Boolean, Set<String>> {
    val res = gateway.request("connectors.list", mapOf("owner" to ACCOUNT, "profile" to bot.name), timeoutMs = 60_000)
    val rows = res["connectors"].arr.orEmpty()
    return (res["available"].bool ?: false) to rows.filter { it["connected"].bool == true }.mapNotNull { it["connector"].str }.toSet()
}

suspend fun Machine.connectApp(slug: String, bot: Bot): ConnectOperation =
    operation(gateway.request("connectors.connect",
        mapOf("owner" to ACCOUNT, "connectors" to listOf(slug), "profile" to bot.name), timeoutMs = 90_000), slug)

suspend fun Machine.connectStatus(opId: String, slug: String, bot: Bot): ConnectOperation =
    operation(gateway.request("connectors.operation.status",
        mapOf("owner" to ACCOUNT, "op_id" to opId, "profile" to bot.name), timeoutMs = 30_000), slug)

private fun operation(res: JsonElement, slug: String): ConnectOperation {
    val targets = res["targets"].arr.orEmpty()
    val t = targets.firstOrNull { it["name"].str == slug } ?: targets.firstOrNull()
    return ConnectOperation(res["op_id"].str ?: "", res["settled"].bool ?: false, t["state"].str ?: "pending",
        t["connect_url"].str, t["detail"].str ?: t["instructions"].str)
}

suspend fun Machine.browseSkills(bot: Bot): List<HubSkill> =
    gateway.request("skills.manage", mapOf("action" to "browse", "query" to "1", "page" to 1, "page_size" to 30, "profile" to bot.name),
        timeoutMs = 60_000)["items"].arr.orEmpty().mapNotNull(::hubSkill)

suspend fun Machine.searchSkills(q: String, bot: Bot): List<HubSkill> =
    gateway.request("skills.manage", mapOf("action" to "search", "query" to q, "profile" to bot.name), timeoutMs = 60_000)["results"]
        .arr.orEmpty().mapNotNull(::hubSkill)

private fun hubSkill(j: JsonElement): HubSkill? {
    val n = j["name"].str?.takeIf { it.isNotEmpty() } ?: return null
    return HubSkill(n, j["description"].str ?: "", j["source"].str ?: "", j["identifier"].str)
}
