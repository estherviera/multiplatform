package com.example.nexora.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy

// Lecciones completadas por cada cuenta: así el progreso no se comparte entre usuarios.
@Entity(tableName = "progreso", primaryKeys = ["email", "leccionId"])
data class Progreso(
    val email: String,
    val leccionId: Int,
    val cursoId: Int
)

@Dao
interface ProgresoDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun completar(progreso: Progreso)
}
