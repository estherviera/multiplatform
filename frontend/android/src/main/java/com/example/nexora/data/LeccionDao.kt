package com.example.nexora.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LeccionDao {
    @Query("""SELECT l.id, l.cursoId, l.titulo, l.orden,
        EXISTS(SELECT 1 FROM progreso p WHERE p.leccionId = l.id AND p.email = :email) AS completada
        FROM lecciones l WHERE l.cursoId = :cursoId ORDER BY l.orden, l.id""")
    fun porCurso(cursoId: Int, email: String): Flow<List<Leccion>>

    @Query("SELECT * FROM lecciones WHERE id = :id AND cursoId = :cursoId")
    suspend fun porId(id: Int, cursoId: Int): Leccion?

    @Query("""SELECT EXISTS(SELECT 1 FROM lecciones l
        WHERE l.cursoId = :cursoId AND (l.orden < :orden OR (l.orden = :orden AND l.id < :id))
        AND NOT EXISTS(SELECT 1 FROM progreso p WHERE p.leccionId = l.id AND p.email = :email))""")
    suspend fun hayAnterioresPendientes(cursoId: Int, orden: Int, id: Int, email: String): Boolean

    @Query("SELECT COUNT(*) FROM lecciones WHERE cursoId = :cursoId")
    suspend fun totalPorCurso(cursoId: Int): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertar(lecciones: List<Leccion>)

    @Insert
    suspend fun insertarUna(leccion: Leccion)
}
