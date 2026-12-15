@file:OptIn(ExperimentalLayoutApi::class)

package com.example.nexora.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Longitud máxima del campo `body` que acepta Ktor, con las marcas de formato incluidas. */
private const val LIMITE_CUERPO = 50_000

// ── Estilos compartidos por el editor y la vista de lectura ──

/** Tipografía de cada tamaño predefinido, derivada de la escala del tema. */
private data class EstilosParrafo(val normal: TextStyle, val pequeno: TextStyle, val grande: TextStyle, val titulo: TextStyle) {
    fun de(tamano: TamanoParrafo) = when (tamano) {
        TamanoParrafo.Normal -> normal
        TamanoParrafo.Pequeno -> pequeno
        TamanoParrafo.Grande -> grande
        TamanoParrafo.Titulo -> titulo
    }
}

@Composable
private fun estilosParrafo(): EstilosParrafo {
    val tipografia = MaterialTheme.typography
    return remember(tipografia) {
        EstilosParrafo(
            normal = tipografia.bodyLarge,
            pequeno = tipografia.bodyMedium,
            grande = tipografia.bodyLarge.copy(fontSize = 20.sp, lineHeight = 28.sp),
            titulo = tipografia.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}

private fun estiloMarca(marca: Int): SpanStyle {
    val decoraciones = listOfNotNull(
        TextDecoration.Underline.takeIf { marca and Marca.SUBRAYADO != 0 },
        TextDecoration.LineThrough.takeIf { marca and Marca.TACHADO != 0 },
    )
    return SpanStyle(
        fontWeight = if (marca and Marca.NEGRITA != 0) FontWeight.Bold else null,
        fontStyle = if (marca and Marca.CURSIVA != 0) FontStyle.Italic else null,
        textDecoration = if (decoraciones.isEmpty()) null else TextDecoration.combine(decoraciones),
    )
}

private fun TextAlign.Companion.de(alineacion: Alineacion) = when (alineacion) {
    Alineacion.Izquierda -> Start
    Alineacion.Centro -> Center
    Alineacion.Derecha -> End
}

/** Marca de lista que se muestra delante de cada párrafo; la numeración se reinicia al cortar la lista. */
private fun prefijosLista(parrafos: List<FormatoParrafo>): List<String> {
    var numero = 0
    return parrafos.map { p ->
        when (p.lista) {
            Lista.Ninguna -> { numero = 0; "" }
            Lista.Vinetas -> { numero = 0; "•  " }
            Lista.Numerada -> { numero++; "$numero. " }
        }
    }
}

/** Añade al constructor el tramo [desde, hasta) del texto con sus marcas en línea. */
private fun AnnotatedString.Builder.tramo(contenido: TextoEnriquecido, desde: Int, hasta: Int) {
    var i = desde
    while (i < hasta) {
        val marca = contenido.marcas[i]
        var j = i
        while (j < hasta && contenido.marcas[j] == marca) j++
        if (marca == 0) append(contenido.texto, i, j) else withStyle(estiloMarca(marca)) { append(contenido.texto, i, j) }
        i = j
    }
}

// ── Editor ──

/**
 * Estado del editor: el texto con sus marcas, el valor del campo y la marca que recibirá lo que se
 * escriba. [ultimoEmitido] es la cadena enviada al formulario; si el valor externo cambia por otro
 * motivo (recarga del temario), el editor se reinicia con él.
 */
private class EstadoEditor(cuerpo: String) {
    var contenido by mutableStateOf(decodificarTexto(cuerpo))
    var valor by mutableStateOf(TextFieldValue(contenido.texto))
    var activa by mutableIntStateOf(0)
    var ultimoEmitido: String = cuerpo

    fun reiniciar(cuerpo: String) {
        val leido = decodificarTexto(cuerpo)
        contenido = leido
        valor = TextFieldValue(leido.texto, TextRange(leido.texto.length))
        activa = leido.marcaEn(leido.texto.length)
        ultimoEmitido = cuerpo
    }
}

/**
 * Editor de contenido con formato: negrita, cursiva, subrayado, tachado, cuatro tamaños,
 * listas con viñetas o numeradas, alineación y quitar formato. Guarda el resultado con
 * [codificarTexto] en la misma cadena que recibía el campo de texto anterior.
 */
@Composable
internal fun EditorTextoEnriquecido(
    valor: String,
    onCambio: (String) -> Unit,
    etiqueta: String,
    habilitado: Boolean,
    modifier: Modifier = Modifier,
) {
    val estado = remember { EstadoEditor(valor) }
    if (valor != estado.ultimoEmitido) estado.reiniciar(valor)
    val colores = MaterialTheme.colorScheme
    val estilos = estilosParrafo()

    fun emitir(nuevo: TextoEnriquecido) {
        estado.contenido = nuevo
        val cuerpo = codificarTexto(nuevo)
        estado.ultimoEmitido = cuerpo
        onCambio(cuerpo)
    }

    val seleccion = estado.valor.selection
    val contenido = estado.contenido

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(etiqueta, style = MaterialTheme.typography.labelLarge, color = colores.onSurfaceVariant)
        Surface(
            color = colores.surface,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, colores.outline),
        ) {
            Column {
                if (habilitado) {
                    BarraFormato(
                        contenido = contenido,
                        seleccion = seleccion,
                        activa = estado.activa,
                        alternarMarca = { marca ->
                            if (seleccion.collapsed) estado.activa = estado.activa xor marca
                            else emitir(contenido.alternarMarca(seleccion.min, seleccion.max, marca))
                        },
                        cambiarParrafo = { cambio -> emitir(contenido.conFormatoParrafo(seleccion.min, seleccion.max, cambio)) },
                        quitarFormato = {
                            estado.activa = 0
                            if (!seleccion.collapsed || contenido.parrafos[contenido.parrafoDe(seleccion.min)] != FormatoParrafo.NORMAL) {
                                emitir(contenido.quitarFormato(seleccion.min, seleccion.max))
                            }
                        },
                    )
                    HorizontalDivider(color = colores.outlineVariant)
                }
                val transformacion = remember(contenido, estilos) { TransformacionEnriquecida(contenido, estilos) }
                BasicTextField(
                    value = estado.valor,
                    onValueChange = { nuevo ->
                        val anterior = estado.valor
                        if (nuevo.text == anterior.text) {
                            // Solo se movió el cursor: lo que se escriba hereda el formato del punto nuevo.
                            if (nuevo.selection != anterior.selection && nuevo.selection.collapsed) {
                                estado.activa = estado.contenido.marcaEn(nuevo.selection.start)
                            }
                            estado.valor = nuevo
                        } else {
                            val texto = nuevo.text.take(LIMITE_CUERPO)
                            val ajustado = if (texto.length == nuevo.text.length) nuevo
                                else nuevo.copy(text = texto, selection = TextRange(nuevo.selection.start.coerceAtMost(texto.length),
                                    nuevo.selection.end.coerceAtMost(texto.length)), composition = null)
                            val cambio = calcularCambio(anterior.text, texto, anterior.selection.min, anterior.selection.max,
                                ajustado.selection.min)
                            val actualizado = estado.contenido.reemplazar(cambio.inicio, cambio.finViejo,
                                texto.substring(cambio.inicio, cambio.finNuevo), estado.activa)
                            estado.valor = ajustado
                            emitir(actualizado)
                        }
                    },
                    enabled = habilitado,
                    textStyle = estilos.normal.copy(color = colores.onSurface),
                    cursorBrush = SolidColor(colores.primary),
                    visualTransformation = transformacion,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 168.dp),
                    decorationBox = { campo ->
                        // El campo interior recibe el ancho completo como mínimo: si se ajustara al texto,
                        // centrar o alinear a la derecha se haría respecto a la línea más larga.
                        Box(Modifier.fillMaxWidth().padding(16.dp), propagateMinConstraints = true) {
                            if (estado.valor.text.isEmpty()) {
                                Text(
                                    if (habilitado) "Escribe aquí el contenido. Selecciona texto para darle formato." else "Sin contenido",
                                    style = estilos.normal, color = colores.onSurfaceVariant,
                                )
                            }
                            campo()
                        }
                    },
                )
            }
        }
        // La longitud cuenta también las marcas de formato: se avisa antes de llegar al límite de Ktor.
        val longitud = estado.ultimoEmitido.length
        if (longitud > LIMITE_CUERPO * 9 / 10) {
            AvisoEditorial(
                "%,d de %,d caracteres con formato. Si se supera el límite, el temario no se podrá guardar.".format(longitud, LIMITE_CUERPO),
                tipo = if (longitud > LIMITE_CUERPO) TipoAviso.Error else TipoAviso.Aviso, anunciar = false,
            )
        }
    }
}

