package com.example.nexora.data

import com.example.nexora.BuildConfig
import java.net.URI

/**
 * Destinos de Ktor y Supabase Auth. En compilaciones de distribución exige HTTPS; en depuración
 * admite además HTTP hacia el ordenador anfitrión (10.0.2.2, 127.0.0.1 o localhost). La red de depuración se limita en src/debug/res/xml/network_security_config.xml.
 */
internal data class ConfigNube(
    val api: String,
    val auth: String,
    val clave: String,
    val depuracion: Boolean,
) {
    val completa: Boolean
        get() = urlServicio(api, depuracion) && urlServicio(auth, depuracion) && clavePublicable(clave)

    /** Referencia del proyecto Supabase si la URL de Auth es la alojada; si no, el host de Auth. */
    val proyecto: String
        get() = proyectoSupabase(auth) ?: runCatching { URI(auth).authority }.getOrNull().orEmpty()

    companion object {
        fun desdeBuild() = ConfigNube(
            BuildConfig.NEXORA_APIURL.trimEnd('/'),
            BuildConfig.NEXORA_AUTHURL.trimEnd('/'),
            BuildConfig.NEXORA_PUBLISHABLEKEY,
            BuildConfig.DEBUG,
        )
    }
}

private val hostsLocales = setOf("10.0.2.2", "127.0.0.1", "localhost")

internal fun urlServicio(value: String, permitirLocal: Boolean): Boolean = runCatching {
    val uri = URI(value)
    val host = uri.host?.lowercase() ?: return false
    val esquemaValido = uri.scheme == "https" || (permitirLocal && uri.scheme == "http" && host in hostsLocales)
    esquemaValido && uri.userInfo == null && uri.rawQuery == null && uri.rawFragment == null
}.getOrDefault(false)

internal fun clavePublicable(value: String) = Regex("sb_publishable_[A-Za-z0-9_-]+").matches(value)

internal fun proyectoSupabase(authUrl: String): String? = runCatching {
    Regex("([a-z0-9]{20})\\.supabase\\.co").matchEntire(URI(authUrl).host.lowercase())?.groupValues?.get(1)
}.getOrNull()

internal fun https(value: String): Boolean = runCatching {
    val uri = URI(value)
    uri.scheme == "https" && uri.host != null && uri.userInfo == null &&
        uri.rawQuery == null && uri.rawFragment == null
}.getOrDefault(false)
