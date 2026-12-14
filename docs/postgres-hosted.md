# Instalar Nexora en Supabase alojado

Este procedimiento es para un proyecto nuevo sin objetos de Nexora. La base compartida conserva su configuración administrada y los SQL de desarrollo local siguen usando V1 y V2. El modo alojado requiere PostgreSQL 16 o posterior.

## Preparación

1. Confirma el proyecto de desarrollo del equipo. En **Connect → Session pooler**, copia el host y el puerto. En los ajustes de base de datos descarga el certificado raíz. [Conexión a PostgreSQL](https://supabase.com/docs/guides/database/connecting-to-postgres).
2. Ejecuta [prepare-roles.sql](../infra/hosted/prepare-roles.sql) en SQL Editor como administrador del proyecto. Crea los roles `app_runtime`, `app_migrator` y `app_platform`, y los esquemas privados. Se detiene si ya hay un rol o esquema de Nexora.
3. En una sesión administrativa de `psql` con TLS verificado, asigna contraseñas distintas con `\password app_migrator` y `\password app_runtime`. Usa también `\password app_platform` si vais a habilitar el alta global de empresas. El comando las pide de forma interactiva. Guarda las contraseñas en el gestor de secretos del equipo. [Conexión con psql](https://supabase.com/docs/guides/database/psql).

## Ejecutar Flyway por etapas

Desde la raíz del repositorio, en PowerShell 7:

```powershell
$poolHost = '<host del Session pooler>'
$projectRef = '<identificador del proyecto>'
$ca = [Uri]::EscapeDataString((Resolve-Path '<ruta al certificado descargado>').Path)
$env:FLYWAY_MODE = 'hosted'
$env:FLYWAY_URL = "jdbc:postgresql://${poolHost}:5432/postgres?sslrootcert=$ca"
$env:FLYWAY_SSL_MODE = 'verify-full'
$env:FLYWAY_USER = "app_migrator.$projectRef"
$env:FLYWAY_PASSWORD = Read-Host 'Contraseña de app_migrator' -MaskInput
```

1. Ejecuta `.\gradlew.bat -p backend migrate --args="bootstrap-hosted"`. En una instalación nueva debe dejar V2 como versión objetivo tras aplicar la inicial `B2`. Comprueba el historial de Flyway antes de continuar.
2. En SQL Editor, ejecuta [link-auth-profiles.sql](../infra/hosted/link-auth-profiles.sql) como el mismo administrador. Usa su permiso existente sobre `auth.users(id)` para crear y validar la clave foránea. Ese permiso no se otorga a `app_migrator`.
3. De vuelta en la terminal, ejecuta las migraciones restantes y valida el historial:

```powershell
try {
    .\gradlew.bat -p backend migrate --args="migrate"
    if ($LASTEXITCODE -ne 0) { throw 'Fallaron las migraciones' }
    .\gradlew.bat -p backend migrate --args="validate"
    if ($LASTEXITCODE -ne 0) { throw 'Falló la validación de Flyway' }
    .\gradlew.bat -p backend migrate --args="info"
    if ($LASTEXITCODE -ne 0) { throw 'No se pudo consultar el historial' }
} finally {
    Remove-Item Env:FLYWAY_PASSWORD -ErrorAction SilentlyContinue
}
```

El migrador impide aplicar V3 y posteriores en modo alojado mientras falte la clave foránea validada. Una vez instalado el esquema, usa el rol `app_runtime.<project-ref>` con TLS verificado y configura en Ktor el emisor y JWKS del mismo proyecto de Auth. Consulta el [README del backend](../backend/README.md).

## Importar el catálogo del prototipo Android

Usa el procedimiento de esta página para llegar a la versión vigente de Flyway. Si el proyecto ya contiene Nexora, empieza con `migrate --args="info"` y comprueba la clave foránea validada de `nexora.profiles.id` a `auth.users.id`. Continúa desde la primera etapa pendiente identificada en el historial. La preparación de roles y el bootstrap están previstos para instalaciones nuevas.

1. Confirma la referencia del proyecto con el operador de Ktor. El usuario alojado de Flyway debe ser `app_migrator.<referencia>`. Configura Ktor con el rol de ejecución y el emisor Auth de esa misma referencia. Expo y Android apuntarán a la misma URL HTTPS de Ktor.
2. Usa el alta de empresas de plataforma y las invitaciones para preparar Pixel Academy, CodeLab Studio y Growth Business, o elige las tres empresas existentes que las representan. Cada empresa debe tener un administrador activo y un formador activo con perfiles vinculados a cuentas de Supabase Auth. La misma persona puede participar en varias empresas con sus membresías correspondientes.
3. Fuera del repositorio, prepara un JSON con esta forma. Reemplaza cada etiqueta por el UUID correspondiente. Usa `null` como referencia solo al ensayar en una instancia local.

```json
{
  "projectRef": "<referencia Supabase>",
  "companies": {
    "pixel": { "companyId": "<UUID>", "adminId": "<UUID>", "trainerId": "<UUID>" },
    "code": { "companyId": "<UUID>", "adminId": "<UUID>", "trainerId": "<UUID>" },
    "growth": { "companyId": "<UUID>", "adminId": "<UUID>", "trainerId": "<UUID>" }
  }
}
```

Con las variables `FLYWAY_*` activas, ejecuta desde la raíz de Nexora. Es más sencillo usar una ruta absoluta sin espacios en el primer ensayo.

```powershell
.\gradlew.bat -p backend migrate --args="validate"
.\gradlew.bat -p backend importAndroidCatalog --args="preview C:/ruta/privada/catalogo.json"
.\gradlew.bat -p backend importAndroidCatalog --args="apply C:/ruta/privada/catalogo.json"
.\gradlew.bat -p backend importAndroidCatalog --args="preview C:/ruta/privada/catalogo.json"
```

La última simulación debe indicar seis coincidencias. La importación se confirma en una transacción. Un conflicto de título en una empresa aborta el lote. Resuelve la colisión con el responsable del curso antes de repetir. Las filas ya importadas conservan sus cambios editoriales. El importador inscribe el temario inicial en una revisión privada de cada borrador y asigna al formador indicado. El administrador puede designarlo como formador principal en `/admin`; el equipo completa la clasificación y publica mediante el flujo habitual.

| Curso | Empresa | Contenido importado |
| --- | --- | --- |
| Fundamentos de UX/UI | Pixel Academy | 5 módulos, 15 lecciones de texto, materiales y enlaces, y un examen al final del quinto módulo. |
| Diseño visual para marcas | Pixel Academy | 1 módulo con 3 títulos de lección. |
| Desarrollo web desde cero | CodeLab Studio | 1 módulo con 4 títulos de lección. |
| Introducción a la IA | CodeLab Studio | 1 módulo con 3 títulos de lección. |
| Marketing digital estratégico | Growth Business | 1 módulo con 3 títulos de lección. |
| Emprender paso a paso | Growth Business | 1 módulo con 3 títulos de lección. |

Los cinco esquemas necesitan contenido editorial antes de publicarse. Las fichas PDF y ZIP de la semilla Android solo tienen metadatos de demostración. Si recuperas los archivos, súbelos mediante el flujo de recursos privados de Ktor. Fundamentos de UX/UI usa una secuencia de prerrequisitos para exigir las quince lecciones antes del examen. Se califica con el flujo existente de ejercicios (10 de 12 respuestas, umbral entero de 83 %, hasta 20 intentos). Las explicaciones de corrección del prototipo requieren una ampliación del contrato para ofrecer retroalimentación individual.

### Android conectado y verificación

Compila desde la raíz con las propiedades Gradle `nexora.apiUrl`, `nexora.authUrl` (incluye `/auth/v1`) y `nexora.publishableKey`. Una compilación de distribución exige HTTPS. La variante de depuración admite además HTTP hacia `127.0.0.1`, `10.0.2.2` y `localhost`, para usar el Ktor local de la demo. El permiso de tráfico sin cifrar está solo en `src/debug`. Si falta la configuración, Android muestra un aviso.

La app nativa ya no usa Room para cuentas, catálogo ni gestión: todo pasa por Ktor y Supabase Auth.

- **Cuenta**:
  - inicio de sesión, registro (entra como cliente sin empresa; el proyecto debe tener desactivado **Confirm email**) y cambio de contraseña, que cierra todas las sesiones. Nexora no envía correos: no hay confirmación ni recuperación por correo;
  - invitaciones propias recibidas dentro de la app, que puedes aceptar o rechazar;
  - cierre de sesión.
- **Sesión**: el token de acceso vive solo en memoria. El de renovación se guarda en DataStore, cifrado con una clave AES-GCM de Android Keystore, para que la sesión sobreviva al cerrar la app. Ante un 401 de Ktor o un fallo de renovación, la sesión se descarta.
- **Inicio**, **Grupos** y **Mis cursos**: muestran el catálogo publicado, las matrículas y el temario, y permiten completar lecciones y enviar intentos.
- **Gestión de cursos**:
  - inventario de `/me/course-administration` y, si la cuenta es de plataforma, de `/platform/courses`;
  - crear un borrador (rol formador), cambiar el título y publicar una revisión del temario (lecciones de texto con enlace HTTPS opcional; los ejercicios existentes se conservan);
  - publicar con visibilidad, precio y moneda, archivar, y asignar, retirar o hacer principal a un formador.
- **Usuarios**:
  - miembros e invitaciones de las empresas que administras: buscar una cuenta por su correo exacto e invitarla por su UUID, revocar, cambiar el rol, suspender y reactivar;
  - con administración global, el directorio de cuentas: suspender, reactivar y dar de alta empresas.
- **MFA**: cuando Ktor responde `mfa_required` o `mfa_reauthentication_required`, la pantalla pide el código TOTP, eleva la sesión a `aal2` y repite la operación.
- **Datos de este dispositivo** (en Cuenta) sube a Supabase los cursos creados con la versión local:
  - cada curso se sube como borrador en la empresa elegida, con su temario de módulos, lecciones y detalle;
  - también sube publicaciones, vídeos MP4 de hasta 20 MB y enlaces HTTPS, e invita dentro de la app a las cuentas locales que ya tengan cuenta en Supabase;
  - los seis cursos de la semilla se omiten porque ya se importaron;
  - las contraseñas locales no se migran;
  - nada se borra de Room y lo ya subido queda registrado para no duplicarlo.

El permiso de cada acción lo decide Ktor. Los botones solo reflejan las `actions` que devuelve el servidor.

Ejemplo desde la raíz con valores públicos del despliegue:

```powershell
.\gradlew.bat :app:assembleRelease `
  "-Pnexora.apiUrl=https://api.ejemplo.invalid" `
  "-Pnexora.authUrl=https://referencia.supabase.co/auth/v1" `
  "-Pnexora.publishableKey=sb_publishable_ejemplo"
```

En un entorno de prueba, publica primero UX/UI como gratuito y comprueba lo siguiente:

- El formador y el administrador ven sus cursos en **Perfil → Administración → Gestión de cursos**. Un alumno sin permisos carece de inventario de gestión.
- El curso publicado aparece en Android. Tras una edición permitida, comprueba el cambio con una recarga. Una revisión nueva solo afecta a matrículas que aún no tienen una revisión fijada.
- La misma cuenta matriculada conserva su avance al cambiar de cliente. Verifica el examen bloqueado antes de la última lección, un intento de 9 aciertos y uno aprobado con 10.
- Los otros cinco cursos siguen como borradores hasta completar su contenido. Una instalación actualizada conserva los datos de Room. Los porcentajes de la semilla quedan fuera de las matrículas de Supabase.

Para recuperar avance real de instalaciones antiguas, primero copia la base de origen en un lugar privado. Verifica la titularidad con una sesión de Supabase y revisa la correspondencia por curso y actividad con su revisión remota. Las cuatro lecciones UX/UI anteriores se preservaron en Room y corresponden a las unidades remotas 1, 6, 7 y 11. El avance antiguo puede incluir marcas de la semilla y es global al dispositivo, así que requiere reconciliación por cuenta. Esta entrega no sube ese avance automáticamente ni copia intentos examinados en el dispositivo.

Si hay que revertir en un entorno compartido, retira primero la distribución conectada y vuelve a la versión anterior del cliente. Archiva los cursos ya publicados mediante el flujo de Ktor para conservar las matrículas y sus revisiones. Los borradores pueden permanecer privados mientras corriges la importación. Para revertir completamente un ensayo aislado, restaura la instantánea previa y vuelve a validar Flyway. No restaures una instantánea del entorno compartido sobre cambios posteriores de usuarios.
