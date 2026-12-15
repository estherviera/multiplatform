package com.example.nexora.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.nexora.data.Adjunto
import com.example.nexora.data.CursoNube
import com.example.nexora.data.FiltroCatalogo
import com.example.nexora.data.LeccionNube
import com.example.nexora.data.MatriculaNube
import com.example.nexora.data.Pedido
import com.example.nexora.data.precioTexto
import kotlinx.coroutines.launch
import java.net.URI

private sealed class DestinoNube(val ruta: String, val titulo: String, val icono: ImageVector) {
    data object Inicio : DestinoNube("inicio", "Inicio", Icons.Default.Home)
    data object Empresas : DestinoNube("empresas", "Empresas", Icons.Default.Star)
    data object MisCursos : DestinoNube("mis_cursos", "Mis cursos", Icons.Default.PlayArrow)
    data object Avisos : DestinoNube("avisos", "Avisos", Icons.Default.Notifications)
    data object Perfil : DestinoNube("perfil", "Perfil", Icons.Default.Person)
}

private val destinosNube = listOf(DestinoNube.Inicio, DestinoNube.Empresas, DestinoNube.MisCursos, DestinoNube.Avisos, DestinoNube.Perfil)
private const val RUTA_ADMIN_CURSOS = "admin_cursos"
private const val RUTA_ADMIN_USUARIOS = "admin_usuarios"
private const val RUTA_COMUNIDAD = "comunidad"
private const val RUTA_TUTOR = "tutor"
private const val RUTA_INFORMES = "informes"
internal const val ETIQUETA_CARGA = "carga_centrada"