/** Barra de herramientas. Sus botones no toman el foco: el teclado y la selección del campo se conservan. */
@Composable
private fun BarraFormato(
    contenido: TextoEnriquecido,
    seleccion: TextRange,
    activa: Int,
    alternarMarca: (Int) -> Unit,
    cambiarParrafo: ((FormatoParrafo) -> FormatoParrafo) -> Unit,
    quitarFormato: () -> Unit,
) {
    fun marcaActiva(marca: Int) = if (seleccion.collapsed) activa and marca != 0
        else contenido.todasTienen(seleccion.min, seleccion.max, marca)
    val parrafos = contenido.parrafosEn(seleccion.min, seleccion.max)
    val actual = contenido.parrafos[parrafos.first]
    fun todos(condicion: (FormatoParrafo) -> Boolean) = parrafos.all { condicion(contenido.parrafos[it]) }

    Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        FlowRow(verticalArrangement = Arrangement.Center) {
            listOf(
                Triple(Marca.NEGRITA, "Negrita", SpanStyle(fontWeight = FontWeight.Bold)),
                Triple(Marca.CURSIVA, "Cursiva", SpanStyle(fontStyle = FontStyle.Italic)),
                Triple(Marca.SUBRAYADO, "Subrayado", SpanStyle(textDecoration = TextDecoration.Underline)),
                Triple(Marca.TACHADO, "Tachado", SpanStyle(textDecoration = TextDecoration.LineThrough)),
            ).forEach { (marca, nombre, estilo) ->
                BotonFormato(nombre, marcaActiva(marca), femenino = nombre != "Subrayado" && nombre != "Tachado",
                    onClick = { alternarMarca(marca) }) {
                    Text(buildAnnotatedString { withStyle(estilo) { append(nombre.first().toString()) } },
                        style = MaterialTheme.typography.titleMedium)
                }
            }
            SeparadorBarra()
            val vinetas = todos { it.lista == Lista.Vinetas }
            BotonFormato("Lista con viñetas", vinetas, femenino = true,
                onClick = { cambiarParrafo { it.copy(lista = if (vinetas) Lista.Ninguna else Lista.Vinetas) } }) {
                Icon(IconoListaVinetas, contentDescription = null)
            }
            val numerada = todos { it.lista == Lista.Numerada }
            BotonFormato("Lista numerada", numerada, femenino = true,
                onClick = { cambiarParrafo { it.copy(lista = if (numerada) Lista.Ninguna else Lista.Numerada) } }) {
                Icon(IconoListaNumerada, contentDescription = null)
            }
            SeparadorBarra()
            Alineacion.entries.forEach { alineacion ->
                OpcionFormato(alineacion.etiqueta, actual.alineacion == alineacion,
                    onClick = { cambiarParrafo { it.copy(alineacion = alineacion) } }) {
                    Icon(iconoAlineacion(alineacion), contentDescription = null)
                }
            }
        }
        FlowRow(verticalArrangement = Arrangement.Center) {
            listOf(TamanoParrafo.Pequeno, TamanoParrafo.Normal, TamanoParrafo.Grande, TamanoParrafo.Titulo).forEach { tamano ->
                OpcionFormato("Tamaño ${tamano.etiqueta.lowercase()}", actual.tamano == tamano,
                    onClick = { cambiarParrafo { it.copy(tamano = tamano) } }) {
                    Text(tamano.etiqueta, style = MaterialTheme.typography.labelLarge)
                }
            }
            SeparadorBarra()
            TextButton(onClick = quitarFormato, modifier = Modifier.focusProperties { canFocus = false }) { Text("Quitar formato") }
        }
    }
}

