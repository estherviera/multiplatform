package com.example.nexora.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal val MIGRACION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE recursos ADD COLUMN contenido TEXT")
        db.execSQL("""
            CREATE TABLE modulos (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, cursoId INTEGER NOT NULL,
                titulo TEXT NOT NULL, orden INTEGER NOT NULL,
                FOREIGN KEY(cursoId) REFERENCES cursos(id)
            )
        """)
        db.execSQL("CREATE UNIQUE INDEX index_modulos_cursoId_orden ON modulos(cursoId, orden)")
        db.execSQL("""
            CREATE TABLE leccion_detalles (
                leccionId INTEGER NOT NULL PRIMARY KEY, moduloId INTEGER,
                objetivo TEXT NOT NULL, explicacion TEXT NOT NULL, ejemplo TEXT NOT NULL,
                actividad TEXT NOT NULL, resultado TEXT NOT NULL,
                FOREIGN KEY(leccionId) REFERENCES lecciones(id) ON DELETE CASCADE,
                FOREIGN KEY(moduloId) REFERENCES modulos(id)
            )
        """)
        db.execSQL("CREATE INDEX index_leccion_detalles_moduloId ON leccion_detalles(moduloId)")
        crearTablaEnlaces(db)
        insertarFormacionDeEjemplo(db)
    }
}

internal fun crearTablaEnlaces(db: SupportSQLiteDatabase) {
    db.execSQL("""
            CREATE TABLE leccion_recursos (
                leccionId INTEGER NOT NULL, recursoId INTEGER NOT NULL, orden INTEGER NOT NULL,
                indicacion TEXT NOT NULL, obligatorio INTEGER NOT NULL,
                PRIMARY KEY(leccionId, recursoId),
                FOREIGN KEY(leccionId) REFERENCES lecciones(id) ON DELETE CASCADE,
                FOREIGN KEY(recursoId) REFERENCES recursos(id) ON DELETE CASCADE
            )
        """)
    db.execSQL("CREATE INDEX index_leccion_recursos_recursoId ON leccion_recursos(recursoId)")
    db.execSQL("CREATE UNIQUE INDEX index_leccion_recursos_leccionId_orden ON leccion_recursos(leccionId, orden)")
}

// Solo se ejecuta en la migración o en la transacción inicial de datos de ejemplo.
private fun insertarFormacionDeEjemplo(db: SupportSQLiteDatabase) {
    importarContenidoUxUi(db) { leccionId, orden, leccion ->
        val cursoId = CursoFundamentosUxUi.id
        db.execSQL(
            "INSERT INTO modulos(cursoId, titulo, orden) VALUES (?, ?, ?)",
            arrayOf<Any>(cursoId, leccion.modulo, orden)
        )
        val moduloId = checkNotNull(db.idDe("SELECT id FROM modulos WHERE cursoId = ? AND orden = ?", cursoId, orden))
        db.execSQL(
            """INSERT INTO leccion_detalles(leccionId, moduloId, objetivo, explicacion, ejemplo, actividad, resultado)
               VALUES (?, ?, ?, ?, ?, ?, ?)""",
            arrayOf<Any>(leccionId, moduloId, leccion.objetivo, leccion.explicacion, leccion.ejemplo, leccion.actividad, leccion.resultado)
        )
    }
}

internal fun insertarContenidoUxUi(db: SupportSQLiteDatabase) {
    importarContenidoUxUi(db) { leccionId, _, leccion ->
        db.execSQL(
            """INSERT INTO leccion_detalles(leccionId, objetivo, explicacion, ejemplo, actividad, resultado)
               VALUES (?, ?, ?, ?, ?, ?)""",
            arrayOf<Any>(leccionId, leccion.objetivo, leccion.explicacion, leccion.ejemplo, leccion.actividad, leccion.resultado)
        )
    }
}

private fun importarContenidoUxUi(
    db: SupportSQLiteDatabase,
    insertarDetalle: (Int, Int, LeccionUxUi) -> Unit
) {
    val demo = CursoFundamentosUxUi
    val cursoId = db.idDe(
        "SELECT id FROM cursos WHERE id = ? AND empresaId = ? AND titulo = ?",
        demo.id, demo.empresaId, demo.titulo
    ) ?: return
    val recursos = mutableMapOf<MaterialUxUi, Int>()
    demo.lecciones.forEachIndexed { index, leccion ->
        val orden = index + 1
        val leccionId = db.idDe(
            "SELECT id FROM lecciones WHERE cursoId = ? AND orden = ? AND titulo = ? ORDER BY id LIMIT 1",
            cursoId, orden, leccion.titulo
        ) ?: return@forEachIndexed
        insertarDetalle(leccionId, orden, leccion)
        leccion.recursos.forEachIndexed { posicion, uso ->
            val recursoId = recursos.getOrPut(uso.material) {
                db.compileStatement(
                    "INSERT INTO recursos(empresaId, titulo, tipo, tamano, contenido) VALUES (?, ?, ?, ?, ?)"
                ).use { insert ->
                    insert.bindString(1, demo.empresaId)
                    insert.bindString(2, uso.material.titulo)
                    insert.bindString(3, "TEXTO")
                    insert.bindString(4, "${uso.material.contenido.toByteArray().size} B")
                    insert.bindString(5, uso.material.contenido)
                    insert.executeInsert().toInt()
                }
            }
            db.execSQL(
                "INSERT INTO leccion_recursos(leccionId, recursoId, orden, indicacion, obligatorio) VALUES (?, ?, ?, ?, ?)",
                arrayOf<Any>(leccionId, recursoId, posicion + 1, uso.indicacion, if (uso.obligatorio) 1 else 0)
            )
        }
    }
}

private fun SupportSQLiteDatabase.idDe(sql: String, vararg args: Any): Int? =
    query(sql, args).use { if (it.moveToFirst()) it.getInt(0) else null }
