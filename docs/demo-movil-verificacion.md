# Registro de verificación de la demo móvil

Fecha: 14-12-2026. Equipo: Windows 11, Windows PowerShell 5.1, Node.js 24.22.1, JDK 25 de Android Studio y emulador Pixel 4 con Android 17 y Expo Go 58.0.7.

## Revisión

- Base: `9ff5a7f` en la rama `ale`. Incluye `4c21a99` y `eda5bdd`.
- Cambios de esta entrega:
  - scripts `infra/hosted/Start-DemoKtor.ps1`, `Start-DemoExpo.ps1`, `Initialize-DemoAdminTotp.ps1` y `DemoCommon.ps1`;
  - configuración compartible `infra/hosted/demo.psd1` y certificado `infra/hosted/certs/supabase-ca.crt`;
  - indicador de conexión solo en desarrollo (`frontend/mobile/src/connection.ts`);
  - tecleo carácter a carácter en `infra/ci/account-expo-smoke.mjs`.

## Proyecto Supabase

| Comprobación | Resultado |
| --- | --- |
| Referencia | `ujiypafbrieenwdvonsn`. Es la que usaba el lanzador anterior. El equipo debe confirmar que es la de la demo. |
| Supabase Auth con la clave publicable | Responde. Confirmación de correo activa (`mailer_autoconfirm=false`) y altas permitidas. |
| Pooler `aws-0-eu-west-1.pooler.supabase.com:5432` | Accesible. Presenta la raíz «Supabase Root 2021 CA», con la misma huella que el certificado versionado. |
| `Start-DemoKtor.ps1` hasta pedir los secretos | Correcto: certificado, pooler y Auth verificados. |
| Historial de Flyway y V25 | **Sin verificar.** Requiere SQL Editor del proyecto o la contraseña de `app_migrator`. |
| `prepare-account-auth.sql` | **Sin ejecutar.** Requiere el rol `postgres` del proyecto. |
| SMTP, plantillas y URL de redirección | **Sin verificar.** Requiere acceso de administración a Authentication. |
| Cuentas de cliente, organizador y formador | **Sin preparar.** El UUID del administrador global (`admin@nexora.test`) ya está en `demo.psd1`. |

## Emulador Android con Expo Go

| Recorrido | Entorno | Resultado |
| --- | --- | --- |
| Expo Go conectado al proyecto alojado, indicador «Desarrollo · API 127.0.0.1:8080 · Supabase ujiypafbrieenwdvonsn» | Alojado | Verificado |
| Ktor con `app_runtime` y `app_platform` por TLS `verify-full`: `/health/ready` con `database: ok` | Alojado | Verificado |
| Catálogo de Supabase en el emulador | Alojado | Se carga mediante `adb reverse`, pero muestra «Aún no hay cursos»: el proyecto no tiene cursos públicos publicados. `10.0.2.2:8080` no acepta conexiones TCP desde este emulador |
| Ktor detenido: «No se pudo cargar el catálogo» con **Reintentar** | Alojado (Auth) | Verificado |
| Inicio de sesión, matrícula y progreso tras reabrir | Alojado | **Pendiente:** requiere un curso publicado y gratuito, y una cuenta de cliente |
| Organizador: invitación por correo, alta de cuenta nueva y aceptación | Aislado (Docker, Mailpit) | Verificado con `node infra/ci/test-postgres.mjs --account-email --expo-android` |
| Cliente: no ve «Administrar usuarios» y abre «Mi cuenta» | Aislado | Verificado |
| Registro, confirmación por correo, cambio de contraseña con cierre de sesiones y recuperación | Aislado | Verificado |
| Administrador global: TOTP, búsqueda, ficha, suspensión y reactivación | Aislado | Verificado |
| API: pérdida de acceso de la sesión suspendida (`401` en la siguiente petición) y recuperación al reactivar | Aislado | Verificado |
| Formularios con el teclado abierto | Aislado | Verificado: el recorrido rellena y envía todos los formularios con el teclado visible |
| Reenvío y revocación de invitaciones, rechazo del directorio global al organizador, aislamiento entre empresas | Aislado (API y SQL) | Verificado por la API en la misma ejecución (`account-email-smoke.mjs` y `verifyAccountAdministration`). En las pantallas del emulador queda pendiente |
| Protección del último administrador activo | — | Cubierta por `MembershipManagementIntegrationTest`, que necesita PostgreSQL. **Pendiente** en el emulador |
| Editor de versiones del temario y revisión fijada a una matrícula anterior | — | **Pendiente** en el emulador. Necesita datos de demostración en el proyecto |
| Enlace inválido o caducado en `/auth/confirm` | — | **Pendiente** en el navegador del emulador |
| PDF con Storage y ClamAV | — | **Pendiente:** requiere la clave secreta de Storage |

## Incidencias encontradas