@Composable
private fun SeparadorBarra() {
    VerticalDivider(Modifier.padding(horizontal = 4.dp, vertical = 12.dp).height(28.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun aspectoBoton(activo: Boolean): Triple<Color, Color, BorderStroke?> {
    val colores = MaterialTheme.colorScheme
    return if (activo) Triple(colores.primaryContainer, colores.onPrimaryContainer, BorderStroke(1.dp, colores.primary))
    else Triple(Color.Transparent, colores.onSurface, null)
}

/** Formato que se activa o desactiva. TalkBack lo anuncia, por ejemplo, como «Negrita, activada». */
@Composable
private fun BotonFormato(nombre: String, activo: Boolean, femenino: Boolean, onClick: () -> Unit, contenido: @Composable () -> Unit) {
    val (fondo, tinta, borde) = aspectoBoton(activo)
    val estado = when {
        activo && femenino -> "activada"
        activo -> "activado"
        femenino -> "desactivada"
        else -> "desactivado"
    }
    CasillaBarra(fondo, tinta, borde, contenido) {
        semantics { contentDescription = nombre; stateDescription = estado }
            .toggleable(value = activo, role = Role.Switch, onValueChange = { onClick() })
    }
}

/** Opción de un grupo excluyente (tamaño o alineación) de los párrafos seleccionados. */
@Composable
private fun OpcionFormato(nombre: String, seleccionada: Boolean, onClick: () -> Unit, contenido: @Composable () -> Unit) {
    val (fondo, tinta, borde) = aspectoBoton(seleccionada)
    CasillaBarra(fondo, tinta, borde, contenido) {
        semantics { contentDescription = nombre }
            .selectable(selected = seleccionada, role = Role.RadioButton, onClick = onClick)
    }
}

/**
 * Botón de la barra: 48 dp como mínimo, sin tomar el foco (el campo conserva cursor y selección) y
 * un único nodo de accesibilidad con nombre y estado; el contenido visible es solo decorativo.
 */
@Composable
private fun CasillaBarra(
    fondo: Color, tinta: Color, borde: BorderStroke?, contenido: @Composable () -> Unit,
    interaccion: Modifier.() -> Modifier,
) {
    val forma = MaterialTheme.shapes.small
    Box(
        Modifier.padding(2.dp).sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(forma).background(fondo, forma)
            .then(if (borde != null) Modifier.border(borde, forma) else Modifier)
            .focusProperties { canFocus = false }
            .interaccion()
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides tinta) {
            Box(Modifier.clearAndSetSemantics {}) { contenido() }
        }
    }
}

/**
 * Pinta el formato sobre el texto del campo sin cambiarlo. Las marcas de lista se añaden solo en
 * pantalla, y la correspondencia de posiciones mantiene el cursor y la selección en su sitio.
 */
private class TransformacionEnriquecida(private val contenido: TextoEnriquecido, private val estilos: EstilosParrafo) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        if (text.text != contenido.texto) return TransformedText(text, OffsetMapping.Identity)
        val texto = contenido.texto
        val inicios = iniciosParrafos(texto)
        val prefijos = prefijosLista(contenido.parrafos)
        if (!contenido.tieneFormato) return TransformedText(text, OffsetMapping.Identity)

        val acumulado = IntArray(inicios.size) // prefijos hasta el párrafo i, incluido
        var suma = 0
        prefijos.forEachIndexed { i, p -> suma += p.length; acumulado[i] = suma }

        val resultado = buildAnnotatedString {
            inicios.forEachIndexed { i, inicio ->
                val fin = if (i + 1 < inicios.size) inicios[i + 1] - 1 else texto.length
                val formato = contenido.parrafos[i]
                val desde = length
                if (prefijos[i].isNotEmpty()) append(prefijos[i])
                tramo(contenido, inicio, fin)
                if (i + 1 < inicios.size) append('\n')
                val hasta = length
                if (!formato.esNormal && hasta > desde) {
                    val estilo = estilos.de(formato.tamano)
                    addStyle(estilo.toSpanStyle(), desde, hasta)
                    addStyle(
                        ParagraphStyle(
                            textAlign = TextAlign.de(formato.alineacion),
                            lineHeight = estilo.lineHeight,
                            textIndent = if (formato.lista != Lista.Ninguna) TextIndent(restLine = 20.sp) else null,
                        ),
                        desde, hasta,
                    )
                }
            }
        }

        fun parrafoOriginal(posicion: Int): Int {
            var i = inicios.size - 1
            while (i > 0 && inicios[i] > posicion) i--
            return i
        }

        val mapa = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int {
                val o = offset.coerceIn(0, texto.length)
                return (o + acumulado[parrafoOriginal(o)]).coerceIn(0, resultado.length)
            }

            override fun transformedToOriginal(offset: Int): Int {
                var i = inicios.size - 1
                while (i > 0 && inicios[i] + acumulado[i] - prefijos[i].length > offset) i--
                return (offset - acumulado[i]).coerceIn(inicios[i], texto.length)
            }
        }
        return TransformedText(resultado, mapa)
    }
}

