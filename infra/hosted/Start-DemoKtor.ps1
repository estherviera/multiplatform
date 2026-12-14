<#
.SYNOPSIS
Arranca Ktor en este ordenador conectado por TLS al Supabase alojado de la demo.

.DESCRIPTION
Lee la configuración compartible de demo.psd1 (y demo.local.psd1 si existe), comprueba
el certificado, el pooler y Supabase Auth, compila Ktor y lo arranca en 127.0.0.1.
Las credenciales se piden de forma oculta y solo se entregan al proceso de Ktor:
no se guardan en disco, no se muestran y no quedan en la sesión de PowerShell.

.EXAMPLE
.\infra\hosted\Start-DemoKtor.ps1

.EXAMPLE
.\infra\hosted\Start-DemoKtor.ps1 -SkipBuild -WithStorage
#>
[CmdletBinding()]
param(
    # Perfil de configuración: demo (Supabase compartido) o demo-aislado (registro de la demo).
    [ValidatePattern('^[a-z0-9-]+$')] [string] $Perfil = 'demo',
    # Omite la compilación si ya ejecutaste installDist con esta revisión.
    [switch] $SkipBuild,
    # Arranca sin app_platform aunque haya GlobalAdminSub: desactiva el ámbito «Toda la plataforma».
    [switch] $WithoutPlatform,
    # Habilita PDF: pide la clave secreta de Storage y exige ClamAV escuchando en 127.0.0.1.
    [switch] $WithStorage
)

. (Join-Path $PSScriptRoot 'DemoCommon.ps1')
$root = Get-NexoraRoot
$config = Get-DemoConfig $Perfil

Write-Host "Perfil $($config.Profile) · proyecto Supabase: $($config.ProjectRef)" -ForegroundColor Cyan

# 1. Certificado raíz de PostgreSQL.
$caPath = [string] $config.CaCertificate
if (-not [IO.Path]::IsPathRooted($caPath)) { $caPath = Join-Path $root $caPath }
if (-not (Test-Path -LiteralPath $caPath)) {
    throw "Falta el certificado CA en $caPath. Descárgalo en Database → Settings → SSL Configuration y guárdalo ahí (es público)."
}
$caPath = (Resolve-Path -LiteralPath $caPath).Path
$certificate = New-Object Security.Cryptography.X509Certificates.X509Certificate2 -ArgumentList $caPath
Write-Host "Certificado CA: $($certificate.Subject) (caduca $($certificate.NotAfter.ToString('yyyy-MM-dd')))"
if ($certificate.Subject -notmatch 'CN=Supabase Root 2021 CA' -or $certificate.Subject -ne $certificate.Issuer) {
    throw 'El archivo no es el certificado raíz «Supabase Root 2021 CA» que presenta el pooler. Descárgalo de nuevo desde el panel.'
}

# 2. Red hasta el pooler y Supabase Auth.
$tcp = New-Object Net.Sockets.TcpClient
try {
    if (-not $tcp.ConnectAsync($config.PoolerHost, [int] $config.PoolerPort).Wait(8000)) { throw 'tiempo de espera agotado' }
} catch {
    throw "No se alcanza $($config.PoolerHost):$($config.PoolerPort). Revisa la red o el cortafuegos. $($_.Exception.Message)"
} finally { $tcp.Dispose() }
Write-Host "Pooler accesible: $($config.PoolerHost):$($config.PoolerPort)"

$publishableKey = Get-DemoPublishableKey $config
$authSettings = Test-DemoAuth $config $publishableKey
# Nexora no usa correos: sin autoconfirmación, las cuentas creadas desde la app quedan pendientes.
if (-not ($authSettings.PSObject.Properties.Name -contains 'mailer_autoconfirm' -and $authSettings.mailer_autoconfirm)) {
    Write-Warning 'Este proyecto exige confirmar el correo. Nexora no envía correos: las cuentas creadas en la app no podrán entrar hasta que un Owner desactive «Confirm email» en Authentication → Sign In / Providers. Las cuentas de Initialize-DemoAccounts.ps1 ya se crean confirmadas.'
}

$apiPort = [int] $config.ApiPort
Test-DemoPortFree $apiPort

