# Arrancar y probar Nexora

Esta guía abre el catálogo de Nexora en el navegador de Windows y permite probar su diseño en modo móvil. Usa **PowerShell 7**, **Node.js 24**, el JDK del proyecto y dos terminales de Android Studio. Los comandos de Ktor se ejecutan desde la raíz de `multiplatform-git`.

## Demo local con cuentas persistentes

Para probar el registro en la misma base que el catálogo, abre **PowerShell 7** desde la raíz y ejecuta este comando con Docker Desktop en marcha.

```powershell
.\infra\local\Start-CatalogDemo.ps1
```

El comando arranca PostgreSQL, Supabase Auth y Ktor. El catálogo conserva los cursos de ejemplo y Auth guarda las cuentas en el volumen Docker `nexora-catalog-data`. Puedes volver a ejecutar el comando tras reiniciar Docker. En el entorno local el correo se confirma automáticamente y conviene usar un correo de prueba. Puedes parar los contenedores con `docker --context desktop-linux stop nexora-catalog-auth nexora-catalog-db`.

Abre [Nexora](http://localhost:8083/), pulsa **Registrarse**, introduce un correo y una contraseña de al menos ocho caracteres y comprueba que aparezca tu correo en la parte superior. Cierra sesión y usa **Iniciar sesión** para comprobar la misma cuenta. La sesión actual se mantiene en memoria mientras está abierta la app. La cuenta se conserva en PostgreSQL.

Para usar cuentas del equipo, define en `frontend/mobile/.env.local` la URL HTTPS de Supabase Auth con el sufijo `/auth/v1` y la clave **publicable** del proyecto. Reinicia Expo después de cambiarlo.

```dotenv
EXPO_PUBLIC_AUTH_URL=https://tu-proyecto.supabase.co/auth/v1
EXPO_PUBLIC_SUPABASE_PUBLISHABLE_KEY=sb_publishable_...
```

Las cuentas creadas en local y las del proyecto compartido pertenecen a cada entorno. La configuración de Auth del proyecto compartido decide si hay que confirmar el correo. [Registro con Supabase Auth](https://supabase.com/docs/guides/auth/passwords)

## 1. Arranca Ktor

### Con el Supabase compartido

Usa la contraseña de **`app_runtime`** del gestor del equipo y el certificado raíz que descargaste de Supabase. Si tu certificado está en otra carpeta, cambia la ruta de `$certificado`.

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
$env:NEXORA_CORS_ALLOWED_ORIGINS = 'http://localhost:8083,http://127.0.0.1:8083'
$env:NEXORA_RUNTIME_PASSWORD = Read-Host 'Contraseña de app_runtime' -MaskInput
try {
    .\gradlew.bat -p backend runSaas
} finally {
    Remove-Item Env:NEXORA_RUNTIME_PASSWORD -ErrorAction SilentlyContinue
}
```

La instalación del esquema compartido se gestiona con la [guía de migraciones alojadas](postgres-hosted.md).

### Con el curso de ejemplo en PostgreSQL local

Para reproducir la prueba de **Introducción a Nexora** sin depender de datos compartidos, prepara y arranca PostgreSQL y Auth según la [guía local](postgres-local.md). Aplica las migraciones locales siguiendo el [README del backend](../backend/README.md).

En PowerShell 7, con el contenedor local `supabase_db_nexora_prephase` en marcha, ejecuta la semilla. Crea una academia y dos cursos de demostración. Puedes repetirla sin duplicar los cursos.

```powershell
Get-Content -Raw -Encoding UTF8 .\infra\local\seed-catalog-demo.sql |
    docker --context desktop-linux exec -i supabase_db_nexora_prephase psql -X -v ON_ERROR_STOP=1 -U supabase_admin -d postgres
```

Arranca Ktor con la credencial local creada por `Initialize-LocalRoles.ps1`.

```powershell
$roles = @(Get-Content (Join-Path $env:LOCALAPPDATA 'Nexora\prephase-roles.dpapi'))
$env:NEXORA_ENV = 'local'
$env:NEXORA_HOST = '127.0.0.1'
$env:NEXORA_PORT = '8080'
$env:NEXORA_DB_ENABLED = 'true'
$env:NEXORA_RUNTIME_JDBC_URL = 'jdbc:postgresql://127.0.0.1:55422/postgres'
$env:NEXORA_RUNTIME_USER = 'app_runtime'
$env:NEXORA_RUNTIME_SSL_MODE = 'disable'
$env:NEXORA_CORS_ALLOWED_ORIGINS = 'http://localhost:8083,http://127.0.0.1:8083'
$env:NEXORA_RUNTIME_PASSWORD = ConvertFrom-SecureString (ConvertTo-SecureString $roles[0]) -AsPlainText
try {
    .\gradlew.bat -p backend runSaas
} finally {
    Remove-Item Env:NEXORA_RUNTIME_PASSWORD -ErrorAction SilentlyContinue
}
```

Deja Ktor en marcha. Abre [el estado de Ktor](http://127.0.0.1:8080/health/ready) y comprueba que indique `database: ok`. En [la API del catálogo](http://127.0.0.1:8080/api/v1/catalog/courses) puedes comprobar los datos antes de abrir la aplicación.

## 2. Abre el frontend

En otra terminal, desde la raíz del proyecto:

```powershell
cd frontend\mobile
npm.cmd ci
npm.cmd run web
```

Abre [Nexora](http://localhost:8083/). Con la semilla local debe aparecer **Introducción a Nexora**, de **Academia de prueba**, por **12,50 €**. También aparecerá **Java desde cero**, que puedes abrir para leer su primera lección de muestra. Usa **Tecnología** y **Programación** para probar los filtros. La búsqueda por curso o academia filtra la página de resultados que estás viendo.

## 3. Prueba la vista móvil

En Chrome o Edge, pulsa **F12** y después **Ctrl + Mayús + M**. Selecciona **Responsive** y cambia el ancho. La cuadrícula pasa de tres columnas a dos y después a una. También puedes abrir la app nativa con `npm.cmd run android -- --localhost` desde la carpeta móvil.

## Si el catálogo no carga

- Si **la página** no abre, comprueba que Expo sigue en marcha en el puerto `8083`.
- Si ves **«No se pudo cargar el catálogo»**, abre el estado de Ktor. Si el navegador bloquea la petición por CORS, comprueba la variable de orígenes y reinicia Ktor.
- Si ves **«Aún no hay cursos»**, la API respondió con una lista vacía. Usa la semilla del entorno local para tener un curso visible.

Para terminar, pulsa **Ctrl+C** en cada terminal. Para más opciones, consulta el [README del frontend](../frontend/mobile/README.md).
