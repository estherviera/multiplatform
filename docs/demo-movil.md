# Demo móvil de Nexora con Supabase compartido

Esta guía prepara una demostración de la app Android de Nexora (Kotlin y Compose) en un emulador. Ktor se ejecuta en el ordenador de quien presenta. Supabase alojado guarda el catálogo, las cuentas, las empresas, las membresías, las matrículas, el temario, el progreso, los muros, los vídeos y los recursos.

```
Emulador Android (app Nexora) ──127.0.0.1:8080 (adb reverse)──▶ Ktor en 127.0.0.1:8080 ──TLS verify-full──▶ PostgreSQL de Supabase
        │                                                          ├──────────── JWKS / Auth ──────────▶ Supabase Auth
        │                                                          └──────────── Storage (opcional) ───▶ Supabase Storage
        └──── Auth con clave publicable ─────────────────────────────────────────────────────────────▶ Supabase Auth
```

Ktor decide los permisos. Supabase Auth gestiona las identidades. La app solo recibe la clave publicable. Las credenciales de PostgreSQL y de Storage se introducen únicamente en el proceso de Ktor.

**Nexora no envía correos.** No hay confirmación de registro, recuperación de contraseña ni invitaciones por correo. El organizador escribe el correo exacto de una cuenta que ya existe y la invita dentro de la app. La persona invitada acepta la invitación en **Perfil**. Si alguien olvida su contraseña, un Owner del proyecto la restablece desde el panel de Supabase.

## 1. Qué se comparte y qué es secreto

| Dato | Dónde está | ¿Se puede compartir? |
| --- | --- | --- |
| Referencia del proyecto, pooler y puertos | [`infra/hosted/demo.psd1`](../infra/hosted/demo.psd1) | Sí, está versionado. |
| URL de Auth `https://<ref>.supabase.co/auth/v1` | Se deriva de la referencia | Sí. |
| Clave publicable `sb_publishable_…` | `PublishableKey` en `demo.psd1` | Sí. Es pública y ya está versionada. |
| Certificado CA de PostgreSQL | `infra/hosted/certs/supabase-ca.crt` ([huella y renovación](../infra/hosted/certs/README.md)) | Sí. Es público y ya está versionado. |
| UUID del administrador global | `GlobalAdminSub` en `demo.psd1` | Sí. Es un identificador, no un secreto. |
| Contraseña de `app_runtime.<ref>` | Gestor de secretos del equipo | **No.** Se pide al arrancar Ktor. |
| Contraseña de `app_platform.<ref>` | Gestor de secretos del equipo | **No.** Solo si hay administración global. |
| Clave secreta del proyecto `sb_secret_…` | Gestor de secretos del equipo | **No.** La usan `Initialize-DemoAccounts.ps1` y Ktor con `-WithStorage`. |
| Contraseñas de las cuentas de prueba y semillas TOTP | Gestor de secretos del equipo, compartidas con quien presenta | **No.** Nunca en el repositorio, en chats ni en capturas. |
| Contraseña de `app_migrator` y del administrador de la base | Solo el operador de la base | **No.** No se necesitan para presentar. |

`Start-DemoKtor.ps1` pide los secretos con `Read-Host -AsSecureString` y los pasa solo al entorno del proceso Java de Ktor. No los guarda, no los muestra ni los deja en la sesión de PowerShell ni en el daemon de Gradle. Para ajustes de un solo equipo, como otra ruta del certificado u otros puertos, copia `demo.psd1` como `demo.local.psd1`, que Git ignora.

## 2. Preparación del equipo (una vez por ordenador)

Requisitos en Windows 10 u 11:

