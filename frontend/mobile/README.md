# Nexora móvil

Primer recorrido React Native con Expo y TypeScript. El catálogo consulta los cursos públicos de Ktor, con filtros por categoría y temática, precio y paginación.

Para arrancar Ktor y configurar Supabase Auth en Expo, sigue la [guía de arranque de Nexora](../../docs/arranque-nexora.md).

## Probar en Android Studio

Desde la raíz del repositorio, arranca el backend Ktor en una terminal. Carga la configuración de PostgreSQL de desarrollo de la [guía del backend](../../backend/README.md) antes de ejecutar el comando. Comprueba desde Windows que `http://127.0.0.1:8080/health/ready` responde y deja Ktor en marcha.

```powershell
.\gradlew.bat -p backend runSaas
```

En Android Studio, inicia un emulador desde **Device Manager** y espera a que se vea la pantalla de inicio de Android. Abre otra terminal en la raíz, configura `EXPO_PUBLIC_AUTH_URL` y `EXPO_PUBLIC_SUPABASE_PUBLISHABLE_KEY` como en la guía de arranque y ejecuta estos comandos con Node.js 24.

```powershell
cd frontend\mobile
npm.cmd ci
npm.cmd run android
```

En Windows, `npm.cmd run android` busca el SDK en `ANDROID_HOME`, `ANDROID_SDK_ROOT` y la ubicación habitual de Android Studio. Si ADB indica `offline`, espera a que Android termine de arrancar y vuelve a ejecutar el comando. Si persiste, usa **Cold Boot Now** en el menú del emulador.

