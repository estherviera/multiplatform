package com.nexora.backend.adapter.storage

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.application.media.MediaStorageUnavailableException
import com.nexora.backend.application.media.PrivateObjectStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.UUID

class SupabasePrivateObjectStore(
    projectUrl: URI,
    private val bucket: String,
    private val serviceKey: String,
) : PrivateObjectStore {
    init {
        require(projectUrl.host != null && projectUrl.userInfo == null && projectUrl.rawQuery == null &&
            projectUrl.rawFragment == null && projectUrl.path in listOf("", "/"))
        require(projectUrl.scheme == "https" || (projectUrl.scheme == "http" && projectUrl.host in setOf("localhost", "127.0.0.1")))
        require(bucket.matches(Regex("[a-z0-9][a-z0-9-]{0,62}")))
        require(serviceKey.startsWith("sb_secret_") || serviceKey.count { it == '.' } == 2)
    }

    private val base = projectUrl.toString().trimEnd('/') + "/storage/v1"
    private val mapper = ObjectMapper()
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build()

    override suspend fun put(id: UUID, contentType: String, bytes: ByteArray) {
        val response = send(request("/object/$bucket/$id", contentType)
            .header("x-upsert", "false")
            .POST(HttpRequest.BodyPublishers.ofByteArray(bytes)).build())
        checkSuccess(response.statusCode())
    }

    override suspend fun sign(id: UUID, ttlSeconds: Int): URI {
        val response = send(request("/object/sign/$bucket/$id", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("""{"expiresIn":$ttlSeconds}""")).build())
        checkSuccess(response.statusCode())
        val signedPath = try {
            mapper.readTree(response.body()).path("signedURL").asText()
        } catch (_: IOException) {
            throw MediaStorageUnavailableException()
        }
        val signed = runCatching { URI.create(signedPath) }.getOrNull()
        if (signed?.rawPath != "/object/sign/$bucket/$id" || signed.rawQuery?.startsWith("token=") != true ||
            signed.isAbsolute || signed.rawAuthority != null || signed.rawFragment != null
        ) throw MediaStorageUnavailableException()
        return URI.create(base + signedPath)
    }

    private fun request(path: String, contentType: String): HttpRequest.Builder =
        HttpRequest.newBuilder(URI.create(base + path))
            .timeout(Duration.ofSeconds(15))
            .header("apikey", serviceKey)
            .header("Content-Type", contentType)
            .apply { if (!serviceKey.startsWith("sb_secret_")) header("Authorization", "Bearer $serviceKey") }

    private suspend fun send(request: HttpRequest): HttpResponse<String> = withContext(Dispatchers.IO) {
        try {
            client.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (_: IOException) {
            throw MediaStorageUnavailableException()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw MediaStorageUnavailableException()
        }
    }

    private fun checkSuccess(status: Int) {
        if (status !in 200..299) throw MediaStorageUnavailableException()
    }

    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()): SupabasePrivateObjectStore? {
            val url = env["NEXORA_STORAGE_URL"]
            val key = env["NEXORA_STORAGE_SERVICE_KEY"]
            if (url == null && key == null) return null
            return SupabasePrivateObjectStore(
                URI.create(requireNotNull(url) { "NEXORA_STORAGE_URL is required" }),
                env["NEXORA_STORAGE_BUCKET"] ?: "nexora-private",
                requireNotNull(key) { "NEXORA_STORAGE_SERVICE_KEY is required" },
            )
        }
    }
}