- Inyectar una cadena entera con `adb input text` en Android 17 perdía caracteres y una `!` aislada fallaba en la shell del dispositivo. El arnés ahora teclea cada carácter entre comillas. Un usuario que teclea a mano no se ve afectado.
- Con el emulador saturado (carga 34 en 4 núcleos y uso de swap), Expo Go mostró un ANR y el servidor de adb dejó de responder. Un arranque en frío lo resolvió. La guía incluye ambos remedios.
- En el entorno de este equipo, `NoDefaultCurrentDirectoryInExePath=1` impide que `test-postgres.mjs` encuentre `gradlew.bat`. Elimina la variable en la terminal antes de ejecutarlo.

## Comprobaciones automáticas

- `npm.cmd test` (52 pruebas) y `npm.cmd run typecheck` en `frontend/mobile`: correctos.
- `node infra/ci/test-postgres.mjs --account-email --expo-android`: correcto (salida 0).
- `.\gradlew.bat -p backend test`: correcto, 192 pruebas sin fallos. Se omiten 36 de integración que necesitan PostgreSQL.

## App Android nativa contra Supabase (2026-12-14)

| Comprobación | Resultado |
| --- | --- |
| `.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest` | Correcto. 8 pruebas, 0 fallos. `NubeTest` cubre las URL de depuración y de distribución, la validación del temario, la conservación de ejercicios al publicar y la conversión de cursos de Room. |
| `.\gradlew.bat :app:lintDebug` | Sin errores. Solo avisos de versiones nuevas de dependencias. |
| `Start-DemoAndroid.ps1 -SkipBuild` con Ktor y Supabase `ujiypafbrieenwdvonsn` | Comprueba Auth y Ktor, aplica `adb reverse` y abre la app. |
| Catálogo en el emulador | Muestra `Desarrollo · API 127.0.0.1:8080 · Supabase ujiypafbrieenwdvonsn` y «Aún no hay cursos publicados», igual que `GET /api/v1/catalog/courses`. |
| Secciones con sesión sin iniciar sesión | Muestran el acceso con Iniciar sesión, Crear cuenta y Recuperar acceso. |
| Sesión, gestión de cursos, usuarios, MFA y migración con cuentas reales | **Sin verificar.** Requiere que el operador inicie sesión con las cuentas de demostración del proyecto compartido. Usa el guion de la sección 5 desde la app nativa. |

## Fase 2: Android a la par que Expo (2026-12-14, segunda entrega)

| Comprobación | Resultado |
| --- | --- |
| `.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` | Correcto. `NubeTest` tiene 10 pruebas y 0 fallos. Lint no da avisos en los archivos remotos nuevos; quedan los avisos previos de dependencias y del código local. |
| Token de otro proyecto | Cubierto por una prueba unitaria de `decidirRestauracion`. Sin sesión guardada no hay nada que restaurar. Si el proyecto coincide, se renueva. Si es distinto o falta, se descarta y se borra localmente sin llamar a Auth. |
| Branding, precios, PDF y ejercicios | Cubiertos por pruebas unitarias: el branding descarta HTML y colores no válidos, el límite del PDF es 5 MiB, el enlace de descarga solo admite HTTPS o HTTP local en depuración, y el ejercicio editado se valida con los límites del contrato y se serializa. |
| Barra inferior, catálogo con filtros, avisos, perfil, certificados, PDF de lección, clasificación, editor de ejercicios, invitación por UUID y alta de empresas en el emulador | **Sin verificar.** Ktor y el emulador estaban apagados; arrancar Ktor requiere que el operador escriba los secretos. |
| Búsqueda de candidatos y `checks.authProject` | **Pendientes del backend (fase 1).** El cliente Android ya usa el contrato `GET /companies/{id}/user-administration/candidates?email=` → `{"items":[{"id","email","displayName","member"}]}`. |

## Fase 3, primera entrega: empresas (2026-12-14)

| Comprobación | Resultado |
| --- | --- |
| `.\gradlew.bat -p backend test` y `node infra/ci/test-postgres.mjs` | Correcto. 197 pruebas, 0 fallos y 0 omitidas, con V26–V29, muro, vídeos, recursos, favoritos, candidatos e invitación por UUID. |
| `.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` | Correcto. `NubeTest` tiene 11 pruebas y 0 fallos. Lint no da avisos en los archivos remotos. |
| Muro y vídeo en Android | Las pruebas unitarias cubren que el contenido retirado no muestra texto, que solo se aceptan enlaces HTTPS sin credenciales, las reacciones y el límite de 20 MB. |
| Directorio, muro, subida y reproducción de vídeo, y recursos en el emulador | **Sin verificar.** Ktor y el emulador estaban apagados. |
| Migraciones V26–V29 y bucket `nexora-videos` en el Supabase alojado | **Sin aplicar.** Lo hace el operador de la base, después de comprobar V25 y `prepare-account-auth.sql`. |

