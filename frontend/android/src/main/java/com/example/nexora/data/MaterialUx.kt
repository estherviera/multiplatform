package com.example.nexora.data

internal data class PreguntaUx(
    val enunciado: String,
    val opciones: List<String>,
    val correcta: Int
)

internal data class MaterialUx(val pdf: String, val preguntas: List<PreguntaUx>) {
    fun aciertos(respuestas: List<Int>): Int? {
        if (respuestas.size != preguntas.size) return null
        if (preguntas.indices.any { respuestas[it] !in preguntas[it].opciones.indices }) return null
        return preguntas.indices.count { respuestas[it] == preguntas[it].correcta }
    }

    fun aprobado(respuestas: List<Int>): Boolean =
        aciertos(respuestas)?.let { it > preguntas.size / 2 } == true
}

internal object FundamentosUx {
    const val CURSO_ID = 1

    fun material(leccion: Leccion): MaterialUx? =
        if (leccion.cursoId == CURSO_ID) materiales.getOrNull(leccion.orden - 1) else null

    private val materiales = listOf(
        MaterialUx("01-introduccion-ux.pdf", listOf(
            PreguntaUx("¿Qué se evalúa principalmente al estudiar la experiencia de usuario?", listOf(
                "Si las personas logran su objetivo con claridad y sin fricción",
                "Cuántas ilustraciones tiene la pantalla",
                "Si todas las pantallas usan el mismo color"
            ), 0),
            PreguntaUx("¿Cuál de estos elementos pertenece principalmente al diseño de interfaz (UI)?", listOf(
                "El motivo por el que una persona abandona una tarea",
                "La jerarquía visual y los estados de un botón",
                "La selección de participantes de una entrevista"
            ), 1),
            PreguntaUx("¿Qué evidencia ayuda más a validar un nuevo flujo de reserva?", listOf(
                "La opinión de quien diseñó el flujo",
                "El número de pantallas del prototipo",
                "Observar a personas representativas intentar completar la reserva"
            ), 2)
        )),
        MaterialUx("02-investigacion-usuarios.pdf", listOf(
            PreguntaUx("¿Qué pregunta de entrevista evita dar por hecha la respuesta?", listOf(
                "¿Verdad que reservar desde el móvil es más cómodo?",
                "¿Te gustaría que la reserva fuera más rápida?",
                "¿Cómo reservaste una cita la última vez?"
            ), 2),
            PreguntaUx("¿Cuál es un ejemplo de observación?", listOf(
                "Tres personas volvieron a la página anterior al ver el formulario",
                "Los usuarios no confían en los formularios",
                "El formulario debería ser más corto"
            ), 0),
            PreguntaUx("¿Para qué sirve combinar observación y entrevistas?", listOf(
                "Para confirmar la primera hipótesis sin revisarla",
                "Para contrastar lo que las personas hacen con lo que cuentan",
                "Para sustituir cualquier prueba posterior del diseño"
            ), 1)
        )),
        MaterialUx("03-wireframes-prototipos.pdf", listOf(
            PreguntaUx("¿Qué conviene explorar primero con un wireframe de baja fidelidad?", listOf(
                "La tipografía definitiva de la marca",
                "La estructura del contenido y el orden de las acciones",
                "El acabado de las animaciones"
            ), 1),
            PreguntaUx("¿Qué permite comprobar un prototipo navegable?", listOf(
                "Cómo se pasa de una pantalla a otra para completar una tarea",
                "Cuánto tráfico soportará el servidor en producción",
                "Qué archivos conservará la base de datos real"
            ), 0),
            PreguntaUx("¿Cuál es una consigna neutral para probar un flujo de reserva?", listOf(
                "Pulsa el botón azul de abajo y sigue las instrucciones",
                "La reserva es fácil. ¿Puedes confirmarlo?",
                "Imagina que necesitas una cita el viernes. Intenta reservarla"
            ), 2)
        )),
        MaterialUx("04-diseno-interfaces.pdf", listOf(
            PreguntaUx("¿Qué ayuda a reconocer la acción principal de una pantalla?", listOf(
                "Dar el mismo énfasis a todos los botones",
                "Distinguirla mediante una jerarquía visual clara",
                "Cambiar la posición del botón en cada pantalla"
            ), 1),
            PreguntaUx("¿Cómo conviene señalar un error en un formulario?", listOf(
                "Marcando el borde en rojo, sin más información",
                "Ocultando el campo que causó el error",
                "Mostrando un mensaje junto al campo que explique cómo corregirlo"
            ), 2),
            PreguntaUx("¿Qué favorece una interfaz accesible y coherente?", listOf(
                "Contraste suficiente y componentes con estados reconocibles",
                "Texto pequeño para mostrar más información de una vez",
                "Etiquetas que solo se ven al pasar el ratón"
            ), 0)
        ))
    )
}
