package app.hermes.android.vm

import app.hermes.android.core.arr
import app.hermes.android.core.bool
import app.hermes.android.core.dbl
import app.hermes.android.core.get
import app.hermes.android.core.obj
import app.hermes.android.core.str
import app.hermes.android.model.ModelProvider
import app.hermes.android.net.RpcError
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonElement

// Providers & models for one machine, through the REST routes the official Desktop / Webapp
// settings use (`hermes_cli/web_routers/{models,config_env,oauth,local_models}.py`):
//   API key          GET/PUT/DELETE /api/env, POST /api/providers/validate
//   Account sign-in  /api/providers/oauth (device code or browser; "external" = CLI only)
//   Custom endpoint  /api/providers/custom-endpoints (+ /validate, /{id}/activate, DELETE /{id})
//   Local models     /api/local-models/* (catalog, download, activate, delete, quickstart)
// Models: GET /api/model/options, POST /api/model/set (scope "main").

enum class ProviderMethod(val label: String) { API_KEY("API key"), ACCOUNT("Account"), CUSTOM("Custom endpoint"), LOCAL("Local") }

data class ProviderEntry(
    val slug: String,
    val name: String,
    val methods: Set<ProviderMethod> = emptySet(),
    val connected: Boolean = false,
    val models: List<String> = emptyList(),
    val detail: String = "",
    val docsURL: String? = null,
)

data class ApiKeyVar(
    val key: String, val provider: String, val providerLabel: String, val description: String,
    val isSet: Boolean, val isSecret: Boolean, val redacted: String?, val url: String?,
) { val id: String get() = "$key|$provider" }

data class OAuthProviderInfo(
    val id: String, val name: String, val flow: String, val loggedIn: Boolean, val account: String?,
    val cliCommand: String, val docsURL: String?, val subtitle: String?, val splitSignOut: Boolean, val inherited: Boolean,
)

data class CustomEndpointInfo(
    val id: String, val name: String, val baseURL: String, val model: String, val models: List<String>,
    val apiMode: String, val hasKey: Boolean, val isCurrent: Boolean,
)

data class LocalModelRow(
    val id: String, val name: String, val description: String, val sizeLabel: String, val recommended: Boolean,
    val downloaded: Boolean, val downloadedID: String?, val fits: Boolean, val fitSummary: String,
)

data class LocalFile(val id: String, val size: String)

data class LocalStatus(
    val enabled: Boolean = false, val runtimeInstalled: Boolean = false, val serverRunning: Boolean = false,
    val activeModel: String? = null, val downloaded: List<LocalFile> = emptyList(),
)

data class LocalJob(val id: String, val status: String, val label: String, val percent: Int?, val error: String?) {
    val finished: Boolean get() = status in setOf("done", "completed", "failed", "error", "cancelled")
}

sealed class OAuthStart {
    data class DeviceCode(val session: String, val userCode: String, val verifyURL: String, val interval: Double) : OAuthStart()
    data class Browser(val session: String, val authURL: String) : OAuthStart()
}

data class ModelCatalog(val providers: List<ModelProvider>, val currentModel: String, val currentProvider: String)

data class ProviderOverview(
    val entries: List<ProviderEntry>, val keys: List<ApiKeyVar>, val oauth: List<OAuthProviderInfo>,
    val endpoints: List<CustomEndpointInfo>, val local: LocalStatus?,
)

// Models

suspend fun Machine.modelCatalog(includeUnconfigured: Boolean = false, refresh: Boolean = false): ModelCatalog {
    val q = HashMap<String, String>()
    if (includeUnconfigured) q["include_unconfigured"] = "1"
    if (refresh) q["refresh"] = "1"
    val j = api("GET", "api/model/options", q)
    return ModelCatalog(j["providers"].arr.orEmpty().mapNotNull { ModelProvider.fromJson(it) }, j["model"].str ?: "", j["provider"].str ?: "")
}

/** Sets the machine's default model. Returns a confirmation message when Hermes asks first. */
suspend fun Machine.setDefaultModel(provider: String, model: String, confirmed: Boolean = false): String? {
    val body = HashMap<String, Any?>(mapOf("scope" to "main", "provider" to provider, "model" to model))
    if (confirmed) body["confirm_expensive_model"] = true
    val j = api("POST", "api/model/set", body = body)
    if (j["confirm_required"].bool == true) return j["confirm_message"].str ?: "Switch to this model?"
    loadBots()
    return null
}

// API keys

suspend fun Machine.apiKeyVars(): List<ApiKeyVar> {
    val obj = api("GET", "api/env").obj ?: return emptyList()
    val out = ArrayList<ApiKeyVar>()
    for ((key, info) in obj) {
        if (info["channel_managed"].bool == true) continue
        val owners = ArrayList<Triple<String, String, String?>>()
        for (p in info["provider_profiles"].arr.orEmpty()) {
            val slug = p["provider"].str
            if (!slug.isNullOrEmpty()) owners.add(Triple(slug, p["provider_label"].str ?: slug, p["url"].str))
        }
        if (owners.isEmpty()) {
            val slug = info["provider"].str
            if (!slug.isNullOrEmpty()) owners.add(Triple(slug, info["provider_label"].str ?: slug, info["url"].str))
        }
        for ((slug, label, link) in owners) {
            out.add(ApiKeyVar(key, slug, label, info["description"].str ?: "", info["is_set"].bool ?: false,
                info["is_password"].bool ?: false, info["redacted_value"].str, link ?: info["url"].str))
        }
    }
    return out.sortedWith(compareBy({ it.providerLabel.lowercase() }, { it.key }))
}

