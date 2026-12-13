package com.example.nexora.data

// Datos iniciales para instalaciones nuevas y para importar la demo anterior a Room.
internal object CursoFundamentosUxUi {
    const val id = 1
    const val empresaId = "pixel"
    const val tituloAnterior = "Fundamentos de diseño UX/UI"
    const val titulo = "Fundamentos de UX/UI"
    const val descripcion =
        "Diseña y prueba una pantalla para descubrir comunidades y unirse a ellas. Curso para principiantes."

    val lecciones = listOf(
        LeccionUxUi(
            modulo = "Fundamentos",
            titulo = "Detecta una dificultad de incorporación",
            objetivo = "Distinguir UX de UI e identificar una dificultad observable al unirse a una comunidad.",
            explicacion = "La experiencia de usuario (UX) abarca el recorrido completo: entender las opciones, " +
                "tomar una decisión y confirmar que se ha cumplido el objetivo. La interfaz (UI) es lo que la " +
                "persona ve y manipula durante ese recorrido, como textos, tarjetas y botones.",
            ejemplo = "Ana busca un grupo para principiantes. La tarjeta tiene una tipografía legible (UI), " +
                "pero la app le pide unirse antes de mostrar de qué trata el grupo. Eso dificulta decidir (UX).",
            actividad = "Imagina que ves la tarjeta «Diseño en común» con un botón «Entrar». " +
                "Al pulsarlo, aparece «Listo», sin explicar si ya eres miembro. Describe qué esperaba saber la " +
                "persona, en qué momento surgió la duda y qué señal ayudaría a resolverla.",
            resultado = "Una frase con el problema observable y una propuesta concreta de confirmación.",
            recursos = listOf(
                UsoMaterial(MaterialUxUi.PreguntasUxUi, "Úsala si quieres revisar el diagnóstico antes de seguir.", obligatorio = false)
            )
        ),
        LeccionUxUi(
            modulo = "Usuarios y flujos",
            titulo = "Diseña el flujo",
            objetivo = "Convertir una necesidad del usuario en un recorrido corto con un resultado verificable.",
            explicacion = "Define quién quiere hacer qué y para qué. Después, ordena los pasos. En cada uno, " +
                "describe la acción del usuario y la respuesta de la app. Prevé dónde puede volver atrás o reintentar.",
            ejemplo = "«Como persona nueva, quiero saber si el grupo admite principiantes para decidir si me " +
                "conviene». El flujo va de la lista al detalle y del detalle a la confirmación de ingreso.",
            actividad = "Lee el ejemplo completado y rellena la plantilla para tu comunidad. Incluye la lista, " +
                "el detalle, la acción «Unirme» y una confirmación. Añade qué ocurre si la solicitud falla.",
            resultado = "Un flujo de cuatro pasos con una respuesta visible para cada acción y una ruta de recuperación.",
            recursos = listOf(
                UsoMaterial(MaterialUxUi.PlantillaFlujo, "Completa un paso por fila y añade la ruta de recuperación."),
                UsoMaterial(MaterialUxUi.EjemploFlujo, "Compara tu recorrido con este ejemplo antes de dibujar la pantalla.")
            )
        ),
        LeccionUxUi(
            modulo = "Diseño de interfaz",
            titulo = "Dibuja la pantalla y sus estados",
            objetivo = "Diseñar una pantalla de descubrimiento legible y mostrar qué pasa después de cada acción.",
            explicacion = "La jerarquía indica qué leer y qué hacer primero. Dale prioridad al propósito de la " +
                "pantalla, a la información para elegir y a la acción principal. Diseña los estados de carga, " +
                "lista vacía, error y confirmación. Usa etiquetas claras, texto legible y señales que se entiendan sin color.",
            ejemplo = "La tarjeta muestra «Diseño en común», «Para principiantes» y «Ver comunidad». La vista " +
                "de detalle ofrece «Unirme». Si falla el ingreso, muestra qué ocurrió y permite reintentar.",
            actividad = "Dibuja la lista y el detalle a partir del wireframe. Añade los estados de carga, vacío, " +
                "error y confirmación. Revisa el boceto con la lista de accesibilidad y ajusta al menos un detalle.",
            resultado = "Dos bocetos, cuatro estados anotados y un ajuste de accesibilidad que puedas explicar.",
            recursos = listOf(
                UsoMaterial(MaterialUxUi.Wireframe, "Adapta la estructura de la lista y del detalle a tu comunidad."),
                UsoMaterial(MaterialUxUi.ListaRevision, "Comprueba la legibilidad, las acciones y los estados de tu boceto.")
            )
        ),
        LeccionUxUi(
            modulo = "Prototipo y validación",
            titulo = "Prueba el recorrido y registra una mejora",
            objetivo = "Observar a otra persona usando el prototipo y elegir una mejora basada en lo que hizo.",
            explicacion = "Un prototipo en papel o con pantallas enlazadas basta para probar el recorrido. " +
                "Formula una tarea sin mencionar los botones y observa qué hace la persona. Registra la conducta " +
                "antes de interpretar su causa y elige una mejora que puedas volver a probar.",
            ejemplo = "La persona pulsa tres veces la tarjeta esperando abrirla. El hallazgo es que espera " +
                "entrar desde la tarjeta. Una mejora sería hacer visible la acción «Ver comunidad» y probar de nuevo.",
            actividad = "Prepara el prototipo con tus bocetos. Usa el guion para pedirle a alguien que encuentre " +
                "un grupo para principiantes y se una. Anota un hallazgo y una mejora en la plantilla, y revisa ese cambio.",
            resultado = "Un prototipo navegable, una observación concreta, una mejora y un criterio para volver a probarla.",
            recursos = listOf(
                UsoMaterial(MaterialUxUi.GuionPrueba, "Lee la tarea y registra cuándo la persona duda o necesita ayuda."),
                UsoMaterial(MaterialUxUi.PlantillaHallazgos, "Separa la observación, la interpretación y la mejora propuesta."),
                UsoMaterial(MaterialUxUi.ListaRevision, "Aplica de nuevo la lista al cambio que elegiste.")
            )
        )
    )
}

