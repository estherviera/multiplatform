package com.example.nexora.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

// Patrón Singleton: una sola instancia de la base de datos en toda la app
@Database(
    entities = [
        Usuario::class,
        Video::class,
        Empresa::class,
        Curso::class,
        Leccion::class,
        Recurso::class,
        Publicacion::class,
        Modulo::class,
        DetalleLeccion::class,
        EnlaceRecurso::class,
        Examen::class,
        PreguntaExamen::class,
        OpcionExamen::class,
        IntentoExamen::class,
        RespuestaExamen::class
    ],
    version = 6,
    exportSchema = false
)
abstract class NexoraDatabase : RoomDatabase() {

    abstract fun usuarioDao(): UsuarioDao
    abstract fun videoDao(): VideoDao
    abstract fun empresaDao(): EmpresaDao
    abstract fun cursoDao(): CursoDao
    abstract fun leccionDao(): LeccionDao
    abstract fun recursoDao(): RecursoDao
    abstract fun publicacionDao(): PublicacionDao
    internal abstract fun formacionDao(): FormacionDao
    internal abstract fun examenDao(): ExamenDao

    companion object {
        @Volatile
        private var INSTANCE: NexoraDatabase? = null

        fun getInstance(context: Context): NexoraDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: crearBaseLocal(context, "nexora_database").also { INSTANCE = it }
            }
        }
    }
}

// Actualiza la ficha de demostración sin sustituir sus filas ni reiniciar el progreso.
internal val MIGRACION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        val curso = CursoFundamentosUxUi
        curso.lecciones.forEachIndexed { index, leccion ->
            db.execSQL(
                """
                UPDATE lecciones SET titulo = ?
                WHERE cursoId = ? AND orden = ? AND EXISTS (
                    SELECT 1 FROM cursos WHERE id = lecciones.cursoId AND empresaId = ? AND titulo = ?
                )
                """.trimIndent(),
                arrayOf<Any>(leccion.titulo, curso.id, index + 1, curso.empresaId, curso.tituloAnterior)
            )
        }
        db.execSQL(
            "UPDATE cursos SET titulo = ?, descripcion = ? WHERE id = ? AND empresaId = ? AND titulo = ?",
            arrayOf<Any>(curso.titulo, curso.descripcion, curso.id, curso.empresaId, curso.tituloAnterior)
        )
    }
}

internal fun crearBaseLocal(context: Context, nombre: String): NexoraDatabase {
    lateinit var instancia: NexoraDatabase
    instancia = Room.databaseBuilder(context.applicationContext, NexoraDatabase::class.java, nombre)
        .addMigrations(MIGRACION_1_2, MIGRACION_2_3, MIGRACION_3_4, MIGRACION_4_5, MIGRACION_5_6)
        .addCallback(object : RoomDatabase.Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                if (!catalogoVacio(db)) return
                CoroutineScope(Dispatchers.IO).launch {
                    instancia.withTransaction {
                        if (catalogoVacio(instancia.openHelper.writableDatabase)) prepoblar(instancia)
                    }
                }
            }
        })
        .build()
    return instancia
}

private fun catalogoVacio(db: SupportSQLiteDatabase): Boolean =
    db.query("SELECT NOT EXISTS (SELECT 1 FROM empresas) AND NOT EXISTS (SELECT 1 FROM cursos)")
        .use { it.moveToFirst() && it.getInt(0) == 1 }

