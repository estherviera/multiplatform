# Funciones compartidas por los scripts Start-Demo*.ps1.
# Compatible con Windows PowerShell 5.1 y PowerShell 7.

Set-StrictMode -Version 3
$ErrorActionPreference = 'Stop'

function Get-NexoraRoot {
    (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
}

# Perfiles: demo.psd1 (Supabase compartido) o demo-aislado.psd1 (proyecto aislado del registro).
# Cada perfil admite un <perfil>.local.psd1, ignorado por Git, con ajustes de un único equipo.
function Get-DemoConfig([ValidatePattern('^[a-z0-9-]+$')] [string] $Name = 'demo') {
    $path = Join-Path $PSScriptRoot "$Name.psd1"
    if (-not (Test-Path -LiteralPath $path)) { throw "No existe el perfil de demo '$Name' ($path)." }
    $config = Import-PowerShellDataFile -LiteralPath $path
    $config.Profile = $Name
    $localPath = Join-Path $PSScriptRoot "$Name.local.psd1"
    if (Test-Path -LiteralPath $localPath) {
        $local = Import-PowerShellDataFile -LiteralPath $localPath
        foreach ($key in $local.Keys) { $config[$key] = $local[$key] }
    }
    if ($config.ProjectRef -notmatch '^[a-z0-9]{20}$') {
        throw "ProjectRef del perfil '$Name' no parece una referencia de Supabase: '$($config.ProjectRef)'. Complétalo en $Name.psd1 o $Name.local.psd1."
    }
    $config.AuthUrl = "https://$($config.ProjectRef).supabase.co/auth/v1"
    $config
}

function Read-DemoSecret([string] $Prompt) {
    $secure = Read-Host -Prompt $Prompt -AsSecureString
    $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer) }
}

function Get-DemoPublishableKey($Config) {
    $key = [string] $Config.PublishableKey
    if (-not $key) { $key = [string] $env:NEXORA_DEMO_PUBLISHABLE_KEY }
    if (-not $key) {
        Write-Host 'Pega la clave publicable (Project Settings → API Keys, empieza por sb_publishable_).'
        $key = (Read-Host 'Clave publicable').Trim()
    }
    if ($key -notmatch '^sb_publishable_[A-Za-z0-9_-]+$') {
        throw 'La clave debe ser la publicable (sb_publishable_...). Nunca uses la secreta en la app.'
    }
    $key
}

function Test-DemoAuth($Config, [string] $PublishableKey) {
    $uri = "$($Config.AuthUrl)/settings"
    try {
        $settings = Invoke-RestMethod -Uri $uri -Headers @{ apikey = $PublishableKey } -TimeoutSec 10
        Write-Host "Supabase Auth responde para el proyecto $($Config.ProjectRef)." -ForegroundColor Green
        $settings
    } catch {
        throw "Supabase Auth no responde en $uri con esa clave publicable: $($_.Exception.Message)"
    }
}

function Resolve-DemoJava {
    $candidates = @()
    if ($env:JAVA_HOME) { $candidates += (Join-Path $env:JAVA_HOME 'bin\java.exe') }
    $candidates += 'C:\Program Files\Android\Android Studio\jbr\bin\java.exe'
    $onPath = Get-Command java.exe -ErrorAction SilentlyContinue
    if ($onPath) { $candidates += $onPath.Source }
    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path -LiteralPath $candidate)) { return $candidate }
    }
    throw 'No se encontró Java 17+. Instala un JDK o Android Studio, o define JAVA_HOME.'
}

function Resolve-DemoAdb {
    foreach ($sdk in @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA 'Android\Sdk'))) {
        if ($sdk) {
            $adb = Join-Path $sdk 'platform-tools\adb.exe'
            if (Test-Path -LiteralPath $adb) { return $adb }
        }
    }
    throw 'No se encontró adb.exe. Instala Android SDK Platform-Tools desde Android Studio.'
}

function Test-DemoPortFree([int] $Port) {
    $listener = Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue
    if ($listener) {
        $owner = ($listener | Select-Object -First 1).OwningProcess
        throw "El puerto $Port ya está en uso (proceso $owner). Detén ese proceso o cambia el puerto en demo.local.psd1."
    }
}

# Referencia del proyecto de Auth que usa el Ktor en marcha (checks.authProject de /health/ready).
# Devuelve $null si Ktor no responde o no la publica.
function Get-KtorAuthProject([int] $Port) {
    try {
        $ready = Invoke-RestMethod -Uri "http://127.0.0.1:$Port/health/ready" -TimeoutSec 5
    } catch { return $null }
    $checks = $ready.PSObject.Properties['checks']
    if (-not $checks) { return '' }
    $project = $checks.Value.PSObject.Properties['authProject']
    if ($project) { [string] $project.Value } else { '' }
}
