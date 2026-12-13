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
import com.example.nexora.data.NexoraDatabase
import com.example.nexora.data.NexoraRepository
import com.example.nexora.data.Recurso
import com.example.nexora.data.TITULO_MODULO_INICIAL
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
                    .addMigrations(MIGRACION_1_2, MIGRACION_2_3, MIGRACION_3_4, MIGRACION_4_5)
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
                    if (versionInicial == 4) {
                        MIGRACION_3_4.migrate(sqlite)
                        sqlite.execSQL("UPDATE modulos SET titulo = 'Fundamentos previos' WHERE cursoId = 1 AND orden = 1")
                    }
                    sqlite.version = versionInicial
                }
                abrirBase { db ->
                    assertEquals(
                        curso.copy(titulo = CursoFundamentosUxUi.titulo, descripcion = CursoFundamentosUxUi.descripcion),
                        db.cursoDao().porId(curso.id)
                    )
                    assertEquals(
                        lecciones.mapIndexed { index, leccion ->
                            leccion.copy(titulo = CursoFundamentosUxUi.lecciones[index].titulo)
                        },
                        db.leccionDao().porCurso(curso.id).first().map { it.copy(moduloId = 0) }
                    )
                    assertEquals(otroCurso, db.cursoDao().porId(otroCurso.id))
                    val moduloOtroCurso = db.formacionDao().modulos(otroCurso.id).first().single()
                    assertEquals(TITULO_MODULO_INICIAL, moduloOtroCurso.modulo.titulo)
                    assertEquals(otraLeccion.copy(moduloId = moduloOtroCurso.modulo.id), moduloOtroCurso.lecciones.single().leccion)
                    assertEquals(emptyList<Leccion>(), db.formacionDao().modulos(cursoVacio.id).first().single().lecciones)
                    val modulos = db.formacionDao().modulos(curso.id).first()
                    val formacion = modulos.flatMap { it.lecciones }
                    val titulos = demo.lecciones.map { it.modulo }.toMutableList()
                    if (versionInicial == 4) titulos[0] = "Fundamentos previos"
                    assertEquals(titulos, modulos.map { it.modulo.titulo })
                    assertEquals(demo.lecciones.map { it.explicacion }, formacion.map { it.detalle?.explicacion })
                    assertEquals(
                        demo.lecciones.map { leccion -> leccion.recursos.map { it.obligatorio } },
                        formacion.map { fila -> fila.recursos.sortedBy { it.enlace.orden }.map { it.enlace.obligatorio } }
                    )
                    val compartidoDiseno = formacion[2].recursos.single { it.recurso.titulo == "Lista de revisión de interfaz y accesibilidad" }
                    val compartidoPrueba = formacion[3].recursos.single { it.recurso.id == compartidoDiseno.recurso.id }
                    assertEquals(compartidoDiseno.recurso, compartidoPrueba.recurso)
                    val indice = db.recursoDao().porEmpresa("pixel").first()
                    assertEquals(recursoAnterior, indice.single { it.id == recursoAnterior.id })
                    assertEquals(7, indice.count { !it.contenido.isNullOrBlank() })
                    val sqlite = db.openHelper.writableDatabase
                    sqlite.execSQL("UPDATE modulos SET titulo = 'Fundamentos editados' WHERE id = ?", arrayOf(modulos[0].modulo.id))
                    sqlite.execSQL("UPDATE lecciones SET moduloId = ? WHERE id = ?", arrayOf(modulos[0].modulo.id, lecciones[1].id))
                    sqlite.execSQL("UPDATE recursos SET contenido = 'Texto editado' WHERE id = ?", arrayOf(compartidoDiseno.recurso.id))
                    val repositorio = NexoraRepository(context, db)
                    repositorio.completarLeccion(lecciones[2].id, curso.id)
                    repositorio.completarLeccion(lecciones[2].id, curso.id)
                }
                abrirBase { db ->
                    val repositorio = NexoraRepository(context, db)
                    assertEquals(75, repositorio.obtenerCurso(curso.id)?.progreso)
                    val modulos = db.formacionDao().modulos(curso.id).first()
                    val formacion = modulos.flatMap { it.lecciones }
                    assertEquals(4, formacion.size)
                    assertEquals("Fundamentos editados", modulos.first().modulo.titulo)
                    assertEquals(2, modulos.first().lecciones.size)
                    assertEquals(2, formacion.flatMap { it.recursos }.count { it.recurso.contenido == "Texto editado" })
                    val indice = db.recursoDao().porEmpresa("pixel").first()
                    assertEquals(8, indice.size)
                    assertEquals("Texto editado", indice.single { it.titulo == "Lista de revisión de interfaz y accesibilidad" }.contenido)
                    assertEquals(
                        listOf(true, true, true, false),
                        repositorio.leccionesPorCurso(curso.id).first().map { it.completada }
                    )
                }
            } finally {
                context.deleteDatabase(nombre)
            }
        }
    }
}

internal fun quitarTablasDeCatalogo(db: SupportSQLiteDatabase) {
    listOf("leccion_recursos", "leccion_detalles", "lecciones", "modulos", "recursos", "cursos", "empresas", "publicaciones")
        .forEach { tabla -> db.execSQL("DROP TABLE $tabla") }
}
