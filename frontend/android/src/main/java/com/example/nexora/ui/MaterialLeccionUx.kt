package com.example.nexora.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.nexora.data.MaterialUx
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AccionesMaterialUx(
    titulo: String,
    material: MaterialUx,
    completada: Boolean,
    enviar: (List<Int>, (Boolean) -> Unit) -> Unit
) {
    var dialogo by rememberSaveable { mutableStateOf<String?>(null) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { dialogo = "pdf" }) { Text("Leer PDF") }
        if (!completada) Button(onClick = { dialogo = "test" }) { Text("Hacer test") }
    }

    when (dialogo) {
        "pdf" -> LectorMaterialUx(titulo, material.pdf) { dialogo = null }
        "test" -> TestMaterialUx(titulo, material, { dialogo = null }, enviar)
    }
}

@Composable
private fun TestMaterialUx(
    titulo: String,
    material: MaterialUx,
    cerrar: () -> Unit,
    enviar: (List<Int>, (Boolean) -> Unit) -> Unit
) {
    var respuestas by rememberSaveable { mutableStateOf(IntArray(material.preguntas.size) { -1 }) }
    var aviso by rememberSaveable { mutableStateOf<String?>(null) }
    var guardando by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!guardando) cerrar() },
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(titulo)
                aviso?.let { mensaje ->
                    Text(
                        mensaje,
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Text("Responde las tres preguntas. Necesitas acertar al menos dos.") }
                itemsIndexed(material.preguntas) { indice, pregunta ->
                    Column(Modifier.selectableGroup()) {
                        Text("${indice + 1}. ${pregunta.enunciado}", style = MaterialTheme.typography.titleSmall)
                        pregunta.opciones.forEachIndexed { opcion, texto ->
                            val marcada = respuestas[indice] == opcion
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .selectable(marcada, enabled = !guardando, role = Role.RadioButton) {
                                        respuestas = respuestas.copyOf().apply { set(indice, opcion) }
                                        aviso = null
                                    },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(selected = marcada, onClick = null, modifier = Modifier.padding(end = 8.dp))
                                Text(texto, Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = cerrar, enabled = !guardando) { Text("Cerrar") } },
        confirmButton = {
            Button(enabled = !guardando && respuestas.all { it >= 0 }, onClick = {
                val intento = respuestas.toList()
                if (!material.aprobado(intento)) {
                    aviso = "Aciertos: ${material.aciertos(intento)} de 3. Revisa el PDF e inténtalo de nuevo."
                } else {
                    guardando = true
                    enviar(intento) { guardado ->
                        guardando = false
                        if (guardado) cerrar() else aviso = "No se pudo guardar. Comprueba el progreso e inténtalo de nuevo."
                    }
                }
            }) { Text(if (guardando) "Guardando…" else "Corregir test") }
        }
    )
}

@Composable
private fun LectorMaterialUx(titulo: String, archivo: String, cerrar: () -> Unit) {
    val contexto = LocalContext.current.applicationContext
    val resultado by produceState<Result<Bitmap>?>(null, archivo) {
        value = withContext(Dispatchers.IO) {
            try {
                Result.success(renderizarPdf(contexto, archivo))
            } catch (error: IOException) {
                Result.failure(error)
            }
        }
    }
    Dialog(onDismissRequest = cerrar, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                BarraEditorial(titulo, cerrar)
                val documento = resultado
                val pagina = documento?.getOrNull()
                when {
                    pagina != null -> PaginaPdfUx(titulo, pagina)
                    documento == null -> EstadoEditorial("Cargando PDF…")
                    else -> EstadoEditorial("No se pudo abrir el PDF.")
                }
            }
        }
    }
}

@Composable
private fun PaginaPdfUx(titulo: String, pagina: Bitmap) {
    var zoom by rememberSaveable { mutableIntStateOf(1) }
    val imagen = remember(pagina) { pagina.asImageBitmap() }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { zoom-- }, enabled = zoom > 1) { Text("Reducir") }
        TextButton(onClick = { zoom++ }, enabled = zoom < 3) { Text("Ampliar") }
    }
    BoxWithConstraints(Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
        val ancho = maxWidth * zoom
        Box(Modifier.verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
            Image(imagen, "PDF de $titulo", Modifier.width(ancho).aspectRatio(pagina.width.toFloat() / pagina.height))
        }
    }
}

private fun renderizarPdf(contexto: Context, archivo: String): Bitmap {
    val copia = File.createTempFile("material-ux-", ".pdf", contexto.cacheDir)
    try {
        contexto.assets.open("ux-ui/$archivo").use { origen ->
            copia.outputStream().use { destino -> origen.copyTo(destino) }
        }
        ParcelFileDescriptor.open(copia, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { lector ->
                lector.openPage(0).use { pagina ->
                    val ancho = 1440
                    val alto = pagina.height * ancho / pagina.width
                    return Bitmap.createBitmap(ancho, alto, Bitmap.Config.ARGB_8888).apply {
                        eraseColor(Color.WHITE)
                        pagina.render(this, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }
        }
    } finally {
        copia.delete()
    }
}
