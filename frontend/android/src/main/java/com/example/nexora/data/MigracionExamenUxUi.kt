package com.example.nexora.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal val MIGRACION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE recursos ADD COLUMN url TEXT")
        db.execSQL("""
            CREATE TABLE examenes (
                cursoId INTEGER NOT NULL PRIMARY KEY, minimoAciertos INTEGER NOT NULL,
                FOREIGN KEY(cursoId) REFERENCES cursos(id)
            )
        """)
        db.execSQL("""
            CREATE TABLE preguntas_examen (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, cursoId INTEGER NOT NULL,
                orden INTEGER NOT NULL, enunciado TEXT NOT NULL, correcta INTEGER NOT NULL,
                explicacion TEXT NOT NULL, FOREIGN KEY(cursoId) REFERENCES examenes(cursoId)
            )
        """)
        db.execSQL("CREATE UNIQUE INDEX index_preguntas_examen_cursoId_orden ON preguntas_examen(cursoId, orden)")
        db.execSQL("""
            CREATE TABLE opciones_examen (
                preguntaId INTEGER NOT NULL, orden INTEGER NOT NULL, texto TEXT NOT NULL,
                PRIMARY KEY(preguntaId, orden), FOREIGN KEY(preguntaId) REFERENCES preguntas_examen(id)
            )
        """)
        db.execSQL("""
            CREATE TABLE intentos_examen (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, cursoId INTEGER NOT NULL,
                aciertos INTEGER NOT NULL, total INTEGER NOT NULL, aprobado INTEGER NOT NULL,
                entregadoEn INTEGER NOT NULL, FOREIGN KEY(cursoId) REFERENCES examenes(cursoId)
            )
        """)
        db.execSQL("CREATE INDEX index_intentos_examen_cursoId ON intentos_examen(cursoId)")
        db.execSQL("""
            CREATE TABLE respuestas_examen (
                intentoId INTEGER NOT NULL, preguntaId INTEGER NOT NULL, opcion INTEGER NOT NULL,
                PRIMARY KEY(intentoId, preguntaId),
                FOREIGN KEY(intentoId) REFERENCES intentos_examen(id) ON DELETE CASCADE,
                FOREIGN KEY(preguntaId, opcion) REFERENCES opciones_examen(preguntaId, orden)
            )
        """)
        db.execSQL("CREATE INDEX index_respuestas_examen_preguntaId_opcion ON respuestas_examen(preguntaId, opcion)")
        ampliarCursoUxUi(db)
    }
}

