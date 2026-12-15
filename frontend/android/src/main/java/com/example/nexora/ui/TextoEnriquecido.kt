package com.example.nexora.ui

import org.json.JSONArray
import org.json.JSONObject

/*
 * Texto enriquecido de las lecciones, guardado en el mismo campo `body` que ya existe.
 *
 * Ktor guarda el cuerpo tal cual (solo limita su longitud a 50 000 caracteres), así que el formato
 * viaja dentro de esa misma cadena, sin campos, endpoints ni contratos nuevos:
 * - Un cuerpo sin formato se guarda exactamente como texto plano, igual que hasta ahora.
 * - Un cuerpo con formato es un objeto JSON que empieza por PREFIJO_FORMATO y contiene el texto,
 *   las marcas en línea por tramos y el formato de los párrafos que no son normales.
 * Cualquier cuerpo que no empiece por ese prefijo, o que no se pueda leer, se muestra como texto
 * plano: los contenidos antiguos no cambian.
 */

/** Marcas en línea como bits: un carácter puede tener varias a la vez. */
internal object Marca {
    const val NEGRITA = 1
    const val CURSIVA = 2
    const val SUBRAYADO = 4
    const val TACHADO = 8
    const val TODAS = NEGRITA or CURSIVA or SUBRAYADO or TACHADO
}

/** Tamaños predefinidos: no se admiten tamaños arbitrarios. */
internal enum class TamanoParrafo(val codigo: Int, val etiqueta: String) {
    Normal(0, "Normal"), Pequeno(1, "Pequeño"), Grande(2, "Grande"), Titulo(3, "Título");

    companion object {
        fun de(codigo: Int) = entries.firstOrNull { it.codigo == codigo } ?: Normal
    }
}

internal enum class Alineacion(val codigo: Int, val etiqueta: String) {
    Izquierda(0, "Alinear a la izquierda"), Centro(1, "Centrar"), Derecha(2, "Alinear a la derecha");

    companion object {
        fun de(codigo: Int) = entries.firstOrNull { it.codigo == codigo } ?: Izquierda
    }
}

internal enum class Lista(val codigo: Int) {
    Ninguna(0), Vinetas(1), Numerada(2);

    companion object {
        fun de(codigo: Int) = entries.firstOrNull { it.codigo == codigo } ?: Ninguna
    }
}

internal data class FormatoParrafo(
    val tamano: TamanoParrafo = TamanoParrafo.Normal,
    val alineacion: Alineacion = Alineacion.Izquierda,
    val lista: Lista = Lista.Ninguna,
) {
    val esNormal: Boolean get() = this == NORMAL

    companion object {
        val NORMAL = FormatoParrafo()
    }
}

/**
 * Texto con una marca por carácter y un formato por párrafo (los párrafos se separan con '\n').
 * Es inmutable: cada operación devuelve una copia.
 */
internal class TextoEnriquecido(val texto: String, val marcas: IntArray, val parrafos: List<FormatoParrafo>) {
    init {
        require(marcas.size == texto.length) { "Una marca por carácter" }
        require(parrafos.size == texto.count { it == '\n' } + 1) { "Un formato por párrafo" }
    }

    val tieneFormato: Boolean get() = marcas.any { it != 0 } || parrafos.any { !it.esNormal }

    /** Índice del párrafo que contiene la posición (0..texto.length). */
    fun parrafoDe(posicion: Int): Int {
        var indice = 0
        for (i in 0 until posicion.coerceIn(0, texto.length)) if (texto[i] == '\n') indice++
        return indice
    }

    /** Sustituye texto[inicio, finViejo) por [insertado], que recibe la [marca] indicada. */
    fun reemplazar(inicio: Int, finViejo: Int, insertado: String, marca: Int): TextoEnriquecido {
        val desde = inicio.coerceIn(0, texto.length)
        val hasta = finViejo.coerceIn(desde, texto.length)
        val nuevoTexto = texto.substring(0, desde) + insertado + texto.substring(hasta)
        val nuevasMarcas = IntArray(nuevoTexto.length)
        marcas.copyInto(nuevasMarcas, 0, 0, desde)
        nuevasMarcas.fill(marca and Marca.TODAS, desde, desde + insertado.length)
        marcas.copyInto(nuevasMarcas, desde + insertado.length, hasta, texto.length)

        val k = parrafoDe(desde)
        val borrados = (desde until hasta).count { texto[it] == '\n' }
        val nuevos = insertado.count { it == '\n' }
        // Un párrafo nuevo hereda lista, alineación y tamaño; tras un título se vuelve a texto normal.
        val heredado = parrafos[k].let { if (it.tamano == TamanoParrafo.Titulo) it.copy(tamano = TamanoParrafo.Normal) else it }
        val nuevosParrafos = parrafos.subList(0, k + 1) + List(nuevos) { heredado } + parrafos.subList(k + borrados + 1, parrafos.size)
        return TextoEnriquecido(nuevoTexto, nuevasMarcas, nuevosParrafos)
    }