/**
 * Nexora conectada a Supabase: Ktor decide los permisos de cada acción y Supabase Auth gestiona
 * las cuentas. Room solo se lee para migrar contenido creado antes en este dispositivo.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PantallaFormacionNube(
    cuenta: CuentaNubeViewModel = viewModel(),
    formacion: FormacionNubeViewModel = viewModel(),
    perfil: PerfilNubeViewModel = viewModel(),
    empresas: EmpresasNubeViewModel = viewModel(),
    comunidad: ComunidadNubeViewModel = viewModel(),
) {
    if (!cuenta.config.completa) {
        Text(
            "Nexora no está disponible en este momento. Contacta con soporte.",
            Modifier.safeDrawingPadding().padding(16.dp),
        )
        return
    }
    val usuario by cuenta.usuario.collectAsStateWithLifecycle()
    val restaurando by cuenta.restaurando.collectAsStateWithLifecycle()
    val estadoPerfil by perfil.estado.collectAsStateWithLifecycle()
    val navegacion = rememberNavController()
    val entrada by navegacion.currentBackStackEntryAsState()
    val ruta = entrada?.destination?.route
    val admin = if (usuario != null) estadoPerfil.admin else AccesoAdmin()
    var menuAbierto by remember { mutableStateOf(false) }
    val ir: (String) -> Unit = { destino ->
        formacion.volver()
        navegacion.navigate(destino) {
            popUpTo(navegacion.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
    val abrirCursosAdmin: () -> Unit = {
        navegacion.navigate(RUTA_ADMIN_CURSOS) { launchSingleTop = true }
    }
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Box {
                            MarcaNexora { menuAbierto = true }
                            DropdownMenu(expanded = menuAbierto, onDismissRequest = { menuAbierto = false }) {
                                destinosNube.forEach { destino ->
                                    DropdownMenuItem(text = { Text(destino.titulo) }, onClick = {
                                        menuAbierto = false
                                        ir(destino.ruta)
                                    })
                                }
                                if (admin.cursos) {
                                    HorizontalDivider()
                                    DropdownMenuItem(text = { Text("Gestión de cursos") }, onClick = {
                                        menuAbierto = false
                                        abrirCursosAdmin()
                                    })
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                )
                HorizontalDivider()
            }
        },
        bottomBar = {
            if (ruta in destinosNube.map { it.ruta }) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
                    destinosNube.forEach { destino ->
                        NavigationBarItem(
                            selected = ruta == destino.ruta,
                            onClick = { ir(destino.ruta) },
                            icon = {
                                if (destino == DestinoNube.Avisos && estadoPerfil.sinLeer > 0) {
                                    BadgedBox(badge = { Badge { Text(estadoPerfil.sinLeer.coerceAtMost(99).toString()) } }) {
                                        Icon(destino.icono, contentDescription = null)
                                    }
                                } else Icon(destino.icono, contentDescription = null)
                            },
                            label = { Text(destino.titulo, style = MaterialTheme.typography.bodySmall) },
                        )
                    }
                }
            }
        },
    ) { relleno ->
        Box(Modifier.fillMaxSize().padding(relleno).consumeWindowInsets(relleno).padding(horizontal = 16.dp)) {
            if (restaurando) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
                return@Box
            }
            NavHost(navegacion, startDestination = DestinoNube.Inicio.ruta,
                enterTransition = { EnterTransition.None }, exitTransition = { ExitTransition.None }) {
                val abrirComunidad: (CursoNube) -> Unit = { curso ->
                    comunidad.abrirCurso(curso.id, curso.titulo)
                    navegacion.navigate(RUTA_COMUNIDAD)
                }
                composable(DestinoNube.Inicio.ruta) {
                    ConCargaCentrada(formacion, cuenta) {
                        PantallaCatalogoNube(
                            VistaCatalogo.Inicio, formacion, cuenta, usuario != null, abrirComunidad,
                            abrirGestionCursos = abrirCursosAdmin.takeIf { admin.cursos },
                        )
                    }
                }
                composable(DestinoNube.Empresas.ruta) {
                    ConCargaCentrada(empresas, formacion, cuenta) {
                        PantallaEmpresasNube(empresas, formacion, cuenta, usuario?.usuarioId) {
                            // Abre el detalle en Inicio sin limpiar el curso elegido.
                            navegacion.navigate(DestinoNube.Inicio.ruta) {
                                popUpTo(navegacion.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                            }
                        }
                    }
                }
                composable(DestinoNube.MisCursos.ruta) {
                    ConCargaCentrada(formacion, cuenta) {
                        if (usuario == null) PantallaAcceso(cuenta)
                        else PantallaCatalogoNube(VistaCatalogo.MisCursos, formacion, cuenta, true, abrirComunidad)
                    }
                }
                composable(DestinoNube.Avisos.ruta) {
                    ConCargaCentrada(perfil, cuenta) {
                        if (usuario == null) PantallaAcceso(cuenta) else PantallaAvisosNube(perfil, cuenta)
                    }
                }
                composable(DestinoNube.Perfil.ruta) {
                    PantallaCuentaNube(cuenta, perfil, formacion,
                        abrirCursos = abrirCursosAdmin,
                        abrirUsuarios = { navegacion.navigate(RUTA_ADMIN_USUARIOS) },
                        abrirTutor = { navegacion.navigate(RUTA_TUTOR) },
                        abrirInformes = { navegacion.navigate(RUTA_INFORMES) })
                }
                composable(RUTA_COMUNIDAD) {
                    ConVolver(comunidad.estado.collectAsStateWithLifecycle().value.cursoTitulo.ifEmpty { "Comunidad" }, navegacion::popBackStack) {
                        ConCargaCentrada(comunidad, cuenta) {
                            usuario?.let { PantallaComunidadNube(comunidad, cuenta, it.usuarioId, soloTutor = false) } ?: PantallaAcceso(cuenta)
                        }
                    }
                }
                composable(RUTA_TUTOR) {
                    ConVolver("Conversaciones con tutores", navegacion::popBackStack) {
                        ConCargaCentrada(comunidad, cuenta) {
                            usuario?.let { PantallaComunidadNube(comunidad, cuenta, it.usuarioId, soloTutor = true) } ?: PantallaAcceso(cuenta)
                        }
                    }
                }
                composable(RUTA_INFORMES) {
                    ConVolver("Informes y auditoría", navegacion::popBackStack) {
                        usuario?.let { PantallaInformesNube(cuenta, it.usuarioId) } ?: ConCargaCentrada(cuenta) { PantallaAcceso(cuenta) }
                    }
                }
                composable(RUTA_ADMIN_CURSOS) {
                    ConVolver("Gestión de cursos", navegacion::popBackStack) {
                        usuario?.let { PantallaCursosAdmin(cuenta, it.usuarioId, alPublicar = formacion::cargar) }
                            ?: ConCargaCentrada(cuenta) { PantallaAcceso(cuenta) }
                    }
                }
                composable(RUTA_ADMIN_USUARIOS) {
                    ConVolver("Usuarios y empresas", navegacion::popBackStack) {
                        usuario?.let { PantallaUsuariosAdmin(cuenta, it.usuarioId) } ?: ConCargaCentrada(cuenta) { PantallaAcceso(cuenta) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConVolver(titulo: String, volver: () -> Unit, contenido: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { volver() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver") }
            Text(titulo, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        }
        contenido()
    }
}

/**
 * Indicador de carga centrado sobre la pantalla activa. Observa directamente los ViewModels de
 * esa pantalla: no depende de que un BloqueOperacion siga compuesto o visible en una LazyColumn,
 * y desaparece con la pantalla al volver atrás.
 */
