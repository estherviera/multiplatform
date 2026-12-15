package com.example.nexora.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.nexora.data.EmpresaPropia
import com.example.nexora.data.etiquetaRol

private enum class ModoAcceso(val titulo: String) { Entrar("Iniciar sesión"), Registrar("Crear cuenta") }

/** Acceso con Supabase Auth. Las contraseñas nunca se guardan: solo el token de renovación, cifrado. */
@Composable
internal fun PantallaAcceso(cuenta: CuentaNubeViewModel) {
    val operacion by cuenta.operacion.collectAsStateWithLifecycle()
    var modo by rememberSaveable { mutableStateOf(ModoAcceso.Entrar) }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val disponible = !operacion.ocupado
    val correoValido = email.trim().let { it.contains('@') && it.length <= 320 }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ModoAcceso.entries.forEach {
                FilterChip(selected = modo == it, onClick = { modo = it; cuenta.limpiarAvisos() }, label = { Text(it.titulo) })
            }
        }
        OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), label = { Text("Correo") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
        OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Contraseña") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            supportingText = if (modo == ModoAcceso.Registrar) ({ Text("Mínimo 8 caracteres.") }) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        when (modo) {
            ModoAcceso.Entrar -> Button(enabled = disponible && correoValido && password.isNotEmpty(), onClick = {
                cuenta.entrar(email, password); password = ""
            }) { Text("Iniciar sesión") }
            ModoAcceso.Registrar -> {
                Text("La cuenta nueva entra como cliente, sin acceso a ninguna empresa. Solo una invitación aceptada " +
                    "desde Perfil da acceso a una empresa.", style = MaterialTheme.typography.bodySmall)
                Button(enabled = disponible && correoValido && password.length >= 8, onClick = {
                    cuenta.registrar(email, password); password = ""
                }) { Text("Crear cuenta") }
            }
        }
        if (modo == ModoAcceso.Entrar) {
            Text("¿Olvidaste la contraseña? Nexora no envía correos: pide a la administración que la restablezca.",
                style = MaterialTheme.typography.bodySmall)
        }
        BloqueOperacion(cuenta, cuenta)
    }
}

@Composable
internal fun PantallaCuentaNube(
    cuenta: CuentaNubeViewModel,
    perfil: PerfilNubeViewModel,
    formacion: FormacionNubeViewModel,
    abrirCursos: () -> Unit,
    abrirUsuarios: () -> Unit,
    abrirTutor: () -> Unit,
    abrirInformes: () -> Unit,
    migracion: MigracionViewModel = viewModel(),
) {
    ConCargaCentrada(cuenta, perfil, migracion) {
        ContenidoCuentaNube(cuenta, perfil, formacion, abrirCursos, abrirUsuarios, abrirTutor, abrirInformes, migracion)
    }
}

