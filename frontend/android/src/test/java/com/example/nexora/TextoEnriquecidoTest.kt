package com.example.nexora

import com.example.nexora.ui.Alineacion
import com.example.nexora.ui.CambioTexto
import com.example.nexora.ui.FormatoParrafo
import com.example.nexora.ui.Lista
import com.example.nexora.ui.Marca
import com.example.nexora.ui.PREFIJO_FORMATO
import com.example.nexora.ui.TamanoParrafo
import com.example.nexora.ui.TextoEnriquecido
import com.example.nexora.ui.calcularCambio
import com.example.nexora.ui.codificarTexto
import com.example.nexora.ui.decodificarTexto
import com.example.nexora.ui.formatoAutomatico
import com.example.nexora.ui.textoPlano
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextoEnriquecidoTest {

    private fun idaYVuelta(t: TextoEnriquecido): TextoEnriquecido = decodificarTexto(codificarTexto(t))

    @Test
    fun textoAntiguoSinFormatoSeConservaIdentico() {
        val antiguos = listOf(
            "", "Hola", "Línea 1\nLínea 2\n\nPárrafo con «comillas», ñ y tildes: áéíóú.",
            "{\"no es\": \"formato de Nexora\"}", "**no es markdown** <b>ni html</b> https://ejemplo.com/a?b=1",
        )
        antiguos.forEach { cuerpo ->
            val leido = decodificarTexto(cuerpo)
            assertEquals(cuerpo, leido.texto)
            assertFalse(leido.tieneFormato)
            // Sin usar las herramientas, el cuerpo que se envía es exactamente el mismo texto.
            assertEquals(cuerpo, codificarTexto(leido))
        }
    }

    @Test
    fun formatoSeConservaAlGuardarYLeer() {
        val texto = "Título del módulo\nTexto con negrita y cursiva.\nUno\nDos\nCentrado"
        var t = TextoEnriquecido.plano(texto)
        val negrita = texto.indexOf("negrita")
        t = t.alternarMarca(negrita, negrita + "negrita".length, Marca.NEGRITA)
        val cursiva = texto.indexOf("cursiva")
        t = t.alternarMarca(cursiva, cursiva + "cursiva".length, Marca.CURSIVA or Marca.SUBRAYADO)
        t = t.conFormatoParrafo(0, 0) { it.copy(tamano = TamanoParrafo.Titulo) }
        val uno = texto.indexOf("Uno")
        t = t.conFormatoParrafo(uno, texto.indexOf("Dos")) { it.copy(lista = Lista.Numerada) }
        t = t.conFormatoParrafo(texto.length, texto.length) { it.copy(alineacion = Alineacion.Centro, tamano = TamanoParrafo.Grande) }

        val cuerpo = codificarTexto(t)
        assertTrue(cuerpo.startsWith(PREFIJO_FORMATO))
        // Es JSON válido y el texto legible queda íntegro.
        assertEquals(texto, JSONObject(cuerpo).getString("texto"))
        assertEquals(texto, textoPlano(cuerpo))

        val leido = idaYVuelta(t)
        assertEquals(texto, leido.texto)
        assertArrayEquals(t.marcas, leido.marcas)
        assertEquals(t.parrafos, leido.parrafos)
        assertEquals(TamanoParrafo.Titulo, leido.parrafos[0].tamano)
        assertEquals(Lista.Numerada, leido.parrafos[2].lista)
        assertEquals(Lista.Numerada, leido.parrafos[3].lista)
        assertEquals(FormatoParrafo(TamanoParrafo.Grande, Alineacion.Centro), leido.parrafos[4])
    }

    @Test
    fun caracteresEspecialesYComillasSobrevivenALaCodificacion() {
        val texto = "Comillas \"dobles\", barra \\ inversa, </script>, emoji 🎓, tab\tfin\n¿Qué tal? ¡Bien!"
        val t = TextoEnriquecido.plano(texto).alternarMarca(0, 8, Marca.TACHADO)
        val leido = idaYVuelta(t)
        assertEquals(texto, leido.texto)
        assertArrayEquals(t.marcas, leido.marcas)
    }

    @Test
    fun cuerpoDanadoONoReconocidoSeMuestraComoTextoPlano() {
        val danado = PREFIJO_FORMATO + "\"texto\": roto"
        assertEquals(danado, decodificarTexto(danado).texto)
        // Tramos fuera de rango no rompen la lectura.
        val fueraDeRango = PREFIJO_FORMATO + "\"texto\":\"abc\",\"marcas\":[[-5,99,1]],\"parrafos\":[[7,3,0,0]]}"
        val leido = decodificarTexto(fueraDeRango)
        assertEquals("abc", leido.texto)
        assertArrayEquals(intArrayOf(1, 1, 1), leido.marcas)
        assertEquals(listOf(FormatoParrafo.NORMAL), leido.parrafos)
    }

    @Test
    fun formatoSobreTextoVacioSeGuardaComoTextoPlano() {
        // Así la validación «Cada lección de texto necesita contenido» sigue funcionando igual.
        val t = TextoEnriquecido.plano("   ").alternarMarca(0, 3, Marca.NEGRITA)
        assertEquals("   ", codificarTexto(t))
    }

    @Test
    fun escribirHeredaLaMarcaActivaSinTocarElResto() {
        var t = TextoEnriquecido.plano("ab").alternarMarca(0, 1, Marca.NEGRITA)
        t = t.reemplazar(1, 1, "XY", Marca.CURSIVA)
        assertEquals("aXYb", t.texto)
        assertArrayEquals(intArrayOf(Marca.NEGRITA, Marca.CURSIVA, Marca.CURSIVA, 0), t.marcas)
    }

    @Test
    fun saltoDeLineaCreaParrafoQueHeredaListaYTituloPasaANormal() {
        var t = TextoEnriquecido.plano("Uno").conFormatoParrafo(0, 0) { it.copy(lista = Lista.Vinetas) }
        t = t.reemplazar(3, 3, "\nDos", 0)
        assertEquals(listOf(Lista.Vinetas, Lista.Vinetas), t.parrafos.map { it.lista })

        var titulo = TextoEnriquecido.plano("Título").conFormatoParrafo(0, 0) { it.copy(tamano = TamanoParrafo.Titulo) }
        titulo = titulo.reemplazar(6, 6, "\n", 0)
        assertEquals(listOf(TamanoParrafo.Titulo, TamanoParrafo.Normal), titulo.parrafos.map { it.tamano })
    }

    @Test
    fun borrarSaltoDeLineaUneParrafosConElFormatoDelPrimero() {
        var t = TextoEnriquecido.plano("A\nB\nC")
            .conFormatoParrafo(0, 0) { it.copy(alineacion = Alineacion.Derecha) }
            .conFormatoParrafo(2, 2) { it.copy(lista = Lista.Numerada) }
        t = t.reemplazar(1, 2, "", 0)
        assertEquals("AB\nC", t.texto)
        assertEquals(listOf(FormatoParrafo(alineacion = Alineacion.Derecha), FormatoParrafo.NORMAL), t.parrafos)
    }

    @Test
    fun alternarMarcaQuitaSoloSiTodoElTramoLaTiene() {
        var t = TextoEnriquecido.plano("abcd").alternarMarca(0, 2, Marca.NEGRITA)
        t = t.alternarMarca(0, 4, Marca.NEGRITA)
        assertTrue(t.todasTienen(0, 4, Marca.NEGRITA))
        t = t.alternarMarca(1, 3, Marca.NEGRITA)
        assertArrayEquals(intArrayOf(Marca.NEGRITA, 0, 0, Marca.NEGRITA), t.marcas)
    }

    @Test
    fun quitarFormatoNoCambiaElTexto() {
        val t = TextoEnriquecido.plano("Hola\nmundo")
            .alternarMarca(0, 10, Marca.TODAS)
            .conFormatoParrafo(0, 10) { it.copy(tamano = TamanoParrafo.Grande) }
            .quitarFormato(0, 10)
        assertEquals("Hola\nmundo", t.texto)
        assertFalse(t.tieneFormato)
    }

    @Test
    fun calcularCambioResuelveLetrasRepetidasConElCursor() {
        // Escribir una «a» entre dos «a»: el cursor indica que se insertó en la posición 1.
        assertEquals(CambioTexto(1, 1, 2), calcularCambio("aa", "aaa", 1, 1, 2))
        // Borrar hacia atrás la segunda «a» de «aaa».
        assertEquals(CambioTexto(1, 2, 1), calcularCambio("aaa", "aa", 2, 2, 1))
        // Sustituir una selección por texto pegado.
        assertEquals(CambioTexto(2, 5, 4), calcularCambio("abcdef", "abXYf", 2, 5, 4))
        // Autocorrección que cambia texto antes del cursor.
        assertEquals(CambioTexto(3, 4, 6), calcularCambio("helo", "hello ", 4, 4, 6))
    }

    @Test
    fun formatoAutomaticoMarcaComoTituloLosEncabezadosDeSeccion() {
        val texto = "Objetivo\nDistinguir la experiencia completa.\n\nResultado esperado\nUna lista de tres puntos.\n\n" +
            "NN/g · Experiencia de usuario\nhttps://www.nngroup.com/articles/definition-user-experience/\nPara la actividad, separa tres columnas."
        val auto = formatoAutomatico(texto)
        val titulos = auto.parrafos.withIndex().filter { it.value.tamano == TamanoParrafo.Titulo }.map { texto.split('\n')[it.index] }
        assertEquals(listOf("Objetivo", "Resultado esperado", "NN/g · Experiencia de usuario"), titulos)
        // Solo cambia la presentación: el texto, las marcas y lo que se guarda siguen igual.
        assertEquals(texto, auto.texto)
        assertTrue(auto.marcas.all { it == 0 })
        assertEquals(texto, codificarTexto(TextoEnriquecido.plano(texto)))
    }

    @Test
    fun formatoAutomaticoNoTocaFrasesEnlacesNiTextosDeUnSoloBloque() {
        assertFalse(formatoAutomatico("Responde las 12 preguntas.\nNecesitas 10 aciertos").tieneFormato)
        assertFalse(formatoAutomatico("Una frase completa.\nSigue aquí.\n\nOtra frase:\ncon dos puntos.").tieneFormato)
        assertFalse(formatoAutomatico("https://example.com\nTexto.\n\nSolo\n\nFinal").tieneFormato)
        assertFalse(formatoAutomatico("").tieneFormato)
    }
}
