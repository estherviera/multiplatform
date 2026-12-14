package com.example.nexora.ui

import android.app.Application
import com.example.nexora.data.CursoExtrasNube
import com.example.nexora.data.EmpresasNube
import com.example.nexora.data.EventoAuditoria
import com.example.nexora.data.MiEmpresa
import com.example.nexora.data.ProgresoAlumno
import com.example.nexora.data.ResumenCurso
import com.example.nexora.data.ResumenEmpresa
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class EstadoInformes(
    val empresas: List<MiEmpresa> = emptyList(),
    val empresa: MiEmpresa? = null,
    val resumen: ResumenEmpresa? = null,
    val curso: ResumenCurso? = null,
    val alumnos: List<ProgresoAlumno> = emptyList(),
    val alumnosHayMas: Boolean = false,
    val auditoria: List<EventoAuditoria> = emptyList(),
    val auditoriaHayMas: Boolean = false,
    val verAuditoria: Boolean = false,
    val cargado: Boolean = false,
)

/** Informes de empresa y registro de auditoría. Ktor solo los entrega a organizadores. */
internal class InformesNubeViewModel(app: Application) : ViewModelNube(app) {
    private val empresas = EmpresasNube(sesion.cliente)
    private val api = CursoExtrasNube(sesion.cliente)
    private val mutable = MutableStateFlow(EstadoInformes())
    val estado = mutable.asStateFlow()

    fun cargar() = ejecutar {
        val propias = empresas.misEmpresas(token()).filter { it.activa && it.rol == "company_admin" }
        mutable.update { EstadoInformes(empresas = propias, cargado = true) }
        propias.singleOrNull()?.let { elegirCon(it, token()) }
    }

    fun elegir(empresa: MiEmpresa) = ejecutar { elegirCon(empresa, token()) }

    private suspend fun elegirCon(empresa: MiEmpresa, acceso: String) {
        val resumen = api.resumen(empresa.id, acceso)
        mutable.update { it.copy(empresa = empresa, resumen = resumen, curso = null, alumnos = emptyList(), verAuditoria = false) }
    }

    fun curso(curso: ResumenCurso?) = ejecutar {
        val empresa = mutable.value.empresa ?: return@ejecutar
        if (curso == null) {
            mutable.update { it.copy(curso = null, alumnos = emptyList()) }
            return@ejecutar
        }
        val pagina = api.progreso(empresa.id, curso.id, token(), 0)
        mutable.update { it.copy(curso = curso, alumnos = pagina.items, alumnosHayMas = pagina.hayMas) }
    }

    fun masAlumnos() = ejecutar {
        val actual = mutable.value
        val empresa = actual.empresa ?: return@ejecutar
        val curso = actual.curso ?: return@ejecutar
        val pagina = api.progreso(empresa.id, curso.id, token(), actual.alumnos.size)
        mutable.update { it.copy(alumnos = it.alumnos + pagina.items, alumnosHayMas = pagina.hayMas) }
    }

    fun auditoria(ver: Boolean) = ejecutar {
        val empresa = mutable.value.empresa ?: return@ejecutar
        if (!ver) {
            mutable.update { it.copy(verAuditoria = false) }
            return@ejecutar
        }
        val pagina = api.auditoria(empresa.id, token(), 0)
        mutable.update { it.copy(verAuditoria = true, auditoria = pagina.items, auditoriaHayMas = pagina.hayMas) }
    }

    fun masAuditoria() = ejecutar {
        val empresa = mutable.value.empresa ?: return@ejecutar
        val pagina = api.auditoria(empresa.id, token(), mutable.value.auditoria.size)
        mutable.update { it.copy(auditoria = it.auditoria + pagina.items, auditoriaHayMas = pagina.hayMas) }
    }
}
