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
