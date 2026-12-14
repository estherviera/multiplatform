package com.example.nexora.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Sesión de Supabase Auth. El token de acceso solo vive en memoria. */
internal data class SesionAuth(
    val acceso: String,
    val renovacion: String,
    val expira: Long,
    val usuarioId: String,
    val email: String,
    val nivel: String,
)

/** Resultado de un registro: con confirmación de correo, Auth no devuelve sesión. */
internal sealed interface Registro {
    data object PendienteConfirmacion : Registro
    data class Activa(val sesion: SesionAuth) : Registro
}

/** Llamadas a Supabase Auth con la clave publicable. */
internal class AuthNube(private val cliente: ClienteNube) {
    suspend fun entrar(email: String, password: String) = sesion(
        cliente.auth("/token?grant_type=password", null, cuerpo = JSONObject().put("email", email).put("password", password))
    )

    suspend fun registrar(email: String, password: String): Registro {
        val json = cliente.auth("/signup", null, cuerpo = JSONObject().put("email", email).put("password", password))
        return if (json.has("access_token")) Registro.Activa(sesion(json)) else Registro.PendienteConfirmacion
    }

    suspend fun renovar(renovacion: String) = sesion(
        cliente.auth("/token?grant_type=refresh_token", null, cuerpo = JSONObject().put("refresh_token", renovacion))
    )

    suspend fun salir(token: String, global: Boolean) {
        cliente.auth("/logout?scope=${if (global) "global" else "local"}", token)
    }

    suspend fun cambiarPassword(token: String, password: String) {
        cliente.auth("/user", token, "PUT", JSONObject().put("password", password))
    }

    suspend fun factorTotp(token: String): String? =
        cliente.auth("/user", token, "GET").objetos("factors")
            .firstOrNull { it.optString("factor_type") == "totp" && it.optString("status") == "verified" }
            ?.getString("id")

    suspend fun verificarTotp(token: String, factor: String, codigo: String): SesionAuth {
        val ruta = "/factors/${codificar(factor)}"
        val reto = cliente.auth("$ruta/challenge", token, cuerpo = JSONObject()).getString("id")
        return sesion(cliente.auth("$ruta/verify", token, cuerpo = JSONObject().put("challenge_id", reto).put("code", codigo)))
    }

    private fun sesion(json: JSONObject): SesionAuth {
        val acceso = json.getString("access_token")
        val usuario = json.getJSONObject("user")
        val ahora = System.currentTimeMillis() / 1000
        return SesionAuth(
            acceso, json.getString("refresh_token"),
            json.optLong("expires_at", ahora + json.optLong("expires_in", 3600)),
            usuario.uuid("id"), usuario.optString("email"), nivelToken(acceso),
        )
    }
}

/** Lee el claim aal del JWT sin validarlo: solo decide si la UI debe pedir el TOTP. */
internal fun nivelToken(jwt: String): String = runCatching {
    val partes = jwt.split('.')
    val carga = String(Base64.decode(partes[1], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP))
    JSONObject(carga).optString("aal", "aal1")
}.getOrDefault("aal1")

internal enum class Restauracion { SinSesion, Descartar, Renovar }

/**
 * Decide qué hacer con el token guardado. Uno de otro proyecto (se cambió de perfil sin cerrar
 * sesión) se descarta solo en el dispositivo: nunca se envía al proyecto nuevo, ni para renovarlo
 * ni para revocarlo.
 */
internal fun decidirRestauracion(proyectoGuardado: String?, proyectoActual: String, hayToken: Boolean) = when {
    !hayToken -> Restauracion.SinSesion
    proyectoGuardado != proyectoActual -> Restauracion.Descartar
    else -> Restauracion.Renovar
}

private val Context.almacenNube by preferencesDataStore(name = "sesion_nube")

/**
 * Guarda el token de renovación cifrado con una clave AES-GCM de Android Keystore, que no sale
 * del dispositivo. Si la clave no está (restauración de copia en otro equipo), la sesión se descarta.
 */
internal class AlmacenSesionNube(private val context: Context) {
    private val claveRenovacion = stringPreferencesKey("renovacion")
    private val claveProyecto = stringPreferencesKey("proyecto")
    private val alias = "nexora_sesion_nube"