# 3. Compilación sin secretos en el entorno de Gradle.
$java = Resolve-DemoJava
if (-not $SkipBuild) {
    if (-not $env:JAVA_HOME) { $env:JAVA_HOME = Split-Path (Split-Path $java) }
    & (Join-Path $root 'gradlew.bat') -p (Join-Path $root 'backend') installDist --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Falló la compilación de Ktor (installDist).' }
}
$lib = Join-Path $root 'backend\build\install\nexora-backend\lib'
if (-not (Test-Path -LiteralPath $lib)) { throw 'Falta la compilación de Ktor. Ejecuta el script sin -SkipBuild.' }

# 4. Configuración no secreta de Ktor.
$jdbc = "jdbc:postgresql://$($config.PoolerHost):$($config.PoolerPort)/postgres?sslrootcert=$([Uri]::EscapeDataString($caPath))"
$settings = [ordered] @{
    NEXORA_ENV                  = 'local'
    NEXORA_HOST                 = '127.0.0.1'
    NEXORA_PORT                 = "$apiPort"
    NEXORA_DB_ENABLED           = 'true'
    NEXORA_DB_MAX_POOL_SIZE     = "$($config.DbMaxPoolSize)"
    NEXORA_DB_MIN_IDLE          = "$($config.DbMinIdle)"
    NEXORA_RUNTIME_JDBC_URL     = $jdbc
    NEXORA_RUNTIME_SSL_MODE     = 'verify-full'
    NEXORA_RUNTIME_USER         = "app_runtime.$($config.ProjectRef)"
    NEXORA_AUTH_ISSUER          = $config.AuthUrl
    NEXORA_AUTH_JWKS_URL        = "$($config.AuthUrl)/.well-known/jwks.json"
    NEXORA_AUTH_ALLOWED_ALGS    = 'ES256'
    NEXORA_AUTH_API_KEY         = $publishableKey
}

$globalAdmin = [string] $config.GlobalAdminSub
if ($globalAdmin -and -not $WithoutPlatform) {
    if ($globalAdmin -notmatch '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$') {
        throw 'GlobalAdminSub debe ser el UUID en minúsculas del usuario de Supabase Auth.'
    }
    $settings.NEXORA_GLOBAL_ADMIN_SUB = $globalAdmin
    $settings.NEXORA_PLATFORM_JDBC_URL = $jdbc
    $settings.NEXORA_PLATFORM_SSL_MODE = 'verify-full'
    $settings.NEXORA_PLATFORM_USER = "app_platform.$($config.ProjectRef)"
} else {
    Write-Warning 'Ámbito global desactivado (GlobalAdminSub vacío o -WithoutPlatform).'
}
if ($WithStorage) {
    $scanner = New-Object Net.Sockets.TcpClient
    try {
        $scanner.Connect('127.0.0.1', [int] $config.MediaScannerPort)
        $stream = $scanner.GetStream()
        $stream.ReadTimeout = 5000
        $ping = [Text.Encoding]::ASCII.GetBytes("zPING`0")
        $stream.Write($ping, 0, $ping.Length)
        $buffer = New-Object byte[] 5
        $read = $stream.Read($buffer, 0, 5)
        if ([Text.Encoding]::ASCII.GetString($buffer, 0, $read) -ne "PONG`0") { throw 'respuesta inesperada' }
    } catch {
        throw "ClamAV no responde en 127.0.0.1:$($config.MediaScannerPort). Arranca el contenedor nexora-clamav y espera a que cargue las firmas."
    } finally { $scanner.Dispose() }
    $settings.NEXORA_STORAGE_URL = "https://$($config.ProjectRef).supabase.co"
    $settings.NEXORA_STORAGE_BUCKET = $config.StorageBucket
    $settings.NEXORA_MEDIA_SCANNER_PORT = "$($config.MediaScannerPort)"
}

