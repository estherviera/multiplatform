package com.example.nexora.data

internal data class PreguntaUx(
    val enunciado: String,
    val opciones: List<String>,
    val correcta: Int,
    val explicacion: String
)

internal const val ACIERTOS_PARA_APROBAR_UX = 10

internal val preguntasUxUi = listOf(
    PreguntaUx(
        "Una persona puede leer y pulsar «Unirme», pero tras el ingreso no sabe si ya es miembro. ¿Qué cambio responde al problema observado?",
        listOf("Aumentar el contraste del botón", "Mostrar una confirmación con el nombre del grupo y el estado de membresía",
            "Mover el botón al inicio de la pantalla", "Añadir un segundo botón con la misma función"),
        1, "El bloqueo está en reconocer el resultado. Una confirmación concreta hace visible el estado del sistema."
    ),
    PreguntaUx(
        "Tras descubrir que las personas comparan comunidades con criterios distintos, ¿qué harías antes de elegir una interfaz?",
        listOf("Fijar la primera solución y medirla después del lanzamiento", "Crear una pantalla de alta fidelidad para cada perfil",
            "Ordenar las pantallas por popularidad antes de analizar las notas", "Agrupar la evidencia y definir qué decisión necesita apoyar el diseño"),
        3, "Definir convierte lo descubierto en un problema concreto. Después puedes explorar alternativas y comprobar cuál lo resuelve."
    ),
    PreguntaUx(
        "Al pulsar «Unirme», la app tarda varios segundos y el botón sigue igual. ¿Qué heurística se relaciona más directamente con este problema?",
        listOf("Visibilidad del estado del sistema", "Coherencia y estándares",
            "Flexibilidad para usuarios expertos", "Control y libertad del usuario"),
        0, "La interfaz carece de una señal sobre lo que está ocurriendo. Mostrar el estado pendiente reduce la incertidumbre."
    ),
    PreguntaUx(
        "¿Qué pregunta de entrevista aporta la evidencia más útil para entender cómo se elige una comunidad?",
        listOf("¿Preferirías ver etiquetas en cada tarjeta?", "¿Te pareció intuitivo el listado?",
            "Cuéntame la última vez que buscaste un grupo. ¿Qué miraste para elegir?", "¿Estás de acuerdo en que mostrar el nivel ayudaría?"),
        2, "Una experiencia pasada permite repreguntar por acciones y obstáculos concretos. Las otras opciones sugieren una solución o una valoración."
    ),
    PreguntaUx(
        "Tres participantes abrieron varias fichas y volvieron al listado. ¿Qué puedes registrar directamente como evidencia?",
        listOf("Las fichas generan desconfianza", "Tres personas volvieron al listado después de abrir varias fichas",
            "El problema afecta a la mayoría de los alumnos", "La categoría del menú es incorrecta"),
        1, "La conducta observada se puede documentar. La causa y su frecuencia en toda la población requieren más evidencia."
    ),
    PreguntaUx(
        "Quieres saber si se puede encontrar un grupo de diseño usando solo los nombres y la jerarquía del menú. ¿Qué método elegirías?",
        listOf("Prueba de árbol", "Clasificación abierta de tarjetas", "Entrevista de satisfacción", "Inspección de contraste"),
        0, "Una prueba de árbol aísla las etiquetas y la estructura. La clasificación abierta sirve para generar agrupaciones posibles."
    ),
    PreguntaUx(
        "La lista tiene grupos, pero un filtro no devuelve coincidencias. ¿Cuál es la respuesta más útil de la interfaz?",
        listOf("Mostrar el estado de error general y pedir reiniciar", "Restablecer el filtro sin avisar",
            "Mantener un indicador de carga hasta que se quite el filtro", "Explicar que el filtro no devuelve resultados y ofrecer quitarlo"),
        3, "El filtrado funciona y el resultado está vacío. El mensaje debe explicar ese estado y ofrecer una salida pertinente."
    ),
    PreguntaUx(
        "Un texto normal en la web tiene contraste de 3,8:1 con su fondo. Sin aplicar excepciones, ¿qué corresponde según WCAG 2.2 AA?",
        listOf("Es suficiente porque el mínimo de cualquier texto es 3:1", "Es suficiente si el texto está en negrita",
            "Hay que alcanzar 4,5:1 para ese texto normal", "Hay que alcanzar 7:1 para cualquier texto en nivel AA"),
        2, "El criterio 1.4.3 pide 4,5:1 para texto normal. La excepción de texto grande admite 3:1; la negrita por sí sola no convierte un texto pequeño en grande."
    ),
    PreguntaUx(
        "Necesitas comprobar hoy si una persona entiende cómo volver atrás y recuperarse de un ingreso fallido. ¿Qué prototipo te basta para una primera ronda?",
        listOf("Una pantalla estática que solo muestre la ficha", "Pantallas enlazadas con vuelta atrás y una ruta de fallo recuperable",
            "La app completa conectada a producción", "Un vídeo que indique la secuencia correcta"),
        1, "La tarea requiere acciones y resultados. Un prototipo enlazado puede reproducirlos sin integrar el servicio definitivo."
    ),
    PreguntaUx(
        "¿Qué instrucción evita señalar los controles en una prueba moderada de ingreso?",
        listOf("Busca un grupo para principiantes y únete; avísame cuando creas que has terminado",
            "Abre Comunidades y toca el primer botón morado", "Explora la tarjeta Diseño en común y pulsa Unirme", "Usa el filtro Nivel y confirma la solicitud"),
        0, "La instrucción enuncia un objetivo y deja que la persona elija su recorrido, lo que permite observar problemas de descubrimiento."
    ),
    PreguntaUx(
        "¿Qué criterio de aceptación es más útil para entregar a desarrollo el estado de fallo al unirse?",
        listOf("El estado de error debe verse moderno", "Debe haber una animación al tocar Unirme",
            "La comunidad debe mostrar siempre un mensaje de color rojo",
            "Si el ingreso falla, se conserva la ficha, se explica el fallo y se ofrece Reintentar"),
        3, "Describe la condición, la respuesta visible y la recuperación. Se puede implementar y probar con una situación concreta."
    ),
    PreguntaUx(
        "En una semana, 80 personas únicas abren una ficha elegible. Veinticuatro confirman su ingreso y hubo 40 pulsaciones en «Unirme». ¿Qué conversión mide ingresos confirmados desde la ficha?",
        listOf("50 %, usando las pulsaciones sobre las vistas", "60 %, usando confirmaciones sobre pulsaciones",
            "30 %, usando personas con ingreso confirmado sobre las 80 que abrieron la ficha", "El porcentaje no se puede calcular sin conocer la duración de cada sesión"),
        2, "Para esa pregunta, se divide 24 entre 80. Las pulsaciones miden intención y pueden incluir reintentos."
    )
)