    suspend fun leer(proyecto: String): String? {
        val datos = context.almacenNube.data.first()
        val cifrado = datos[claveRenovacion]
        when (decidirRestauracion(datos[claveProyecto], proyecto, cifrado != null)) {
            Restauracion.SinSesion -> return null
            Restauracion.Descartar -> { borrar(); return null }
            Restauracion.Renovar -> Unit
        }
        return try {
            val bytes = Base64.decode(requireNotNull(cifrado), Base64.NO_WRAP)
            val cifrador = Cipher.getInstance("AES/GCM/NoPadding")
            cifrador.init(Cipher.DECRYPT_MODE, clave(), GCMParameterSpec(128, bytes, 0, 12))
            String(cifrador.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
        } catch (_: GeneralSecurityException) {
            borrar()
            null
        } catch (_: IllegalArgumentException) {
            borrar()
            null
        }
    }

    suspend fun guardar(proyecto: String, renovacion: String) {
        val cifrador = Cipher.getInstance("AES/GCM/NoPadding")
        cifrador.init(Cipher.ENCRYPT_MODE, clave())
        val datos = cifrador.iv + cifrador.doFinal(renovacion.toByteArray(Charsets.UTF_8))
        context.almacenNube.edit {
            it[claveProyecto] = proyecto
            it[claveRenovacion] = Base64.encodeToString(datos, Base64.NO_WRAP)
        }
    }

    suspend fun borrar() {
        context.almacenNube.edit { it.clear() }
    }

    private fun clave(): SecretKey {
        val almacen = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (almacen.getKey(alias, null) as? SecretKey)?.let { return it }
        val generador = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generador.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generador.generateKey()
    }
}

/**
 * Sesión compartida por las pantallas remotas. Renueva el token antes de caducar, lo persiste
 * cifrado para que la app conserve la sesión al reabrirse y la descarta ante un 401.
 */
internal class SesionNube private constructor(context: Context) {
    val config = ConfigNube.desdeBuild()
    val cliente = ClienteNube(config)
    val auth = AuthNube(cliente)
    private val almacen = AlmacenSesionNube(context.applicationContext)
    private val mutex = Mutex()
    private val actual = MutableStateFlow<SesionAuth?>(null)
    private val restaurando = MutableStateFlow(true)
    val sesion: StateFlow<SesionAuth?> = actual.asStateFlow()
    val restaurandoSesion: StateFlow<Boolean> = restaurando.asStateFlow()

    suspend fun restaurar() = mutex.withLock {
        try {
            if (actual.value != null || !config.completa) return@withLock
            val renovacion = almacen.leer(config.proyecto) ?: return@withLock
            try {
                establecer(auth.renovar(renovacion))
            } catch (error: ApiNubeError) {
                if (error.status in 400..401) almacen.borrar()
            }
        } finally {
            restaurando.value = false
        }
    }

    suspend fun iniciar(sesion: SesionAuth) = mutex.withLock { establecer(sesion) }

    /** Token vigente, renovado si caduca en menos de un minuto. Null si no hay sesión. */
    suspend fun token(): String? = mutex.withLock {
        val sesion = actual.value ?: return@withLock null
        if (sesion.expira - System.currentTimeMillis() / 1000 > 60) return@withLock sesion.acceso
        try {
            establecer(auth.renovar(sesion.renovacion)).acceso
        } catch (error: ApiNubeError) {
            if (error.status in 400..401) limpiarSinBloqueo()
            throw error
        }
    }

    suspend fun cerrar(global: Boolean = false) {
        val sesion = mutex.withLock { actual.value.also { limpiarSinBloqueo() } } ?: return
        runCatching { auth.salir(sesion.acceso, global) }
    }

    /** Ktor rechazó el token (sesión revocada o cuenta suspendida). */
    suspend fun invalidar() = mutex.withLock { limpiarSinBloqueo() }

    private suspend fun establecer(sesion: SesionAuth): SesionAuth {
        actual.value = sesion
        almacen.guardar(config.proyecto, sesion.renovacion)
        return sesion
    }

    private suspend fun limpiarSinBloqueo() {
        actual.value = null
        almacen.borrar()
    }

    companion object {
        @Volatile private var instancia: SesionNube? = null
        fun get(context: Context): SesionNube = instancia ?: synchronized(this) {
            instancia ?: SesionNube(context.applicationContext).also { instancia = it }
        }
    }
}
