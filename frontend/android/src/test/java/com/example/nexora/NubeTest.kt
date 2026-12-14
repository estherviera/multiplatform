package com.example.nexora

import com.example.nexora.data.ConfigNube
import com.example.nexora.data.CursoLocal
import com.example.nexora.data.DetalleLeccion
import com.example.nexora.data.EjercicioEditable
import com.example.nexora.data.Leccion
import com.example.nexora.data.LeccionEditable
import com.example.nexora.data.LeccionFormacion
import com.example.nexora.data.Modulo
import com.example.nexora.data.ModuloEditable
import com.example.nexora.data.ModuloFormacion
import com.example.nexora.data.PreguntaEditable
import com.example.nexora.data.Restauracion
import com.example.nexora.data.RevisionEditable
import com.example.nexora.data.brandingSeguro
import com.example.nexora.data.cursoCatalogo
import com.example.nexora.data.conversacion
import com.example.nexora.data.decidirRestauracion
import com.example.nexora.data.mensaje
import com.example.nexora.data.motivoVideo
import com.example.nexora.data.pedido
import com.example.nexora.data.enlaceHttps
import com.example.nexora.data.entradaMuro
import com.example.nexora.data.validarVideo
import com.example.nexora.data.precioTexto
import com.example.nexora.data.urlDescarga
import com.example.nexora.data.validarPdf
import com.example.nexora.data.claveDesdeTitulo
import com.example.nexora.data.proyectoSupabase
import com.example.nexora.data.temarioJson
import com.example.nexora.data.temarioLocal
import com.example.nexora.data.urlServicio
import com.example.nexora.data.validarEjercicio
import com.example.nexora.data.validarTemario
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NubeTest {
    @Test
    fun soloDepuracionAdmiteHttpHaciaElAnfitrion() {
        assertTrue(urlServicio("https://api.example.com", false))
        assertFalse(urlServicio("http://127.0.0.1:8080", false))
        assertTrue(urlServicio("http://127.0.0.1:8080", true))
        assertTrue(urlServicio("http://10.0.2.2:8080", true))
        assertFalse(urlServicio("http://192.168.1.10:8080", true))
        assertFalse(urlServicio("https://user@api.example.com", true))
        assertFalse(urlServicio("https://api.example.com?x=1", true))
    }

    @Test
    fun configuracionCompletaYProyecto() {
        val config = ConfigNube(
            "http://127.0.0.1:8080", "https://ujiypafbrieenwdvonsn.supabase.co/auth/v1",
            "sb_publishable_abc", depuracion = true,
        )
        assertTrue(config.completa)
        assertEquals("ujiypafbrieenwdvonsn", config.proyecto)
        assertFalse(config.copy(depuracion = false).completa)
        assertFalse(config.copy(clave = "sb_secret_abc").completa)
        assertNull(proyectoSupabase("https://auth.example.com"))
    }

    @Test
    fun clavesDeActividadEstablesYUnicas() {
        assertEquals("introduccion-a-ux", claveDesdeTitulo("Introducción a UX", emptySet()))
        assertEquals("leccion", claveDesdeTitulo("¿¡!?", emptySet()))
        assertEquals("intro-2", claveDesdeTitulo("Intro", setOf("intro")))
        assertTrue(claveDesdeTitulo("x".repeat(200), emptySet()).length <= 64)
    }

    @Test
    fun validaElTemarioComoElContrato() {
        val texto = LeccionEditable("uno", "Uno", "Contenido", null, null, null)
        assertNull(validarTemario(RevisionEditable(null, listOf(ModuloEditable("M", listOf(texto))))))
        assertEquals("Cada lección de texto necesita contenido o un enlace.",
            validarTemario(RevisionEditable(null, listOf(ModuloEditable("M", listOf(texto.copy(cuerpo = " ")))))))
        assertEquals("El prerrequisito debe aparecer antes en el temario.",
            validarTemario(RevisionEditable(null, listOf(ModuloEditable("M", listOf(texto.copy(requiere = "dos")))))))
        assertEquals("Los enlaces de las lecciones requieren HTTPS.",
            validarTemario(RevisionEditable(null, listOf(ModuloEditable("M", listOf(texto.copy(recurso = "http://x.test")))))))
        assertTrue(validarTemario(RevisionEditable(null, listOf(ModuloEditable("M", listOf(texto, texto))))) != null)
        assertTrue(validarTemario(RevisionEditable(null, listOf(ModuloEditable("M", emptyList())))) != null)
    }

    @Test
    fun publicarRevisionConservaLosEjercicios() {
        val original = JSONObject("""
            {"activityKey":"quiz","title":"Quiz","kind":"exercise","body":"",
             "exercise":{"maxAttempts":3,"passingScorePercent":70,
               "questions":[{"prompt":"¿2+2?","options":["3","4"],"correctOption":1}]}}
        """)
        val ejercicio = LeccionEditable("quiz", "Quiz editado", "", null, "intro", original)
        val intro = LeccionEditable("intro", "Intro", "Hola", "https://example.com/a.pdf", null, null)
        val json = temarioJson(RevisionEditable(4, listOf(ModuloEditable(" Módulo ", listOf(intro, ejercicio)))))

        val modulo = json.getJSONArray("modules").getJSONObject(0)
        assertEquals("Módulo", modulo.getString("title"))
        val lecciones = modulo.getJSONArray("lessons")
        assertEquals("text", lecciones.getJSONObject(0).getString("kind"))
        assertEquals("https://example.com/a.pdf", lecciones.getJSONObject(0).getString("resourceUrl"))
        val quiz = lecciones.getJSONObject(1)
        assertEquals("exercise", quiz.getString("kind"))
        assertEquals("Quiz editado", quiz.getString("title"))
        assertEquals("intro", quiz.getString("prerequisiteKey"))
        val pregunta = quiz.getJSONObject("exercise").getJSONArray("questions").getJSONObject(0)
        assertEquals(1, pregunta.getInt("correctOption"))
        assertEquals(70, quiz.getJSONObject("exercise").getInt("passingScorePercent"))
    }

    @Test
    fun temarioLocalConvierteModulosYDetalles() {
        val leccion = Leccion(id = 10, cursoId = 7, moduloId = 3, titulo = "Primeros pasos", orden = 1)
        val detalle = DetalleLeccion(10, "Aprender", "Explicación", "", "Practicar", "")
        val curso = CursoLocal(7, "Mi curso", "Descripción", listOf(
            ModuloFormacion(Modulo(3, 7, "Básico", 1), listOf(LeccionFormacion(leccion, detalle, emptyList()))),
            ModuloFormacion(Modulo(4, 7, "Vacío", 2), emptyList()),
        ))
        val temario = temarioLocal(curso)
        assertNull(validarTemario(temario))
        assertEquals(1, temario.modulos.size)
        assertEquals("primeros-pasos", temario.modulos[0].lecciones[0].clave)
        assertEquals("Objetivo\nAprender\n\nExplicación\nExplicación\n\nActividad\nPracticar", temario.modulos[0].lecciones[0].cuerpo)

        val sinContenido = temarioLocal(curso.copy(modulos = emptyList()))
        assertNull(validarTemario(sinContenido))
        assertEquals("Descripción", sinContenido.modulos[0].lecciones[0].cuerpo)
    }

    @Test
    fun tokenDeOtroProyectoSeBorraSinEnviarse() {
        assertEquals(Restauracion.SinSesion, decidirRestauracion("abc", "abc", hayToken = false))
        assertEquals(Restauracion.Renovar, decidirRestauracion("abc", "abc", hayToken = true))
        assertEquals(Restauracion.Descartar, decidirRestauracion("otro", "abc", hayToken = true))
        assertEquals(Restauracion.Descartar, decidirRestauracion(null, "abc", hayToken = true))
    }

    @Test
    fun brandingYCatalogoSaneados() {
        assertNull(brandingSeguro(JSONObject("""{"displayName":"<b>x</b>","primaryColor":"red"}""")))
        val branding = brandingSeguro(JSONObject("""{"displayName":" Acme ","primaryColor":"#112233"}"""))!!
        assertEquals("Acme", branding.nombre)
        assertEquals("#112233", branding.acento)
        val curso = cursoCatalogo(JSONObject("""
            {"id":"11111111-1111-1111-1111-111111111111","companyId":"22222222-2222-2222-2222-222222222222",
             "companyName":"Acme","title":"UX","topicIds":[],"priceMinor":1250,"currency":"EUR"}
        """))
        assertEquals("12,50 EUR", precioTexto(curso.precio, curso.moneda))
        assertEquals("Gratis", precioTexto(0, "EUR"))
    }

    @Test
    fun pdfYEnlacesDeDescarga() {
        assertNull(validarPdf(1024))
        assertTrue(validarPdf(0) != null)
        assertTrue(validarPdf(5L * 1024 * 1024 + 1) != null)
        assertTrue(urlDescarga("https://x.supabase.co/storage/v1/object/sign/a?token=t", false))
        assertFalse(urlDescarga("http://10.0.2.2:54321/a", false))
        assertTrue(urlDescarga("http://10.0.2.2:54321/a", true))
        assertFalse(urlDescarga("https://u:p@x.test/a", true))
    }

    @Test
    fun ejercicioEditadoSeValidaYSePublica() {
        assertNull(validarEjercicio(EjercicioEditable(3, 70, listOf(PreguntaEditable("¿2+2?", listOf("3", "4"), 1)))))
        assertTrue(validarEjercicio(EjercicioEditable.nuevo) != null)
        assertTrue(validarEjercicio(EjercicioEditable(0, 70, listOf(PreguntaEditable("p", listOf("a", "b"), 0)))) != null)
        assertTrue(validarEjercicio(EjercicioEditable(3, 70, listOf(PreguntaEditable("p", listOf("a", "b"), 2)))) != null)

        val nuevo = EjercicioEditable(5, 80, listOf(PreguntaEditable(" ¿Capital? ", listOf("Roma", "Madrid"), 1)))
        val leccion = LeccionEditable("quiz", "Quiz", "", null, null, null, nuevo)
        val revision = RevisionEditable(null, listOf(ModuloEditable("M", listOf(leccion))))
        assertNull(validarTemario(revision))
        val quiz = temarioJson(revision).getJSONArray("modules").getJSONObject(0).getJSONArray("lessons").getJSONObject(0)
        assertEquals("exercise", quiz.getString("kind"))
        val ejercicio = quiz.getJSONObject("exercise")
        assertEquals(5, ejercicio.getInt("maxAttempts"))
        assertEquals("¿Capital?", ejercicio.getJSONArray("questions").getJSONObject(0).getString("prompt"))
        assertEquals(1, ejercicio.getJSONArray("questions").getJSONObject(0).getInt("correctOption"))
    }

    @Test
    fun muroYVideosDeEmpresa() {
        val entrada = entradaMuro(JSONObject("""
            {"id":"33333333-3333-3333-3333-333333333333","companyId":"22222222-2222-2222-2222-222222222222",
             "kind":"post","status":"visible","createdAt":"2026-12-14T10:00:00Z",
             "authorId":"44444444-4444-4444-4444-444444444444","title":null,"body":"Hola",
             "links":["https://ok.test/a?b=1","http://inseguro.test","https://u:p@x.test"],
             "reactions":{"counts":{"like":2,"useful":0,"insightful":1},"mine":["like"]},"commentCount":3}
        """))
        assertEquals(listOf("https://ok.test/a?b=1"), entrada.enlaces)
        assertEquals(2, entrada.reacciones.conteo["like"])
        assertTrue("like" in entrada.reacciones.mias)
        assertNull(entrada.titulo)
        assertEquals(3, entrada.comentarios)

        val retirada = entradaMuro(JSONObject("""
            {"id":"33333333-3333-3333-3333-333333333334","companyId":"22222222-2222-2222-2222-222222222222",
             "kind":"post","status":"removed","createdAt":"2026-12-14T10:00:00Z","removedAt":"2026-12-14T11:00:00Z"}
        """))
        assertTrue(retirada.retirada)
        assertNull(retirada.texto)

        assertNull(validarVideo(5_000_000))
        assertTrue(validarVideo(20_000_001) != null)
        assertTrue(validarVideo(0) != null)
        assertFalse(enlaceHttps("javascript:alert(1)"))
    }

    @Test
    fun tutorYPedidosSimulados() {
        val c = conversacion(JSONObject("""
            {"id":"55555555-5555-5555-5555-555555555555","courseId":"11111111-1111-1111-1111-111111111111",
             "studentId":"44444444-4444-4444-4444-444444444444","tutorId":"66666666-6666-6666-6666-666666666666",
             "createdAt":"2026-12-14T10:00:00Z","role":"tutor","lastSeq":4,"unread":2,"lastMessageAt":null}
        """))
        assertFalse(c.soyAlumno)
        assertEquals(2, c.sinLeer)
        assertNull(c.ultimaFecha)
        val m = mensaje(JSONObject("""{"seq":5,"senderId":"44444444-4444-4444-4444-444444444444","body":"Hola","createdAt":"2026-12-14T10:01:00Z"}"""))
        assertEquals(5, m.seq)
        val p = pedido(JSONObject("""
            {"id":"77777777-7777-7777-7777-777777777777","courseId":"11111111-1111-1111-1111-111111111111",
             "invitationId":null,"priceMinor":1999,"currency":"EUR","status":"pending","failureReason":null}
        """))
        assertEquals("19,99 EUR", precioTexto(p.precio, p.moneda))
        assertNull(p.fallo)
    }

    @Test
    fun migracionDeVideosSoloAceptaMp4Pequenos() {
        val dir = kotlin.io.path.createTempDirectory("nexora").toFile()
        try {
            val mp4 = java.io.File(dir, "a.mp4").apply { writeBytes(byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray() + ByteArray(32)) }
            assertNull(motivoVideo(mp4))
            val webm = java.io.File(dir, "b.webm").apply { writeBytes(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(32)) }
            assertEquals("Solo se pueden subir vídeos MP4.", motivoVideo(webm))
            assertEquals("El archivo ya no está en el dispositivo.", motivoVideo(java.io.File(dir, "no-existe.mp4")))
            val vacio = java.io.File(dir, "c.mp4").apply { writeBytes(ByteArray(0)) }
            assertNotNull(motivoVideo(vacio))
        } finally {
            dir.deleteRecursively()
        }
    }
}
