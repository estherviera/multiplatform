package com.example.nexora

import com.example.nexora.data.FundamentosUx
import com.example.nexora.data.Leccion
import org.junit.Assert.*
import org.junit.Test

class FundamentosUxTest {
    @Test
    fun lasCuatroLeccionesTienenMaterialPropioYTresPreguntas() {
        val materiales = (1..4).map { orden ->
            requireNotNull(FundamentosUx.material(Leccion(cursoId = 1, titulo = "UX", orden = orden)))
        }
        assertEquals(4, materiales.map { it.pdf }.toSet().size)
        materiales.forEach { material ->
            assertEquals(3, material.preguntas.size)
            assertTrue(material.preguntas.all { it.opciones.size == 3 && it.correcta in it.opciones.indices })
        }
        assertNull(FundamentosUx.material(Leccion(cursoId = 2, titulo = "Otro curso", orden = 1)))
        assertNull(FundamentosUx.material(Leccion(cursoId = 1, titulo = "Añadida manualmente", orden = 5)))
    }

    @Test
    fun apruebaSoloConDosOTresAciertosEnUnIntentoValido() {
        val material = requireNotNull(FundamentosUx.material(Leccion(cursoId = 1, titulo = "UX", orden = 1)))
        assertFalse(material.aprobado(listOf(0, 0, 0)))
        assertTrue(material.aprobado(listOf(0, 1, 0)))
        assertTrue(material.aprobado(listOf(0, 1, 2)))
        assertFalse(material.aprobado(listOf(0, 1)))
        assertFalse(material.aprobado(listOf(0, 1, 9)))
    }
}
