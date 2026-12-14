# Arrancar y probar Nexora

El catálogo, las cuentas y el progreso se guardan en Supabase. Ktor puede ejecutarse en tu ordenador y la app Android se conecta a él desde el emulador. Usa PowerShell y el JDK de Android Studio.

Para preparar o presentar la demo con el Supabase compartido, usa la [guía de la demo móvil](demo-movil.md) y sus scripts de `infra/hosted` (`Start-DemoKtor.ps1` y `Start-DemoAndroid.ps1`), que automatizan lo que describe esta guía.

Para las pruebas de administración global, la cuenta debe estar configurada en Ktor y completar el TOTP.

## Arrancar Ktor con Supabase alojado

Desde la raíz del repositorio, usa el usuario de ejecución del proyecto y su certificado raíz. Si todavía tienes que preparar la base, sigue la [guía de Supabase alojado](postgres-hosted.md).

```powershell
$certificado = Join-Path $env:USERPROFILE 'Downloads\prod-ca-2021.crt'
$ca = [Uri]::EscapeDataString((Resolve-Path $certificado).Path)
$env:NEXORA_ENV = 'local'
$env:NEXORA_HOST = '127.0.0.1'
$env:NEXORA_PORT = '8080'
$env:NEXORA_DB_ENABLED = 'true'
$env:NEXORA_RUNTIME_JDBC_URL = "jdbc:postgresql://aws-0-eu-west-1.pooler.supabase.com:5432/postgres?sslrootcert=$ca"
$env:NEXORA_RUNTIME_SSL_MODE = 'verify-full'
$env:NEXORA_RUNTIME_USER = 'app_runtime.ujiypafbrieenwdvonsn'
$env:NEXORA_AUTH_ISSUER = 'https://ujiypafbrieenwdvonsn.supabase.co/auth/v1'
$env:NEXORA_AUTH_JWKS_URL = "$env:NEXORA_AUTH_ISSUER/.well-known/jwks.json"
$env:NEXORA_AUTH_ALLOWED_ALGS = 'ES256'
$env:NEXORA_AUTH_API_KEY = 'sb_publishable_...'
$env:NEXORA_RUNTIME_PASSWORD = Read-Host 'Contraseña de app_runtime' -MaskInput
try {
    .\gradlew.bat -p backend runSaas
} finally {
    Remove-Item Env:NEXORA_RUNTIME_PASSWORD -ErrorAction SilentlyContinue
}
```

Comprueba que [el estado de Ktor](http://127.0.0.1:8080/health/ready) indica que la base está disponible. Si vas a usar MFA para la administración global, consulta la [configuración de plataforma](../backend/README.md#panel-de-administración-de-cursos).

Para editar revisiones en el ámbito global, el operador de la base debe haber aplicado Flyway hasta V24. Configura `NEXORA_GLOBAL_ADMIN_SUB` con el UUID de Supabase Auth de la cuenta global y usa la misma URL JDBC con el rol `app_platform.ujiypafbrieenwdvonsn` en la conexión de plataforma. Pide las credenciales de los roles de servidor por el gestor de secretos del equipo. Si vas a subir PDF, configura también el [bucket privado y ClamAV](../backend/README.md#archivos-privados-y-eventos-de-chat).

## Abrir la app Android

Con el emulador arrancado, compila e instala la app apuntando al Ktor local y al mismo proyecto de Supabase. Sustituye el valor de ejemplo por la clave publicable.

```powershell
adb reverse tcp:8080 tcp:8080
.\gradlew.bat :app:installDebug "-Pnexora.apiUrl=http://127.0.0.1:8080" "-Pnexora.authUrl=https://ujiypafbrieenwdvonsn.supabase.co/auth/v1" "-Pnexora.publishableKey=sb_publishable_..."
```

Las entradas de administración aparecen en **Perfil → Administración** según los permisos que devuelve Ktor.

## Demo local con cuentas persistentes

Para pruebas aisladas de PostgreSQL y Auth, la [guía local de PostgreSQL](postgres-local.md) explica cómo preparar un entorno de integración. La antigua demo local de catálogo (`infra/local/Start-CatalogDemo.ps1`) se retiró: la app Android usa el Supabase alojado o un proyecto aislado con `-Perfil` (consulta [demo-movil.md](demo-movil.md)).