/** Live-checks a credential before saving. Returns (ok, message); unreachable checks let the save decide. */
suspend fun Machine.validateKey(key: String, value: String): Pair<Boolean, String> {
    val j = try { api("POST", "api/providers/validate", body = mapOf("key" to key, "value" to value, "api_key" to "")) }
    catch (_: Exception) { return true to "" }
    val ok = j["ok"].bool ?: true
    val reachable = j["reachable"].bool ?: false
    return (ok || !reachable) to (j["message"].str ?: "")
}

suspend fun Machine.saveKey(key: String, value: String) {
    api("PUT", "api/env", body = mapOf("key" to key, "value" to value, "provider_setup" to true))
}

suspend fun Machine.deleteKey(key: String) {
    api("DELETE", "api/env", body = mapOf("key" to key))
}

/** Removes every credential Hermes holds for a provider (keys and sign-ins). */
suspend fun Machine.disconnectProvider(slug: String) {
    gateway.request("model.disconnect", mapOf("slug" to slug))
}

// Account sign-in (OAuth)

suspend fun Machine.oauthProviders(): List<OAuthProviderInfo> =
    api("GET", "api/providers/oauth")["providers"].arr.orEmpty().mapNotNull { p ->
        val id = p["id"].str ?: return@mapNotNull null
        val st = p["status"]
        OAuthProviderInfo(id, p["name"].str ?: id, p["flow"].str ?: "external", st["logged_in"].bool ?: false,
            st["account_email"].str ?: st["email"].str, p["cli_command"].str ?: "", p["docs_url"].str,
            p["subtitle"].str, p["split_sign_out"].bool ?: false, st["inherited"].bool ?: false)
    }

suspend fun Machine.startOAuth(id: String): OAuthStart {
    val j = api("POST", "api/providers/oauth/$id/start", body = emptyMap())
    val sid = j["session_id"].str ?: ""
    val code = j["user_code"].str
    val verify = j["verification_url"].str
    if (j["flow"].str == "device_code" && code != null && verify != null) {
        return OAuthStart.DeviceCode(sid, code, verify, j["poll_interval"].dbl ?: 5.0)
    }
    val auth = j["auth_url"].str ?: throw RpcError(-1, "This provider didn't return a sign-in link.")
    return OAuthStart.Browser(sid, auth)
}

data class OAuthPoll(val status: String, val message: String?, val model: String?)

suspend fun Machine.pollOAuth(id: String, session: String): OAuthPoll {
    val j = api("GET", "api/providers/oauth/$id/poll/$session", mapOf("wait" to "25"))
    return OAuthPoll(j["status"].str ?: "pending", j["error_message"].str, j["model"].str)
}

suspend fun Machine.submitOAuthCode(id: String, session: String, code: String): Pair<Boolean, String?> {
    val j = api("POST", "api/providers/oauth/$id/submit", body = mapOf("session_id" to session, "code" to code))
    return (j["ok"].bool ?: false) to j["message"].str
}

suspend fun Machine.cancelOAuth(session: String) {
    try { api("DELETE", "api/providers/oauth/sessions/$session") } catch (_: Exception) {}
}

suspend fun Machine.signOutOAuth(id: String, mode: String? = null) {
    api("DELETE", "api/providers/oauth/$id", if (mode != null) mapOf("mode" to mode) else emptyMap())
}

// Custom endpoints

fun parseEndpoints(j: JsonElement?): List<CustomEndpointInfo> =
    j["endpoints"].arr.orEmpty().mapNotNull { e ->
        val id = e["id"].str ?: return@mapNotNull null
        CustomEndpointInfo(id, e["name"].str ?: id, e["base_url"].str ?: "", e["model"].str ?: "",
            e["models"].arr.orEmpty().mapNotNull { it.str }, e["api_mode"].str ?: "",
            e["has_api_key"].bool ?: false, e["is_current"].bool ?: false)
    }

suspend fun Machine.customEndpoints(): List<CustomEndpointInfo> = parseEndpoints(api("GET", "api/providers/custom-endpoints"))

data class EndpointCheck(val ok: Boolean, val message: String, val models: List<String>, val baseURL: String)

suspend fun Machine.validateEndpoint(baseURL: String, apiKey: String, apiMode: String): EndpointCheck {
    val j = api("POST", "api/providers/custom-endpoints/validate", body = mapOf(
        "name" to "check", "base_url" to baseURL, "api_key" to apiKey, "api_mode" to apiMode, "model" to ""))
    return EndpointCheck(j["ok"].bool ?: false, j["message"].str ?: "", j["models"].arr.orEmpty().mapNotNull { it.str },
        j["resolved_base_url"].str ?: baseURL)
}