## Fase 3, segunda entrega: comunidad, tutor, compras, invitaciones a cursos e informes (2026-12-14)

| Comprobación | Resultado |
| --- | --- |
| `.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` | Correcto. `NubeTest` tiene 12 pruebas y 0 fallos, con conversaciones, mensajes y pedidos simulados. Lint no da avisos en los archivos remotos. |
| Contratos | Los clientes usan las rutas existentes de Ktor: `/courses/{id}/community/*`, `/community/*`, `/tutor-conversations/*` (con SSE), `/courses/{id}/orders`, `/orders/{id}/confirm/cancel`, `/course-invitations/*`, `/courses/{id}/invitations` y `/companies/{id}/reports/*` y `/audit-events`. No requieren migraciones nuevas. |
| Comunidad, chat en directo, compra simulada, canje de código e informes en el emulador | **Sin verificar.** Ktor y el emulador estaban apagados. |

## Fase 4: limpieza de Android y cuentas de la demo (2026-12-14)

| Cambio o comprobación | Resultado |
| --- | --- |
| Modo local | Se eliminaron `NEXORA_LOCAL_DEMO`, `-Pnexora.localDemo`, el acceso local con contraseñas en Room, `SesionManager`, `NexoraViewModel`, `VideoViewModel` y las pantallas locales. `MainActivity` abre siempre la app conectada a Ktor y Supabase. |
| Room | Sin cambios de esquema; solo se añadieron dos consultas de lectura. La semilla de ejemplo se conserva porque las pruebas de migración de Room dependen de ella y no se muestra en la app. |
| Datos de este dispositivo | Ahora sube también las publicaciones propias al muro, los vídeos MP4 de hasta 20 MB (con una `upload_key` fija por vídeo y proyecto) y los recursos con enlace HTTPS. Los recursos locales sin archivo se listan con el motivo y no se suben. Lo ya subido no se repite. |
| Demo local de catálogo | Se retiraron `infra/local/Start-CatalogDemo.ps1`, su semilla y sus scripts auxiliares. |
| `Initialize-DemoAccounts.ps1` | Se comprobó su sintaxis. **No se ejecutó**: necesita la clave secreta del proyecto. |
| `.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` y compilación de `androidTest` | Correcto. `NubeTest` tiene 13 pruebas, incluida la detección de MP4. Se borraron las pruebas instrumentadas de las pantallas locales. |
| Emulador | **Sin verificar.** Ktor y el emulador estaban apagados. |

## Fase 5: retirada de Expo y de los correos (2026-12-14)

Decisión del usuario: Nexora no envía correos de confirmación ni de recuperación, y las invitaciones llegan dentro de la app.

| Cambio o comprobación | Resultado |
| --- | --- |
| Expo | Se borró `frontend/mobile`, el job `expo` de CI, `Start-DemoExpo.ps1`, `account-expo-smoke.mjs` y `account-email-smoke.mjs`. Los cambios de Expo sin confirmar se guardaron en el `git stash` «Expo: cambios sin confirmar guardados antes de retirarlo (fase 5)». |
| Ktor sin correos | Se retiraron `POST /auth/recovery`, `POST /platform/users/{id}/recovery`, la invitación por correo y su reenvío, el adaptador `SupabaseAccountEmail`, `NEXORA_AUTH_ADMIN_KEY` y `NEXORA_ACCOUNT_CALLBACK_URL`. Esas rutas responden 404. Se actualizó el contrato OpenAPI. Sin migraciones nuevas. |
| Android sin correos | Sin «Recuperar acceso», sin reenvío de confirmación, sin invitación por correo, sin recuperación en el panel global y sin `nexora.accountCallbackUrl`. Si el proyecto aún exige confirmar el correo, el registro lo explica. La migración local invita por UUID a las cuentas que ya existen. |
| Scripts de la demo | Sin puerto web 8083 ni retorno de correo. `Start-DemoKtor.ps1` ya no pide la clave secreta de Auth y avisa si el proyecto exige confirmar el correo. |
| CI | Nuevos jobs `android` (compilación, pruebas unitarias, lint y compilación de `androidTest`) y `account-smoke`. |
| `node infra/ci/test-postgres.mjs --account-smoke` | Correcto: registro como cliente sin empresa, búsqueda por correo exacto, invitación por UUID idempotente que otra cuenta no puede aceptar, revocación, rutas de correo en 404, membresías, cambio de contraseña, MFA y suspensión global. |
| `.\gradlew.bat -p backend test` | Correcto. |
| `.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` | Correcto. `NubeTest` tiene 13 pruebas y 0 fallos. |
| Smoke por adb en un emulador (`android-smoke.mjs`) | **No implementado.** El job de Android compila y prueba sin emulador. |
| Supabase compartido | **Pendiente de un Owner:** desactivar **Confirm email** para que el registro desde la app funcione. No se cambió desde el repositorio. |
