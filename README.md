# Nexora

Nexora es una plataforma de comunidades y formación. El único cliente es la app Android nativa (Kotlin y Compose). El servidor usa Kotlin y Ktor, con PostgreSQL de Supabase para los datos, Supabase Auth para las cuentas y Supabase Storage para PDF y vídeos. El cliente Expo se retiró: su historial sigue en Git.

| Ruta | Contenido |
| --- | --- |
| `backend/` | API Ktor con perfiles, empresas, cursos, matrículas, aprendizaje, comunidad y tutoría. |
| `frontend/android/` | App Android con Kotlin y Compose: catálogo, cursos, empresas, comunidad, tutor, compras simuladas, avisos y administración, todo a través de Ktor. [Configuración](docs/postgres-hosted.md#android-conectado-y-verificación). |

## Arranque

Para presentar Nexora en un emulador Android con el Supabase compartido, sigue la [guía de la demo móvil](docs/demo-movil.md). La [guía de arranque](docs/arranque-nexora.md) explica cómo conectar Ktor y la app a Supabase. Consulta también el [contrato OpenAPI](docs/openapi/nexora-saas-v1.yaml) y la [configuración del backend](backend/README.md).

## Comprobaciones

Desde la raíz, con JDK 17 o posterior:

```powershell
.\gradlew.bat -p backend test
```

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

Con Docker y Node.js 24, `node infra/ci/test-postgres.mjs` prueba contra PostgreSQL y GoTrue desechables, y `node infra/ci/test-postgres.mjs --account-smoke` recorre las cuentas, las invitaciones dentro de la app y el MFA. La [guía del backend](backend/README.md#ejecución-de-pruebas-unitarias-y-de-integración-local) recoge los pasos adicionales para las pruebas con PostgreSQL y Supabase Auth.

## Estado de entrega

Nexora no envía correos: no hay confirmación de registro, recuperación de contraseña ni invitaciones por correo. Las invitaciones a empresas se hacen dentro de la app por el UUID de la cuenta. El [plan de implementación](docs/implementation-plan.md#fase-9--verificación-final) recoge la verificación de la Fase 9 y los criterios pendientes de cierre.