    /** Si todos los caracteres (salvo saltos de línea) de [inicio, fin) tienen la marca. */
    fun todasTienen(inicio: Int, fin: Int, marca: Int): Boolean {
        var alguno = false
        for (i in inicio.coerceAtLeast(0) until fin.coerceAtMost(texto.length)) {
            if (texto[i] == '\n') continue
            alguno = true
            if (marcas[i] and marca == 0) return false
        }
        return alguno
    }

    /** Quita la marca si todo el tramo la tiene; si no, la añade a todo el tramo. */
    fun alternarMarca(inicio: Int, fin: Int, marca: Int): TextoEnriquecido {
        val quitar = todasTienen(inicio, fin, marca)
        val nuevas = marcas.copyOf()
        for (i in inicio.coerceAtLeast(0) until fin.coerceAtMost(texto.length)) {
            nuevas[i] = if (quitar) nuevas[i] and marca.inv() else nuevas[i] or marca
        }
        return TextoEnriquecido(texto, nuevas, parrafos)
    }

    /** Párrafos que toca el tramo [inicio, fin]. */
    fun parrafosEn(inicio: Int, fin: Int): IntRange = parrafoDe(minOf(inicio, fin))..parrafoDe(maxOf(inicio, fin))

    fun conFormatoParrafo(inicio: Int, fin: Int, cambio: (FormatoParrafo) -> FormatoParrafo): TextoEnriquecido {
        val rango = parrafosEn(inicio, fin)
        return TextoEnriquecido(texto, marcas, parrafos.mapIndexed { i, p -> if (i in rango) cambio(p) else p })
    }

    /** Quita las marcas del tramo y devuelve a normal sus párrafos. El texto no cambia. */
    fun quitarFormato(inicio: Int, fin: Int): TextoEnriquecido {
        val nuevas = marcas.copyOf()
        for (i in inicio.coerceAtLeast(0) until fin.coerceAtMost(texto.length)) nuevas[i] = 0
        val rango = parrafosEn(inicio, fin)
        return TextoEnriquecido(texto, nuevas, parrafos.mapIndexed { i, p -> if (i in rango) FormatoParrafo.NORMAL else p })
    }

    /** Marca que hereda lo que se escriba en [posicion]: la del carácter anterior del mismo párrafo. */
    fun marcaEn(posicion: Int): Int = when {
        posicion > 0 && posicion <= texto.length && texto[posicion - 1] != '\n' -> marcas[posicion - 1]
        posicion < texto.length && texto[posicion] != '\n' -> marcas[posicion]
        else -> 0
    }

    companion object {
        fun plano(texto: String) = TextoEnriquecido(texto, IntArray(texto.length), List(texto.count { it == '\n' } + 1) { FormatoParrafo.NORMAL })
    }
}

/** Posiciones de inicio de cada párrafo. */
internal fun iniciosParrafos(texto: String): IntArray {
    val inicios = ArrayList<Int>().apply { add(0) }
    texto.forEachIndexed { i, c -> if (c == '\n') inicios += i + 1 }
    return inicios.toIntArray()
}

internal const val PREFIJO_FORMATO = "{\"nexoraFormato\":1,"

/** Cadena para el campo `body`: texto plano si no hay formato, el objeto de formato en otro caso. */
internal fun codificarTexto(contenido: TextoEnriquecido): String {
    if (!contenido.tieneFormato || contenido.texto.isBlank()) return contenido.texto
    val salida = StringBuilder(contenido.texto.length + 64)
    salida.append(PREFIJO_FORMATO).append("\"texto\":").append(JSONObject.quote(contenido.texto)).append(",\"marcas\":[")
    var primero = true
    var i = 0
    while (i < contenido.texto.length) {
        val marca = contenido.marcas[i]
        var j = i
        while (j < contenido.texto.length && contenido.marcas[j] == marca) j++
        if (marca != 0) {
            if (!primero) salida.append(',')
            salida.append('[').append(i).append(',').append(j).append(',').append(marca).append(']')
            primero = false
        }
        i = j
    }
    salida.append("],\"parrafos\":[")
    primero = true
    contenido.parrafos.forEachIndexed { indice, p ->
        if (!p.esNormal) {
            if (!primero) salida.append(',')
            salida.append('[').append(indice).append(',').append(p.tamano.codigo).append(',')
                .append(p.alineacion.codigo).append(',').append(p.lista.codigo).append(']')
            primero = false
        }
    }
    return salida.append("]}").toString()
}