suspend fun Machine.saveEndpoint(id: String?, name: String, baseURL: String, apiKey: String?, apiMode: String,
                                 model: String, models: List<String>, makeDefault: Boolean) {
    val body = HashMap<String, Any?>(mapOf("name" to name, "base_url" to baseURL, "api_mode" to apiMode, "model" to model,
        "models" to models, "discover_models" to models.isEmpty(), "make_default" to makeDefault))
    if (id != null) body["id"] = id
    if (!apiKey.isNullOrEmpty()) body["api_key"] = apiKey
    api("POST", "api/providers/custom-endpoints", body = body)
}

suspend fun Machine.activateEndpoint(id: String) { api("POST", "api/providers/custom-endpoints/$id/activate") }
suspend fun Machine.deleteEndpoint(id: String) { api("DELETE", "api/providers/custom-endpoints/$id") }

// Local models

suspend fun Machine.localStatus(): LocalStatus {
    val j = api("GET", "api/local-models/status")
    return LocalStatus(j["enabled"].bool ?: false, j["runtime_installed"].bool ?: false, j["server_running"].bool ?: false,
        j["active_model_id"].str, j["models"].arr.orEmpty().mapNotNull { m -> m["id"].str?.let { LocalFile(it, m["size_label"].str ?: "") } })
}

suspend fun Machine.localCatalog(): List<LocalModelRow> =
    api("GET", "api/local-models/catalog")["models"].arr.orEmpty().mapNotNull { m ->
        val id = m["id"].str ?: return@mapNotNull null
        LocalModelRow(id, m["display_name"].str ?: id, m["description"].str ?: "", m["size_label"].str ?: "",
            m["recommended"].bool ?: false, m["downloaded"].bool ?: false, m["downloaded_model_id"].str,
            m["fits"].bool ?: true, m["fit_summary"].str ?: "")
    }

/** Starts a download, or the one-step quickstart (engine + recommended model + make default). */
suspend fun Machine.startLocal(modelID: String?, quickstart: Boolean): String? {
    val j = if (quickstart) api("POST", "api/local-models/quickstart", body = if (modelID != null) mapOf("model_id" to modelID) else emptyMap())
    else api("POST", "api/local-models/download", body = mapOf("model_id" to (modelID ?: "")))
    return j["job_id"].str
}

suspend fun Machine.localJob(id: String): LocalJob {
    val j = api("GET", "api/local-models/jobs/$id")
    return LocalJob(id, j["status"].str ?: "running", j["message"].str ?: j["label"].str ?: j["phase"].str ?: "",
        j["percent"].dbl?.toInt(), j["error"].str)
}

suspend fun Machine.activateLocal(modelID: String) { api("POST", "api/local-models/activate", body = mapOf("model_id" to modelID)) }
suspend fun Machine.deleteLocal(modelID: String) { api("DELETE", "api/local-models/models/$modelID") }

// The combined list

suspend fun Machine.providerOverview(): ProviderOverview = coroutineScope {
    val catalogR = async { try { modelCatalog(includeUnconfigured = true) } catch (_: Exception) { null } }
    val keysR = async { try { apiKeyVars() } catch (_: Exception) { null } }
    val oauthR = async { try { oauthProviders() } catch (_: Exception) { null } }
    val endpointsR = async { try { customEndpoints() } catch (_: Exception) { null } }
    val localR = async { try { localStatus() } catch (_: Exception) { null } }
    val catalog = catalogR.await(); val keys = keysR.await(); val oauth = oauthR.await()
    val endpoints = endpointsR.await(); val local = localR.await()

    val bySlug = LinkedHashMap<String, ProviderEntry>()
    for (p in catalog?.providers.orEmpty()) {
        val e = bySlug[p.slug] ?: ProviderEntry(p.slug, p.name)
        bySlug[p.slug] = e.copy(models = p.models, connected = e.connected || p.authenticated)
    }
    for (k in keys.orEmpty()) {
        if (!k.isSecret) continue
        var e = bySlug[k.provider] ?: ProviderEntry(k.provider, k.providerLabel)
        e = e.copy(methods = e.methods + ProviderMethod.API_KEY, docsURL = e.docsURL ?: k.url)
        if (k.isSet) e = e.copy(connected = true, detail = k.redacted ?: e.detail)
        bySlug[k.provider] = e
    }
    for (o in oauth.orEmpty()) {
        var e = bySlug[o.id] ?: ProviderEntry(o.id, o.name)
        e = e.copy(methods = e.methods + ProviderMethod.ACCOUNT, docsURL = e.docsURL ?: o.docsURL)
        if (o.loggedIn) e = e.copy(connected = true, detail = o.account ?: "Signed in")
        bySlug[o.id] = e
    }
    ProviderOverview(bySlug.values.sortedBy { it.name.lowercase() }, keys.orEmpty(), oauth.orEmpty(), endpoints.orEmpty(), local)
}
