package com.example.nexora

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.nexora.data.CursoFundamentosUxUi
import com.example.nexora.data.NexoraRepository
import com.example.nexora.data.crearBaseLocal
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExamenUxUiTest {
    @Test
    fun corrigeYConservaIntentosTrasReabrirRoom() = runBlocking(Dispatchers.IO) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nombre = "examen-ux-${UUID.randomUUID()}"
        val cursoId = CursoFundamentosUxUi.id
        try {
            val db = crearBaseLocal(context, nombre)
            try {
                val repo = NexoraRepository(context, db)
                val examen = withTimeout(10_000) { checkNotNull(repo.examenPorCurso(cursoId).first { it != null }) }
                assertEquals(12, examen.preguntas.size)
                assertEquals(10, examen.examen.minimoAciertos)
                val correctas = examen.preguntas.associate { it.pregunta.id to it.pregunta.correcta }
                assertTrue(runCatching { repo.entregarExamen(cursoId, correctas) }.exceptionOrNull() is IllegalStateException)
                val lecciones = repo.leccionesPorCurso(cursoId).first()
                assertEquals(15, lecciones.size)
                lecciones.forEach { repo.completarLeccion(it.id, cursoId) }
                assertTrue(runCatching { repo.entregarExamen(cursoId, emptyMap()) }.exceptionOrNull() is IllegalArgumentException)
                assertTrue(runCatching {
                    repo.entregarExamen(cursoId, correctas + (examen.preguntas.first().pregunta.id to 999))
                }.exceptionOrNull() is IllegalArgumentException)
                assertNull(repo.ultimoIntentoExamen(cursoId).first())

                fun conErrores(cantidad: Int) = examen.preguntas.sortedBy { it.pregunta.orden }
                    .mapIndexed { index, (pregunta, opciones) ->
                        pregunta.id to if (index < cantidad) opciones.first { it.orden != pregunta.correcta }.orden else pregunta.correcta
                    }.toMap()
                repo.entregarExamen(cursoId, conErrores(3))
                assertFalse(repo.examenAprobado(cursoId).first())
                repo.entregarExamen(cursoId, conErrores(2))
                assertTrue(repo.examenAprobado(cursoId).first())
                repo.entregarExamen(cursoId, conErrores(3))
            } finally {
                db.close()
            }
            val reabierta = crearBaseLocal(context, nombre)
            try {
                val repo = NexoraRepository(context, reabierta)
                val ultimo = checkNotNull(repo.ultimoIntentoExamen(cursoId).first())
                assertEquals(9, ultimo.intento.aciertos)
                assertEquals(12, ultimo.respuestas.size)
                assertTrue(repo.examenAprobado(cursoId).first())
                assertEquals(100, repo.obtenerCurso(cursoId)?.progreso)
            } finally {
                reabierta.close()
            }
        } finally {
            context.deleteDatabase(nombre)
        }
        Unit
    }
}
