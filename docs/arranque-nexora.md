# Arrancar y probar Nexora

El catálogo, las cuentas y el progreso se guardan en Supabase. Ktor puede ejecutarse en tu ordenador y Expo se conecta a él desde el navegador o el emulador. Usa PowerShell 7, Node.js 24 y el JDK del proyecto.

Para probar una instancia compartida, pide al equipo la URL del cliente web o de la API de desarrollo y una cuenta con el rol que quieras probar. En Expo local configura `EXPO_PUBLIC_API_URL` con esa API. Para las pruebas de administración global, la cuenta debe estar configurada en Ktor y completar el TOTP.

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
$env:NEXORA_CORS_ALLOWED_ORIGINS = 'http://localhost:8083,http://127.0.0.1:8083'
$env:NEXORA_RUNTIME_PASSWORD = Read-Host 'Contraseña de app_runtime' -MaskInput
try {
    .\gradlew.bat -p backend runSaas
} finally {
    Remove-Item Env:NEXORA_RUNTIME_PASSWORD -ErrorAction SilentlyContinue
}
```

Comprueba que [el estado de Ktor](http://127.0.0.1:8080/health/ready) indica que la base está disponible. Si vas a usar MFA para la administración global, consulta la [configuración de plataforma](../backend/README.md#panel-de-administración-de-cursos).

Para editar revisiones en el ámbito global, el operador de la base debe haber aplicado Flyway hasta V24. Configura `NEXORA_GLOBAL_ADMIN_SUB` con el UUID de Supabase Auth de la cuenta global y usa la misma URL JDBC con el rol `app_platform.ujiypafbrieenwdvonsn` en la conexión de plataforma. Pide las credenciales de los roles de servidor por el gestor de secretos del equipo. Si vas a subir PDF, configura también el [bucket privado y ClamAV](../backend/README.md#archivos-privados-y-eventos-de-chat).

## Abrir Expo

Desde otra terminal, define la URL y la clave publicable del mismo proyecto de Supabase. Sustituye el valor de ejemplo por la clave publicable.

```powershell
$env:EXPO_PUBLIC_AUTH_URL = 'https://ujiypafbrieenwdvonsn.supabase.co/auth/v1'
$env:EXPO_PUBLIC_SUPABASE_PUBLISHABLE_KEY = 'sb_publishable_...'
cd frontend\mobile
npm.cmd ci
npm.cmd run web
```

Abre [Administración de cursos](http://localhost:8083/admin) para ver los cursos que puedes gestionar. Los borradores aparecen en administración y los cursos públicos publicados aparecen en el catálogo. Para abrir Nexora en el emulador, sigue la [guía de Expo para Android](../frontend/mobile/README.md#probar-en-android-studio).

## Demo local con cuentas persistentes

Para pruebas aisladas de PostgreSQL, Auth y el catálogo, inicia Docker Desktop y ejecuta `.\infra\local\Start-CatalogDemo.ps1`. Desde la terminal de Expo, configura `EXPO_PUBLIC_AUTH_URL` con `http://127.0.0.1:55421` en web o con la dirección de Auth que alcance el emulador. La demo conserva los datos en el volumen Docker `nexora-catalog-data`. La [guía local de PostgreSQL](postgres-local.md) explica cómo preparar un entorno de integración.
