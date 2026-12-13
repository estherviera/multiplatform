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

@Entity(tableName = "examenes", foreignKeys = [
    ForeignKey(entity = Curso::class, parentColumns = ["id"], childColumns = ["cursoId"])
])
internal data class Examen(@PrimaryKey val cursoId: Int, val minimoAciertos: Int)

@Entity(tableName = "preguntas_examen", foreignKeys = [
    ForeignKey(entity = Examen::class, parentColumns = ["cursoId"], childColumns = ["cursoId"])
], indices = [Index(value = ["cursoId", "orden"], unique = true)])
internal data class PreguntaExamen(
    @PrimaryKey(autoGenerate = true) val id: Int,
    val cursoId: Int,
    val orden: Int,
    val enunciado: String,
    val correcta: Int,
    val explicacion: String
)

@Entity(tableName = "opciones_examen", primaryKeys = ["preguntaId", "orden"], foreignKeys = [
    ForeignKey(entity = PreguntaExamen::class, parentColumns = ["id"], childColumns = ["preguntaId"])
])
internal data class OpcionExamen(val preguntaId: Int, val orden: Int, val texto: String)

@Entity(tableName = "intentos_examen", foreignKeys = [
    ForeignKey(entity = Examen::class, parentColumns = ["cursoId"], childColumns = ["cursoId"])
], indices = [Index("cursoId")])
internal data class IntentoExamen(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val cursoId: Int,
    val aciertos: Int,
    val total: Int,
    val aprobado: Boolean,
    val entregadoEn: Long
)

@Entity(tableName = "respuestas_examen", primaryKeys = ["intentoId", "preguntaId"], foreignKeys = [
    ForeignKey(entity = IntentoExamen::class, parentColumns = ["id"], childColumns = ["intentoId"], onDelete = ForeignKey.CASCADE),
    ForeignKey(entity = OpcionExamen::class, parentColumns = ["preguntaId", "orden"], childColumns = ["preguntaId", "opcion"])
], indices = [Index(value = ["preguntaId", "opcion"])])
internal data class RespuestaExamen(val intentoId: Long, val preguntaId: Int, val opcion: Int)

internal data class PreguntaConOpciones(
    @Embedded val pregunta: PreguntaExamen,
    @Relation(parentColumn = "id", entityColumn = "preguntaId") val opciones: List<OpcionExamen>
)

internal data class ExamenConPreguntas(
    @Embedded val examen: Examen,
    @Relation(entity = PreguntaExamen::class, parentColumn = "cursoId", entityColumn = "cursoId")
    val preguntas: List<PreguntaConOpciones>
)

internal data class IntentoConRespuestas(
    @Embedded val intento: IntentoExamen,
    @Relation(parentColumn = "id", entityColumn = "intentoId") val respuestas: List<RespuestaExamen>
)

@Dao
internal interface ExamenDao {
    @Transaction
    @Query("SELECT * FROM examenes WHERE cursoId = :cursoId")
    fun observar(cursoId: Int): Flow<ExamenConPreguntas?>

    @Transaction
    @Query("SELECT * FROM examenes WHERE cursoId = :cursoId")
    suspend fun obtener(cursoId: Int): ExamenConPreguntas?

    @Transaction
    @Query("SELECT * FROM intentos_examen WHERE cursoId = :cursoId ORDER BY id DESC LIMIT 1")
    fun ultimoIntento(cursoId: Int): Flow<IntentoConRespuestas?>

    @Query("SELECT EXISTS(SELECT 1 FROM intentos_examen WHERE cursoId = :cursoId AND aprobado = 1)")
    fun aprobado(cursoId: Int): Flow<Boolean>

    @Insert
    suspend fun insertarIntento(intento: IntentoExamen): Long

    @Insert
    suspend fun insertarRespuestas(respuestas: List<RespuestaExamen>)
}

internal fun puntuarExamen(examen: ExamenConPreguntas, elecciones: Map<Int, Int>): Int {
    require(examen.preguntas.isNotEmpty() && elecciones.keys == examen.preguntas.map { it.pregunta.id }.toSet())
    return examen.preguntas.count { (pregunta, opciones) ->
        val elegida = elecciones.getValue(pregunta.id)
        require(opciones.any { it.orden == elegida })
        elegida == pregunta.correcta
    }
}
