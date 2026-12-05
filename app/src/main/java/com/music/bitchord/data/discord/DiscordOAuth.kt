package com.music.bitchord.data.discord

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.widget.Toast
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.SocketTimeoutException
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Official Discord OAuth authorization-code flow using PKCE.
 *
 * Discord credentials are handled by Discord in the browser. The redirect may
 * expose the one-time ticket to another app that claims the custom URI scheme,
 * but that app cannot exchange it without the verifier kept in encrypted app
 * storage.
 */
object DiscordOAuth {
    private const val REDIRECT_URI = "zotify://discord/oauth/callback"
    private const val AUTHORIZE_URL = "/auth/discord/authorize"
    private const val LEGACY_AUTHORIZE_URL = "/auth/discord"
    private const val BROKER_CONNECT_TIMEOUT_MS = 15_000
    private const val BROKER_READ_TIMEOUT_MS = 90_000
    private const val BROKER_EXCHANGE_TIMEOUT_MS = 45_000

    private class BrokerHttpException(val statusCode: Int) :
        IOException("Discord authorization setup failed (HTTP $statusCode)")

    /**
     * Newer brokers return JSON from /authorize. Older, already-deployed brokers
     * expose the same PKCE flow at /auth/discord and respond with a 302 directly
     * to Discord. Supporting both avoids a hard 404 after an app update when the
     * Render service has not yet rolled forward.
     */
    private fun fetchAuthorizeUrl(challenge: String): String {
        try {
            return requestJsonAuthorizeUrl(AUTHORIZE_URL, challenge)
        } catch (failure: Exception) {
            val shouldUseLegacyRoute = when (failure) {
                is BrokerHttpException -> failure.statusCode == 404 || failure.statusCode == 405
                is IOException -> true // includes a cold-start timeout; retry once via the stable route
                else -> false
            }
            if (!shouldUseLegacyRoute) throw failure
        }
        return requestRedirectAuthorizeUrl(LEGACY_AUTHORIZE_URL, challenge)
    }

    private fun authorizationRequestUri(path: String, challenge: String): Uri =
        Uri.parse(DiscordRPC.BASE_URL + path).buildUpon()
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .build()