@Composable
internal fun ConCargaCentrada(vararg modelos: ViewModelNube, contenido: @Composable () -> Unit) {
    val ocupado = modelos.map { it.operacion.collectAsStateWithLifecycle().value.ocupado }.any { it }
    IndicadorCargaCentrado(ocupado, contenido)
}

@Composable
internal fun IndicadorCargaCentrado(ocupado: Boolean, contenido: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        contenido()
        if (ocupado) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).testTag(ETIQUETA_CARGA).semantics { contentDescription = "Cargando" })
        }
    }
}

/** Error, aviso, Reintentar y la petición de código TOTP cuando Ktor exige aal2. La carga la dibuja ConCargaCentrada. */
@Composable
internal fun BloqueOperacion(modelo: ViewModelNube, cuenta: CuentaNubeViewModel) {
    val operacion by modelo.operacion.collectAsStateWithLifecycle()
    val opCuenta by cuenta.operacion.collectAsStateWithLifecycle()
    // La región viva es el contenedor: los avisos hijos no se anuncian por separado.
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        operacion.aviso?.let { AvisoEditorial(it, tipo = TipoAviso.Info, anunciar = false) }
        operacion.error?.let { error ->
            AvisoEditorial(error, tipo = TipoAviso.Error, anunciar = false)
            if (!operacion.pideMfa) TextButton(enabled = !operacion.ocupado, onClick = modelo::reintentar) { Text("Reintentar") }
        }
        if (operacion.pideMfa) {
            var codigo by remember { mutableStateOf("") }
            Text("Escribe el código de 6 dígitos de tu aplicación de autenticación.")
            OutlinedTextField(codigo, { value -> codigo = value.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(),
                label = { Text("Código TOTP") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
            opCuenta.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = codigo.length == 6 && !opCuenta.ocupado, onClick = {
                    cuenta.verificarMfa(codigo) { modelo.reintentar() }
                    codigo = ""
                }) { Text("Verificar") }
                TextButton(onClick = modelo::cancelarMfa) { Text("Cancelar") }
            }
        }
    }
}

internal enum class VistaCatalogo { Inicio, MisCursos }

