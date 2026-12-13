package com.example.nexora

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.nexora.data.Curso
import com.example.nexora.data.CursoFundamentosUxUi
import com.example.nexora.data.Leccion
import com.example.nexora.data.MIGRACION_1_2
import com.example.nexora.data.MIGRACION_2_3
import com.example.nexora.data.MIGRACION_3_4
import com.example.nexora.data.MIGRACION_4_5
import com.example.nexora.data.MIGRACION_5_6
import com.example.nexora.data.NexoraDatabase
import com.example.nexora.data.NexoraRepository
import com.example.nexora.data.Recurso
import com.example.nexora.data.TITULO_MODULO_INICIAL
import com.example.nexora.data.MaterialUx
import com.example.nexora.data.modulosUxUi
import com.example.nexora.data.unidadesUxUi
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CursoFundamentosUxUiMigrationTest {
    @Test
    fun migraDesdeVersion2() = comprobarMigracion(2)

    @Test
    fun migraDesdeVersion3() = comprobarMigracion(3)

    @Test
    fun migraDesdeVersion4() = comprobarMigracion(4)

    @Test
    fun migraDesdeVersion5() = comprobarMigracion(5)

    private fun comprobarMigracion(versionInicial: Int) {
        runBlocking(Dispatchers.IO) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val nombre = "migracion-ux-ui-${UUID.randomUUID()}"
            val demo = CursoFundamentosUxUi
            val tituloInicial = if (versionInicial == 2) demo.tituloAnterior else demo.titulo
            val descripcionInicial = if (versionInicial == 2) "Demo" else demo.descripcion
            val curso = Curso(1, "pixel", tituloInicial, descripcionInicial, "🎨", "B9A7FF,6E65D6", 50)
            val otroCurso = curso.copy(id = 2, titulo = "Diseño visual para marcas", progreso = 25)
            val lecciones = (1..4).map { orden ->
                val titulo = if (versionInicial == 2) "Lección anterior $orden" else demo.lecciones[orden - 1].titulo
                Leccion(id = orden + 40, cursoId = 1, moduloId = 0, titulo = titulo, orden = orden, completada = orden < 3)
            }
            val otraLeccion = Leccion(id = 50, cursoId = 2, moduloId = 0, titulo = "Principios visuales", orden = 1)
            val cursoVacio = curso.copy(id = 3, titulo = "Curso sin lecciones", progreso = 0)
            val recursoAnterior = Recurso(21, "pixel", "Material anterior", "PDF", "1 KB")

            suspend fun abrirBase(action: suspend (NexoraDatabase) -> Unit) {
                val db = Room.databaseBuilder(context, NexoraDatabase::class.java, nombre)
                    .addMigrations(MIGRACION_1_2, MIGRACION_2_3, MIGRACION_3_4, MIGRACION_4_5, MIGRACION_5_6)
                    .build()
                try {
                    action(db)
                } finally {
                    db.close()
                }
            }

            try {
                abrirBase { db ->
                    val sqlite = db.openHelper.writableDatabase
                    quitarTablasDeCatalogo(sqlite)
                    MIGRACION_1_2.migrate(sqlite)
                    db.cursoDao().insertar(listOf(curso, otroCurso, cursoVacio))
                    (lecciones + otraLeccion).forEach {
                        sqlite.execSQL(
                            "INSERT INTO lecciones(id, cursoId, titulo, orden, completada) VALUES (?, ?, ?, ?, ?)",
                            arrayOf<Any>(it.id, it.cursoId, it.titulo, it.orden, if (it.completada) 1 else 0)
                        )
                    }
                    sqlite.execSQL(
                        "INSERT INTO recursos(id, empresaId, titulo, tipo, tamano) VALUES (?, ?, ?, ?, ?)",
                        arrayOf<Any>(recursoAnterior.id, recursoAnterior.empresaId, recursoAnterior.titulo, recursoAnterior.tipo, recursoAnterior.tamano)
                    )
                    if (versionInicial >= 4) {
                        MIGRACION_3_4.migrate(sqlite)
                        if (versionInicial == 5) MIGRACION_4_5.migrate(sqlite)
                    }
                    sqlite.version = versionInicial
                }
                abrirBase { db ->
                    val cursoMigrado = checkNotNull(db.cursoDao().porId(curso.id))
                    assertEquals(CursoFundamentosUxUi.titulo, cursoMigrado.titulo)
                    assertEquals(2 * 100 / unidadesUxUi.size, cursoMigrado.progreso)
                    val leccionesMigradas = db.leccionDao().porCurso(curso.id).first()
                    assertEquals(unidadesUxUi.map { it.titulo }, leccionesMigradas.map { it.titulo })
                    unidadesUxUi.forEachIndexed { index, unidad ->
                        val previo = unidad.leccionPrevia?.let { lecciones[it - 1] }
                        if (previo != null) {
                            assertEquals(previo.id, leccionesMigradas[index].id)
                            assertEquals(previo.completada, leccionesMigradas[index].completada)
                        }
                    }
                    assertEquals(otroCurso, db.cursoDao().porId(otroCurso.id))
                    val moduloOtroCurso = db.formacionDao().modulos(otroCurso.id).first().single()
                    assertEquals(TITULO_MODULO_INICIAL, moduloOtroCurso.modulo.titulo)
                    assertEquals(otraLeccion.copy(moduloId = moduloOtroCurso.modulo.id), moduloOtroCurso.lecciones.single().leccion)
                    assertEquals(emptyList<Leccion>(), db.formacionDao().modulos(cursoVacio.id).first().single().lecciones)
                    val modulos = db.formacionDao().modulos(curso.id).first()
                    val formacion = modulos.flatMap { it.lecciones }.sortedBy { it.leccion.orden }
                    assertEquals(modulosUxUi, modulos.map { it.modulo.titulo })
                    assertEquals(unidadesUxUi.map { it.explicacion }, formacion.map { it.detalle?.explicacion })
                    val compartidoDiseno = formacion.single { it.leccion.id == lecciones[2].id }
                        .recursos.single { it.recurso.titulo == "Lista de revisión de interfaz y accesibilidad" }
                    val compartidoPrueba = formacion.single { it.leccion.id == lecciones[3].id }
                        .recursos.single { it.recurso.id == compartidoDiseno.recurso.id }
                    assertEquals(compartidoDiseno.recurso, compartidoPrueba.recurso)
                    val indice = db.recursoDao().porEmpresa("pixel").first()
                    assertEquals(recursoAnterior, indice.single { it.id == recursoAnterior.id })
                    assertEquals(7 + MaterialUx.entries.size, indice.count { !it.contenido.isNullOrBlank() })
                    assertTrue(indice.any { it.url == MaterialUx.Wcag.url })
                    val sqlite = db.openHelper.writableDatabase
                    sqlite.execSQL("UPDATE modulos SET titulo = 'Fundamentos editados' WHERE id = ?", arrayOf(modulos[0].modulo.id))
                    sqlite.execSQL("UPDATE recursos SET contenido = 'Texto editado' WHERE id = ?", arrayOf(compartidoDiseno.recurso.id))
                    val repositorio = NexoraRepository(context, db)
                    repositorio.completarLeccion(lecciones[2].id, curso.id)
                    repositorio.completarLeccion(lecciones[2].id, curso.id)
                }
                abrirBase { db ->
                    val repositorio = NexoraRepository(context, db)
                    assertEquals(3 * 100 / unidadesUxUi.size, repositorio.obtenerCurso(curso.id)?.progreso)
                    val modulos = db.formacionDao().modulos(curso.id).first()
                    val formacion = modulos.flatMap { it.lecciones }
                    assertEquals(15, formacion.size)
                    assertEquals("Fundamentos editados", modulos.first().modulo.titulo)
                    assertEquals(3, modulos.first().lecciones.size)
                    assertEquals(2, formacion.flatMap { it.recursos }.count { it.recurso.contenido == "Texto editado" })
                    val indice = db.recursoDao().porEmpresa("pixel").first()
                    assertEquals(8 + MaterialUx.entries.size, indice.size)
                    assertEquals("Texto editado", indice.single { it.titulo == "Lista de revisión de interfaz y accesibilidad" }.contenido)
                    assertEquals(
                        setOf(lecciones[0].id, lecciones[1].id, lecciones[2].id),
                        repositorio.leccionesPorCurso(curso.id).first().filter { it.completada }.map { it.id }.toSet()
                    )
                }
            } finally {
                context.deleteDatabase(nombre)
            }
        }
    }
}

internal fun quitarTablasDeCatalogo(db: SupportSQLiteDatabase) {
    listOf("respuestas_examen", "intentos_examen", "opciones_examen", "preguntas_examen", "examenes",
        "leccion_recursos", "leccion_detalles", "lecciones", "modulos", "recursos", "cursos", "empresas", "publicaciones")
        .forEach { tabla -> db.execSQL("DROP TABLE $tabla") }
}