| Herramienta | Versión | Comprobación |
| --- | --- | --- |
| Git | Cualquiera reciente | `git --version` |
| Windows PowerShell 5.1 o PowerShell 7 | Incluido en Windows | `$PSVersionTable.PSVersion` |
| JDK 17 o posterior | El de Android Studio sirve (`C:\Program Files\Android\Android Studio\jbr`) | Los scripts lo buscan en `JAVA_HOME`, Android Studio y `PATH` |
| Android Studio | Con Android SDK Platform-Tools y Emulator | `& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" version` |
| Emulador Android | API 33 o superior (verificado con un Pixel 4 en Android 17) | Device Manager → Create Device |

1. Clona la rama `ale` y entra en la carpeta:

   ```powershell
   git clone --branch ale <URL del repositorio> Nexora
   ```

   ```powershell
   cd Nexora
   ```

2. El certificado, la clave publicable y el UUID del administrador global ya vienen en el repositorio.
3. Compila Ktor una vez para que el día de la demo arranque rápido:

   ```powershell
   .\gradlew.bat -p backend installDist
   ```

   Si Gradle no encuentra Java, define antes `$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'`.

4. En Android Studio, abre **Device Manager**, crea el emulador y arráncalo una vez.
5. Pide al responsable del proyecto acceso a las credenciales del apartado 1 y a las cuentas de prueba del apartado 6.

Si PowerShell bloquea los scripts, permite los scripts locales solo para tu usuario con `Set-ExecutionPolicy -Scope CurrentUser RemoteSigned` o ejecuta cada uno con `powershell -ExecutionPolicy Bypass -File <script>`.

## 3. Preparación de Supabase (operador de la base, una vez)

Esta sección requiere permisos de administración del proyecto. La persona que presenta no la necesita.

### 3.1 Confirmar el proyecto y el estado de Flyway

1. Confirma con el equipo que `ujiypafbrieenwdvonsn` es el proyecto de la demo. Si cambia, actualiza `ProjectRef` y `PoolerHost` en `demo.psd1`.
2. En **SQL Editor**, ejecuta estas consultas de solo lectura:

   ```sql
   SELECT installed_rank, version, description, success, installed_on
   FROM nexora.flyway_schema_history ORDER BY installed_rank DESC LIMIT 6;

   SELECT to_regclass('nexora.auth_account_directory') AS directorio,
          to_regclass('nexora.auth_account_sessions') AS sesiones;

   SELECT (SELECT count(*) FROM nexora.courses) AS cursos,
          (SELECT count(*) FROM nexora.companies) AS empresas,
          (SELECT count(*) FROM nexora.enrollments) AS matriculas;
   ```

   Anota los recuentos. Sirven para comprobar después que no se ha perdido nada.

