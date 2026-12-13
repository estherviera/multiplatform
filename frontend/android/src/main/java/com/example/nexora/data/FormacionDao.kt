package com.example.nexora.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "modulos",
    foreignKeys = [ForeignKey(entity = Curso::class, parentColumns = ["id"], childColumns = ["cursoId"])],
    indices = [
        Index(value = ["cursoId", "orden"], unique = true),
        Index(value = ["id", "cursoId"], unique = true)
    ]
)
internal data class Modulo(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val cursoId: Int,
    val titulo: String,
    val orden: Int
)

@Entity(
    tableName = "leccion_detalles",
    foreignKeys = [
        ForeignKey(entity = Leccion::class, parentColumns = ["id"], childColumns = ["leccionId"], onDelete = ForeignKey.CASCADE)
    ]
)
internal data class DetalleLeccion(
    @PrimaryKey val leccionId: Int,
    val objetivo: String,
    val explicacion: String,
    val ejemplo: String,
    val actividad: String,
    val resultado: String
)

@Entity(
    tableName = "leccion_recursos",
    primaryKeys = ["leccionId", "recursoId"],
    foreignKeys = [
        ForeignKey(entity = Leccion::class, parentColumns = ["id"], childColumns = ["leccionId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = Recurso::class, parentColumns = ["id"], childColumns = ["recursoId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("recursoId"), Index(value = ["leccionId", "orden"], unique = true)]
)
internal data class EnlaceRecurso(
    val leccionId: Int,
    val recursoId: Int,
    val orden: Int,
    val indicacion: String,
    val obligatorio: Boolean
)

internal data class RecursoDeLeccion(
    @Embedded val enlace: EnlaceRecurso,
    @Relation(parentColumn = "recursoId", entityColumn = "id") val recurso: Recurso
)

internal data class LeccionFormacion(
    @Embedded val leccion: Leccion,
    @Relation(parentColumn = "id", entityColumn = "leccionId") val detalle: DetalleLeccion?,
    @Relation(entity = EnlaceRecurso::class, parentColumn = "id", entityColumn = "leccionId")
    val recursos: List<RecursoDeLeccion>
)

internal data class ModuloFormacion(
    @Embedded val modulo: Modulo,
    @Relation(entity = Leccion::class, parentColumn = "id", entityColumn = "moduloId")
    val lecciones: List<LeccionFormacion>
)

@Dao
internal interface FormacionDao {
    @Insert
    suspend fun insertarModulo(modulo: Modulo): Long

    @Transaction
    @Query("SELECT * FROM modulos WHERE cursoId = :cursoId ORDER BY orden, id")
    fun modulos(cursoId: Int): Flow<List<ModuloFormacion>>
}

internal const val TITULO_MODULO_INICIAL = "Contenido del curso"
