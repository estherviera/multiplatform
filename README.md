# Nexora

Nexora es una aplicación Android nativa para comunidades de formación. Reúne en un mismo sitio los cursos, recursos, vídeos y conversaciones de varias empresas o academias, y permite a cada alumno seguir su progreso.

Se dirige al alumnado que necesita un itinerario de aprendizaje y a los equipos que organizan la formación de sus miembros. El progreso queda asociado a la cuenta, cada empresa tiene su propio ámbito y la gestión distingue entre editar, guardar y publicar.

Proyecto final de la asignatura PAMN · Grupo 19.

## Autores

| Integrante | Qué hizo |
| --- | --- |
| **Alejandro** | Montó la base del backend SaaS con Ktor, PostgreSQL, Flyway y Supabase Auth. Desarrolló la separación de datos por empresa y funciones como certificados, informes y avisos. Rediseñó Android con Kotlin y Compose, conectó el catálogo y el editor a Supabase, retiró Expo y ajustó la navegación y la publicación de cursos. |
| **Esther Viera** | Creó el backend inicial y las primeras operaciones de comunidades. Desarrolló buena parte de la gestión de cursos: borradores, edición, asignación de formadores, publicación y catálogo público. Añadió medios privados y eventos de chat, preparó migraciones para Supabase alojado y trabajó en las comprobaciones de compilación, lint y OpenAPI. |
| **Victoria Yolanda Sánchez Fernández** | Creó el prototipo inicial de Android con acceso, registro y reproducción de vídeo. Implementó las matrículas, compras simuladas e invitaciones, además del temario versionado, el progreso por alumno y los intentos evaluados. Desarrolló los casos de uso, la persistencia y las rutas de comunidad y chat de tutoría. |

## Funcionalidades

- **Cuentas:** registro, inicio y cierre de sesión y cambio de contraseña con Supabase Auth.
- **Catálogo:** búsqueda y filtros por categoría y tema.
- **Cursos:** matrícula, lecciones, ejercicios con intentos, progreso, PDF por lección y certificados.
- **Comunidades de empresa:** muro con publicaciones, comentarios, reacciones y denuncias; vídeos y recursos.
- **Tutoría:** conversación privada con el tutor, con mensajes en directo.
- **Avisos:** bandeja de notificaciones y preferencias.
- **Gestión:** creación y publicación de cursos, formadores, códigos de invitación, miembros, informes y auditoría, según los permisos de la cuenta.
- **Compras simuladas:** no hay pasarela de pago ni se cobra nada.

## Capturas

![Inicio con aviso de red, acceso, registro, empresas, mis cursos y menú de Nexora](docs/capturas/nexora-android.png)

*Capturas de la versión actual en el emulador, sin el servidor en marcha: aviso de fallo de red, acceso, registro y menú.*

## Tecnologías

| Parte | Tecnología |
| --- | --- |
| App Android | Kotlin 2.4.21, Jetpack Compose, Material 3, Navigation Compose, ViewModel, corrutinas y Flow |
| Datos en el dispositivo | Room 2.8.5 y DataStore |
| Vídeo | Media3 1.6.1 |
| Servidor | Kotlin y Ktor 3.6.1 |
| Base de datos | PostgreSQL de Supabase, con migraciones Flyway |
| Cuentas y archivos | Supabase Auth y Supabase Storage |
| Comprobaciones | JUnit, pruebas instrumentadas, Android Lint y GitHub Actions |

## Arquitectura

```
App Android (Compose + ViewModel)
   │                      │
   │ HTTP                 │ Inicio de sesión (clave publicable)
   ▼                      ▼
Backend Ktor ────────▶ Supabase Auth
   │
   ├──▶ PostgreSQL de Supabase
   └──▶ Supabase Storage
```

El backend sigue una **arquitectura hexagonal** (puertos y adaptadores): el dominio y los casos de uso no dependen de Ktor ni de la base de datos, las rutas HTTP son los adaptadores de entrada y la persistencia y el almacenamiento son los de salida.

La app sigue el patrón MVVM: las pantallas observan el estado de los ViewModel y la capa de datos habla con Ktor. Los permisos de cada acción los decide el servidor. El token de acceso se guarda solo en memoria y el de renovación se cifra con Android Keystore.

| Ruta | Contenido |
| --- | --- |
| `frontend/android/` | App Android |
| `backend/` | API Ktor (dominio, casos de uso, adaptadores y arranque) |
| `infra/` | Scripts para arrancar y probar |
| `docs/` | Guías y contrato OpenAPI |

## Compilación y ejecución

### Requisitos

- Android Studio con SDK 37 y un emulador (Android 8.0 o superior).
- JDK 17 o posterior (sirve el de Android Studio).
- Windows con PowerShell, para los scripts de arranque.

### Compilar la app

```powershell
.\gradlew.bat :app:assembleDebug
```

### Ejecutar la demo completa

La app necesita el backend en marcha y las credenciales del proyecto de Supabase, que no están en el repositorio. En una terminal:

```powershell
.\infra\hosted\Start-DemoKtor.ps1
```

Con el emulador encendido, en otra terminal:

```powershell
.\infra\hosted\Start-DemoAndroid.ps1
```

La [guía de la demo móvil](docs/demo-movil.md) explica la preparación, las cuentas de prueba y el guion. Más detalles en la [guía de arranque](docs/arranque-nexora.md), el [contrato OpenAPI](docs/openapi/nexora-saas-v1.yaml) y la [configuración del backend](backend/README.md).

### Pruebas

```powershell
.\gradlew.bat -p backend test
```

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

Con Docker y Node.js 24, `node infra/ci/test-postgres.mjs` prueba contra PostgreSQL y GoTrue desechables.

## Versiones

| Versión de la app | Compilación | SDK mínimo | SDK objetivo | Gradle | Android Gradle Plugin |
| --- | --- | --- | --- | --- | --- |
| 1.0 (versionCode 1) | SDK 37 | 26 | 37 | 9.9.2 | 9.5.1 |

## Limitaciones

- Nexora no envía correos: no hay confirmación de registro, recuperación de contraseña ni invitaciones por correo.
- Las compras son simuladas.
- La demo depende del backend y del proyecto de Supabase del equipo.
- El recorrido conectado completo (matrícula, progreso y publicación) está pendiente de verificar en la versión final.
- Quedan por medir el contraste, el escalado de fuente y la navegación con TalkBack.