3. V25 debe figurar con `success = true` y las dos vistas deben existir. Si las vistas aparecen como `NULL`, ejecuta [`infra/hosted/prepare-account-auth.sql`](../infra/hosted/prepare-account-auth.sql) en SQL Editor con el administrador del proyecto (`postgres`). **No apliques V26 o posteriores hasta que se cumplan las dos condiciones.**
4. Aplica las migraciones pendientes (V26–V29) con `app_migrator` siguiendo la [guía alojada](postgres-hosted.md#ejecutar-flyway-por-etapas). Usa `migrate`, `validate` e `info` en ese orden. Flyway solo añade migraciones y conserva los datos existentes.
5. Repite las consultas. Deben aparecer V29 con `success = true` y los mismos recuentos o mayores.

### 3.2 Auth sin correos

En **Authentication** del proyecto:

1. **Sign In / Providers → Email**: desactiva **Confirm email**. Así una cuenta creada en la app entra directamente como cliente. Si se deja activado, la app avisa de que la cuenta quedó pendiente y no puede entrar. Este cambio lo hace un Owner del proyecto; los scripts no lo tocan.
2. No hace falta SMTP, plantillas de correo ni URL de redirección: Nexora no los usa.
3. **Multi-Factor**: mantén TOTP habilitado para el administrador global.

### 3.3 Cuentas y datos de demostración

Las cuentas se preparan con `Initialize-DemoAccounts.ps1`, descrito más abajo en «Cuentas de la demo». Después:

1. Copia el UUID del administrador global en `GlobalAdminSub` y reinicia Ktor.
2. La persona titular del administrador global inscribe su TOTP con `.\infra\hosted\Initialize-DemoAdminTotp.ps1 -Email <correo>`. Si ya tiene uno verificado, el script lo conserva.
3. En la app, el administrador global abre **Perfil → Administración → Usuarios y empresas → Toda la plataforma**, busca la cuenta del organizador y da de alta **Nexora Demo** con ella como organizador.
4. El organizador invita al formador por su correo exacto con el rol de formador. El formador acepta en **Perfil**. Después, el organizador lo asigna al curso de prueba en **Gestión de cursos**.
5. Crea en **Nexora Demo** un curso **[DEMO] Recorrido Nexora** con al menos dos revisiones publicadas del temario. Matricula al cliente antes de publicar la segunda revisión, para mostrar que conserva la primera.

No modifiques cursos, cuentas ni matrículas reales. Las pruebas que crean muchas cuentas o alteran el catálogo se hacen en un entorno aislado con `node infra/ci/test-postgres.mjs --account-smoke` y Docker Desktop.

### 3.4 PDF y vídeos (opcional)

Crea en **Storage** el bucket privado `nexora-private` para PDF y otros adjuntos (5 MiB) y `nexora-videos` para vídeos (20 MB, solo `video/mp4`), sin políticas para clientes. Arranca ClamAV en `127.0.0.1:3310` en el ordenador de quien presenta, con `StreamMaxLength` de al menos 20 MB. Por ejemplo, con Docker:

```powershell
docker run -d --name nexora-clamav -p 127.0.0.1:3310:3310 clamav/clamav:stable
```

Espera a que termine de cargar las firmas (`docker logs -f nexora-clamav`) y arranca Ktor con `-WithStorage`. Los detalles están en `backend/README.md`.

## 4. Día de la demo: lista de arranque

Abre dos terminales de PowerShell en la raíz del repositorio y sigue este orden.

| # | Terminal | Comando | Puerto | Debe mostrar |
| --- | --- | --- | --- | --- |
| 0 | Android Studio | Device Manager → ▶ del emulador | `emulator-5554` | Pantalla de inicio de Android |
| 1 | Ktor | `.\infra\hosted\Start-DemoKtor.ps1 -SkipBuild` | 8080 | `Ktor listo en http://127.0.0.1:8080 → Supabase ujiypafbrieenwdvonsn` y `"status": "ready"` |
| 2 | App | `.\infra\hosted\Start-DemoAndroid.ps1` | 8080 | Nexora abierta en el emulador |

1. En la terminal 1, Ktor comprueba el certificado, el pooler y Supabase Auth, y después pide las credenciales. Pega cada una desde el gestor de secretos. No se ven al escribir.
2. Comprueba Ktor y el proyecto:

   ```powershell
   Invoke-RestMethod http://127.0.0.1:8080/health/ready | ConvertTo-Json -Depth 5
   ```

3. `Start-DemoAndroid.ps1` comprueba Auth y que Ktor usa el mismo proyecto que el perfil (`checks.authProject` de `/health/ready`). Después aplica `adb reverse` al puerto 8080, cierra la app con `am force-stop`, compila e instala la variante de depuración y la abre. Usa `-SkipBuild` si ya está instalada. No pide secretos.
4. Comprueba el proyecto en el resultado de `/health/ready` o en la salida de `Start-DemoAndroid.ps1`.

### Volver a abrir Nexora

Si solo cerraste Nexora, toca su icono en el emulador. Si cerraste el emulador, arranca el Pixel 4 desde **Device Manager** y ejecuta `.\infra\hosted\Start-DemoAndroid.ps1 -SkipBuild` para volver a enlazar el puerto y abrir la app instalada.

Si Ktor se detuvo, ejecuta primero `.\infra\hosted\Start-DemoKtor.ps1 -SkipBuild -WithoutPlatform`. Introduce la contraseña habitual del rol `app_runtime` en la terminal y déjala abierta. Este arranque permite usar el catálogo y las cuentas. La credencial de migración se utiliza al actualizar el esquema.

### Qué hay en la app

La barra inferior tiene cinco pestañas:

- **Inicio**: el catálogo con búsqueda (sobre lo ya cargado), filtros de categoría y tema, colores de cada empresa y **Cargar más**. Desde aquí también se continúan los cursos matriculados. Si el catálogo está vacío, las cuentas con permiso pueden abrir **Ver cursos en gestión** y consultar los borradores. El menú superior también ofrece **Gestión de cursos** a esas cuentas.
- **Empresas**: el directorio de empresas con su icono, categoría, miembros y cursos. Para los miembros activos, la ficha de cada empresa tiene:
  - **Muro**: publicaciones con enlace HTTPS opcional, comentarios, reacciones y denuncias. El organizador ve las denuncias pendientes y puede retirar el contenido o descartar la denuncia.
  - **Vídeos**: el organizador o formador elige un MP4 de hasta 20 MB con el selector del sistema. Si la subida se corta, «Reintentar subida» repite la misma clave y no duplica el vídeo. Se reproducen con Media3 desde una URL temporal que firma Ktor.
  - **Recursos**: enlaces HTTPS y archivos PDF, PNG o JPEG de hasta 5 MiB.
  - **Cursos**: los cursos publicados de la empresa.

  Quien no es miembro solo ve la ficha pública y los cursos.
- **Mis cursos**: matrículas, certificados y canje de códigos de invitación a cursos. En el detalle de un curso están los ejercicios con intentos y prerrequisitos y los PDF de cada lección. Al llegar al 100 % aparece **Emitir certificado**.
- **Avisos**: la bandeja guardada en Supabase, con filtro de no leídos y **Marcar todos como leídos**.
- **Perfil**: inicio de sesión, «Crear cuenta», nombre visible, invitaciones propias (aceptar o rechazar), preferencias de avisos, cambio de contraseña, conversaciones con tutores, **Datos de este dispositivo** y cierre de sesión.

En el detalle de un curso:

- **Comprar (simulado)** abre un pedido de un curso de pago con `Idempotency-Key`. «Confirmar compra» matricula y «Cancelar» lo anula. No hay pasarela de pago real ni se cobra nada.
- **Comunidad y tutor**, para matriculados y formadores:
  - la comunidad del curso, con publicaciones, comentarios, reacciones y denuncias; los formadores moderan;
  - la conversación privada con el tutor principal. Los mensajes llegan en directo por SSE y la app reconecta sola desde el último mensaje.

En **Perfil → Administración** aparecen las entradas que Ktor permite a la cuenta:

- **Gestión de cursos**: borradores, clasificación, temario con editor de ejercicios, PDF por lección (hasta 5 MiB, en streaming), publicación, archivo, formadores y códigos de invitación al curso (gratis o con compra simulada, con usos y validez; el código solo se muestra al crearlo y se puede revocar). **Guardar revisión del temario** guarda el contenido. El formador principal puede usar **Publicar curso** y elegir **Público** para que aparezca en el catálogo. Cada persona abre el curso y se matricula para que se muestre en **Mis cursos**. La administración global tiene además un modo plataforma.
- **Usuarios y empresas**:
  - el organizador busca una cuenta existente por su correo exacto y la invita por su UUID. Repetir la invitación no la duplica y solo esa cuenta puede aceptarla en Perfil;
  - las invitaciones pendientes se pueden revocar;
  - con TOTP, el directorio global permite suspender y reactivar cuentas y dar de alta empresas con la cuenta abierta como primer organizador. El alta lleva `Idempotency-Key`: un reintento no la duplica.
- **Informes y auditoría**, solo para organizadores: resumen de la empresa, progreso de cada alumno por curso y registro de auditoría.

Una cuenta creada desde la app entra como cliente, sin acceso a ninguna empresa. Solo una invitación aceptada por esa misma cuenta le da acceso.

**Datos de este dispositivo** sube a Supabase lo que se creó con la antigua versión local de la app (cursos, publicaciones, vídeos MP4 y enlaces) e invita a las cuentas locales que ya tengan cuenta en Supabase. No borra nada de Room ni repite lo ya subido.

### Perfiles de Supabase y cambio de proyecto

Los scripts aceptan `-Perfil` (por defecto `demo`), que carga `infra/hosted/<perfil>.psd1` y, si existe, `<perfil>.local.psd1`. Los `*.local.psd1` están en `.gitignore`. `demo-aislado.psd1` es la plantilla de un proyecto alojado y aislado para enseñar el registro sin tocar el compartido. Rellena `ProjectRef` y `PublishableKey` en `demo-aislado.local.psd1`. No contiene secretos.

Para cambiar de proyecto:

1. En la app, **Perfil → Cerrar sesión**, mientras sigue conectada al Supabase anterior. Así el token se revoca en el proyecto que lo emitió.
2. Detén Ktor (`Ctrl+C`) y arráncalo con el perfil nuevo: `.\infra\hosted\Start-DemoKtor.ps1 -Perfil demo-aislado`. Vuelve a pedir los secretos de ese proyecto.
3. Recompila e instala Android con el mismo perfil mediante `.\infra\hosted\Start-DemoAndroid.ps1 -Perfil demo-aislado`.

Si se olvidó el paso 1, la app compara el proyecto guardado con el de la compilación. Si no coinciden, borra el token cifrado solo en el dispositivo y pide iniciar sesión. Ese token nunca se envía al Supabase nuevo. Los datos locales de Room no se borran.

### Conexión del emulador

El script aplica `adb reverse` para redirigir el puerto 8080 del emulador al ordenador. La app usa `http://127.0.0.1:8080`. Si el catálogo muestra un error de conexión mientras `/health/ready` responde en Windows, vuelve a ejecutar el lanzador con `-SkipBuild`. Si ADB muestra `offline`, usa **Cold Boot Now** en el menú del emulador.

### Mostrar el error y el reintento

Pulsa `Ctrl+C` en la terminal 1. En la app, recarga el catálogo: aparece el error con **Reintentar**. Vuelve a arrancar Ktor con `.\infra\hosted\Start-DemoKtor.ps1 -SkipBuild`, espera a `Ktor listo` y pulsa **Reintentar**.

## 5. Guion de la demo (10–15 minutos)

Las contraseñas de las cuentas están en el gestor de secretos del equipo, en la entrada «Nexora demo». El código TOTP lo genera el autenticador de quien presenta.

1. **Conexión (1 min).** Muestra el catálogo en la app. La terminal de Ktor y `/health/ready` permiten comprobar el estado de la conexión y el proyecto.
2. **Organizador (4 min).** Inicia sesión como organizador. En **Perfil → Administración → Usuarios y empresas**, busca la cuenta del cliente por su correo exacto y invítala como cliente. Repite la invitación: no se duplica. En **Empresas → Nexora Demo → Vídeos**, sube un clip y reprodúcelo.
3. **Cliente (4 min).** Cierra sesión y entra como cliente. En **Perfil → Invitaciones**, acepta la invitación y abre **Empresas → Nexora Demo**: ya ve el muro, los vídeos y los cursos. Abre **[DEMO] Recorrido Nexora**, completa una lección y escribe al tutor. Cambia la contraseña con la sesión abierta.
4. **Formador (3 min).** Entra como formador. En **Gestión de cursos**, edita y publica una revisión del curso asignado. El cliente matriculado antes sigue viendo su revisión fijada.
5. **Administrador global (3 min).** Entra como administrador global, abre **Usuarios y empresas → Toda la plataforma** e introduce el TOTP. Suspende y reactiva una cuenta de prueba y comprueba que conserva su matrícula y progreso.
6. **Registro (opcional, 2 min).** En el proyecto aislado (`-Perfil demo-aislado`), crea una cuenta con un correo ficticio desde **Perfil → Crear cuenta**: entra directamente como cliente, sin empresas.

### 5.1 Flujo Fundamentos de UX/UI (organizadora y cliente)

Prueba el permiso de publicación del organizador (V30) y la matrícula del cliente con las cuentas reales `organizadora@nexora.test` y `cliente@nexora.test` en **Pixel Academy**. Requiere Flyway hasta **V31** en el proyecto.

**Migraciones.** Aplica las pendientes con `.\infra\hosted\Update-DemoSchema.ps1`, que pide la contraseña de `app_migrator`. Si nadie la conoce, usa `-NewPassword`: genera una nueva, la copia al portapapeles y espera a que la asignes en el SQL Editor con `ALTER ROLE app_migrator WITH PASSWORD '…'` antes de migrar. Instala la app solo con `Start-DemoAndroid.ps1`: una compilación sin sus parámetros muestra «Nexora no está disponible en este momento».

**Diagnóstico.** [`infra/hosted/diagnostico-organizadora.sql`](../infra/hosted/diagnostico-organizadora.sql) es de solo lectura y muestra las migraciones aplicadas, las membresías, los cursos que ve la organizadora y las matrículas. La organizadora ve los cursos de todas las empresas en las que es `company_admin` activa.

**Preparación (operador de la base, una vez por ensayo).** Ejecuta [`infra/hosted/flujo-ux-ui.sql`](../infra/hosted/flujo-ux-ui.sql) en **SQL Editor**:

1. Ejecuta la consulta del paso 1 del script y copia el **ID exacto** de *Fundamentos de UX/UI* en Pixel Academy.
2. Pega el ID en `curso_id` y ejecuta el bloque. Solo crea las membresías que falten (organizadora como `company_admin`, cliente como `member`). No toca revisiones, contraseñas ni matrículas.
3. Si el script se detiene, no ha cambiado nada. Lee el motivo: membresía suspendida, invitada o con otro rol (corrígela en **Usuarios y empresas**), revisión vigente sin lecciones, o cliente ya matriculado en un ensayo anterior. En este último caso usa otra cuenta de cliente de prueba y cambia `correo_cliente`.

**Organizadora.**

1. Inicia sesión con `organizadora@nexora.test`. Abre el menú superior o **Perfil → Administración → Gestión de cursos**.
2. Abre *Fundamentos de UX/UI*. El temario muestra los cinco módulos de la revisión vigente.
3. Si el curso está en **Borrador**: elige **Público**, precio `0` y moneda `EUR` y pulsa **Publicar curso**. No hace falta designar formador principal. Si respondiera «Guarda el temario con al menos una lección…», la revisión vigente está vacía: guarda el temario y repite.
4. Comprueba en **Inicio** que el curso aparece en el catálogo. Cierra sesión.

Si el curso se publicó como **Privado** o **No listado**, no aparece en el catálogo y solo admite matrículas con invitación. La visibilidad no se puede cambiar después de publicar. Para esta demo, [`infra/hosted/flujo-ux-ui-publico.sql`](../infra/hosted/flujo-ux-ui-publico.sql) la pasa a pública tras comprobar que es el curso publicado de Pixel Academy.

**Cliente.**

1. Inicia sesión con `cliente@nexora.test` (o la cuenta de prueba elegida).
2. En **Inicio**, abre *Fundamentos de UX/UI* y pulsa **Matricularme**.
3. Comprueba que el curso aparece en **Mis cursos** y abre la primera lección.
4. **Comunidad y tutor → Tutor → Abrir conversación**: si el curso se publicó sin formador principal, la app muestra «Este curso no tiene tutor disponible». Es el comportamiento esperado; el selector de otros formadores queda para una entrega posterior.

Durante cada carga, el indicador aparece centrado en la pantalla.

## 6. Cuentas de prueba

| Rol | Correo por defecto | Datos necesarios |
| --- | --- | --- |
| Administrador global | `nexora.demo.admin@example.com` | UUID en `GlobalAdminSub` y TOTP en el autenticador de quien presenta |
| Organizador | `nexora.demo.organizador@example.com` | `company_admin` activo de **Nexora Demo** |
| Formador | `nexora.demo.formador@example.com` | `trainer` activo asignado al curso de prueba |
| Cliente | `nexora.demo.cliente@example.com` | Sin empresa al empezar: la invitación se hace en directo |
| Organizadora (flujo UX/UI) | `organizadora@nexora.test` | `company_admin` activo de **Pixel Academy** (apartado 5.1) |
| Cliente (flujo UX/UI) | `cliente@nexora.test` | `member` activo de **Pixel Academy** y sin matrícula en el curso |

Las contraseñas solo están en el gestor de secretos, no en este archivo.

## 7. Problemas frecuentes

| Síntoma | Causa probable | Solución |
| --- | --- | --- |
| `Falta el certificado CA` | No está `infra/hosted/certs/supabase-ca.crt` | Descárgalo según [sus instrucciones](../infra/hosted/certs/README.md) |
| `Supabase Auth no responde … 401` | Clave publicable incorrecta o de otro proyecto | Copia la clave de **Project Settings → API Keys** del proyecto de `demo.psd1` |
| `/health/ready` devuelve 503 | Contraseña de `app_runtime` errónea o pooler inaccesible | Vuelve a arrancar Ktor y revisa el mensaje de la base |
| «Toda la plataforma» no aparece | `GlobalAdminSub` vacío, cuenta distinta o falta `app_platform` | Revisa el UUID y arranca sin `-WithoutPlatform` |
| «La cuenta quedó pendiente de confirmar por correo» al registrarse | **Confirm email** sigue activado en el proyecto | Un Owner lo desactiva (apartado 3.2) y confirma la cuenta en el panel |
| «No hay ninguna cuenta con ese correo» al invitar | La persona aún no tiene cuenta | Que la cree en la app, o prepárala con `Initialize-DemoAccounts.ps1` |
| `Ktor usa el proyecto … y el perfil …` | Ktor arrancado con otro perfil | Cierra sesión en la app, reinicia Ktor con el mismo `-Perfil` y repite |
| `El puerto 8080 ya está en uso` | Otra instancia de Ktor | Ciérrala o cambia `ApiPort` en `demo.local.psd1` |
| `adb devices muestra 0` con el emulador abierto | Servidor de adb colgado | `& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" kill-server` y vuelve a lanzar la terminal 2 |

## 8. Registro de verificación

Consulta el [registro de verificación](demo-movil-verificacion.md).

## Cuentas de la demo

Las prepara una persona con acceso de administración al proyecto Supabase: el rol Owner o Administrator de la organización, que puede ver **Project Settings → API Keys → Secret keys**. Si nadie del equipo lo tiene, debe ejecutarlo quien sea Owner del proyecto.

```powershell
.\infra\hosted\Initialize-DemoAccounts.ps1 -SoloComprobar
```

```powershell
.\infra\hosted\Initialize-DemoAccounts.ps1
```

- Pide la clave secreta de forma oculta. Solo vive en ese proceso.
- Reutiliza las cuentas existentes (`nexora.demo.admin`, `.organizador`, `.formador` y `.cliente`, en `@example.com` por defecto) sin cambiar su contraseña.
- Crea ya confirmadas las que falten. No envía correos.
- Muestra una sola vez la contraseña de cada cuenta nueva para entregarla por un canal privado y luego limpia la pantalla. No hay contraseñas temporales ni se guardan en disco.

Con `-Perfil demo-aislado` el script trabaja sobre el proyecto aislado.