internal data class LeccionUxUi(
    val modulo: String,
    val titulo: String,
    val objetivo: String,
    val explicacion: String,
    val ejemplo: String,
    val actividad: String,
    val resultado: String,
    val recursos: List<UsoMaterial>
)

internal data class UsoMaterial(
    val material: MaterialUxUi,
    val indicacion: String,
    val obligatorio: Boolean = true
)

internal enum class MaterialUxUi(val titulo: String, val contenido: String) {
    PreguntasUxUi(
        "Preguntas para distinguir UX de UI",
        """
        1. ¿Qué intenta conseguir la persona y en qué momento sabe que lo ha conseguido?
        2. ¿Qué texto, control o señal le indica qué hacer? Escribe su etiqueta tal como aparece.
        3. ¿Dónde se detiene o vuelve atrás? Describe lo que observas.

        Ejemplo: «Después de pulsar Entrar, Ana lee Listo y vuelve a la lista para comprobar si es miembro». La etiqueta es una decisión de UI. Tener que volver a comprobar el resultado afecta a la UX.
        """.trimIndent()
    ),
    PlantillaFlujo(
        "Plantilla de flujo de usuario",
        """
        Copia la plantilla y rellena los espacios.

        Como [persona], quiero [acción] para [motivo].
        Inicio del recorrido: [desde dónde llega].

        1. Descubrimiento. Acción: […]. Respuesta de la app: […].
        2. Detalle. Acción: […]. Información para decidir: […].
        3. Ingreso. Acción: […]. Respuesta mientras se procesa: […].
        4. Confirmación. ¿Qué lee la persona? ¿Qué puede hacer ahora? […].

        Si falla el ingreso: [mensaje, qué se conserva y cómo reintentar].
        Sabremos que funcionó cuando la persona [conducta observable].
        """.trimIndent()
    ),
    EjemploFlujo(
        "Ejemplo completado de un flujo",
        """
        Como principiante, quiero saber si un grupo de diseño admite personas nuevas para elegir uno en el que pueda participar.

        1. Ana abre Comunidades. La lista muestra «Diseño en común» y la etiqueta «Para principiantes».
        2. Pulsa «Ver comunidad». El detalle muestra el tema, a quién va dirigido y las normas básicas.
        3. Pulsa «Unirme a Diseño en común». La app muestra «Uniéndote…» y evita un segundo envío.
        4. La app muestra «Ya eres miembro de Diseño en común» y la acción «Ver publicaciones».

        Si falla, el detalle sigue visible y muestra «No pudimos unirte al grupo» junto a «Reintentar».
        El recorrido funciona cuando Ana identifica un grupo adecuado y puede decir si ya es miembro.
        """.trimIndent()
    ),
    Wireframe(
        "Wireframe de descubrimiento e ingreso",
        """
        PANTALLA 1 · COMUNIDADES
        ┌────────────────────────┐
        │ Comunidades            │
        │ Diseño en común        │
        │ Para principiantes     │
        │ [Ver comunidad]        │
        └────────────────────────┘

        PANTALLA 2 · DETALLE
        ┌────────────────────────┐
        │ [Atrás]                │
        │ Diseño en común        │
        │ Talleres de iniciación │
        │ [Unirme]               │
        └────────────────────────┘

        Tras pulsar «Unirme», sustituye la acción por «Uniéndote…» mientras espera. Al terminar, muestra «Ya eres miembro» y «Ver publicaciones». En caso de error, conserva el detalle y ofrece «Reintentar».
        """.trimIndent()
    ),
    ListaRevision(
        "Lista de revisión de interfaz y accesibilidad",
        """
        Marca cada punto que puedas demostrar en tu diseño.

        □ El título cuenta qué se puede hacer en cada pantalla.
        □ La acción principal tiene una etiqueta que describe su efecto.
        □ Los textos de carga, vacío, error y confirmación indican qué ocurre y qué hacer a continuación.
        □ El significado de cada estado se entiende sin depender del color.
        □ El texto y el fondo se distinguen, y el texto ampliado cabe sin cortarse.
        □ Las acciones táctiles tienen un área de al menos 48 × 48 dp en Android.
        □ El orden de lectura permite entender la tarjeta antes de llegar al botón.

        Anota el primer punto sin marcar, la revisión que harás y cómo comprobarás el cambio.
        """.trimIndent()
    ),
    GuionPrueba(
        "Guion de prueba de usabilidad",
        """
        Antes de empezar: «Estamos probando el diseño. Puedes parar cuando quieras. Si te parece bien, tomaré notas de lo que ocurra durante la tarea».

        Tarea: «Te interesa aprender diseño y buscas un grupo que admita principiantes. Encuentra uno adecuado y hazte miembro. Avísame cuando creas que has terminado».

        Durante la tarea, anota la primera acción, las pausas, los retrocesos y cualquier ayuda que solicite. Si se detiene, pregunta «¿Qué esperabas ver aquí?».

        Al terminar, pregunta «¿Cómo sabes si ya eres miembro?». Considera completada la tarea si elige un grupo adecuado y reconoce la confirmación sin ayuda. Registra por separado si la completa con ayuda o no la completa.
        """.trimIndent()
    ),
    PlantillaHallazgos(
        "Plantilla de hallazgos y mejoras",
        """
        Tarea y versión del prototipo: […].
        Resultado: [sin ayuda / con ayuda / sin completar].
        Observación: [acción o frase exacta, sin datos personales].
        Interpretación: [qué pudo dificultar la tarea].
        Mejora: [qué cambiarás y dónde].
        Nueva prueba: [qué pedirás y qué conducta indicará que mejoró].

        Ejemplo: la persona volvió a la lista después de leer «Listo». Puede que el mensaje no indicara el resultado. Cambiaré el mensaje a «Ya eres miembro de Diseño en común». En la siguiente prueba, comprobaré si puede decir si ya es miembro sin volver a la lista.
        """.trimIndent()
    )
}