// ── Lectura ──

/**
 * Contenido de una lección para el alumno. Un cuerpo sin formato se muestra como siempre; uno con
 * formato se divide en párrafos para que TalkBack navegue por ellos y anuncie los títulos.
 */
@Composable
internal fun TextoEnriquecidoVista(cuerpo: String, modifier: Modifier = Modifier) {
    // El contenido guardado sin formato recibe títulos automáticos solo al mostrarse.
    val contenido = remember(cuerpo) { decodificarTexto(cuerpo).let { if (it.tieneFormato) it else formatoAutomatico(it.texto) } }
    if (!contenido.tieneFormato) {
        Text(cuerpo, modifier, style = MaterialTheme.typography.bodyLarge)
        return
    }
    val estilos = estilosParrafo()
    val inicios = remember(contenido) { iniciosParrafos(contenido.texto) }
    val prefijos = remember(contenido) { prefijosLista(contenido.parrafos) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        inicios.forEachIndexed { i, inicio ->
            val fin = if (i + 1 < inicios.size) inicios[i + 1] - 1 else contenido.texto.length
            val formato = contenido.parrafos[i]
            if (fin == inicio && formato.lista == Lista.Ninguna) {
                Spacer(Modifier.height(4.dp))
                return@forEachIndexed
            }
            val texto = remember(contenido, i) { buildAnnotatedString { tramo(contenido, inicio, fin) } }
            val estilo = estilos.de(formato.tamano)
            val alineacion = TextAlign.de(formato.alineacion)
            if (formato.lista == Lista.Ninguna) {
                Text(
                    texto,
                    Modifier.fillMaxWidth().then(if (formato.tamano == TamanoParrafo.Titulo) Modifier.semantics { heading() } else Modifier),
                    style = estilo, textAlign = alineacion,
                )
            } else {
                // La viñeta es decorativa; el número sí se lee. Cada elemento se anuncia como una unidad.
                Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                    Text(
                        prefijos[i].trimEnd(' '),
                        Modifier.width(28.dp).then(if (formato.lista == Lista.Vinetas) Modifier.clearAndSetSemantics {} else Modifier),
                        style = estilo, color = MaterialTheme.colorScheme.primary,
                    )
                    Text(texto, Modifier.weight(1f), style = estilo, textAlign = alineacion)
                }
            }
        }
    }
}

