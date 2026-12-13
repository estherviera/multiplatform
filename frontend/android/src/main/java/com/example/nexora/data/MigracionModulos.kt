package com.example.nexora.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

// La versión 1 solo tenía usuarios y vídeos. Sus tablas conservan el esquema y los datos.
internal val MIGRACION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE empresas (
                id TEXT NOT NULL PRIMARY KEY, nombre TEXT NOT NULL, categoria TEXT NOT NULL,
                descripcion TEXT NOT NULL, emoji TEXT NOT NULL, colorGradiente TEXT NOT NULL,
                miembros INTEGER NOT NULL
            )
        """)
        db.execSQL("""
            CREATE TABLE cursos (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, empresaId TEXT NOT NULL,
                titulo TEXT NOT NULL, descripcion TEXT NOT NULL, emoji TEXT NOT NULL,
                gradiente TEXT NOT NULL, progreso INTEGER NOT NULL
            )
        """)
        db.execSQL("""
            CREATE TABLE lecciones (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, cursoId INTEGER NOT NULL,
                titulo TEXT NOT NULL, orden INTEGER NOT NULL, completada INTEGER NOT NULL
            )
        """)
        db.execSQL("""
            CREATE TABLE recursos (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, empresaId TEXT NOT NULL,
                titulo TEXT NOT NULL, tipo TEXT NOT NULL, tamano TEXT NOT NULL
            )
        """)
        db.execSQL("""
            CREATE TABLE publicaciones (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, empresaId TEXT NOT NULL,
                autor TEXT NOT NULL, titulo TEXT NOT NULL, texto TEXT NOT NULL,
                likes INTEGER NOT NULL, fecha INTEGER NOT NULL
            )
        """)
    }
}

internal val MIGRACION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.query("""
            SELECT l.id FROM lecciones l LEFT JOIN cursos c ON c.id = l.cursoId
            WHERE c.id IS NULL LIMIT 1
        """).use { check(!it.moveToFirst()) { "Hay una lección cuyo curso no existe" } }

        db.execSQL("CREATE UNIQUE INDEX index_modulos_id_cursoId ON modulos(id, cursoId)")
        db.execSQL("""
            INSERT INTO modulos(cursoId, titulo, orden)
            SELECT c.id, ?, COALESCE((SELECT MAX(orden) FROM modulos WHERE cursoId = c.id), 0) + 1
            FROM cursos c
            WHERE NOT EXISTS (SELECT 1 FROM modulos WHERE cursoId = c.id)
               OR EXISTS (
                   SELECT 1 FROM lecciones l
                   LEFT JOIN leccion_detalles d ON d.leccionId = l.id
                   LEFT JOIN modulos m ON m.id = d.moduloId AND m.cursoId = c.id
                   WHERE l.cursoId = c.id AND m.id IS NULL
               )
        """, arrayOf(TITULO_MODULO_INICIAL))

        db.execSQL("""
            CREATE TABLE lecciones_nuevas (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                cursoId INTEGER NOT NULL, moduloId INTEGER NOT NULL, titulo TEXT NOT NULL,
                orden INTEGER NOT NULL, completada INTEGER NOT NULL,
                FOREIGN KEY(moduloId, cursoId) REFERENCES modulos(id, cursoId)
            )
        """)
        db.execSQL("""
            INSERT INTO lecciones_nuevas(id, cursoId, moduloId, titulo, orden, completada)
            SELECT l.id, l.cursoId, COALESCE(m.id, (
                SELECT id FROM modulos WHERE cursoId = l.cursoId ORDER BY orden DESC LIMIT 1
            )), l.titulo, l.orden, l.completada
            FROM lecciones l
            LEFT JOIN leccion_detalles d ON d.leccionId = l.id
            LEFT JOIN modulos m ON m.id = d.moduloId AND m.cursoId = l.cursoId
        """)

        // Conserva los hijos antes de reconstruir la tabla que referencian.
        db.execSQL("""
            CREATE TEMP TABLE detalles_previos AS
            SELECT leccionId, objetivo, explicacion, ejemplo, actividad, resultado FROM leccion_detalles
        """)
        db.execSQL("CREATE TEMP TABLE enlaces_previos AS SELECT * FROM leccion_recursos")
        db.execSQL("DROP TABLE leccion_recursos")
        db.execSQL("DROP TABLE leccion_detalles")
        db.execSQL("DROP TABLE lecciones")
        db.execSQL("ALTER TABLE lecciones_nuevas RENAME TO lecciones")
        db.execSQL("CREATE INDEX index_lecciones_cursoId ON lecciones(cursoId)")
        db.execSQL("CREATE INDEX index_lecciones_moduloId_cursoId ON lecciones(moduloId, cursoId)")

        db.execSQL("""
            CREATE TABLE leccion_detalles (
                leccionId INTEGER NOT NULL PRIMARY KEY,
                objetivo TEXT NOT NULL, explicacion TEXT NOT NULL, ejemplo TEXT NOT NULL,
                actividad TEXT NOT NULL, resultado TEXT NOT NULL,
                FOREIGN KEY(leccionId) REFERENCES lecciones(id) ON DELETE CASCADE
            )
        """)
        db.execSQL("INSERT INTO leccion_detalles SELECT * FROM detalles_previos")
        db.execSQL("DROP TABLE detalles_previos")

        crearTablaEnlaces(db)
        db.execSQL("INSERT INTO leccion_recursos SELECT * FROM enlaces_previos")
        db.execSQL("DROP TABLE enlaces_previos")
    }
}
