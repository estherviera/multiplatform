package com.example.nexora

import com.example.nexora.data.CursoFundamentosUxUi
import com.example.nexora.data.MaterialUxUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CursoFundamentosUxUiTest {
    @Test
    fun cadaActividadEnlazaSusMaterialesEnElOrdenDelCurso() {
        val lecciones = CursoFundamentosUxUi.lecciones
        assertEquals(
            listOf(
                emptyList(),
                listOf(MaterialUxUi.PlantillaFlujo, MaterialUxUi.EjemploFlujo),
                listOf(MaterialUxUi.Wireframe, MaterialUxUi.ListaRevision),
                listOf(MaterialUxUi.GuionPrueba, MaterialUxUi.PlantillaHallazgos, MaterialUxUi.ListaRevision)
            ),
            lecciones.map { leccion -> leccion.recursos.filter { it.obligatorio }.map { it.material } }
        )
        val usos = lecciones.flatMap { it.recursos }
        assertEquals(MaterialUxUi.entries.toSet(), usos.map { it.material }.toSet())
        assertTrue(usos.all { it.indicacion.isNotBlank() && it.material.contenido.isNotBlank() })
    }
}