// ── Iconos sencillos dibujados aquí (material-icons-core no incluye los de formato) ──

private fun iconoDeBarras(nombre: String, vararg barras: FloatArray): ImageVector =
    ImageVector.Builder(nombre, 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            barras.forEach { (x, y, ancho, alto) ->
                moveTo(x, y); horizontalLineToRelative(ancho); verticalLineToRelative(alto); horizontalLineToRelative(-ancho); close()
            }
        }
    }.build()

private val IconoAlineacionIzquierda = iconoDeBarras("izquierda",
    floatArrayOf(3f, 5f, 18f, 2f), floatArrayOf(3f, 9f, 12f, 2f), floatArrayOf(3f, 13f, 18f, 2f), floatArrayOf(3f, 17f, 12f, 2f))
private val IconoAlineacionCentro = iconoDeBarras("centro",
    floatArrayOf(3f, 5f, 18f, 2f), floatArrayOf(6f, 9f, 12f, 2f), floatArrayOf(3f, 13f, 18f, 2f), floatArrayOf(6f, 17f, 12f, 2f))
private val IconoAlineacionDerecha = iconoDeBarras("derecha",
    floatArrayOf(3f, 5f, 18f, 2f), floatArrayOf(9f, 9f, 12f, 2f), floatArrayOf(3f, 13f, 18f, 2f), floatArrayOf(9f, 17f, 12f, 2f))
private val IconoListaVinetas = iconoDeBarras("vinetas",
    floatArrayOf(3f, 5f, 3f, 3f), floatArrayOf(8f, 5.5f, 13f, 2f), floatArrayOf(3f, 10.5f, 3f, 3f), floatArrayOf(8f, 11f, 13f, 2f),
    floatArrayOf(3f, 16f, 3f, 3f), floatArrayOf(8f, 16.5f, 13f, 2f))
// «1» y «2» con trazos rectos a la izquierda y una línea de texto junto a cada uno.
private val IconoListaNumerada = iconoDeBarras("numerada",
    floatArrayOf(4.5f, 3f, 2f, 7f), // 1
    floatArrayOf(3f, 13f, 5f, 1.6f), floatArrayOf(6.4f, 13f, 1.6f, 4f), floatArrayOf(3f, 16.2f, 5f, 1.6f),
    floatArrayOf(3f, 16.2f, 1.6f, 4f), floatArrayOf(3f, 19.4f, 5f, 1.6f), // 2
    floatArrayOf(11f, 5.5f, 10f, 2f), floatArrayOf(11f, 16f, 10f, 2f))

private fun iconoAlineacion(alineacion: Alineacion) = when (alineacion) {
    Alineacion.Izquierda -> IconoAlineacionIzquierda
    Alineacion.Centro -> IconoAlineacionCentro
    Alineacion.Derecha -> IconoAlineacionDerecha
}