@Composable
private fun PantallaCatalogoNube(
    vista: VistaCatalogo, modelo: FormacionNubeViewModel, cuenta: CuentaNubeViewModel, autenticado: Boolean,
    abrirComunidad: (CursoNube) -> Unit,
    abrirGestionCursos: (() -> Unit)? = null,
) {
    val estado by modelo.estado.collectAsStateWithLifecycle()
    val operacion by modelo.operacion.collectAsStateWithLifecycle()
    val curso = estado.seleccionado
    val disponible = !operacion.ocupado
    BackHandler(curso != null && disponible, onBack = modelo::volver)
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 12.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (curso != null) TextButton(enabled = disponible, onClick = modelo::volver) { Text("Volver") }
                else TextButton(enabled = disponible, onClick = modelo::cargar) { Text("Actualizar") }
            }
            BloqueOperacion(modelo, cuenta)
        }
        estado.pedido?.let { pedido -> item(key = "pedido") { PanelPedido(pedido, disponible, modelo) } }
        if (curso != null) {
            detalle(curso, estado, autenticado, disponible, modelo, abrirComunidad)
            return@LazyColumn
        }
        val vacio = estado.cargado && disponible && operacion.error == null
        when (vista) {
            VistaCatalogo.MisCursos -> {
                item { TituloEditorial("Mis cursos", "Tus matrículas y certificados.") }
                item { CanjearCodigo(disponible, modelo) }
                if (estado.matriculas.isEmpty() && vacio) item {
                    EstadoEditorial("Todavía no tienes matrículas.", "Abre un curso en el catálogo y matricúlate para verlo aquí.")
                }
                matriculas(estado, disponible, modelo)
                if (estado.certificados.isNotEmpty()) {
                    item { Text("Certificados", style = MaterialTheme.typography.titleLarge) }
                    items(estado.certificados, key = { "cert-${it.id}" }) { cert ->
                        PanelEditorial {
                            Text(cert.curso, style = MaterialTheme.typography.titleMedium)
                            Text("Nº ${cert.numero} · ${cert.empresa}", style = MaterialTheme.typography.bodySmall)
                            Text("${cert.completadas}/${cert.total} lecciones" + (cert.media?.let { " · media de ejercicios $it %" } ?: "") +
                                " · emitido ${cert.emitido.take(10)}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            VistaCatalogo.Inicio -> {
                if (estado.matriculas.isNotEmpty()) {
                    item { Text("Continúa aprendiendo", style = MaterialTheme.typography.titleLarge) }
                    matriculas(estado, disponible, modelo)
                }
                item { FiltrosCatalogo(estado, disponible, modelo) }
                if (estado.visibles.isEmpty() && vacio) {
                    val sinFiltros = estado.busqueda.isBlank() && estado.filtro == FiltroCatalogo()
                    item {
                        EstadoEditorial(
                            if (sinFiltros) "Aún no hay cursos publicados." else "Ningún curso coincide con la búsqueda.",
                        )
                        if (sinFiltros && abrirGestionCursos != null) {
                            TextButton(onClick = abrirGestionCursos) { Text("Ver cursos en gestión") }
                        }
                    }
                }
                items(estado.visibles, key = { "catalogo-${it.id}" }) { TarjetaCurso(it, estado, disponible, modelo::abrir) }
                masCursos(estado, disponible, modelo)
            }
        }
    }
}

private fun LazyListScope.masCursos(estado: EstadoFormacionNube, disponible: Boolean, modelo: FormacionNubeViewModel) {
    if (estado.hayMas) item { OutlinedButton(enabled = disponible, onClick = modelo::cargarMas) { Text("Cargar más cursos") } }
}

@Composable
private fun FiltrosCatalogo(estado: EstadoFormacionNube, disponible: Boolean, modelo: FormacionNubeViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Catálogo", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        OutlinedTextField(estado.busqueda, modelo::buscar, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Buscar por título o empresa") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) })
        val taxonomia = estado.taxonomia
        if (taxonomia.categorias.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = estado.filtro.categoria == null, enabled = disponible,
                    onClick = { modelo.filtrar(estado.filtro.copy(categoria = null)) }, label = { Text("Todas") })
                taxonomia.categorias.forEach { categoria ->
                    FilterChip(selected = estado.filtro.categoria == categoria.id, enabled = disponible,
                        onClick = { modelo.filtrar(estado.filtro.copy(categoria = categoria.id.takeIf { it != estado.filtro.categoria })) },
                        label = { Text(categoria.etiqueta) })
                }
            }
        }
        if (taxonomia.temas.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                taxonomia.temas.forEach { tema ->
                    FilterChip(selected = estado.filtro.tema == tema.id, enabled = disponible,
                        onClick = { modelo.filtrar(estado.filtro.copy(tema = tema.id.takeIf { it != estado.filtro.tema })) },
                        label = { Text(tema.etiqueta) })
                }
            }
        }
    }
}

private fun colorDe(hex: String?, defecto: Color): Color =
    hex?.let { runCatching { Color(it.toColorInt()) }.getOrNull() } ?: defecto

