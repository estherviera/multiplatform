package com.example.nexora.data

import org.json.JSONObject

/** Branding público de una empresa, ya saneado: texto plano acotado y colores #RRGGBB. */
internal data class BrandingNube(
    val nombre: String? = null,
    val lema: String? = null,
    val colorPrimario: String? = null,
    val colorSecundario: String? = null,
    val colorAcento: String? = null,
) {
    val acento: String? get() = colorAcento ?: colorPrimario
}

internal data class EntradaTaxonomia(val id: String, val etiqueta: String)
internal data class TaxonomiaNube(val categorias: List<EntradaTaxonomia>, val temas: List<EntradaTaxonomia>)
internal data class FiltroCatalogo(val categoria: String? = null, val tema: String? = null)

/** Catálogo público: no envía token. */
internal class CatalogoNube(private val cliente: ClienteNube) {

    suspend fun pagina(filtro: FiltroCatalogo, offset: Int, limite: Int = TAMANO_PAGINA): Pagina<CursoNube> {
        val consulta = buildString {
            append("/catalog/courses?")
            filtro.categoria?.let { append("categoryId=${codificar(it)}&") }
            filtro.tema?.let { append("topicId=${codificar(it)}&") }
        }.removeSuffix("&").removeSuffix("?")
        return cliente.pagina(consulta, null, offset, limite, ::cursoCatalogo)
    }

    suspend fun taxonomia(): TaxonomiaNube {
        val json = cliente.ktor("/catalog/taxonomy", null)
        fun entradas(campo: String) = json.objetos(campo).map { EntradaTaxonomia(it.uuid("id"), it.getString("label")) }
        return TaxonomiaNube(entradas("categories"), entradas("topics"))
    }

    companion object {
        const val TAMANO_PAGINA = 12
    }
}

internal fun cursoCatalogo(row: JSONObject): CursoNube {
    val moneda = row.getString("currency")
    require(Regex("[A-Z]{3}").matches(moneda)) { "Moneda no válida" }
    val precio = row.getLong("priceMinor")
    require(precio >= 0) { "Precio no válido" }
    return CursoNube(
        id = row.uuid("id"),
        titulo = row.getString("title"),
        empresa = row.getString("companyName"),
        descripcion = row.textoOpcional("description").orEmpty(),
        precio = precio,
        empresaId = row.uuid("companyId"),
        moneda = moneda,
        categoria = row.textoOpcional("categoryId"),
        temas = row.textos("topicIds"),
        branding = row.optJSONObject("companyBranding")?.let(::brandingSeguro),
    )
}

private val colorHex = Regex("#[0-9A-Fa-f]{6}")
private val textoInseguro = Regex("[\\u0000-\\u001F\\u007F<>]")

private fun textoPlano(json: JSONObject, campo: String, maximo: Int): String? =
    json.textoOpcional(campo)?.trim()?.takeIf { it.isNotEmpty() && it.length <= maximo && !textoInseguro.containsMatchIn(it) }

private fun color(json: JSONObject, campo: String): String? = json.textoOpcional(campo)?.trim()?.takeIf(colorHex::matches)

/** Igual que parseSafeCompanyBranding de Expo: descarta lo que no sea texto plano o color válido. */
internal fun brandingSeguro(json: JSONObject): BrandingNube? {
    val branding = BrandingNube(
        textoPlano(json, "displayName", 120), textoPlano(json, "tagline", 180),
        color(json, "primaryColor"), color(json, "secondaryColor"), color(json, "accentColor"),
    )
    return branding.takeIf { it != BrandingNube() }
}

internal fun precioTexto(minor: Long, moneda: String) =
    if (minor == 0L) "Gratis" else "%d,%02d %s".format(minor / 100, minor % 100, moneda)