@Composable
private fun ContenidoCuentaNube(
    cuenta: CuentaNubeViewModel,
    perfil: PerfilNubeViewModel,
    formacion: FormacionNubeViewModel,
    abrirCursos: () -> Unit,
    abrirUsuarios: () -> Unit,
    abrirTutor: () -> Unit,
    abrirInformes: () -> Unit,
    migracion: MigracionViewModel,
) {
    val usuario by cuenta.usuario.collectAsStateWithLifecycle()
    val sesion = usuario ?: run {
        LazyColumn(contentPadding = PaddingValues(vertical = 12.dp)) {
            item { TituloEditorial("Tu cuenta", "Inicia sesión o crea una cuenta de Nexora.") }
            item { PantallaAcceso(cuenta) }
            item(key = "apariencia") { ApartadoPerfil { SelectorTema() } }
        }
        return
    }
    val invitaciones by cuenta.invitaciones.collectAsStateWithLifecycle()
    val operacion by cuenta.operacion.collectAsStateWithLifecycle()
    val estadoPerfil by perfil.estado.collectAsStateWithLifecycle()
    val opPerfil by perfil.operacion.collectAsStateWithLifecycle()
    var nueva by remember { mutableStateOf("") }
    var nombre by rememberSaveable(estadoPerfil.perfil?.nombre) { mutableStateOf(estadoPerfil.perfil?.nombre.orEmpty()) }
    LaunchedEffect(sesion.usuarioId) { cuenta.cargarInvitaciones() }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
        item {
            CabeceraEditorial(estadoPerfil.perfil?.nombre ?: sesion.email, sesion.email,
                etiqueta = if (sesion.nivel == "aal2") "Identidad verificada con autenticador" else "Sesión con contraseña")
            BloqueOperacion(cuenta, cuenta)
        }
        item { ApartadoPerfil {
            Text("Perfil", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(nombre, { nombre = it.take(120) }, Modifier.fillMaxWidth(), label = { Text("Nombre visible") },
                singleLine = true, supportingText = { Text("Aparece en tus certificados y en las empresas.") })
            Button(enabled = !opPerfil.ocupado && nombre.isNotBlank() && nombre.trim() != estadoPerfil.perfil?.nombre,
                onClick = { perfil.guardarNombre(nombre) }) { Text("Guardar nombre") }
            BloqueOperacion(perfil, cuenta)
        } }
        item(key = "apariencia") { ApartadoPerfil { SelectorTema() } }
        item { ApartadoPerfil {
            OutlinedButton(onClick = abrirTutor) { Text("Conversaciones con tutores") }
        } }
        // Formación, organización y administración; una cuenta de cliente no gestiona contenido de empresas.
        val gestiona = estadoPerfil.admin.cursos || estadoPerfil.admin.usuarios || estadoPerfil.admin.informes
        if (gestiona) {
            item { ApartadoPerfil {
                HorizontalDivider()
                Text("Administración", style = MaterialTheme.typography.titleMedium)
                if (estadoPerfil.admin.cursos) OutlinedButton(onClick = abrirCursos) { Text("Gestión de cursos") }
                if (estadoPerfil.admin.usuarios) OutlinedButton(onClick = abrirUsuarios) { Text("Usuarios y empresas") }
                if (estadoPerfil.admin.informes) OutlinedButton(onClick = abrirInformes) { Text("Informes y auditoría") }
            } }
        }
        item { ApartadoPerfil {
            HorizontalDivider()
            Text("Invitaciones pendientes", style = MaterialTheme.typography.titleMedium)
        } }
        if (invitaciones.isEmpty()) item { Text("No tienes invitaciones pendientes.") }
        items(invitaciones, key = { it.id }) { invitacion ->
            Column {
                Text("${invitacion.empresa} · ${etiquetaRol[invitacion.rol] ?: invitacion.rol}")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !operacion.ocupado, onClick = {
                        // Al aceptar cambian los permisos: se recargan catálogo, matrículas y paneles.
                        cuenta.responder(invitacion, true) { formacion.cargar(); perfil.cargar() }
                    }) { Text("Aceptar") }
                    OutlinedButton(enabled = !operacion.ocupado, onClick = { cuenta.responder(invitacion, false) }) { Text("Rechazar") }
                }
            }
        }
        item { ApartadoPerfil {
            HorizontalDivider()
            Text("Cambiar contraseña", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(nueva, { nueva = it }, Modifier.fillMaxWidth(), label = { Text("Nueva contraseña") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                supportingText = { Text("Al guardarla se cierran todas tus sesiones.") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            Button(enabled = !operacion.ocupado && nueva.length >= 8, onClick = { cuenta.cambiarPassword(nueva); nueva = "" }) {
                Text("Guardar contraseña")
            }
        } }
        estadoPerfil.preferencias?.let { preferencias ->
            item { ApartadoPerfil {
                HorizontalDivider()
                Text("Preferencias de avisos", style = MaterialTheme.typography.titleMedium)
                val ocupado = opPerfil.ocupado
                FilaInterruptor("Avisos en la app", preferencias.activos, !ocupado) { perfil.guardarPreferencias(preferencias.copy(activos = it)) }
                FilaInterruptor("Invitaciones", preferencias.invitaciones, !ocupado && preferencias.activos) {
                    perfil.guardarPreferencias(preferencias.copy(invitaciones = it))
                }
                FilaInterruptor("Certificados", preferencias.certificados, !ocupado && preferencias.activos) {
                    perfil.guardarPreferencias(preferencias.copy(certificados = it))
                }
                FilaInterruptor("Comunidad", preferencias.comunidad, !ocupado && preferencias.activos) {
                    perfil.guardarPreferencias(preferencias.copy(comunidad = it))
                }
            } }
        }
        // Subir contenido local exige ser formador u organizador en una empresa.
        if (gestiona) item { ApartadoPerfil {
            HorizontalDivider()
            SeccionMigracion(migracion, cuenta)
        } }
        item { ApartadoPerfil {
            HorizontalDivider()
            TextButton(enabled = !operacion.ocupado, onClick = cuenta::salir) { Text("Cerrar sesión") }
        } }
    }
}

/** Contenido creado en Room antes de usar Supabase. Nada se borra del dispositivo. */
@Composable
private fun SeccionMigracion(modelo: MigracionViewModel, cuenta: CuentaNubeViewModel) {
    val estado by modelo.estado.collectAsStateWithLifecycle()
    val empresas by modelo.empresas.collectAsStateWithLifecycle()
    val operacion by modelo.operacion.collectAsStateWithLifecycle()
    var empresa by remember { mutableStateOf<EmpresaPropia?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Datos de este dispositivo", style = MaterialTheme.typography.titleMedium)
        Text("Sube a Nexora los cursos, publicaciones, vídeos y enlaces creados en este dispositivo. " +
            "Para invitar a otra persona, pídele que cree su cuenta en la app y acepte la invitación en Perfil.")
        val actual = estado
        if (actual == null) {
            Button(enabled = !operacion.ocupado, onClick = modelo::cargar) { Text("Revisar datos locales") }
            BloqueOperacion(modelo, cuenta)
            return@Column
        }
        BloqueOperacion(modelo, cuenta)
        if (empresas.isEmpty()) {
            Text("Tu cuenta no tiene membresías activas. Pide una invitación como formador u organizador.")
            return@Column
        }
        Text("Empresa de destino")
        Column {
            empresas.forEach {
                FilterChip(selected = empresa == it, onClick = { empresa = it },
                    label = { Text("${it.nombre} · ${etiquetaRol[it.rol] ?: it.rol}") })
            }
        }
        val destino = empresa
        if (actual.cursos.isEmpty()) Text("No hay cursos creados en este dispositivo para subir.")
        actual.cursos.forEach { curso ->
            val migrado = actual.migrados[curso.id]
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(curso.titulo, Modifier.weight(1f))
                if (migrado != null) Text("Subido")
                else Button(enabled = destino != null && !operacion.ocupado, onClick = { modelo.subirCurso(curso, destino!!) }) {
                    Text("Subir")
                }
            }
        }
        listOf("Publicaciones" to actual.publicaciones, "Vídeos" to actual.videos, "Recursos" to actual.recursos).forEach { (grupo, lista) ->
            if (lista.isNotEmpty()) Text(grupo, style = MaterialTheme.typography.titleSmall)
            lista.forEach { elemento ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(elemento.titulo)
                        Text(elemento.motivo ?: elemento.detalle, style = MaterialTheme.typography.bodySmall)
                    }
                    when {
                        elemento.clave in actual.subidos -> Text("Subido")
                        elemento.motivo == null -> Button(enabled = destino != null && !operacion.ocupado,
                            onClick = { modelo.subirElemento(elemento, destino!!) }) { Text("Subir") }
                    }
                }
            }
        }
        if (actual.usuarios.isEmpty()) Text("No hay cuentas locales.")
        actual.usuarios.forEach { email ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(email, Modifier.weight(1f))
                if (email in actual.invitados) Text("Invitada")
                else OutlinedButton(enabled = destino != null && !operacion.ocupado, onClick = { modelo.invitar(email, destino!!) }) {
                    Text("Invitar")
                }
            }
        }
    }
}

@Composable
private fun FilaInterruptor(texto: String, activo: Boolean, habilitado: Boolean, cambiar: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value = activo, enabled = habilitado, role = Role.Switch, onValueChange = cambiar),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(texto)
        Switch(checked = activo, onCheckedChange = null, enabled = habilitado)
    }
}

/** Apartado de Perfil: aire por encima para separarlo del anterior y entre sus propios elementos. */
@Composable
private fun ApartadoPerfil(contenido: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = contenido)
}