@Composable
private fun TarjetaCurso(curso: CursoNube, estado: EstadoFormacionNube, disponible: Boolean, abrir: (CursoNube) -> Unit) {
    val acento = colorDe(curso.branding?.acento, MaterialTheme.colorScheme.primary)
    val matriculado = estado.matriculas.any { it.cursoId == curso.id }
    val categoria = estado.taxonomia.categorias.find { it.id == curso.categoria }?.etiqueta
    Surface(
        onClick = { abrir(curso) }, enabled = disponible, modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(6.dp).fillMaxHeight().background(acento))
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(curso.titulo, style = MaterialTheme.typography.titleMedium)
                if (curso.empresa.isNotEmpty()) {
                    Text(curso.branding?.nombre ?: curso.empresa, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (curso.descripcion.isNotEmpty()) Text(curso.descripcion, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(categoria, if (curso.empresa.isEmpty()) null else precioTexto(curso.precio, curso.moneda),
                    "Matriculado".takeIf { matriculado }).joinToString(" · "),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

private fun LazyListScope.matriculas(estado: EstadoFormacionNube, disponible: Boolean, modelo: FormacionNubeViewModel) {
    items(estado.matriculas, key = { "matricula-${it.cursoId}" }) { matricula ->
        val curso = estado.cursos.find { it.id == matricula.cursoId } ?: matricula.comoCurso()
        TarjetaCurso(curso, estado, disponible, modelo::abrir)
    }
}

private fun MatriculaNube.comoCurso() = CursoNube(cursoId, titulo, "", "", 0)

@Composable
private fun PanelPedido(pedido: Pedido, disponible: Boolean, modelo: FormacionNubeViewModel) {
    PanelEditorial {
        Text("Compra simulada", style = MaterialTheme.typography.titleMedium)
        Text("${precioTexto(pedido.precio, pedido.moneda)} · Nexora no cobra nada: no hay pasarela de pago real.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = disponible, onClick = modelo::confirmarPedido) { Text("Confirmar compra") }
            TextButton(enabled = disponible, onClick = modelo::cancelarPedido) { Text("Cancelar") }
        }
    }
}

@Composable
private fun CanjearCodigo(disponible: Boolean, modelo: FormacionNubeViewModel) {
    var codigo by remember { mutableStateOf("") }
    PanelEditorial {
        Text("¿Tienes un código de invitación?", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(codigo, { codigo = it.trim().take(200) }, Modifier.fillMaxWidth(), label = { Text("Código") }, singleLine = true)
        OutlinedButton(enabled = disponible && codigo.isNotBlank(), onClick = { modelo.canjear(codigo); codigo = "" }) { Text("Canjear") }
    }
}

private fun LazyListScope.detalle(
    curso: CursoNube, estado: EstadoFormacionNube, autenticado: Boolean, disponible: Boolean, modelo: FormacionNubeViewModel,
    abrirComunidad: (CursoNube) -> Unit,
) {
    item {
        CabeceraEditorial(curso.titulo, curso.descripcion.ifEmpty { null },
            etiqueta = (curso.branding?.nombre ?: curso.empresa).ifEmpty { null })
    }
    val aprendizaje = estado.aprendizaje
    if (aprendizaje == null) {
        item {
            if (!autenticado) Text("Inicia sesión en la pestaña Perfil para matricularte.")
            else if (estado.matriculas.any { it.cursoId == curso.id }) {
                TextButton(enabled = disponible, onClick = { modelo.abrir(curso) }) { Text("Abrir temario") }
            } else if (curso.precio == 0L) {
                Button(enabled = disponible, onClick = modelo::matricular) { Text("Matricularme") }
            } else {
                if (estado.pedido == null) Column {
                    Text("Este curso cuesta ${precioTexto(curso.precio, curso.moneda)}.")
                    Button(enabled = disponible, onClick = modelo::comprar) { Text("Comprar (simulado)") }
                }
            }
        }
        return
    }
    val completadas = aprendizaje.modulos.flatMap { it.lecciones }
        .filter { it.id in aprendizaje.completadas }.map { it.clave }.toSet()
    item {
        PanelEditorial {
            Text("Tu progreso", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            ProgresoEditorial(aprendizaje.porcentaje)
            val certificado = estado.certificado(curso.id)
            when {
                certificado != null -> AvisoEditorial(
                    "Certificado ${certificado.numero} emitido el ${certificado.emitido.take(10)}.", tipo = TipoAviso.Exito,
                )
                aprendizaje.porcentaje >= 100 -> Button(enabled = disponible, onClick = modelo::emitirCertificado) { Text("Emitir certificado") }
            }
            OutlinedButton(enabled = disponible, onClick = { abrirComunidad(curso) }) { Text("Comunidad y tutor") }
        }
    }
    aprendizaje.modulos.forEach { modulo ->
        item { SubtituloEditorial(modulo.titulo, grande = true) }
        items(modulo.lecciones, key = { it.id }) { leccion ->
            LeccionNubeVista(
                leccion, leccion.id in aprendizaje.completadas,
                leccion.requiere == null || leccion.requiere in completadas,
                aprendizaje.editable && disponible, aprendizaje.ultimoResultado[leccion.id],
                estado.pdfs[leccion.id].orEmpty(), modelo,
            ) { respuestas -> modelo.completar(leccion, respuestas) }
        }
    }
    val matricula = estado.matriculas.find { it.cursoId == curso.id }
    if (matricula != null && matricula.origen != "purchase") item(key = "baja-${curso.id}") {
        BajaMatricula(curso.titulo, disponible, modelo::desmatricular)
    }
}

/** Baja voluntaria con confirmación: se pierde el acceso y el progreso no se recupera al volver. */
@Composable
private fun BajaMatricula(titulo: String, disponible: Boolean, confirmar: () -> Unit) {
    var preguntar by rememberSaveable { mutableStateOf(false) }
    SeccionEditorial("Matrícula", principal = false,
        descripcion = "Si te das de baja pierdes el acceso al temario, a la comunidad y al tutor. " +
            "Puedes volver a matricularte, pero empezarás con el progreso a cero.") {
        AccionDestructiva("Darme de baja", "Darme de baja de $titulo", enabled = disponible, contorno = true) { preguntar = true }
    }
    if (preguntar) AlertDialog(
        onDismissRequest = { preguntar = false },
        title = { Text("¿Darte de baja de «$titulo»?") },
        text = { Text("Perderás el acceso al curso. Si vuelves a matricularte, el progreso empezará de cero. " +
            "Los certificados ya emitidos se conservan.") },
        confirmButton = {
            TextButton(onClick = { preguntar = false; confirmar() },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Darme de baja") }
        },
        dismissButton = { TextButton(onClick = { preguntar = false }) { Text("Cancelar") } },
    )
}

@Composable
private fun LeccionNubeVista(
    leccion: LeccionNube, completada: Boolean, habilitada: Boolean, editable: Boolean, resultado: Int?,
    pdfs: List<Adjunto>, modelo: FormacionNubeViewModel, completar: (List<Int>?) -> Unit,
) {
    val ambito = rememberCoroutineScope()
    var abierta by remember(leccion.id) { mutableStateOf(false) }
    PanelEditorial {
        val (estadoTexto, tono, icono) = when {
            completada -> Triple("Completada", TonoEstado.Positivo, Icons.Default.Check)
            !habilitada -> Triple("Bloqueada", TonoEstado.Neutro, Icons.Default.Lock)
            else -> Triple("Pendiente", TonoEstado.Neutro, null)
        }
        // Toda la cabecera despliega o pliega la lección; TalkBack anuncia su estado.
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = if (abierta) "Plegar lección" else "Desplegar lección") { abierta = !abierta }
                .semantics { stateDescription = if (abierta) "desplegada" else "plegada" },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(leccion.titulo, style = MaterialTheme.typography.titleMedium)
                EtiquetaEstado(estadoTexto, tono, icono)
            }
            Icon(if (abierta) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, contentDescription = null)
        }
        if (!abierta) return@PanelEditorial
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        if (leccion.contenido.isNotBlank()) TextoEnriquecidoVista(leccion.contenido)
        val uri = LocalUriHandler.current
        // Los enlaces se buscan en el texto legible, nunca en las marcas internas de formato.
        val referencias = Regex("""https://[^\s]+""").findAll(textoPlano(leccion.contenido)).map { it.value }.toList()
        (listOfNotNull(leccion.recurso) + referencias).distinct().filter { value ->
            runCatching { URI(value).let { it.scheme == "https" && it.host != null && it.userInfo == null } }
                .getOrDefault(false)
        }.forEachIndexed { indice, url ->
            // Nombre comprensible en lugar de la URL completa; el dominio indica el destino.
            val dominio = runCatching { URI(url).host }.getOrNull()
            TextButton(onClick = { uri.openUri(url) }) {
                Text("Abrir recurso ${indice + 1}" + (dominio?.let { " ($it)" } ?: ""))
            }
        }
        pdfs.forEachIndexed { indice, pdf ->
            // El enlace firmado caduca pronto: se pide a Ktor justo al pulsar.
            OutlinedButton(onClick = { ambito.launch { modelo.enlacePdf(pdf.id)?.let(uri::openUri) } }) {
                Text("Abrir PDF ${indice + 1} (${(pdf.tamano + 1023) / 1024} KB)")
            }
        }
        if (resultado != null) AvisoEditorial("Último intento: $resultado %", tipo = TipoAviso.Info)
        when {
            completada -> Text("Completada", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            !habilitada -> AvisoEditorial("Completa la actividad anterior.", tipo = TipoAviso.Aviso, anunciar = false)
            leccion.preguntas.isEmpty() -> Button(enabled = editable, onClick = { completar(null) }) {
                Text("Marcar como completada")
            }
            else -> {
                var respuestas by remember(leccion.id) { mutableStateOf<Map<Int, Int>>(emptyMap()) }
                leccion.preguntas.forEachIndexed { index, pregunta ->
                    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Pregunta ${index + 1} de ${leccion.preguntas.size}", style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary)
                        Text(pregunta.titulo, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                        Column(Modifier.selectableGroup()) {
                            pregunta.opciones.forEachIndexed { opcion, etiqueta ->
                                FilaOpcionRadio(respuestas[index] == opcion, editable, etiqueta) {
                                    respuestas = respuestas + (index to opcion)
                                }
                            }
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
