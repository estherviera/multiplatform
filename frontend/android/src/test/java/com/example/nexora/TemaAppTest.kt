package com.example.nexora

import com.example.nexora.data.TemaApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TemaAppTest {
    @Test
    fun sinPreferenciaOConValorDesconocidoSigueAlSistema() {
        assertEquals(TemaApp.Sistema, TemaApp.desde(null))
        assertEquals(TemaApp.Sistema, TemaApp.desde("sepia"))
    }

    @Test
    fun cadaTemaSeRecuperaDeSuClave() {
        TemaApp.entries.forEach { assertEquals(it, TemaApp.desde(it.clave)) }
    }

    @Test
    fun claroYOscuroIgnoranElSistema() {
        assertTrue(TemaApp.Sistema.esOscuro(sistemaOscuro = true))
        assertFalse(TemaApp.Sistema.esOscuro(sistemaOscuro = false))
        assertFalse(TemaApp.Claro.esOscuro(sistemaOscuro = true))
        assertTrue(TemaApp.Oscuro.esOscuro(sistemaOscuro = false))
    }
}
