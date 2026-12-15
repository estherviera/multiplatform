# Nexora

Nexora es una plataforma de comunidades y formación. El único cliente es la app Android nativa (Kotlin y Compose). El servidor usa Kotlin y Ktor, con PostgreSQL de Supabase para los datos, Supabase Auth para las cuentas y Supabase Storage para PDF y vídeos. El cliente Expo se retiró: su historial sigue en Git.

| Ruta | Contenido |
| --- | --- |
| `backend/` | API Ktor con perfiles, empresas, cursos, matrículas, aprendizaje, comunidad y tutoría. |
| `frontend/android/` | App Android con Kotlin y Compose: catálogo, cursos, empresas, comunidad, tutor, compras simuladas, avisos y administración, todo a través de Ktor. [Configuración](docs/postgres-hosted.md#android-conectado-y-verificación). |

## Ejecutar la aplicación

La app se ejecuta en un emulador Android y habla con Ktor en el mismo ordenador. Ktor usa el Supabase compartido (proyecto `ujiypafbrieenwdvonsn`). Los scripts están en `infra/hosted/`, leen la configuración pública de [`demo.psd1`](infra/hosted/demo.psd1) y funcionan en cualquier Windows sin rutas propias de un equipo. Las contraseñas se piden al ejecutar y nunca se guardan.

### Requisitos (una vez por ordenador)

| Herramienta | Notas |
| --- | --- |
| Windows 10/11 con PowerShell 5.1 o 7 | Los scripts usan `gradlew.bat`; no funcionan tal cual en macOS ni Linux. |
| Git | Para clonar el repositorio. |
| Android Studio | Con Android SDK Platform-Tools y Emulator. Su Java (`jbr`) sirve para Gradle. |
| Emulador Android | API 33 o superior, creado en **Device Manager**. Verificado con un Pixel 4. |
| Internet | Gradle descarga sus dependencias y, si falta, el JDK 25 de su daemon (`gradle/gradle-daemon-jvm.properties`). Supabase usa el puerto 5432 del Session pooler. |

Si PowerShell bloquea los scripts, ejecuta una vez `Set-ExecutionPolicy -Scope CurrentUser RemoteSigned`.

### Pasos

1. Clona el repositorio y entra en la carpeta:

   ```powershell
   git clone --branch ale <URL del repositorio> Nexora
   ```

   ```powershell
   cd Nexora
   ```

2. Arranca el emulador desde Android Studio (**Device Manager → ▶**). Debe haber solo uno abierto.
3. En una terminal, arranca Ktor. Pide la contraseña de `app_runtime` (y la de `app_platform` para la administración global), que da el responsable del proyecto. Déjala abierta:

   ```powershell
   .\infra\hosted\Start-DemoKtor.ps1
   ```

   Opciones: `-WithoutPlatform` arranca sin administración global, `-WithStorage` habilita los PDF (pide la clave secreta y necesita ClamAV), `-SkipBuild` reutiliza la última compilación.

4. En otra terminal, compila e instala la app en el emulador. Conecta el emulador con Ktor por `adb reverse` y abre la app:

   ```powershell
   .\infra\hosted\Start-DemoAndroid.ps1
   ```

   Instala la app siempre con este script. Una compilación sin sus parámetros muestra «Nexora no está disponible en este momento». No hace falta abrir el proyecto en Android Studio: si no existe `local.properties`, el script usa el SDK donde encuentra `adb`.

5. Inicia sesión con una cuenta de prueba. Las cuentas, sus roles y los recorridos están en la [guía de la demo móvil](docs/demo-movil.md#6-cuentas-de-prueba).

### Base de datos (solo el operador)

Para aplicar migraciones nuevas al Supabase compartido, ejecuta `.\infra\hosted\Update-DemoSchema.ps1`, que pide la contraseña de `app_migrator` y ejecuta `migrate`, `validate` e `info`. `-NewPassword` cambia esa contraseña para todo el equipo: úsalo solo si nadie la conoce. Quien solo presenta no necesita este paso.

### Problemas frecuentes

| Síntoma | Causa y solución |
| --- | --- |
| «Nexora no está disponible en este momento» | La app se instaló sin configuración. Repite `Start-DemoAndroid.ps1`. |
| La app no conecta con el servidor | Ktor no está arrancado o se cerró su terminal. Arráncalo y repite `Start-DemoAndroid.ps1 -SkipBuild`. |
| `installDist` falla: la carpeta «is neither empty nor does it contain an installation» | Un Ktor anterior bloqueaba `backend\build\install`. Ciérralo, borra esa carpeta y repite. |
| Un curso publicado no aparece en el catálogo | Se publicó como Privado o No listado: solo admite matrículas con invitación. |
| Avisos `Failed to create process resource` en el emulador | Son del emulador en Windows y no afectan a la app. |

Más detalle: [guía de la demo móvil](docs/demo-movil.md), [conexión con Supabase](docs/arranque-nexora.md), [configuración del backend](backend/README.md) y [contrato OpenAPI](docs/openapi/nexora-saas-v1.yaml).

## Comprobaciones

Desde la raíz, con JDK 17 o posterior (Gradle descarga el JDK 25 de su daemon si falta):

```powershell
.\gradlew.bat -p backend test
```

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

Con Docker y Node.js 24, `node infra/ci/test-postgres.mjs` prueba contra PostgreSQL y GoTrue desechables, y `node infra/ci/test-postgres.mjs --account-smoke` recorre las cuentas, las invitaciones dentro de la app y el MFA. La [guía del backend](backend/README.md#ejecución-de-pruebas-unitarias-y-de-integración-local) recoge los pasos adicionales para las pruebas con PostgreSQL y Supabase Auth.

## Estado de entrega

Nexora no envía correos: no hay confirmación de registro, recuperación de contraseña ni invitaciones por correo. Las invitaciones a empresas se hacen dentro de la app por el UUID de la cuenta. El [plan de implementación](docs/implementation-plan.md#fase-9--verificación-final) recoge la verificación de la Fase 9 y los criterios pendientes de cierre.
