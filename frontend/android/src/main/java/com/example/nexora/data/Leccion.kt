package com.example.nexora.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "lecciones",
    foreignKeys = [ForeignKey(
        entity = Modulo::class,
        parentColumns = ["id", "cursoId"],
        childColumns = ["moduloId", "cursoId"]
    )],
    indices = [Index("cursoId"), Index(value = ["moduloId", "cursoId"])]
)
data class Leccion(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val cursoId: Int,
    val moduloId: Int,
    val titulo: String,
    val orden: Int,
    val completada: Boolean = false
)
