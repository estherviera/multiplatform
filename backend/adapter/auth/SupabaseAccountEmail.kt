package com.nexora.backend.adapter.auth

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.application.auth.AccountEmail
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SupabaseAccountEmail private constructor(
    private val issuer: String,
    private val adminKey: String,
    private val publicKey: String?,
    private val callback: String,
) : AccountEmail {
    private val mapper = ObjectMapper()
    private val timeout = Duration.ofSeconds(5)
    private val client = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build()

    override suspend fun invite(email: String) = send("/invite", email, true)
    override suspend fun notifyExisting(email: String) = send("/otp", email)
    override suspend fun recover(email: String) = send("/recover", email)

    private suspend fun send(path: String, email: String, administrative: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val redirect = URLEncoder.encode(callback, StandardCharsets.UTF_8)
        val body = if (path == "/otp") mapOf("email" to email, "create_user" to false) else mapOf("email" to email)
        val request = HttpRequest.newBuilder(URI.create("$issuer$path?redirect_to=$redirect"))
            .timeout(timeout).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
        val key = if (administrative) adminKey else publicKey
        if (key != null) {
            request.header("apikey", key)
            if (administrative && !key.startsWith("sb_secret_")) request.header("Authorization", "Bearer $key")
        }
        try {
            client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode() in 200..299
        } catch (_: IOException) {
            false
        }
    }

    companion object {
        fun fromEnv(issuer: String?, env: Map<String, String> = System.getenv()): SupabaseAccountEmail? {
            val key = env["NEXORA_AUTH_ADMIN_KEY"]?.trim()?.takeIf(String::isNotEmpty) ?: return null
            require(key.startsWith("sb_secret_") || GlobalAdminAuthConfig.isServiceRoleJwt(key)) { "Invalid NEXORA_AUTH_ADMIN_KEY" }
            val callback = URI.create(requireNotNull(env["NEXORA_ACCOUNT_CALLBACK_URL"]) { "NEXORA_ACCOUNT_CALLBACK_URL is required" })
            require(callback.isAccountUrl() && callback.path == "/auth/confirm") { "Use an HTTPS account callback at /auth/confirm" }
            require(issuer != null && URI.create(issuer).isAccountUrl()) { "Invalid Auth issuer for account email" }
            return SupabaseAccountEmail(issuer.trimEnd('/'), key, env["NEXORA_AUTH_API_KEY"], callback.toString())
        }

        private fun URI.isAccountUrl() = host != null && userInfo == null && rawQuery == null && rawFragment == null &&
            (scheme == "https" || scheme == "http" && host in setOf("localhost", "127.0.0.1"))
    }
}
