package com.example.nexora.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

/** Tema elegido en Perfil. Por defecto sigue el modo claro u oscuro del sistema. */
enum class TemaApp(val clave: String, val etiqueta: String) {
    Sistema("system", "Según el sistema"),
    Claro("light", "Claro"),
    Oscuro("dark", "Oscuro");

    fun esOscuro(sistemaOscuro: Boolean) = when (this) {
        Sistema -> sistemaOscuro
        Claro -> false
        Oscuro -> true
    }

    companion object {
        /** Un valor ausente o desconocido vuelve al tema del sistema. */
        fun desde(clave: String?) = entries.firstOrNull { it.clave == clave } ?: Sistema
    }
}

// Almacén propio, separado de la sesión: es una preferencia del dispositivo, no de la cuenta.
private val Context.almacenApariencia by preferencesDataStore(name = "apariencia")

class PreferenciasApariencia(contexto: Context) {
    private val almacen = contexto.applicationContext.almacenApariencia
    private val claveTema = stringPreferencesKey("tema")

    val tema: Flow<TemaApp> = almacen.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { TemaApp.desde(it[claveTema]) }

    suspend fun guardar(tema: TemaApp) {
        almacen.edit { it[claveTema] = tema.clave }
    }
}
