package app.hermes.android.net

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.browser.customtabs.CustomTabsIntent
import app.hermes.android.MainActivity
import app.hermes.android.core.AppContext
import app.hermes.android.core.AppScope
import app.hermes.android.core.dbl
import app.hermes.android.core.get
import app.hermes.android.core.parseJson
import app.hermes.android.core.str
import app.hermes.android.core.toJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.security.SecureRandom

data class AuthTokens(
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresAt: Double? = null,
    val provider: String? = null,
) {
    val isExpiringSoon: Boolean
        get() {
            val e = expiresAt ?: return false
            return e > 0 && System.currentTimeMillis() / 1000.0 > e - 120
        }

    fun toJson(): JsonElement = toJson(mapOf("access_token" to accessToken, "refresh_token" to refreshToken,
        "expires_at" to expiresAt, "provider" to provider))

    companion object {
        fun fromJson(j: JsonElement): AuthTokens? {
            val at = j["access_token"].str
            if (at.isNullOrEmpty()) return null
            return AuthTokens(at, j["refresh_token"].str, j["expires_at"].dbl, j["provider"].str)
        }
    }
}

class SignInCancelled : Exception("Sign-in was cancelled.")

/**
 * RFC 8252 native-app sign-in against the gateway's Webapp, the flow Hermes Desktop uses
 * (`hermes_cli/dashboard_auth/routes.py`):
 *  1. Listen on `http://127.0.0.1:<port>/callback` (loopback only).
 *  2. Open `/auth/native/authorize?code_challenge=…&redirect_uri=…&state=…` in a Custom Tab.
 *  3. The gateway redirects to the loopback with `code` + `state`.
 *  4. `POST /auth/native/token {code, code_verifier}` returns bearer + refresh tokens.
 */
object NativeSignIn {
    private var pending: CompletableDeferred<String>? = null
    private var cancelJob: Job? = null

    /** Called from MainActivity.onResume: if the browser was closed without signing in, give up. */
    fun onAppResumed() {
        val p = pending ?: return
        cancelJob?.cancel()
        cancelJob = AppScope.launch {
            delay(2500)
            if (!p.isCompleted) p.completeExceptionally(SignInCancelled())
        }
    }

    suspend fun signIn(baseURL: String): AuthTokens {
        val verifier = randomURLSafe(48)
        val challenge = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = randomURLSafe(24)

        val server = withContext(Dispatchers.IO) { ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")) }
        val codeDeferred = CompletableDeferred<String>()
        pending?.completeExceptionally(SignInCancelled())
        pending = codeDeferred
        try {
            val port = server.localPort
            val redirect = "http://127.0.0.1:$port/callback"
            AppScope.launch(Dispatchers.IO) { serve(server, state, codeDeferred) }

            val authorize = Uri.parse("${baseURL.trimEnd('/')}/auth/native/authorize").buildUpon()
                .appendQueryParameter("code_challenge", challenge)
                .appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("redirect_uri", redirect)
                .appendQueryParameter("state", state)
                .build()
            val activity: Activity = AppContext.activity ?: throw Exception("Couldn't start sign-in: the app isn't in front.")
            // Stay awake while the browser is in front, so the loopback socket can answer it.
            SignInKeepAlive.start(activity)
            try {
                CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(activity, authorize)
            } catch (_: Exception) {
                activity.startActivity(Intent(Intent.ACTION_VIEW, authorize))
            }

            val code = codeDeferred.await()
            // Bring Hermes back over the browser tab.
            AppContext.activity?.let { a ->
                a.startActivity(Intent(a, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            return exchange(baseURL, "auth/native/token", mapOf("code" to code, "code_verifier" to verifier))
        } finally {
            SignInKeepAlive.stop(AppContext.app)
            cancelJob?.cancel()
            if (pending === codeDeferred) pending = null
            withContext(Dispatchers.IO) { try { server.close() } catch (_: Exception) {} }
        }
    }

    private fun serve(server: ServerSocket, expectedState: String, sink: CompletableDeferred<String>) {
        while (!server.isClosed && !sink.isCompleted) {
            val conn = try { server.accept() } catch (_: Exception) { return }
            try {
                conn.soTimeout = 5000
                val reader = conn.getInputStream().bufferedReader()
                val firstLine = reader.readLine() ?: ""
                val target = firstLine.split(" ").getOrNull(1) ?: ""
                val uri = Uri.parse("http://127.0.0.1$target")
                val code = uri.getQueryParameter("code")
                val st = uri.getQueryParameter("state")
                val ok = code != null && st == expectedState
                val html = if (ok)
                    "<html><body style='font-family:sans-serif;background:#000;color:#eee;text-align:center;padding-top:30vh'><h2>Signed in to Hermes</h2><p>You can return to the app.</p></body></html>"
                else "<html><body>Sign-in failed. Return to the app and try again.</body></html>"
                val bytes = html.toByteArray()
                val head = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                conn.getOutputStream().apply { write(head.toByteArray()); write(bytes); flush() }
                if (target.startsWith("/callback")) {
                    if (ok && code != null) sink.complete(code)
                    else sink.completeExceptionally(Exception("The sign-in response didn't match. Try again."))
                }
            } catch (_: Exception) {
            } finally {
                try { conn.close() } catch (_: Exception) {}
            }
        }
    }

    suspend fun refresh(baseURL: String, tokens: AuthTokens): AuthTokens {
        val rt = tokens.refreshToken
        if (rt.isNullOrEmpty()) throw Exception("No refresh token")
        val t = exchange(baseURL, "auth/native/refresh", mapOf("refresh_token" to rt, "provider" to (tokens.provider ?: "")))
        return if (t.refreshToken == null) t.copy(refreshToken = rt) else t
    }

    private suspend fun exchange(baseURL: String, path: String, body: Map<String, String>): AuthTokens = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("${baseURL.trimEnd('/')}/$path")
            .post(toJson(body).toString().toRequestBody("application/json".toMediaType())).build()
        Http.client.newCall(req).execute().use { resp ->
            val json = parseJson(resp.body?.string() ?: "")
            val t = json?.let { AuthTokens.fromJson(it) }
            if (!resp.isSuccessful || t == null) throw Exception(json["detail"].str ?: json["error"].str ?: "Sign-in failed.")
            t
        }
    }

    private fun randomURLSafe(bytes: Int): String {
        val b = ByteArray(bytes)
        SecureRandom().nextBytes(b)
        return b64url(b)
    }

    private fun b64url(b: ByteArray): String = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
}
