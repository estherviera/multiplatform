<#
.SYNOPSIS
Compila e instala la app Android nativa (Kotlin/Compose) conectada a Ktor y al Supabase compartido.

.DESCRIPTION
Compila la variante de depuración con las propiedades públicas de demo.psd1 (URL de Auth y clave
publicable), redirige el puerto de Ktor al emulador con adb reverse, instala la app y la abre. No usa secretos: los de la base y de Auth solo los tiene Ktor.
La depuración admite HTTP solo hacia 127.0.0.1, 10.0.2.2 y localhost; una compilación de distribución exige HTTPS.

.EXAMPLE
.\infra\hosted\Start-DemoAndroid.ps1

.EXAMPLE
.\infra\hosted\Start-DemoAndroid.ps1 -SkipBuild
#>
[CmdletBinding()]
param(
    # Perfil de configuración: demo (Supabase compartido) o demo-aislado (registro de la demo).
    [ValidatePattern('^[a-z0-9-]+$')] [string] $Perfil = 'demo',
    # Reutiliza el APK ya instalado: solo prepara adb reverse y abre la app.
    [switch] $SkipBuild
)

. (Join-Path $PSScriptRoot 'DemoCommon.ps1')
$root = Get-NexoraRoot
$config = Get-DemoConfig $Perfil
$apiPort = [int] $config.ApiPort

Write-Host "Perfil $($config.Profile) · proyecto Supabase: $($config.ProjectRef)" -ForegroundColor Cyan
$publishableKey = Get-DemoPublishableKey $config
Test-DemoAuth $config $publishableKey | Out-Null

# Ktor y la app deben usar el mismo proyecto: si no, la app enviaría tokens de un proyecto al otro.
$ktorProject = Get-KtorAuthProject $apiPort
if ($null -eq $ktorProject) {
    Write-Warning "Ktor no responde en http://127.0.0.1:$apiPort/health/ready. La app mostrará el error y Reintentar hasta que lo arranques con -Perfil $($config.Profile)."
} elseif ($ktorProject -eq '') {
    Write-Warning 'Este Ktor no publica checks.authProject; no se puede comprobar que use el mismo proyecto. Reinícialo con el mismo -Perfil.'
} elseif ($ktorProject -ne $config.ProjectRef) {
    throw "Ktor usa el proyecto $ktorProject y el perfil '$($config.Profile)' es $($config.ProjectRef). Cierra sesión en la app, reinicia Ktor con -Perfil $($config.Profile) y vuelve a ejecutar este script."
} else {
    Write-Host "Ktor listo en http://127.0.0.1:$apiPort → Supabase $ktorProject." -ForegroundColor Green
}

$adb = Resolve-DemoAdb
$devices = @(& $adb devices | Select-String -Pattern '^(emulator-\d+)\s+device$')
if ($devices.Count -ne 1) {
    throw "Se necesita exactamente un emulador Android arrancado (adb devices muestra $($devices.Count)). Ábrelo desde Device Manager."
}
$serial = $devices[0].Matches[0].Groups[1].Value
& $adb -s $serial reverse "tcp:$apiPort" "tcp:$apiPort" | Out-Null
Write-Host "Emulador $serial → API http://127.0.0.1:$apiPort"

if (-not $SkipBuild) {
    # Detiene la app antes de reinstalar para que ningún proceso siga con la configuración anterior.
    & $adb -s $serial shell am force-stop com.example.nexora | Out-Null
    $java = Resolve-DemoJava
    $env:JAVA_HOME = Split-Path (Split-Path $java -Parent) -Parent
    $env:ANDROID_SERIAL = $serial
    # Un clon que nunca se abrió en Android Studio no tiene local.properties (lo ignora Git):
    # Gradle usa entonces ANDROID_HOME, que se toma del mismo SDK donde está adb.
    if (-not $env:ANDROID_HOME -and -not (Test-Path -LiteralPath (Join-Path $root 'local.properties'))) {
        $env:ANDROID_HOME = Split-Path (Split-Path $adb -Parent) -Parent
    }
    Remove-Item Env:NoDefaultCurrentDirectoryInExePath -ErrorAction SilentlyContinue
    $gradleArgs = @(
        ':app:installDebug', '--console=plain',
        "-Pnexora.apiUrl=http://127.0.0.1:$apiPort",
        "-Pnexora.authUrl=$($config.AuthUrl)",
        "-Pnexora.publishableKey=$publishableKey"
    )
    Push-Location $root
    try {
        & (Join-Path $root 'gradlew.bat') @gradleArgs
        if ($LASTEXITCODE -ne 0) { throw "La compilación de Android falló (código $LASTEXITCODE)." }
    } finally {
        Pop-Location
    }
}

# am start avisa por stderr si la app ya estaba abierta; no es un error.
$previous = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
try { & $adb -s $serial shell am start -n com.example.nexora/.MainActivity 2>&1 | Out-Null }
finally { $ErrorActionPreference = $previous }
Write-Host 'Nexora abierta en el emulador.' -ForegroundColor Green
