package com.example.nexora

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.*
import androidx.navigation.navArgument
import com.example.nexora.ui.*
import com.example.nexora.ui.theme.NexoraTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val transparente = android.graphics.Color.TRANSPARENT
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(transparente, transparente),
            navigationBarStyle = SystemBarStyle.light(transparente, transparente)
        )
        setContent {
            NexoraTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    if (!BuildConfig.NEXORA_LOCAL_DEMO) {
                        PantallaFormacionNube()
                        return@Surface
                    }
                    val authViewModel: AuthViewModel = viewModel()
                    val videoViewModel: VideoViewModel = viewModel()
                    val nexoraViewModel: NexoraViewModel = viewModel()
                    val usuario by authViewModel.usuario.collectAsStateWithLifecycle()
                    val comprobandoSesion by authViewModel.comprobandoSesion.collectAsStateWithLifecycle()
                    var mostrarRegistro by rememberSaveable { mutableStateOf(false) }

                    if (comprobandoSesion) {
                        Column(
                            Modifier.fillMaxSize().safeDrawingPadding(),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            MarcaNexora()
                            Spacer(Modifier.height(20.dp))
                            CircularProgressIndicator()
                            Spacer(Modifier.height(12.dp))
                            Text("Comprobando la sesión local")
                        }
                    } else if (usuario != null) {
                        AppPrincipal(
                            authViewModel = authViewModel,
                            videoViewModel = videoViewModel,
                            nexoraViewModel = nexoraViewModel,
                            alCerrarSesion = {
                                mostrarRegistro = false
                                authViewModel.cerrarSesion()
                            }
                        )
                    } else if (mostrarRegistro) {
                        PantallaRegistro(
                            authViewModel = authViewModel,
                            volver = { mostrarRegistro = false },
                            alEntrar = { mostrarRegistro = false }
                        )
                    } else {
                        PantallaLogin(
                            authViewModel = authViewModel,
                            irARegistro = { mostrarRegistro = true },
                            alEntrar = {}
                        )
                    }
                }
            }
        }
    }
}

// === Destinos del bottom bar ===
sealed class Destino(val ruta: String, val titulo: String, val icono: ImageVector) {
    data object Explorar : Destino("explorar", "Inicio", Icons.Default.Home)
    data object Empresas : Destino("empresas", "Comunidades", Icons.Default.Star)
    data object MisCursos : Destino("mis_cursos", "Mis cursos", Icons.Default.PlayArrow)
    data object Admin : Destino("admin", "Gestión", Icons.Default.Settings)
    data object Perfil : Destino("perfil", "Perfil", Icons.Default.Person)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppPrincipal(
    authViewModel: AuthViewModel,
    videoViewModel: VideoViewModel,
    nexoraViewModel: NexoraViewModel,
    alCerrarSesion: () -> Unit
) {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val rutaActual = navBackStackEntry?.destination?.route

    val destinos = listOf(
        Destino.Explorar,
        Destino.Empresas,
        Destino.MisCursos,
        Destino.Admin,
        Destino.Perfil
    )

    // Ocultar bottom bar en pantallas de detalle
    val mostrarBottomBar = rutaActual in destinos.map { it.ruta }

    Scaffold(
        topBar = {
            if (mostrarBottomBar && rutaActual != Destino.Perfil.ruta) {
                Column {
                    TopAppBar(
                        title = { MarcaNexora() },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
                    )
                    HorizontalDivider()
                }
            }
        },
        bottomBar = {
            if (mostrarBottomBar) {
                Column {
                    HorizontalDivider()
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
                        destinos.forEach { destino ->
                            NavigationBarItem(
                                icon = { Icon(destino.icono, contentDescription = null) },
                                label = {
                                    if (destino == Destino.Empresas) {
                                        Text(
                                            "Grupos",
                                            Modifier.clearAndSetSemantics { contentDescription = destino.titulo },
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    } else {
                                        Text(destino.titulo, style = MaterialTheme.typography.bodySmall)
                                    }
                                },
                                selected = rutaActual == destino.ruta,
                                onClick = {
                                    navController.navigate(destino.ruta) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = "explorar",
            modifier = Modifier.padding(innerPadding).consumeWindowInsets(innerPadding),
            enterTransition = { EnterTransition.None },
            exitTransition = { ExitTransition.None }
        ) {
            // Pantallas principales (bottom bar)
            composable("explorar") {
                PantallaExplorar(
                    viewModel = nexoraViewModel,
                    abrirEmpresa = { id -> navController.navigate("empresa/$id") },
                    abrirCurso = { id -> navController.navigate("curso/$id") }
                )
            }

            composable("empresas") {
                PantallaEmpresas(
                    viewModel = nexoraViewModel,
                    abrirEmpresa = { id -> navController.navigate("empresa/$id") }
                )
            }

            composable("mis_cursos") {
                PantallaMisCursos(
                    viewModel = nexoraViewModel,
                    abrirCurso = { id -> navController.navigate("curso/$id") }
                )
            }

            composable("admin") {
                PantallaAdmin(viewModel = nexoraViewModel)
            }

            composable("perfil") {
                PantallaPerfil(
                    authViewModel = authViewModel,
                    videoViewModel = videoViewModel,
                    volver = { navController.popBackStack() },
                    alCerrarSesion = alCerrarSesion
                )
            }

            // Pantallas de detalle (sin bottom bar)
            composable(
                "empresa/{empresaId}",
                arguments = listOf(navArgument("empresaId") { type = NavType.StringType })
            ) { backStackEntry ->
                val empresaId = backStackEntry.arguments?.getString("empresaId") ?: ""
                PantallaEmpresa(
                    empresaId = empresaId,
                    viewModel = nexoraViewModel,
                    abrirCurso = { id -> navController.navigate("curso/$id") },
                    volver = { navController.popBackStack() }
                )
            }

            composable(
                "curso/{cursoId}",
                arguments = listOf(navArgument("cursoId") { type = NavType.IntType })
            ) { backStackEntry ->
                val cursoId = backStackEntry.arguments?.getInt("cursoId") ?: 0
                PantallaCurso(
                    cursoId = cursoId,
                    viewModel = nexoraViewModel,
                    volver = { navController.popBackStack() },
                    abrirExamen = { navController.navigate("examen/$cursoId") }
                )
            }

            composable(
                "examen/{cursoId}",
                arguments = listOf(navArgument("cursoId") { type = NavType.IntType })
            ) { backStackEntry ->
                val cursoId = backStackEntry.arguments?.getInt("cursoId") ?: 0
                PantallaExamen(cursoId, nexoraViewModel, volver = { navController.popBackStack() })
            }

            // Pantallas heredadas del proyecto original de vídeos
            composable("subir") {
                PantallaSubir(videoViewModel, authViewModel, volver = { navController.popBackStack() })
            }

            composable(
                "reproductor/{videoId}",
                arguments = listOf(navArgument("videoId") { type = NavType.IntType })
            ) { backStackEntry ->
                val videoId = backStackEntry.arguments?.getInt("videoId") ?: 0
                PantallaReproductor(videoViewModel, authViewModel, videoId, volver = { navController.popBackStack() })
            }
        }
    }
}
