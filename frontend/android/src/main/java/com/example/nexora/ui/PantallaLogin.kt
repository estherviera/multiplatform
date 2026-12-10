package com.example.nexora.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun PantallaLogin(authViewModel: AuthViewModel, irARegistro: () -> Unit, alEntrar: () -> Unit) {
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val usuario by authViewModel.usuario.collectAsStateWithLifecycle()
    val cargando by authViewModel.cargando.collectAsStateWithLifecycle()
    val error by authViewModel.error.collectAsStateWithLifecycle()

    LaunchedEffect(usuario) {
        if (usuario != null) alEntrar()
    }

    MarcoAcceso("Iniciar sesión", "Accede a tus comunidades y continúa con tus cursos.") {
        CampoCorreo(email, { email = it }, cargando)
        CampoContrasena("Contraseña", password, { password = it }, cargando)
        error?.let { AvisoEditorial(it, error = true) }
        Button(
            onClick = { authViewModel.login(email, password) },
            enabled = !cargando,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            shape = MaterialTheme.shapes.small
        ) {
            Text(if (cargando) "Iniciando sesión…" else "Iniciar sesión")
        }
        TextButton(onClick = irARegistro, enabled = !cargando) { Text("Crear una cuenta") }
    }
}

@Composable
fun PantallaRegistro(authViewModel: AuthViewModel, volver: () -> Unit, alEntrar: () -> Unit) {
    var nombre by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var password2 by remember { mutableStateOf("") }
    val usuario by authViewModel.usuario.collectAsStateWithLifecycle()
    val cargando by authViewModel.cargando.collectAsStateWithLifecycle()
    val error by authViewModel.error.collectAsStateWithLifecycle()

    LaunchedEffect(usuario) {
        if (usuario != null) alEntrar()
    }

    MarcoAcceso("Crear cuenta", "Tu cuenta se guarda en este dispositivo.") {
        OutlinedTextField(
            value = nombre,
            onValueChange = { nombre = it },
            label = { Text("Nombre") },
            singleLine = true,
            enabled = !cargando,
            modifier = Modifier.fillMaxWidth()
        )
        CampoCorreo(email, { email = it }, cargando)
        CampoContrasena("Contraseña", password, { password = it }, cargando)
        CampoContrasena("Repite la contraseña", password2, { password2 = it }, cargando)
        error?.let { AvisoEditorial(it, error = true) }
        Button(
            onClick = { authViewModel.registrar(nombre, email, password, password2) },
            enabled = !cargando,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            shape = MaterialTheme.shapes.small
        ) {
            Text(if (cargando) "Creando cuenta…" else "Registrarme")
        }
        TextButton(onClick = volver, enabled = !cargando) { Text("Ya tengo cuenta") }
    }
}

@Composable
private fun MarcoAcceso(titulo: String, descripcion: String, campos: @Composable ColumnScope.() -> Unit) {
    Box(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            Modifier.widthIn(max = 530.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            MarcaNexora()
            CabeceraEditorial(titulo, descripcion)
            PanelEditorial(content = campos)
        }
    }
}

@Composable
private fun CampoCorreo(correo: String, cambiar: (String) -> Unit, cargando: Boolean) {
    OutlinedTextField(
        value = correo,
        onValueChange = cambiar,
        label = { Text("Correo electrónico") },
        singleLine = true,
        enabled = !cargando,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun CampoContrasena(etiqueta: String, valor: String, cambiar: (String) -> Unit, cargando: Boolean) {
    OutlinedTextField(
        value = valor,
        onValueChange = cambiar,
        label = { Text(etiqueta) },
        singleLine = true,
        enabled = !cargando,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth()
    )
}