// Se ejecuta dentro de la transacción de actualización o de la carga inicial.
internal fun ampliarCursoUxUi(db: SupportSQLiteDatabase) {
    val demo = CursoFundamentosUxUi
    val cursoId = db.entero(
        "SELECT id FROM cursos WHERE id = ? AND empresaId = ? AND titulo = ?", demo.id, demo.empresaId, demo.titulo
    ) ?: return
    if (db.entero("SELECT cursoId FROM examenes WHERE cursoId = ?", cursoId) != null) return

    val anteriores = demo.lecciones.mapIndexed { index, original ->
        db.entero(
            "SELECT id FROM lecciones WHERE cursoId = ? AND orden = ? AND titulo = ? ORDER BY id LIMIT 1",
            cursoId, index + 1, original.titulo
        )
    }
    val modulos = modulosUxUi.mapIndexed { index, titulo ->
        val orden = index + 1
        db.execSQL("INSERT OR IGNORE INTO modulos(cursoId, titulo, orden) VALUES (?, ?, ?)", arrayOf<Any>(cursoId, titulo, orden))
        db.execSQL("UPDATE modulos SET titulo = ? WHERE cursoId = ? AND orden = ?", arrayOf<Any>(titulo, cursoId, orden))
        checkNotNull(db.entero("SELECT id FROM modulos WHERE cursoId = ? AND orden = ?", cursoId, orden))
    }
    val idPorMaterial = mutableMapOf<MaterialUx, Int>()
    unidadesUxUi.forEachIndexed { index, unidad ->
        val moduloId = modulos[index / 3]
        val orden = index + 1
        val idAnterior = unidad.leccionPrevia?.let { anteriores[it - 1] }
        val leccionId = if (idAnterior != null) {
            db.execSQL(
                "UPDATE lecciones SET moduloId = ?, titulo = ?, orden = ? WHERE id = ?",
                arrayOf<Any>(moduloId, unidad.titulo, orden, idAnterior)
            )
            idAnterior
        } else {
            db.insertar(
                "INSERT INTO lecciones(cursoId, moduloId, titulo, orden, completada) VALUES (?, ?, ?, ?, 0)",
                cursoId, moduloId, unidad.titulo, orden
            )
        }
        db.execSQL(
            """INSERT OR REPLACE INTO leccion_detalles(leccionId, objetivo, explicacion, ejemplo, actividad, resultado)
               VALUES (?, ?, ?, ?, ?, ?)""",
            arrayOf<Any>(leccionId, unidad.objetivo, unidad.explicacion, unidad.ejemplo, unidad.actividad, unidad.resultado)
        )
        var posicion = checkNotNull(db.entero("SELECT COALESCE(MAX(orden), 0) FROM leccion_recursos WHERE leccionId = ?", leccionId))
        unidad.materiales.forEach { material ->
            val recursoId = idPorMaterial.getOrPut(material) {
                db.insertar(
                    "INSERT INTO recursos(empresaId, titulo, tipo, tamano, contenido, url) VALUES (?, ?, 'TEXTO', ?, ?, ?)",
                    demo.empresaId, material.titulo, "${material.texto.toByteArray().size} B", material.texto, material.url
                )
            }
            posicion++
            db.execSQL(
                "INSERT INTO leccion_recursos(leccionId, recursoId, orden, indicacion, obligatorio) VALUES (?, ?, ?, ?, ?)",
                arrayOf<Any>(leccionId, recursoId, posicion,
                    if (material.url == null) "Utiliza esta plantilla en la actividad." else "Consulta esta guía para aplicar el método de la lección.",
                    if (material.url == null) 1 else 0)
            )
        }
    }
    db.execSQL(
        """
        UPDATE cursos SET descripcion = ?, progreso = (
            SELECT SUM(completada) * 100 / COUNT(*) FROM lecciones WHERE cursoId = cursos.id
        ) WHERE id = ?
        """.trimIndent(),
        arrayOf<Any>(
            "Curso práctico en español. Investiga, diseña y prueba el recorrido para descubrir y unirse a una comunidad. Incluye proyecto y examen final.",
            cursoId
        )
    )
    db.execSQL("INSERT INTO examenes(cursoId, minimoAciertos) VALUES (?, ?)", arrayOf(cursoId, ACIERTOS_PARA_APROBAR_UX))
    preguntasUxUi.forEachIndexed { index, pregunta ->
        val preguntaId = db.insertar(
            "INSERT INTO preguntas_examen(cursoId, orden, enunciado, correcta, explicacion) VALUES (?, ?, ?, ?, ?)",
            cursoId, index + 1, pregunta.enunciado, pregunta.correcta, pregunta.explicacion
        )
        pregunta.opciones.forEachIndexed { opcion, texto ->
            db.execSQL("INSERT INTO opciones_examen(preguntaId, orden, texto) VALUES (?, ?, ?)", arrayOf<Any>(preguntaId, opcion, texto))
        }
    }
}

private fun SupportSQLiteDatabase.entero(sql: String, vararg args: Any): Int? =
    query(sql, args).use { if (it.moveToFirst()) it.getInt(0) else null }

private fun SupportSQLiteDatabase.insertar(sql: String, vararg args: Any?): Int {
    execSQL(sql, args)
    return checkNotNull(entero("SELECT last_insert_rowid()"))
}
