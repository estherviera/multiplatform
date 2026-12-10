package com.example.nexora.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface CursoDao {
    @Query("""SELECT c.id, c.empresaId, c.titulo, c.descripcion, c.emoji, c.gradiente,
    COALESCE((SELECT COUNT(*) FROM progreso p WHERE p.cursoId = c.id AND p.email = :email) * 100 /
        NULLIF((SELECT COUNT(*) FROM lecciones l WHERE l.cursoId = c.id), 0), 0) AS progreso
    FROM cursos c""")
    fun todos(email: String): Flow<List<Curso>>

    @Query("""SELECT c.id, c.empresaId, c.titulo, c.descripcion, c.emoji, c.gradiente,
    COALESCE((SELECT COUNT(*) FROM progreso p WHERE p.cursoId = c.id AND p.email = :email) * 100 /
        NULLIF((SELECT COUNT(*) FROM lecciones l WHERE l.cursoId = c.id), 0), 0) AS progreso
    FROM cursos c WHERE c.empresaId = :empresaId""")
    fun porEmpresa(empresaId: String, email: String): Flow<List<Curso>>

    @Query("""SELECT * FROM (SELECT c.id, c.empresaId, c.titulo, c.descripcion, c.emoji, c.gradiente,
    COALESCE((SELECT COUNT(*) FROM progreso p WHERE p.cursoId = c.id AND p.email = :email) * 100 /
        NULLIF((SELECT COUNT(*) FROM lecciones l WHERE l.cursoId = c.id), 0), 0) AS progreso
    FROM cursos c) WHERE progreso > 0""")
    fun enProgreso(email: String): Flow<List<Curso>>

    @Query("""SELECT c.id, c.empresaId, c.titulo, c.descripcion, c.emoji, c.gradiente,
    COALESCE((SELECT COUNT(*) FROM progreso p WHERE p.cursoId = c.id AND p.email = :email) * 100 /
        NULLIF((SELECT COUNT(*) FROM lecciones l WHERE l.cursoId = c.id), 0), 0) AS progreso
    FROM cursos c WHERE c.id = :id""")
    suspend fun porId(id: Int, email: String): Curso?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertar(cursos: List<Curso>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertarUno(curso: Curso): Long

    @Update
    suspend fun actualizar(curso: Curso)
}