/** Lee un cuerpo guardado. Lo que no tenga el formato reconocible se trata como texto plano. */
internal fun decodificarTexto(cuerpo: String): TextoEnriquecido {
    if (!cuerpo.startsWith(PREFIJO_FORMATO)) return TextoEnriquecido.plano(cuerpo)
    return runCatching {
        val json = JSONObject(cuerpo)
        require(json.getInt("nexoraFormato") == 1)
        val texto = json.getString("texto")
        val marcas = IntArray(texto.length)
        json.optJSONArray("marcas")?.let { tramos ->
            for (n in 0 until tramos.length()) {
                val tramo: JSONArray = tramos.getJSONArray(n)
                val desde = tramo.getInt(0).coerceIn(0, texto.length)
                val hasta = tramo.getInt(1).coerceIn(desde, texto.length)
                marcas.fill(tramo.getInt(2) and Marca.TODAS, desde, hasta)
            }
        }
        val parrafos = MutableList(texto.count { it == '\n' } + 1) { FormatoParrafo.NORMAL }
        json.optJSONArray("parrafos")?.let { lista ->
            for (n in 0 until lista.length()) {
                val p: JSONArray = lista.getJSONArray(n)
                val indice = p.getInt(0)
                if (indice in parrafos.indices) {
                    parrafos[indice] = FormatoParrafo(TamanoParrafo.de(p.getInt(1)), Alineacion.de(p.getInt(2)), Lista.de(p.getInt(3)))
                }
            }
        }
        TextoEnriquecido(texto, marcas, parrafos)
    }.getOrElse { TextoEnriquecido.plano(cuerpo) }
}

/** Texto legible de un cuerpo, sin marcas internas: para buscar enlaces o comprobar si está vacío. */
internal fun textoPlano(cuerpo: String): String = decodificarTexto(cuerpo).texto

/** Tramo sustituido por una edición del campo: texto[inicio, finViejo) pasa a nuevo[inicio, finNuevo). */
internal data class CambioTexto(val inicio: Int, val finViejo: Int, val finNuevo: Int)

/**
 * Deduce qué tramo cambió. Usa la selección anterior y el cursor nuevo para resolver los casos
 * ambiguos (letras repetidas) al escribir, pegar, sustituir la selección o borrar hacia atrás.
 */
internal fun calcularCambio(viejo: String, nuevo: String, selInicio: Int, selFin: Int, cursor: Int): CambioTexto {
    val ini = selInicio.coerceIn(0, viejo.length)
    val fin = selFin.coerceIn(ini, viejo.length)
    // Escribir, pegar o sustituir la selección: lo que rodea la selección anterior no cambia.
    val finSeleccion = nuevo.length - (viejo.length - fin)
    if (finSeleccion >= ini && nuevo.regionMatches(0, viejo, 0, ini) &&
        nuevo.regionMatches(finSeleccion, viejo, fin, viejo.length - fin)
    ) {
        return CambioTexto(ini, fin, finSeleccion)
    }
    // Borrar hacia atrás con el cursor colapsado.
    if (ini == fin && cursor in 0 until ini && viejo.length - nuevo.length == ini - cursor &&
        nuevo.regionMatches(0, viejo, 0, cursor) && nuevo.regionMatches(cursor, viejo, ini, viejo.length - ini)
    ) {
        return CambioTexto(cursor, ini, cursor)
    }
    // Caso general (autocorrección, borrado hacia delante): prefijo y sufijo comunes.
    val minimo = minOf(viejo.length, nuevo.length)
    var prefijo = 0
    while (prefijo < minimo && viejo[prefijo] == nuevo[prefijo]) prefijo++
    var sufijo = 0
    while (sufijo < minimo - prefijo && viejo[viejo.length - 1 - sufijo] == nuevo[nuevo.length - 1 - sufijo]) sufijo++
    return CambioTexto(prefijo, viejo.length - sufijo, nuevo.length - sufijo)
}

/**
 * Formato solo de presentación para contenido antiguo en texto plano, sin tocar lo guardado: en un
 * texto con varios bloques separados por una línea en blanco, la primera línea de cada bloque se
 * muestra como título cuando es corta, tiene texto debajo, no termina como una frase y no es un
 * enlace (por ejemplo «Objetivo» o «Resultado esperado»). Lo demás se queda como estaba.
 */
internal fun formatoAutomatico(texto: String): TextoEnriquecido {
    val plano = TextoEnriquecido.plano(texto)
    if (!texto.contains("\n\n")) return plano
    val lineas = texto.split('\n')
    val parrafos = lineas.mapIndexed { i, linea ->
        val limpia = linea.trim()
        val esTitulo = limpia.isNotEmpty() && limpia.length <= 80 &&
            (i == 0 || lineas[i - 1].isBlank()) &&
            i + 1 < lineas.size && lineas[i + 1].isNotBlank() &&
            limpia.last() !in ".,;:" && !limpia.startsWith("http")
        if (esTitulo) FormatoParrafo.NORMAL.copy(tamano = TamanoParrafo.Titulo) else FormatoParrafo.NORMAL
    }
    return TextoEnriquecido(texto, plano.marcas, parrafos)
}
