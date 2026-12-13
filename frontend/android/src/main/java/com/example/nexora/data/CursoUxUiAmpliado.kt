package com.example.nexora.data

internal data class UnidadUx(
    val titulo: String,
    val objetivo: String,
    val explicacion: String,
    val ejemplo: String,
    val actividad: String,
    val resultado: String,
    val materiales: List<MaterialUx>,
    val leccionPrevia: Int? = null
)

internal enum class MaterialUx(val titulo: String, val url: String?, val texto: String) {
    Experiencia(
        "NN/g · Experiencia de usuario",
        "https://www.nngroup.com/articles/definition-user-experience/",
        "Para la actividad, separa tres columnas: qué intenta conseguir la persona, qué ocurre durante el recorrido y qué elementos de interfaz influyen. Anota al menos un punto fuera de la pantalla inicial."
    ),
    Diamante(
        "Design Council · Double Diamond",
        "https://www.designcouncil.org.uk/resources/framework-for-innovation/",
        "Identifica una decisión que requiere explorar opciones y otra que requiere concentrarse en una. Anota qué evidencia te haría volver a explorar si tu primera propuesta falla."
    ),
    Heuristicas(
        "NN/g · Heurísticas de usabilidad",
        "https://www.nngroup.com/articles/ten-usability-heuristics/",
        "Plantilla de inspección: tarea / pantalla / observación / principio / impacto / posible mejora / cómo validarla. Ejemplo: tras pulsar «Unirme» no cambia la pantalla / visibilidad del estado / la persona puede repetir la acción / mostrar espera y resultado / observar una segunda prueba."
    ),
    Entrevistas(
        "GOV.UK · Entrevistas en profundidad",
        "https://www.gov.uk/service-manual/user-research/using-in-depth-interviews",
        "Guion: explica el propósito y solicita permiso para tomar notas. Pregunta por la última vez que buscó un grupo, cómo comparó opciones y dónde dudó. Pide un ejemplo concreto. Registra citas sin nombres y marca qué observaste directamente."
    ),
    Sintesis(
        "GOV.UK · Análisis de investigación",
        "https://www.gov.uk/service-manual/user-research/analyse-a-research-session",
        "Ficha de análisis: evidencia | interpretación | pregunta abierta. Si hay observaciones contradictorias, registra ambas. Al final redacta una necesidad comprobable y anota quién podría tener una necesidad distinta."
    ),
    Arquitectura(
        "NN/g · Pruebas de árbol para arquitectura de información",
        "https://www.nngroup.com/articles/tree-testing/",
        "Crea un árbol de texto con tres categorías y dos opciones por categoría. Pide encontrar un grupo de diseño para principiantes. Anota primera elección, destino y retrocesos. Cambia la etiqueta si varias personas la interpretan de manera distinta a la prevista."
    ),
    Matriz(
        "Matriz de estados de la interfaz",
        null,
        "Copia una fila por estado: evento → información visible → acción disponible → recuperación. Completa estas filas: primera carga, lista vacía, filtro sin coincidencias, error de red, ingreso pendiente, ingreso confirmado e ingreso desconocido tras perder la conexión. Indica qué datos se conservan al recuperar cada estado."
    ),
    Errores(
        "GOV.UK Design System · Recuperación de errores",
        "https://design-system.service.gov.uk/patterns/validation/",
        "Distingue lo que puede corregir la persona de lo que debe resolver el servicio. Para un campo inválido, ubica el mensaje cerca del campo y conserva lo que ya escribió. Para un fallo de red, describe el estado y ofrece una opción de recuperación."
    ),
    Wcag(
        "W3C · WCAG 2.2",
        "https://www.w3.org/TR/2023/REC-WCAG22-20231005/",
        "Consulta 1.4.1 (color), 1.4.3 (contraste de texto), 2.4.7 (foco visible) y 2.5.8 (tamaño del objetivo). Registra criterio, elemento, comprobación y resultado. Distingue los píxeles CSS del estándar web de los dp del diseño Android."
    ),
    Android(
        "Android Developers · Accesibilidad en Compose",
        "https://developer.android.com/develop/ui/compose/accessibility/api-defaults",
        "Comprueba el área pulsable, la etiqueta anunciada y el orden de foco con TalkBack. Repite con texto ampliado y confirma que todavía se puede terminar la tarea."
    ),
    Prototipos(
        "GOV.UK · Prototipos",
        "https://www.gov.uk/service-manual/design/making-prototypes",
        "Define una incertidumbre antes de elegir fidelidad. Para comprobar un recorrido bastan pantallas conectadas. Si quieres evaluar la ampliación de texto o la navegación por teclado necesitas un prototipo capaz de reproducir esos comportamientos."
    ),
    Pruebas(
        "GOV.UK · Pruebas de usabilidad moderadas",
        "https://www.gov.uk/service-manual/user-research/using-moderated-usability-testing",
        "Antes de empezar fija éxito, éxito con ayuda y abandono. Da la tarea sin nombrar controles. Si la persona se detiene, pregunta qué esperaba que ocurriera. Al final registra la primera acción, el resultado y la ayuda que recibió."
    ),
    Componentes(
        "GOV.UK Design System · Biblioteca de componentes",
        "https://design-system.service.gov.uk/components/",
        "Ficha de componente: propósito, casos de uso, variantes, estados, texto largo y requisitos de accesibilidad. Añade un ejemplo de cuándo la tarjeta y el botón deben combinarse y otro de cuándo conviene usar solo un enlace."
    ),
    Entrega(
        "Plantilla de entrega y medición",
        null,
        "Incluye contexto, prototipo, mapa de estados y condiciones de aceptación. Instrumentación propuesta: vista del detalle, solicitud de ingreso y confirmación efectiva. Define el denominador, la ventana temporal y una regla que elimine duplicados. Registra también errores de ingreso como señal de calidad."
    ),
    Rubrica(
        "Rúbrica del proyecto final",
        null,
        "Puntúa 0 (ausente), 1 (parcial) o 2 (demostrado) en cada criterio: necesidad sustentada en evidencia, recorrido con recuperación, interfaz accesible, prueba moderada documentada e iteración verificable. Adjunta una evidencia por criterio. Revisa primero cualquier barrera que impida terminar la tarea."
    )
}

