package com.example.nexora

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.nexora.data.CursoFundamentosUxUi
import com.example.nexora.data.NexoraDatabase
import com.example.nexora.data.NexoraRepository
import com.example.nexora.data.TITULO_MODULO_INICIAL
import com.example.nexora.data.Usuario
import com.example.nexora.data.Video
import com.example.nexora.data.crearBaseLocal
import com.example.nexora.data.modulosUxUi
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CatalogoRoomTest {
    @Test
    fun siembraTodosLosCursosYCreaElModuloDeUnCursoNuevo() = comprobarCatalogo(desdeVersion1 = false)

    @Test
    fun migraUsuariosYVideosDesdeVersion1SinRecrearLaBase() = comprobarCatalogo(desdeVersion1 = true)

    private fun comprobarCatalogo(desdeVersion1: Boolean) {
        runBlocking(Dispatchers.IO) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val nombre = "catalogo-${UUID.randomUUID()}"
            val usuario = Usuario(id = 12, nombre = "Prueba", email = "prueba@example.test", passwordHash = "valor-de-prueba")
            val video = Video(8, "Vídeo", "Descripción", "ruta/prueba.mp4", usuario.email, usuario.nombre, 55)

            try {
                if (desdeVersion1) {
                    val anterior = Room.databaseBuilder(context, NexoraDatabase::class.java, nombre).build()
                    try {
                        anterior.usuarioDao().insertar(usuario)
                        anterior.videoDao().insertar(video)
                        val sqlite = anterior.openHelper.writableDatabase
                        quitarTablasDeCatalogo(sqlite)
                        sqlite.version = 1
                    } finally {
                        anterior.close()
                    }
                }

                val db = crearBaseLocal(context, nombre)
                try {
                    val repo = NexoraRepository(context, db)
                    val cursos = withTimeout(10_000) { repo.todosLosCursos().first { it.size == 6 } }
                    for (curso in cursos) {
                        val modulos = db.formacionDao().modulos(curso.id).first()
                        val titulos = if (curso.id == CursoFundamentosUxUi.id) {
                            modulosUxUi
                        } else {
                            listOf(TITULO_MODULO_INICIAL)
                        }
                        assertEquals(titulos, modulos.map { it.modulo.titulo })
                        for ((modulo, lecciones) in modulos) {
                            assertTrue(lecciones.isNotEmpty())
                            assertTrue(lecciones.all { it.leccion.cursoId == curso.id && it.leccion.moduloId == modulo.id })
                        }
                    }
                    if (desdeVersion1) {
                        assertEquals(usuario, db.usuarioDao().buscarPorEmail(usuario.email))
                        assertEquals(listOf(video), repo.todosLosVideos().first())
                    }

                    val cursoNuevo = repo.crearCurso("pixel", "Curso nuevo", "Descripción", "📚").toInt()
                    val moduloNuevo = db.formacionDao().modulos(cursoNuevo).first().single()
                    assertEquals(TITULO_MODULO_INICIAL, moduloNuevo.modulo.titulo)
                    assertTrue(moduloNuevo.lecciones.isEmpty())
                    val leccionAjena = db.leccionDao().porCurso(CursoFundamentosUxUi.id).first().first()
                    assertThrows(SQLiteConstraintException::class.java) {
                        db.openHelper.writableDatabase.execSQL(
                            "UPDATE lecciones SET moduloId = ? WHERE id = ?",
                            arrayOf(moduloNuevo.modulo.id, leccionAjena.id)
                        )
                    }
                } finally {
                    db.close()
                }
            } finally {
                context.deleteDatabase(nombre)
            }
        }
    }
}
