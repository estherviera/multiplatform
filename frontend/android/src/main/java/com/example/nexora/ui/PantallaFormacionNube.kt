package com.example.nexora.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.nexora.BuildConfig
import com.example.nexora.data.CursoNube
import com.example.nexora.data.LeccionNube
import com.example.nexora.data.MatriculaNube
import com.example.nexora.data.https
import java.net.URI

@Composable
internal fun PantallaFormacionNube(modelo: FormacionNubeViewModel = viewModel()) {
    val estado by modelo.estado.collectAsStateWithLifecycle()
    if (!modelo.configurada) {
        Text("Configura las URL HTTPS de Ktor y Supabase Auth y la clave publicable.",
            Modifier.safeDrawingPadding().padding(16.dp))
        return
    }

    val curso = estado.seleccionado
    val disponible = !estado.cargando
    BackHandler(curso != null && disponible, onBack = modelo::volver)
    LazyColumn(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Nexora", style = MaterialTheme.typography.headlineMedium)
            if (curso == null) {
                Column {
                    SeccionNube.entries.chunked(2).forEach { fila ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            fila.forEach { seccion ->
                                TextButton(enabled = disponible, onClick = { modelo.cargar(seccion) }) {
                                    Text(seccion.titulo)
                                }
                            }
                        }
                    }
                }
            } else {
                TextButton(enabled = disponible, onClick = modelo::volver) { Text("Volver") }
            }
        }
        if (estado.cargando) item { CircularProgressIndicator() }
        estado.error?.let { error ->
            item {
                Text(error, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = {
                    if (curso == null) modelo.cargar(estado.seccion) else modelo.abrir(curso)
                }) { Text("Actualizar") }
            }
        }
        if (curso != null) {
            detalle(curso, estado, modelo)
        } else {
            if (estado.autenticado) item {
                TextButton(enabled = disponible, onClick = modelo::salir) { Text("Cerrar sesión") }
            }
            when (estado.seccion) {
                SeccionNube.Inicio -> {
                    if (estado.matriculas.isNotEmpty()) {
                        item { Text("Continúa aprendiendo", style = MaterialTheme.typography.titleLarge) }
                        matriculas(estado, modelo)
                    }
                    item { Text("Catálogo", style = MaterialTheme.typography.titleLarge) }
                    if (estado.cursos.isEmpty() && disponible && estado.error == null) item { Text("No hay cursos publicados.") }
                    items(estado.cursos, key = { "catalogo-${it.id}" }) { CursoEnlace(it, disponible, modelo::abrir) }
                }
                SeccionNube.Grupos -> {
                    if (estado.cursos.isEmpty() && disponible && estado.error == null) item { Text("No hay grupos con cursos publicados.") }
                    estado.cursos.groupBy { it.empresa }.forEach { (empresa, cursos) ->
                        item { Text(empresa, style = MaterialTheme.typography.titleLarge) }
                        items(cursos, key = { it.id }) { CursoEnlace(it, disponible, modelo::abrir) }
                    }
                }
                SeccionNube.MisCursos -> {
                    if (!estado.autenticado) item { AccesoNube(disponible, modelo::entrar) }
                    else if (estado.matriculas.isEmpty() && disponible && estado.error == null) item {
                        Text("Todavía no tienes matrículas.")
                    }
                    matriculas(estado, modelo)
                }
                SeccionNube.Gestion -> {
                    if (!estado.autenticado) item { AccesoNube(disponible, modelo::entrar) }
                    estado.gestion?.let { gestion ->
                        if (!gestion.acceso) item { Text("Tu cuenta no tiene acceso a la gestión de cursos.") }
                        else {
                            if (gestion.titulos.isEmpty()) item { Text("Tu inventario de cursos está vacío.") }
                            items(gestion.titulos) { Text(it) }
                            if (https(BuildConfig.NEXORA_ADMINURL)) item {
                                val uri = LocalUriHandler.current
                                Button(onClick = { uri.openUri(BuildConfig.NEXORA_ADMINURL) }) {
                                    Text("Abrir administración web")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.matriculas(estado: EstadoFormacionNube, modelo: FormacionNubeViewModel) {
    items(estado.matriculas, key = { "matricula-${it.cursoId}" }) { matricula ->
        val curso = estado.cursos.find { it.id == matricula.cursoId } ?: matricula.comoCurso()
        CursoEnlace(curso, !estado.cargando, modelo::abrir)
    }
}

private fun MatriculaNube.comoCurso() = CursoNube(cursoId, titulo, "", "", 0)

@Composable
private fun CursoEnlace(curso: CursoNube, disponible: Boolean, abrir: (CursoNube) -> Unit) {
    TextButton(onClick = { abrir(curso) }, enabled = disponible) { Text(curso.titulo) }
}

private fun LazyListScope.detalle(curso: CursoNube, estado: EstadoFormacionNube, modelo: FormacionNubeViewModel) {
    item {
        Text(curso.titulo, style = MaterialTheme.typography.headlineSmall)
        if (curso.descripcion.isNotEmpty()) Text(curso.descripcion)
    }
    val aprendizaje = estado.aprendizaje
    if (aprendizaje == null) {
        item {
            if (!estado.autenticado) AccesoNube(!estado.cargando, modelo::entrar)
            else if (estado.matriculas.any { it.cursoId == curso.id }) {
                TextButton(enabled = !estado.cargando, onClick = { modelo.abrir(curso) }) { Text("Abrir temario") }
            } else if (curso.precio == 0L) {
                Button(enabled = !estado.cargando, onClick = modelo::matricular) { Text("Matricularme") }
            } else {
                Text("La compra de este curso está disponible en Expo.")
            }
        }
        return
    }
    val completadas = aprendizaje.modulos.flatMap { it.lecciones }
        .filter { it.id in aprendizaje.completadas }.map { it.clave }.toSet()
    item { Text("${aprendizaje.porcentaje} % completado") }
    aprendizaje.modulos.forEach { modulo ->
        item { Text(modulo.titulo, style = MaterialTheme.typography.titleLarge) }
        items(modulo.lecciones, key = { it.id }) { leccion ->
            LeccionNubeVista(
                leccion, leccion.id in aprendizaje.completadas,
                leccion.requiere == null || leccion.requiere in completadas,
                aprendizaje.editable && !estado.cargando, aprendizaje.ultimoResultado[leccion.id],
            ) { respuestas -> modelo.completar(leccion, respuestas) }
        }
    }
}

@Composable
private fun LeccionNubeVista(
    leccion: LeccionNube, completada: Boolean, habilitada: Boolean, editable: Boolean, resultado: Int?,
    completar: (List<Int>?) -> Unit,
) {
    var abierta by remember(leccion.id) { mutableStateOf(false) }
    Column {
        TextButton(onClick = { abierta = !abierta }) { Text(leccion.titulo) }
        if (!abierta) return
        Text(leccion.contenido)
        val uri = LocalUriHandler.current
        val referencias = Regex("""https://[^\s]+""").findAll(leccion.contenido).map { it.value }.toList()
        (listOfNotNull(leccion.recurso) + referencias).distinct().filter { value ->
            runCatching { URI(value).let { it.scheme == "https" && it.host != null && it.userInfo == null } }
                .getOrDefault(false)
        }.forEach { url ->
            TextButton(onClick = { uri.openUri(url) }) { Text(url) }
        }
        if (resultado != null) Text("Último intento: $resultado %")
        when {
            completada -> Text("Completada")
            !habilitada -> Text("Completa la actividad anterior.")
            leccion.preguntas.isEmpty() -> Button(enabled = editable, onClick = { completar(null) }) {
                Text("Marcar como completada")
            }
            else -> {
                var respuestas by remember(leccion.id) { mutableStateOf<Map<Int, Int>>(emptyMap()) }
                leccion.preguntas.forEachIndexed { index, pregunta ->
                    Text(pregunta.titulo)
                    pregunta.opciones.forEachIndexed { opcion, etiqueta ->
                        TextButton(enabled = editable, onClick = { respuestas = respuestas + (index to opcion) }) {
                            RadioButton(selected = respuestas[index] == opcion, onClick = null, enabled = editable)
                            Text(etiqueta, Modifier.padding(start = 8.dp))
                        }
                    }
                }
                Button(
                    enabled = editable && respuestas.size == leccion.preguntas.size,
                    onClick = { completar(leccion.preguntas.indices.map(respuestas::getValue)) },
                ) { Text("Enviar respuestas") }
            }
        }
    }
}

@Composable
private fun AccesoNube(disponible: Boolean, entrar: (String, String) -> Unit) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    Column {
        Text("Inicia sesión con tu cuenta de Nexora")
        OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(),
            label = { Text("Correo") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
        OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(),
            label = { Text("Contraseña") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        Button(enabled = disponible && email.isNotBlank() && password.isNotEmpty(), onClick = {
            entrar(email, password)
            password = ""
        }) { Text("Iniciar sesión") }
    }
}
