#requires -Version 7.2
<#
.SYNOPSIS
    Arranca la base local ya aprovisionada y ejecuta TODAS las pruebas del backend, incluidas las de integración.

.DESCRIPTION
    Requisitos, una sola vez por equipo (ver docs/postgres-local.md):
      1. Docker Desktop con contenedores Linux.
      2. El primer arranque de Supabase local y ./infra/local/Initialize-LocalRoles.ps1.
    Después basta con ejecutar este script desde la raíz del repositorio. Reutiliza los contenedores
    supabase_db_nexora_prephase y supabase_auth_nexora_prephase, aplica las migraciones pendientes (V1 a V15)
    como app_migrator y lanza las pruebas. Las contraseñas se leen de los archivos DPAPI de tu cuenta de
    Windows y solo viven en variables de entorno de este proceso.
#>
[CmdletBinding()]
param(
    # Si se indica, ejecuta solo esas clases de prueba, p. ej. -Tests com.nexora.backend.MultitenantRlsIntegrationTest
    [string[]]$Tests = @()
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$context = 'desktop-linux'
$containers = 'supabase_db_nexora_prephase', 'supabase_auth_nexora_prephase'
$repository = Resolve-Path (Join-Path $PSScriptRoot '..\..')

if (!(Get-Command docker -ErrorAction SilentlyContinue)) {
    throw 'Docker no está instalado. Instala Docker Desktop (contenedores Linux) y sigue docs/postgres-local.md.'
}
$endpoint = docker context inspect $context --format '{{.Endpoints.docker.Host}}'
if ($endpoint -ne 'npipe:////./pipe/dockerDesktopLinuxEngine') {
    throw 'Se requiere el motor Linux local de Docker Desktop. Ábrelo y espera a que diga "Engine running".'
}

foreach ($name in $containers) {
    $state = docker --context $context inspect $name --format '{{.State.Status}}' 2>$null
    if ($LASTEXITCODE -or !$state) {
        throw "No existe el contenedor $name. Haz primero el arranque inicial de docs/postgres-local.md."
    }
    if ($state -ne 'running') { docker --context $context start $name | Out-Null }
}

# Espera a que Auth y la base respondan antes de lanzar Gradle.
$deadline = (Get-Date).AddSeconds(90)
do {
    $healthy = $false
    try { $healthy = (Invoke-WebRequest http://127.0.0.1:55421/health -TimeoutSec 3).StatusCode -eq 200 } catch { }
    if (!$healthy) { Start-Sleep -Seconds 2 }
} until ($healthy -or (Get-Date) -gt $deadline)
if (!$healthy) { throw 'Supabase Auth no responde en 127.0.0.1:55421.' }
docker --context $context exec supabase_db_nexora_prephase pg_isready -U supabase_admin -d postgres | Out-Null

$privateDir = Join-Path $env:LOCALAPPDATA 'Nexora'
$rolesFile = Join-Path $privateDir 'prephase-roles.dpapi'
$platformFile = Join-Path $privateDir 'prephase-platform.dpapi'
if (!(Test-Path -LiteralPath $rolesFile) -or !(Test-Path -LiteralPath $platformFile)) {
    throw 'Faltan las credenciales locales. Ejecuta ./infra/local/Initialize-LocalRoles.ps1 una vez.'
}
$ciphertexts = @(Get-Content -LiteralPath $rolesFile)
if ($ciphertexts.Count -ne 2) { throw 'Archivo DPAPI de roles inválido.' }
$platformCiphertext = (Get-Content -LiteralPath $platformFile -Raw).Trim()

if (!$env:JAVA_HOME) {
    $studioJbr = 'C:\Program Files\Android\Android Studio\jbr'
    if (Test-Path -LiteralPath $studioJbr) { $env:JAVA_HOME = $studioJbr }
}

$names = 'NEXORA_RUNTIME_PASSWORD', 'FLYWAY_PASSWORD', 'NEXORA_MIGRATION_PASSWORD', 'NEXORA_PLATFORM_PASSWORD',
    'FLYWAY_URL', 'FLYWAY_USER'
$previous = @{}
foreach ($name in $names) { $previous[$name] = [Environment]::GetEnvironmentVariable($name) }
try {
    $env:NEXORA_RUNTIME_PASSWORD = ConvertFrom-SecureString (ConvertTo-SecureString $ciphertexts[0]) -AsPlainText
    $env:FLYWAY_PASSWORD = ConvertFrom-SecureString (ConvertTo-SecureString $ciphertexts[1]) -AsPlainText
    $env:NEXORA_MIGRATION_PASSWORD = $env:FLYWAY_PASSWORD
    $env:NEXORA_PLATFORM_PASSWORD = ConvertFrom-SecureString (ConvertTo-SecureString $platformCiphertext) -AsPlainText
    $env:FLYWAY_URL = 'jdbc:postgresql://127.0.0.1:55422/postgres'
    $env:FLYWAY_USER = 'app_migrator'

    Push-Location $repository
    try {
        & .\gradlew.bat -p backend migrate --args="migrate"
        & .\gradlew.bat -p backend migrate --args="validate"
        $arguments = @('-p', 'backend', 'test', '--rerun-tasks',
            '-Dnexora.test.localPostgres=true', '-Dnexora.test.localAuth=true', '-Dnexora.test.localCourses=true')
        foreach ($test in $Tests) { $arguments += @('--tests', $test) }
        & .\gradlew.bat @arguments
    } finally {
        Pop-Location
    }
} finally {
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $previous[$name]) }
}
