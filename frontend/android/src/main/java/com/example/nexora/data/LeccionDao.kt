package com.example.nexora.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LeccionDao {
    @Query("SELECT * FROM lecciones WHERE cursoId = :cursoId ORDER BY orden, id")
    fun porCurso(cursoId: Int): Flow<List<Leccion>>

    @Query("UPDATE lecciones SET completada = 1 WHERE id = :leccionId AND cursoId = :cursoId")
    suspend fun completar(leccionId: Int, cursoId: Int): Int

    @Query("SELECT COUNT(*) FROM lecciones WHERE cursoId = :cursoId")
    suspend fun totalPorCurso(cursoId: Int): Int

    @Query("SELECT COUNT(*) FROM lecciones WHERE cursoId = :cursoId AND completada = 1")
    suspend fun completadasPorCurso(cursoId: Int): Int

    @Query("""
        SELECT EXISTS(SELECT 1 FROM lecciones WHERE cursoId = :cursoId)
           AND NOT EXISTS(SELECT 1 FROM lecciones WHERE cursoId = :cursoId AND completada = 0)
    """)
    fun cursoCompletado(cursoId: Int): Flow<Boolean>

    @Insert
    suspend fun insertar(lecciones: List<Leccion>)
}
