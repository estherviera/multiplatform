# Nexora

Nexora es una plataforma de comunidades y formación. Expo es el cliente principal para el desarrollo del SaaS. El servidor usa Kotlin y Ktor, con PostgreSQL para los datos y Supabase Auth para las cuentas.

| Ruta | Contenido |
| --- | --- |
| `frontend/mobile/` | Cliente Expo y TypeScript. Consulta el catálogo público de Ktor y permite registrarse e iniciar y cerrar sesión. |
| `backend/` | API SaaS con perfiles, empresas, cursos, matrículas, aprendizaje, comunidad y tutoría. Incluye la API de demostración con SQLite. |
| `frontend/android/` | Prototipo Android con Kotlin y Compose. Guarda sus datos y sesiones en el dispositivo. |

## Arranque

La [guía de arranque](docs/arranque-nexora.md) explica cómo iniciar Ktor, preparar un curso de ejemplo y abrir el cliente Expo. La [guía de Expo](frontend/mobile/README.md) detalla cómo probarlo en el emulador Android y en el navegador. Consulta también el [contrato OpenAPI](docs/openapi/nexora-saas-v1.yaml) y la [configuración del backend](backend/README.md).

## Comprobaciones

Desde la raíz, con JDK 17 y Node.js 24:

```powershell
.\gradlew.bat -p backend test
npm.cmd --prefix frontend/mobile ci
npm.cmd --prefix frontend/mobile test
npm.cmd --prefix frontend/mobile run typecheck
```

Para compilar y comprobar el prototipo Android, usa `.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`. La [guía del backend](backend/README.md#ejecución-de-pruebas-unitarias-y-de-integración-local) recoge los pasos adicionales para las pruebas con PostgreSQL y Supabase Auth.

## Próxima entrega

La fase 7 conectará en Expo la matrícula gratuita, la lista de cursos del alumno, el acceso a la primera lección y el guardado del progreso. Los [incrementos y criterios de aceptación](docs/implementation-plan.md#fase-7--primer-recorrido-móvil) están en el plan de implementación.