// Datos de demostración — los mismos del prototipo HTML
private suspend fun prepoblar(db: NexoraDatabase) {
    val fundamentos = CursoFundamentosUxUi
    // === EMPRESAS ===
    db.empresaDao().insertar(
        listOf(
            Empresa("pixel", "Pixel Academy", "Diseño y creatividad",
                "Aprende diseño gráfico, UX/UI y creación de contenido digital.",
                "✳", "6854EF,B08EFF", 1240),
            Empresa("code", "CodeLab Studio", "Tecnología",
                "Cursos prácticos de programación, desarrollo web e inteligencia artificial.",
                "⌘", "1E9D9F,5AD8BC", 870),
            Empresa("growth", "Growth Business", "Negocios y marketing",
                "Estrategias para emprender, hacer crecer tu marca y vender más.",
                "↗", "F09B62,EF626D", 560)
        )
    )

    // === CURSOS ===
    val cursos = listOf(
            Curso(fundamentos.id, fundamentos.empresaId, fundamentos.titulo,
                fundamentos.descripcion, "🎨", "B9A7FF,6E65D6"),
            Curso(2, "pixel", "Diseño visual para marcas",
                "Colores, tipografía y lenguaje visual.", "✏️", "FFA78B,FFCDAD", 25),
            Curso(3, "code", "Desarrollo web desde cero",
                "HTML, CSS y JavaScript con proyectos reales.", "💻", "51C8C3,216C8C", 75),
            Curso(4, "code", "Introducción a la IA",
                "Conceptos, herramientas y casos de uso.", "🤖", "3477B4,75BDFF", 0),
            Curso(5, "growth", "Marketing digital estratégico",
                "Campañas, audiencias y análisis de resultados.", "📈", "FFB46F,E86F62", 35),
            Curso(6, "growth", "Emprender paso a paso",
                "De la idea al primer cliente.", "🚀", "ED6D91,A94C9F", 0)
    )
    db.cursoDao().insertar(cursos)

    val formacion = db.formacionDao()
    val modulosIniciales = cursos.filter { it.id != fundamentos.id }.associate { curso ->
        curso.id to formacion.insertarModulo(Modulo(cursoId = curso.id, titulo = TITULO_MODULO_INICIAL, orden = 1)).toInt()
    }
    val leccionesUxUi = fundamentos.lecciones.mapIndexed { index, leccion ->
        val orden = index + 1
        val moduloId = formacion.insertarModulo(
            Modulo(cursoId = fundamentos.id, titulo = leccion.modulo, orden = orden)
        ).toInt()
        Leccion(cursoId = fundamentos.id, moduloId = moduloId, titulo = leccion.titulo, orden = orden)
    }
    fun leccionDemo(cursoId: Int, titulo: String, orden: Int, completada: Boolean = false) =
        Leccion(cursoId = cursoId, moduloId = modulosIniciales.getValue(cursoId), titulo = titulo, orden = orden, completada = completada)

    // === LECCIONES ===
    db.leccionDao().insertar(
        leccionesUxUi + listOf(
            // Curso 2 - Diseño visual
            leccionDemo(2, "Principios visuales", 1, completada = true),
            leccionDemo(2, "Paletas y tipografía", 2),
            leccionDemo(2, "Aplicaciones de marca", 3),
            // Curso 3 - Desarrollo web
            leccionDemo(3, "HTML básico", 1, completada = true),
            leccionDemo(3, "CSS moderno", 2, completada = true),
            leccionDemo(3, "JavaScript práctico", 3, completada = true),
            leccionDemo(3, "Proyecto final", 4),
            // Curso 4 - IA
            leccionDemo(4, "Qué es la inteligencia artificial", 1),
            leccionDemo(4, "Modelos de lenguaje", 2),
            leccionDemo(4, "Aplicaciones prácticas", 3),
            // Curso 5 - Marketing
            leccionDemo(5, "Estrategia digital", 1, completada = true),
            leccionDemo(5, "Redes sociales", 2),
            leccionDemo(5, "Métricas y campañas", 3),
            // Curso 6 - Emprender
            leccionDemo(6, "Validar una idea", 1),
            leccionDemo(6, "Modelo de negocio", 2),
            leccionDemo(6, "Lanzamiento", 3)
        )
    )

    // === RECURSOS ===
    db.recursoDao().insertar(
        listOf(
            Recurso(empresaId = "pixel", titulo = "Guía práctica de diseño UX", tipo = "PDF", tamano = "2,4 MB"),
            Recurso(empresaId = "pixel", titulo = "Plantilla de investigación", tipo = "PDF", tamano = "1,1 MB"),
            Recurso(empresaId = "code", titulo = "Ejercicios de JavaScript", tipo = "PDF", tamano = "1,7 MB"),
            Recurso(empresaId = "code", titulo = "Código de ejemplo", tipo = "ZIP", tamano = "3,2 MB"),
            Recurso(empresaId = "growth", titulo = "Checklist de marketing", tipo = "PDF", tamano = "860 KB"),
            Recurso(empresaId = "growth", titulo = "Plantilla de plan de negocio", tipo = "PDF", tamano = "1,5 MB")
        )
    )

    // === PUBLICACIONES ===
    db.publicacionDao().insertar(
        listOf(
            Publicacion(empresaId = "pixel", autor = "Lucía · Administradora",
                titulo = "¡Bienvenidos a Pixel Academy!",
                texto = "Comparte tus proyectos, haz preguntas y aprende con nuestra comunidad.",
                likes = 24),
            Publicacion(empresaId = "code", autor = "Daniel · Profesor",
                titulo = "Reto de programación de la semana",
                texto = "Os proponemos crear una pequeña página web responsive. ¡Compartid vuestros resultados!",
                likes = 18),
            Publicacion(empresaId = "growth", autor = "Sofía · Administradora",
                titulo = "Nuevo recurso disponible",
                texto = "Ya podéis consultar nuestra guía para planificar una campaña de marketing digital.",
                likes = 12)
        )
    )
    val sqlite = db.openHelper.writableDatabase
    insertarContenidoUxUi(sqlite)
    ampliarCursoUxUi(sqlite)
}