    private fun requestJsonAuthorizeUrl(path: String, challenge: String): String {
        val connection = openAuthorizationConnection(path, challenge)
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw BrokerHttpException(code)
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val authorizeUrl = JSONObject(body).optString("authorize_url")
            return validateDiscordAuthorizeUrl(authorizeUrl)
        } finally {
            connection.disconnect()
        }
    }

    private fun requestRedirectAuthorizeUrl(path: String, challenge: String): String {
        val connection = openAuthorizationConnection(path, challenge)
        try {
            val code = connection.responseCode
            val location = connection.getHeaderField("Location")
            if (code in 300..399 && !location.isNullOrBlank()) {
                return validateDiscordAuthorizeUrl(location)
            }
            throw BrokerHttpException(code)
        } finally {
            connection.disconnect()
        }
    }

    private fun openAuthorizationConnection(path: String, challenge: String): HttpURLConnection {
        return (URL(authorizationRequestUri(path, challenge).toString()).openConnection() as HttpURLConnection).apply {
            // Do not follow the broker's redirect here. Hand the Discord URL to
            // Android so the user sees Discord, never an intermediate web page.
            instanceFollowRedirects = false
            connectTimeout = BROKER_CONNECT_TIMEOUT_MS
            readTimeout = BROKER_READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
        }
    }

    private fun validateDiscordAuthorizeUrl(value: String): String {
        val parsed = runCatching { URI(value) }.getOrNull()
            ?: error("Discord returned an invalid authorization URL")
        require(
            parsed.scheme.equals("https", ignoreCase = true) &&
                parsed.host.equals("discord.com", ignoreCase = true) &&
                parsed.rawUserInfo == null &&
                (parsed.port == -1 || parsed.port == 443) &&
                parsed.path == "/oauth2/authorize"
        ) { "Discord returned an invalid authorization URL" }
        return parsed.toASCIIString()
    }

    fun start(context: Context) {
        val random = ByteArray(32).also(SecureRandom()::nextBytes)
        val verifier = base64Url(random)
        val challenge = base64Url(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        )
        AppSettings.setPendingDiscordOAuthVerifier(verifier)

        CoroutineScope(Dispatchers.Main).launch {
            try {
                val authorizeUrl = withContext(Dispatchers.IO) {
                    fetchAuthorizeUrl(challenge)
                }
                // Open Discord itself, not a Render-hosted redirect page.
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(authorizeUrl)))
            } catch (failure: Exception) {
                AppSettings.setPendingDiscordOAuthVerifier(null)
                Toast.makeText(
                    context,
                    failure.message?.take(120) ?: "Couldn't open Discord authorization",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    fun consumeCallback(context: Context, intent: Intent?, scope: CoroutineScope) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val callback = intent.data ?: return
        if (callback.scheme != "zotify" || callback.host != "discord") return

        // A bare public install link bounces here first. Generate PKCE locally,
        // store the verifier encrypted, then begin the ordinary OAuth request.
        if (callback.path == "/oauth/start") {
            start(context)
            return
        }
        if (callback.path != "/oauth/callback") return

        val error = callback.getQueryParameter("error")
        if (!error.isNullOrBlank()) {
            AppSettings.setPendingDiscordOAuthVerifier(null)
            Toast.makeText(context, "Discord authorization was cancelled", Toast.LENGTH_LONG).show()
            return
        }

        val ticket = callback.getQueryParameter("ticket")
        if (ticket.isNullOrBlank()) {
            AppSettings.setPendingDiscordOAuthVerifier(null)
            Toast.makeText(context, "Discord authorization returned no ticket", Toast.LENGTH_LONG).show()
            return
        }
        val verifier = AppSettings.takePendingDiscordOAuthVerifier()
        if (verifier.isNullOrBlank()) {
            Toast.makeText(context, "Discord authorization expired. Please connect again.", Toast.LENGTH_LONG).show()
            return
        }

        scope.launch(Dispatchers.IO) {
            try {
                val payload = JSONObject()
                    .put("ticket", ticket)
                    .put("code_verifier", verifier)
                val connection = (URL(DiscordRPC.BASE_URL + "/auth/discord/exchange")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = BROKER_CONNECT_TIMEOUT_MS
                    readTimeout = BROKER_EXCHANGE_TIMEOUT_MS
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }

                val responseBody: String
                try {
                    connection.outputStream.use {
                        it.write(payload.toString().toByteArray(Charsets.UTF_8))
                    }
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    responseBody = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    if (code !in 200..299) {
                        error("Discord authorization failed (HTTP $code)")
                    }
                } finally {
                    connection.disconnect()
                }

                val result = JSONObject(responseBody)
                val user = result.getJSONObject("user")
                val session = result.getString("access_token")
                val refreshToken = result.optString("refresh_token")
                val expiresIn = result.optLong("expires_in", 0L)
                if (session.isBlank()) error("The Discord access token was empty")
                if (refreshToken.isBlank()) error("Discord did not return a refresh token")
                val avatarHash = user.optString("avatar").takeIf { it.isNotBlank() }
                val avatarUrl = avatarHash?.let { hash ->
                    val extension = if (hash.startsWith("a_")) "gif" else "png"
                    "https://cdn.discordapp.com/avatars/${user.getString("id")}/$hash.$extension?size=128"
                }

                withContext(Dispatchers.Main) {
                    AppSettings.setDiscordOAuthTokens(session, refreshToken, expiresIn)
                    AppSettings.setDiscordAccount(
                        user.optString("username"),
                        user.optString("global_name").ifBlank {
                            user.optString("username")
                        },
                        avatarUrl,
                    )
                    Toast.makeText(context, "Discord connected", Toast.LENGTH_SHORT).show()
                }
            } catch (failure: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        context,
                        failure.message?.take(120) ?: "Discord authorization failed",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    private fun base64Url(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
}