internal val modulosUxUi = listOf(
    "Fundamentos del diseño centrado en las personas",
    "Investigación y arquitectura de información",
    "Interfaz, estados y accesibilidad",
    "Prototipos y pruebas de usabilidad",
    "Componentes, entrega y proyecto final"
)

internal val unidadesUxUi = listOf(
    UnidadUx(
        "UX, UI y usabilidad",
        "Distinguir la experiencia completa, el diseño de interfaz y la facilidad de uso de una tarea.",
        "La UX incluye lo que sucede antes, durante y después del uso: expectativas, comprensión, esfuerzo y resultado. La UI reúne los controles y señales con que se interactúa. La usabilidad se puede evaluar con una tarea concreta. Define quién la realiza, en qué contexto y con qué criterio reconocerás que terminó.",
        "Ana busca un grupo donde pueda empezar desde cero. El botón tiene buen contraste (UI), pero el detalle no indica el nivel y la confirmación no aclara si ya es miembro (UX). Cuenta como éxito si Ana identifica un grupo adecuado y reconoce que se ha unido sin ayuda.",
        "Dibuja el recorrido desde que Ana busca el grupo hasta que confirma el ingreso. Marca qué decide en cada paso y qué información le falta.",
        "Un recorrido anotado y una definición observable de éxito.",
        listOf(MaterialUx.Experiencia), leccionPrevia = 1
    ),
    UnidadUx(
        "Del problema a una hipótesis de diseño",
        "Separar hechos, suposiciones e hipótesis antes de proponer una interfaz.",
        "El Double Diamond del Design Council alterna exploración y enfoque: descubrir, definir, desarrollar y entregar. Sirve para ordenar decisiones y volver sobre ellas cuando la evidencia cambia. Una hipótesis relaciona un cambio con un resultado esperado e indica cómo se observaría.",
        "Hecho: tres personas regresaron de la ficha sin abrir un grupo durante una prueba exploratoria. Suposición: buscaban una señal de nivel. Hipótesis: mostrar el nivel en la tarjeta ayudará a elegir sin abrir fichas irrelevantes. La causa aún se debe comprobar.",
        "Escribe un problema sin prescribir un botón. Dibuja dos soluciones y define qué observación apoyaría o refutaría cada hipótesis.",
        "Un problema acotado, dos alternativas y una prueba para decidir entre ellas.",
        listOf(MaterialUx.Diamante)
    ),
    UnidadUx(
        "Auditoría heurística de una interfaz",
        "Detectar problemas de usabilidad y explicar el impacto de cada observación.",
        "En una evaluación heurística, recorre tareas con principios como visibilidad del estado, correspondencia con el lenguaje del usuario, control, reconocimiento y prevención de errores. Registra la pantalla, la evidencia y el impacto. Prioriza los bloqueos y valida con personas cuando la causa sea incierta.",
        "Si el botón nunca cambia tras pulsarlo, la interfaz oculta si hay una acción en curso. Si falla y pierde los filtros elegidos, aumenta el esfuerzo de recuperación. Son dos problemas distintos y necesitan soluciones distintas.",
        "Inspecciona un boceto de listado, detalle e ingreso. Documenta tres problemas y ordena su prioridad según cuánto impiden completar la tarea.",
        "Tres hallazgos con principio, impacto y una prueba para validar el hallazgo más importante.",
        listOf(MaterialUx.Heuristicas)
    ),
    UnidadUx(
        "Entrevistas y observación",
        "Construir un guion de investigación que reduzca el sesgo y proteja la privacidad.",
        "Empieza por una decisión que necesitas tomar y una pregunta de investigación. Recluta personas con experiencias relevantes, incluyendo necesidades de acceso. Pide permiso para grabar si es necesario. Pregunta por hechos recientes, escucha y repregunta con neutralidad. Evita las preguntas que incluyen la respuesta deseada.",
        "«¿Cómo encontraste el último grupo al que te uniste?» permite recorrer una experiencia concreta. «¿Te gustaría que la app mostrara comunidades populares?» sugiere una solución y aporta poca información sobre lo que la persona hizo.",
        "Prepara cinco preguntas, un mensaje de consentimiento y dos perfiles de reclutamiento. Haz una entrevista corta si puedes. Si usas notas simuladas, identifícalas como tales.",
        "Un guion neutral y notas que distinguen testimonio, observación y simulación.",
        listOf(MaterialUx.Entrevistas)
    ),
    UnidadUx(
        "De observaciones a necesidades",
        "Transformar datos cualitativos en una necesidad comprobable, sin confundir observación con interpretación.",
        "Escribe una observación por nota y agrúpalas por patrones. Una nota como «abrió tres fichas y volvió al listado» describe conducta. «Las fichas no inspiran confianza» es una interpretación que necesita más datos. Da visibilidad a las excepciones. En una muestra pequeña, las frecuencias orientan qué investigar.",
        "Dos personas compararon horarios y otra buscó requisitos previos. Una formulación útil sería «necesito saber si puedo participar antes de unirme». Todavía queda por comprobar qué atributos son decisivos para cada perfil.",
        "Con las notas de la lección anterior, redacta tres observaciones, una necesidad y una pregunta para la siguiente ronda. Vincula cada hipótesis con las notas que la sustentan.",
        "Una síntesis trazable con una incertidumbre explícita.",
        listOf(MaterialUx.Sintesis)
    ),
    UnidadUx(
        "Diseña el flujo",
        "Organizar etiquetas, decisiones y salidas para que una persona encuentre un grupo y pueda unirse.",
        "La arquitectura de información organiza contenido y navegación. La clasificación de tarjetas ayuda a explorar cómo agrupa conceptos la gente. Una prueba de árbol evalúa si encuentra un destino usando solo etiquetas y jerarquía. Un flujo, en cambio, describe las acciones y respuestas del sistema, incluidos los desvíos y fallos.",
        "Comunidades → Diseño → Diseño en común puede probarse como árbol. En el flujo de ingreso también hay decisiones como «¿cumplo los requisitos?», espera mientras se procesa la solicitud y confirmación o recuperación si falla.",
        "Usa la plantilla y el ejemplo. Propón tres categorías, prueba una tarea de búsqueda con otra persona y dibuja el flujo de ingreso con una vuelta atrás y una ruta de error.",
        "Un árbol de etiquetas, un resultado de búsqueda observado y un flujo que contempla el camino alternativo.",
        listOf(MaterialUx.Arquitectura), leccionPrevia = 2
    ),
    UnidadUx(
        "Dibuja la pantalla y sus estados",
        "Definir jerarquía visual y convertir el flujo en un wireframe que permita decidir qué acción seguir.",
        "Un wireframe describe estructura y contenido. Ordena la información según la tarea: propósito, datos de decisión y acción. Usa tamaño, posición, espaciado y agrupación para establecer jerarquía. Crea una variante para nombres largos o texto ampliado. Decide qué detalle se muestra en la lista y cuál pertenece a la ficha.",
        "La tarjeta muestra nombre, nivel y un enlace «Ver comunidad». La ficha explica a quién va dirigido el grupo y ofrece «Unirme a la comunidad». Con un nombre largo, la tarjeta crece y el texto de la acción sigue visible.",
        "Abre el wireframe de referencia. Dibuja dos variantes del listado y de la ficha. Explica cuál ayuda a comparar grupos y revisa cómo queda con un nombre de dos líneas.",
        "Un par de wireframes anotados y una decisión de jerarquía justificada.",
        emptyList(), leccionPrevia = 3
    ),
    UnidadUx(
        "Diseña carga, vacío, error y confirmación",
        "Representar el comportamiento de la interfaz cuando la tarea tarda, falla o termina.",
        "Distingue carga inicial, lista vacía, filtros sin resultados y fallo de red. Cada caso requiere un mensaje y una acción distintos. En una acción de escritura, mantén visible el estado mientras esperas y explica qué ocurrió al final. Si se pierde la respuesta, comprueba el estado antes de afirmar que el ingreso falló o reenviar la solicitud.",
        "«No hay comunidades con este filtro» ofrece «Quitar filtros». «No pudimos cargar las comunidades» ofrece «Reintentar» y conserva los filtros. Si el ingreso está pendiente, la acción queda temporalmente deshabilitada y aparece «Uniéndote…».",
        "Completa la matriz de estados y redacta el texto de tres casos. Añade cómo evitarías un segundo envío mientras el primero sigue en curso.",
        "Una matriz que cubre espera, vacío, error y éxito, con texto y recuperación implementables.",
        listOf(MaterialUx.Matriz, MaterialUx.Errores)
    ),
    UnidadUx(
        "Accesibilidad que se puede comprobar",
        "Auditar contraste, señales redundantes, foco y áreas táctiles con criterios verificables.",
        "WCAG 2.2 AA exige al menos 4,5:1 para texto normal y 3:1 para texto grande, con excepciones. El color no basta para transmitir estados. Comprueba foco visible al navegar por teclado y que el lector de pantalla anuncia una etiqueta útil. WCAG 2.2 define un mínimo web de 24 × 24 píxeles CSS para objetivos táctiles o de puntero, con excepciones. Android recomienda áreas táctiles de al menos 48 × 48 dp.",
        "Un error marcado solo con un borde rojo no comunica el problema a quien no distingue ese color. Añade texto, conserva la información escrita y sitúa el mensaje cerca del control. En una tarjeta Android, un icono de 24 dp puede tener un área de interacción de 48 dp.",
        "Comprueba dos pares de colores con un medidor de contraste. Recorre el diseño con teclado o TalkBack cuando sea posible y registra qué puedes verificar con tu prototipo.",
        "Una lista de comprobaciones con resultados observados y pruebas pendientes.",
        listOf(MaterialUx.Wcag, MaterialUx.Android)
    ),
    UnidadUx(
        "Prototipos con la fidelidad justa",
        "Elegir el tipo de prototipo según la decisión que se necesita tomar.",
        "La fidelidad visual y la funcional se pueden ajustar por separado. Un boceto navegable puede probar etiquetas y recorrido. Un prototipo con datos simulados permite ensayar estados y validar expectativas antes de invertir en la integración. Identifica los comportamientos simulados para interpretar correctamente el resultado.",
        "Para saber si Ana encuentra un grupo adecuado, enlaza lista, detalle y confirmación. Para evaluar si entiende una solicitud lenta, incorpora una espera realista y una ruta de fallo. La navegación del prototipo debe permitir volver al listado.",
        "Construye un prototipo en papel, Figma o con pantallas enlazadas. Incluye la ruta de éxito, una recuperación y un estado de espera. Pide a alguien que compruebe que los enlaces funcionan.",
        "Un prototipo capaz de reproducir la tarea y su caso alternativo.",
        listOf(MaterialUx.Prototipos)
    ),
    UnidadUx(
        "Prueba el recorrido y registra una mejora",
        "Planificar y moderar una prueba de usabilidad con criterios de éxito observables.",
        "Diseña una tarea que dé contexto sin adelantar el recorrido. Pide a la persona que piense en voz alta si se siente cómoda. Observa primero y aclara después. Separa éxito autónomo, éxito con ayuda y abandono. Si cronometra la tarea, usa las mismas condiciones en todas las sesiones.",
        "«Encuentra un grupo que admita principiantes y únete» permite observar qué señales resultan útiles. «Pulsa Ver comunidad y después Unirme» mide si sigue instrucciones y oculta los problemas de descubrimiento.",
        "Usa el guion para realizar una prueba de 10 a 15 minutos. Anota qué intentó la persona, si necesitó ayuda y cómo supo que se había unido.",
        "Una sesión documentada, un resultado y una mejora que puedas comprobar en otra ronda.",
        listOf(MaterialUx.Pruebas), leccionPrevia = 4
    ),
    UnidadUx(
        "Prioriza hallazgos y vuelve a probar",
        "Convertir la evidencia de una prueba en una decisión de diseño trazable.",
        "Combina impacto, repetición dentro de las sesiones y posibilidad de recuperación. Un bloqueo de acceso merece atención aunque aparezca una sola vez. Separa la observación, las posibles causas y la solución propuesta. Al iterar, intenta mantener la tarea y el criterio de éxito para comparar los recorridos.",
        "Una persona volvió al listado después de leer «Listo». La observación sugiere revisar la confirmación. Cambia el mensaje a «Ya eres miembro de Diseño en común» y vuelve a comprobar si la persona reconoce el estado sin retroceder.",
        "Organiza los hallazgos en una tabla de evidencia, impacto, cambio y retest. Aplica una mejora y registra el segundo resultado o el plan detallado si todavía no has podido probar.",
        "Una recomendación priorizada, una versión revisada y un criterio de comparación.",
        listOf(MaterialUx.Sintesis, MaterialUx.Pruebas)
    ),
    UnidadUx(
        "Componentes y consistencia",
        "Definir un componente reutilizable con variantes, estados y límites claros.",
        "Un sistema de diseño incluye decisiones reutilizables y su documentación. Los tokens nombran roles como color de texto secundario. Un componente une estructura, comportamiento y semántica. Define estados normal, foco, deshabilitado y ocupado, y prueba qué ocurre con texto largo y tamaños diferentes.",
        "La tarjeta de comunidad usa el mismo patrón de título, nivel y acción. La confirmación de ingreso es un estado del detalle. Si creas un componente distinto para cada nombre de comunidad, multiplicas el mantenimiento y las diferencias de comportamiento.",
        "Documenta una tarjeta y un botón para el proyecto. Incluye variantes y estados. Revisa qué debe anunciar el lector de pantalla en cada caso.",
        "Dos fichas de componente que otra persona pueda implementar y comprobar.",
        listOf(MaterialUx.Componentes, MaterialUx.Android)
    ),
    UnidadUx(
        "Entrega a desarrollo y mide el resultado",
        "Describir el comportamiento del diseño y proponer una medición interpretable.",
        "Entrega flujos, contenido, estados y criterios de aceptación junto al diseño. Para medir, fija evento, unidad, denominador y ventana. Diferencia intención y resultado. Acuerda qué eventos puedes recoger sin registrar texto libre ni información innecesaria. Revisa que la medición no premie acciones repetidas o fallidas.",
        "De 80 personas únicas que abren una ficha elegible en una semana, 24 confirman el ingreso en esa ventana: 30 %. Eso describe conversión en ese conjunto. Para entender el motivo, contrasta errores, embudo y observaciones de investigación.",
        "Redacta tres condiciones de aceptación y un plan de eventos para ver, solicitar y confirmar. Añade una señal de errores y explica cómo deduplicarías las confirmaciones.",
        "Una entrega que permite implementar, probar y medir la tarea sin ambigüedad.",
        listOf(MaterialUx.Entrega)
    ),
    UnidadUx(
        "Proyecto final: de la evidencia al prototipo",
        "Integrar investigación, arquitectura, diseño accesible y validación en un caso de estudio breve.",
        "Un buen caso de estudio conecta problema, evidencia, alternativas, decisión, prueba y siguiente paso. Incluye qué esperabas, qué observaste y qué incertidumbre queda. Evalúa el proyecto por la calidad del razonamiento y la posibilidad de reproducir las comprobaciones.",
        "Entrega evidencia de por qué el nivel aparece en la tarjeta, el flujo de error de ingreso, una comprobación de contraste y la revisión de la confirmación tras una sesión. Si las notas son simuladas, sepáralas de lo que se observó en una prueba.",
        "Reúne tu necesidad de usuario, flujo, prototipo, matriz de estados, resultados de accesibilidad y una iteración. Aplica la rúbrica y corrige el criterio más débil antes de abrir el examen.",
        "Un caso de estudio breve con prototipo, evidencias y una mejora verificable.",
        listOf(MaterialUx.Rubrica, MaterialUx.Entrega)
    )
)