El emulador usa `http://10.0.2.2:8080` para llegar a Ktor en Windows. El simulador iOS usa `http://127.0.0.1:8080` y requiere macOS. Para un teléfono físico configura `EXPO_PUBLIC_API_URL` en `.env.local` con una API de desarrollo accesible desde el teléfono. Esta variable es pública y solo contiene la URL. [Red del emulador Android](https://developer.android.com/studio/run/emulator-networking-address) · [Variables de Expo](https://docs.expo.dev/guides/environment-variables/)

Si Android agota el tiempo de espera al usar `10.0.2.2` aunque Ktor responda en Windows, detén Metro y redirige el puerto de Ktor desde `frontend/mobile` con un emulador conectado. Mantén en la terminal la configuración de Supabase Auth alojado.

```powershell
$adb = Join-Path $env:LOCALAPPDATA 'Android/Sdk/platform-tools/adb.exe'
& $adb -e reverse tcp:8080 tcp:8080
$env:EXPO_PUBLIC_API_URL = 'http://127.0.0.1:8080'
npm.cmd run android -- --localhost
```

Si el SDK está en otra carpeta, ajusta la ruta de ADB. Si hay varios emuladores, usa `-s` con el número de serie que muestra `adb devices` en lugar de `-e`.

## Probar cuentas y administración de usuarios

1. Prepara un **proyecto Supabase de pruebas**, aplica V25 y configura Ktor con la [guía del backend](../../backend/README.md#administración-de-usuarios-y-cuentas). Habilita confirmación de correo, la política de contraseña que quieras probar y el segundo factor TOTP. Conecta un SMTP de pruebas y desactiva la reescritura de enlaces del proveedor.
2. En **Authentication → URL Configuration**, configura el **Site URL** al origen web de pruebas, sin barra final. Añade el destino exacto `<origen>/auth/confirm` a la lista de redirecciones. En el host web de Expo sirve tanto `/admin` como `/auth/confirm` con el mismo `index.html`. En el cliente define `EXPO_PUBLIC_ACCOUNT_CALLBACK_URL` con ese destino, además de la URL de Auth y la clave publicable. [Redirecciones de Supabase](https://supabase.com/docs/guides/auth/redirect-urls)
3. En las plantillas de correo **Confirm sign up**, **Invite user**, **Reset password** y **Magic link** usa un enlace al retorno de Nexora. Para las cuatro plantillas cambia `email` por `invite`, `recovery` y `magiclink` respectivamente. El enlace se verifica cuando el titular pulsa **Verificar enlace** y el hash se envía en el cuerpo a Auth. [Plantillas de Supabase](https://supabase.com/docs/guides/auth/auth-email-templates) · [SMTP de pruebas](https://supabase.com/docs/guides/auth/auth-smtp)

   ```html
   <a href="{{ .SiteURL }}/auth/confirm#token_hash={{ .TokenHash }}&amp;type=email">Abrir Nexora</a>
   ```

4. Prepara tres cuentas de prueba con buzones accesibles. Asigna el UUID del administrador global a `NEXORA_GLOBAL_ADMIN_SUB` y configura su autenticador TOTP. Añade al organizador como `company_admin` activo en su empresa. Registra el cliente desde Expo con un correo nuevo. Tras confirmar, su perfil se inicializa con acceso básico y sin membresías de empresa hasta que acepte una invitación.
5. En Expo Go abre **Mi cuenta** para cambiar la contraseña o responder invitaciones. Para confirmar un alta o recuperar una contraseña, abre el correo en el navegador, verifica el enlace en `/auth/confirm` y vuelve a iniciar sesión en Expo Go. El recorrido web funciona con la app abierta o cerrada, ya que el navegador verifica el enlace. Para un entorno local en Windows usa el mismo host para el destino de correo y Expo web. Si abres el navegador del emulador, puedes redirigir el puerto 8083 con ADB y usar `http://127.0.0.1:8083/auth/confirm`.
6. Para probar el retorno directo a la app, instala una **compilación de desarrollo** con el esquema `nexora` de `app.json`. En un proyecto de pruebas puedes configurar plantillas que apunten a `nexora://auth/confirm#token_hash=…&type=…`. Expo escucha tanto el enlace inicial como los que recibe mientras está abierto. Usa el retorno web para Expo Go. [Enlaces entrantes de Expo](https://docs.expo.dev/linking/into-your-app/)

En **Administrar usuarios**, comprueba que el cliente no ve el acceso al panel, que el organizador solo puede gestionar su empresa y que **Toda la plataforma** solicita el TOTP. Prueba la recuperación con un enlace ya usado y solicita otro. Deja una segunda sesión abierta durante el cambio de contraseña o la suspensión. Comprueba en esa sesión el resultado de la siguiente petición y que el progreso anterior se conserva al reactivar. Vuelve a `/admin` en web para verificar el editor de cursos.

Para repetir la comprobación automatizada en un emulador Android con Expo Go, arranca Metro en loopback en el puerto 8082. Usa `http://127.0.0.1:18080` como API, `http://127.0.0.1:55722` como Auth y `http://127.0.0.1:8083/auth/confirm` como retorno web. Ejecuta `node infra/ci/test-postgres.mjs --account-email --expo-android` desde la raíz. La prueba configura ADB y usa únicamente las cuentas desechables de su entorno aislado.

### Comprobaciones

1. Abre **Explorar cursos**. Si aún no tienes cursos públicos publicados, debe aparecer «Aún no hay cursos».
2. Si tienes cursos de prueba publicados, selecciona una categoría o temática y comprueba que cambia la lista. Con más de 12 resultados se ofrece la siguiente página.
3. Detén Ktor. Pulsa **Actualizar** y comprueba que aparece un error. Vuelve a arrancarlo y pulsa **Reintentar**.

El cliente usa la API pública y deja toda la conexión a PostgreSQL en Ktor.

## Probar la sesión con Ktor

Conecta Ktor y Expo al mismo proyecto de Supabase. Para pruebas aisladas puedes activar la [demo local](../../docs/arranque-nexora.md#demo-local-con-cuentas-persistentes) e indicar explícitamente su URL de Auth al iniciar Expo.

1. Regístrate o inicia sesión. Expo consulta `GET /api/v1/auth/me` y muestra el correo cuando Ktor verifica la identidad. Si el registro requiere confirmar el correo, confirma primero e inicia sesión después.
2. Con Ktor detenido, inicia sesión y espera el aviso. El catálogo permanece accesible. Vuelve a arrancar Ktor y pulsa **Reintentar** para verificar la cuenta con la sesión en memoria.
3. Pulsa **Cerrar sesión**. El correo desaparece incluso si la verificación aún está en curso. Si Ktor rechaza el token con `401`, la app pide volver a iniciar sesión.

## Probar la matrícula gratuita

1. Con la demo local y una cuenta iniciada, abre **Java desde cero** en el catálogo y pulsa **Matricularme**.
2. Entra en **Mis cursos** y comprueba que aparece. Cierra sesión, vuelve a entrar con la misma cuenta y comprueba que la matrícula se mantiene.
3. Entra con una segunda cuenta y verifica que su listado está vacío. El curso de pago **Introducción a Nexora** queda fuera del flujo de matrícula gratuita.

## Probar el temario y el progreso

1. Con la demo local, matricúlate en **Java desde cero** y abre el curso desde **Mis cursos**.
2. Lee **Hola, mundo** y pulsa **Marcar como completada**. El progreso debe pasar al 50 % y habilitar **Variables en Java**.
3. Cierra sesión, vuelve a entrar con la misma cuenta y abre el curso. **Hola, mundo** debe seguir completada. Con una segunda cuenta sin matrícula, el curso queda fuera de su listado.

## Probar en el navegador

En la terminal de Ktor, añade el origen de Expo a la configuración local de PostgreSQL antes de arrancar el backend. Si Ktor ya estaba en marcha, deténlo y arráncalo de nuevo para que lea la variable.

```powershell
$env:NEXORA_CORS_ALLOWED_ORIGINS = 'http://localhost:8083,http://127.0.0.1:8083'
.\gradlew.bat -p backend runSaas
```

En otra terminal, desde la raíz del repositorio, configura la URL de Auth y la clave publicable como en la guía de arranque:

```powershell
cd frontend\mobile
npm.cmd ci
npm.cmd run web
```

Abre [Nexora en el navegador](http://localhost:8083/). En Chrome o Edge, pulsa **F12** y después **Ctrl+Mayús+M** para activar la barra de dispositivos. Selecciona **Responsive** o un modelo de teléfono. La app web consulta la API de desarrollo en `http://127.0.0.1:8080` por defecto. [Expo para web](https://docs.expo.dev/workflow/web/)

## Pruebas automáticas

```powershell
npm.cmd test
npm.cmd run typecheck
```

## Administrar cursos

En web, abre directamente [Administración de cursos](http://localhost:8083/admin). En Android e iOS, abre **Administrar cursos** desde la navegación. Con Ktor actualizado a V22, el panel muestra los cursos permitidos para la cuenta que ha iniciado sesión, con búsqueda y paginación. Cada persona usa un correo y una contraseña propios de Supabase Auth.

En pantallas compactas, abre **Abrir menú de navegación** en la parte superior izquierda. Seleccionar un destino, pulsar **Cerrar menú de navegación** o usar **Atrás** de Android cierra el menú.

Para corregir un temario, abre el curso y pulsa **Preparar revisión del temario**. El editor carga la versión vigente y permite usar otra como base cuando hay varias. Al publicar los cambios se crea una revisión nueva. Para ver todos los cursos con la cuenta global, elige **Toda la plataforma** y completa la verificación MFA también en el emulador.

- Si eres formador activo, usa **Nuevo curso** para crear un borrador y abre un curso asignado para editarlo o preparar su temario. Si eres el formador principal, puedes publicarlo o archivarlo cuando cumpla los requisitos.
- Si administras una empresa, abre cualquiera de sus cursos para gestionar el equipo docente y elegir un formador principal entre los asignados.
- Si eres el dueño de la plataforma configurado en Ktor, abre **Toda la plataforma** y valida el código de tu autenticador. La cuenta debe tener un factor TOTP ya inscrito y verificado en Supabase Auth. El panel solicita un código nuevo cuando vence la verificación reciente. [Configuración del backend](../../backend/README.md#panel-de-administración-de-cursos)

Para comprobar tu acceso global, inicia sesión en **Administrar cursos** y pulsa **Actualizar**. Si aparece **Toda la plataforma**, selecciónalo y confirma el TOTP. Si no aparece y el inventario se cargó, la API devolvió `platformAvailable: false`. Quien opera Ktor debe comprobar que Expo apunta a la API y al proyecto Supabase previstos, que Flyway llegó a V22 y que `NEXORA_GLOBAL_ADMIN_SUB` coincide con el UUID de tu usuario en **Authentication → Users**. También debe confirmar que el ejecutor PostgreSQL `app_platform` está configurado. El panel indica por separado si la cuenta carece de rol de empresa, la búsqueda está vacía o la conexión falló.

En el SQL Editor del proyecto usado por Ktor, comprueba V22 con esta consulta de solo lectura.

```sql
SELECT version, success
FROM nexora.flyway_schema_history
WHERE version = '22';
```

**Archivar curso** retira el curso publicado del catálogo y frena las nuevas matrículas y el progreso. Las matrículas existentes conservan acceso de lectura al temario y a su historial. Para retirar una lección inapropiada también a quienes ya la tienen matriculada hace falta una acción específica de retirada y auditar su efecto sobre esas revisiones. El archivo actual conserva el requisito de un formador principal activo.

### Adjuntar PDF a una lección

1. En Supabase, abre **Storage → Buckets** y crea `nexora-private` como bucket privado. Conserva el acceso a través de Ktor. Configura Storage y ClamAV en el servidor según la [guía del backend](../../backend/README.md#archivos-privados-y-eventos-de-chat). Usa el gestor de secretos del servidor para la credencial.
2. En **Administrar cursos**, entra con un formador activo asignado al curso. Publica el temario si aún no tiene revisión. Abre el curso de nuevo y, dentro de **PDF de las lecciones**, pulsa **Cargar lecciones de la revisión**.
3. Selecciona la lección y pulsa **Seleccionar y subir PDF**. Usa un PDF pequeño de ejemplo, de hasta 5 MiB. La lista muestra el adjunto cuando Ktor acaba de validar, analizar y guardar el archivo. El listado de adjuntos usa su posición y tamaño.
4. Con una cuenta de alumno que pueda matricularse en el curso publicado, abre **Mis cursos**, entra en el temario y abre la lección. En web, **Preparar PDF** obtiene el enlace temporal y **Abrir PDF** abre el documento. La matrícula queda vinculada a la revisión vigente cuando el alumno abre el temario por primera vez. Si el PDF se añadió a esa misma revisión, aparecerá al abrir o actualizar la lección. Una matrícula ya vinculada a una revisión anterior sigue leyendo los archivos de su propia revisión.

Antes de subir una colección, revisa **Usage** en el Dashboard de la organización de Supabase. Free incluye 1 GB de archivos, 5 GB mensuales de transferencia sin caché y 5 GB adicionales con caché. Los presupuestos de transferencia se miden por separado. El proveedor permite archivos de hasta 50 MB en Free y Nexora impone un máximo de 5 MiB, 5 adjuntos por destino y 50 MiB acumulados por curso. [Precios y límites de Supabase](https://supabase.com/pricing) · [Medición de transferencia](https://supabase.com/docs/guides/platform/manage-your-usage/egress)

Suma el tamaño de tus PDF y usa la transferencia sin caché disponible para estimar las aperturas. Por ejemplo, 20 PDF de 2 MB ocupan unos 40 MB. Si quedan 4 GB de transferencia sin caché, unas 2.000 descargas completas de 2 MB consumirían ese saldo, antes de contar otras solicitudes. Free puede restringir el servicio al superar la cuota. El alojamiento de Ktor y ClamAV se presupuesta por separado. [Qué ocurre al superar la cuota](https://supabase.com/kb/faqs/platform/exceed-egress-quota)

### Cuentas de administración en la demo

Si tienes Supabase local ocupando `55421` y `55422`, inicia la demo en otros puertos desde la raíz:

```powershell
.\infra\local\Start-CatalogDemo.ps1 -AuthPort 55621 -DatabasePort 55622
```

En la terminal de Expo, apunta Auth a ese mismo puerto antes de iniciar la web:

```powershell
$env:EXPO_PUBLIC_AUTH_URL = 'http://127.0.0.1:55621'
npm.cmd --prefix frontend/mobile run web
```

Registra cada correo de prueba en `/admin`. Desde otra terminal, concede el rol apropiado en la base de la demo:

```powershell
.\infra\local\Set-CatalogDemoCourseAccess.ps1 -Email 'empresa@example.test' -Role company_admin
.\infra\local\Set-CatalogDemoCourseAccess.ps1 -Email 'formador@example.test' -Role trainer
```

Los dos comandos usan **Academia de prueba** por defecto. Para otra empresa de la demo, pasa su UUID con `-CompanyId`. Dentro del panel, el administrador de empresa usa **Equipo docente** para asignar el formador a los cursos correspondientes. Las membresías existentes conservan su rol y estado.

Para probar al dueño, registra su cuenta en `/admin` y ejecuta este comando en una terminal privada. Introduce la contraseña en el aviso y añade la clave que muestra el comando a tu autenticador. Confirma la inscripción con un código del autenticador.

```powershell
.\infra\local\Initialize-CatalogDemoOwnerTotp.ps1 -Email 'dueno@example.test' -AuthPort 55621
```

Detén Ktor con `Ctrl+C` en su terminal y vuelve a arrancarlo con la cuenta elegida. Después, entra con esa cuenta en `/admin` y selecciona **Toda la plataforma**.

```powershell
.\infra\local\Start-CatalogDemo.ps1 -AuthPort 55621 -DatabasePort 55622 -OwnerEmail 'dueno@example.test'
```

### URL en un alojamiento web

Compila con `npx expo export --platform web` desde `frontend/mobile`. Define `EXPO_PUBLIC_API_URL`, `EXPO_PUBLIC_AUTH_URL` y, si usas Supabase alojado, `EXPO_PUBLIC_SUPABASE_PUBLISHABLE_KEY` antes de compilar. Sirve `dist/` por HTTPS y configura el alojamiento para responder con `index.html` al navegar directamente a `/admin`. Autoriza solo el origen web correspondiente en `NEXORA_CORS_ALLOWED_ORIGINS`. Gestiona las cuentas y membresías de cada empresa mediante los endpoints de invitaciones del backend. [Contrato OpenAPI](../../docs/openapi/nexora-saas-v1.yaml)

Las compilaciones de distribución requieren una URL HTTPS alojada en `EXPO_PUBLIC_API_URL` y muestran un error de configuración si falta. El retorno a la API de loopback se reserva para Metro en desarrollo.