# 5. Secretos: se leen ocultos y solo viajan al proceso hijo.
Write-Host ''
Write-Host 'Introduce las credenciales del gestor de secretos del equipo. No se mostrarán ni se guardarán.' -ForegroundColor Yellow
$settings.NEXORA_RUNTIME_PASSWORD = Read-DemoSecret "Contraseña de app_runtime.$($config.ProjectRef)"
if ($settings.Contains('NEXORA_PLATFORM_USER')) {
    $settings.NEXORA_PLATFORM_PASSWORD = Read-DemoSecret "Contraseña de app_platform.$($config.ProjectRef)"
}
if ($WithStorage) {
    $storageKey = Read-DemoSecret 'Clave secreta de Storage (sb_secret_...)'
    if ($storageKey -notmatch '^sb_secret_') { throw 'La clave de Storage debe empezar por sb_secret_.' }
    # Comprueba (y crea si falta) el bucket privado. Nunca acepta un bucket público.
    $bucketUrl = "https://$($config.ProjectRef).supabase.co/storage/v1/bucket"
    $storageHeaders = @{ apikey = $storageKey }
    try {
        $bucket = Invoke-RestMethod -Uri "$bucketUrl/$($config.StorageBucket)" -Headers $storageHeaders -TimeoutSec 15
    } catch {
        $body = @{ id = $config.StorageBucket; name = $config.StorageBucket; public = $false } | ConvertTo-Json -Compress
        try {
            Invoke-RestMethod -Uri $bucketUrl -Method Post -Headers $storageHeaders -ContentType 'application/json' -Body $body -TimeoutSec 15 | Out-Null
            $bucket = Invoke-RestMethod -Uri "$bucketUrl/$($config.StorageBucket)" -Headers $storageHeaders -TimeoutSec 15
        } catch { throw "No se pudo verificar ni crear el bucket privado $($config.StorageBucket): $($_.Exception.Message)" }
    }
    if ($bucket.public -ne $false) { throw "El bucket $($config.StorageBucket) es público. Hazlo privado antes de la demo." }
    Write-Host "Bucket privado $($config.StorageBucket) verificado."
    $settings.NEXORA_STORAGE_SERVICE_KEY = $storageKey
    $storageKey = $null
}
foreach ($name in @($settings.Keys)) {
    if (($name -like '*PASSWORD' -or $name -like '*_KEY') -and $name -ne 'NEXORA_AUTH_API_KEY') {
        if (-not $settings[$name]) { throw "Falta el valor de $name." }
    }
}

# 6. Arranque de Ktor en un proceso hijo con su propio entorno.
$start = New-Object Diagnostics.ProcessStartInfo
$start.FileName = $java
$start.Arguments = "-cp `"$lib\*`" com.nexora.backend.bootstrap.SaasMainKt"
$start.WorkingDirectory = $root
$start.UseShellExecute = $false
foreach ($name in @($start.EnvironmentVariables.Keys)) {
    if ($name -match '^(NEXORA_|FLYWAY_|SUPABASE_|PG[A-Z_]+$)') { $start.EnvironmentVariables.Remove($name) }
}
foreach ($name in $settings.Keys) { $start.EnvironmentVariables[$name] = [string] $settings[$name] }
$settings.Clear()

$ktor = [Diagnostics.Process]::Start($start)
$start.EnvironmentVariables.Clear()
try {
    $ready = "http://127.0.0.1:$apiPort/health/ready"
    $report = $null
    for ($attempt = 0; $attempt -lt 60 -and -not $ktor.HasExited; $attempt++) {
        Start-Sleep -Seconds 1
        try { $report = Invoke-RestMethod -Uri $ready -TimeoutSec 3; break } catch { }
    }
    if ($report) {
        Write-Host ''
        Write-Host "Ktor listo en http://127.0.0.1:$apiPort → Supabase $($config.ProjectRef)" -ForegroundColor Green
        $report | ConvertTo-Json -Depth 5 | Write-Host
        Write-Host 'Emulador Android: http://10.0.2.2:8080 (o 127.0.0.1:8080 con adb reverse). Ctrl+C para detener.'
    } elseif (-not $ktor.HasExited) {
        Write-Warning "Ktor sigue arrancando pero $ready no está listo. Revisa los mensajes anteriores."
    }
    $ktor.WaitForExit()
    if ($ktor.ExitCode -ne 0) { Write-Warning "Ktor terminó con código $($ktor.ExitCode)." }
} finally {
    if (-not $ktor.HasExited) { $ktor.Kill(); $ktor.WaitForExit(5000) | Out-Null }
}
