<#
.SYNOPSIS
Aplica las migraciones Flyway pendientes al Supabase de la demo con el rol app_migrator.

.DESCRIPTION
Lee el proyecto, el Session pooler y el certificado del perfil (demo.psd1). Ejecuta migrate, validate e info.
La contraseña nunca se muestra, no se guarda en disco y se borra del entorno al terminar.

Sin -NewPassword pide la contraseña actual de app_migrator.
Con -NewPassword genera una contraseña aleatoria y la copia al portapapeles. Tú la asignas en el
SQL Editor con ALTER ROLE y la guardas en tu gestor de contraseñas. Al pulsar Enter, el script vacía
el portapapeles y migra con ella.

.EXAMPLE
.\infra\hosted\Update-DemoSchema.ps1 -NewPassword
#>
param(
    # Genera una contraseña nueva para app_migrator (cambia la del proyecto para todo el equipo).
    [switch] $NewPassword,
    # Perfil de configuración: demo (Supabase compartido) o demo-aislado.
    [ValidatePattern('^[a-z0-9-]+$')] [string] $Perfil = 'demo'
)

. (Join-Path $PSScriptRoot 'DemoCommon.ps1')
$root = Get-NexoraRoot
$config = Get-DemoConfig $Perfil
$caPath = (Resolve-Path -LiteralPath (Join-Path $root $config.CaCertificate)).Path
$java = Resolve-DemoJava
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = Split-Path (Split-Path $java) }

if ($NewPassword) {
    $bytes = New-Object byte[] 24
    [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $password = [Convert]::ToBase64String($bytes) -replace '[+/=]', ''
    Set-Clipboard -Value $password
    Write-Host ''
    Write-Host 'Nueva contraseña de app_migrator copiada al portapapeles (no se muestra).' -ForegroundColor Green
    Write-Host "1. Abre el SQL Editor del proyecto $($config.ProjectRef) y ejecuta, pegando con Ctrl+V:"
    Write-Host "   ALTER ROLE app_migrator WITH PASSWORD '<Ctrl+V>';" -ForegroundColor Cyan
    Write-Host '2. Pégala también en tu gestor de contraseñas como "Nexora · app_migrator".'
    Write-Host '3. Borra la consulta del editor y de su historial.'
    Read-Host 'Pulsa Enter cuando el SQL Editor responda Success' | Out-Null
    Set-Clipboard -Value ' '
    Write-Host 'Portapapeles vaciado. Si usas el historial de Windows (Win+V), borra esa entrada.' -ForegroundColor Yellow
} else {
    $password = Read-DemoSecret 'Contraseña de app_migrator'
}
if (-not $password) { throw 'La contraseña está vacía.' }

$ca = [Uri]::EscapeDataString($caPath)
$env:FLYWAY_MODE = 'hosted'
$env:FLYWAY_URL = "jdbc:postgresql://$($config.PoolerHost):$($config.PoolerPort)/postgres?sslrootcert=$ca"
$env:FLYWAY_SSL_MODE = 'verify-full'
$env:FLYWAY_USER = "app_migrator.$($config.ProjectRef)"
$env:FLYWAY_PASSWORD = $password
Remove-Variable password
$gradle = Join-Path $root 'gradlew.bat'
$backend = Join-Path $root 'backend'
try {
    foreach ($command in 'migrate', 'validate', 'info') {
        Write-Host "Flyway $command..." -ForegroundColor Cyan
        & $gradle -p $backend migrate "--args=$command" --console=plain
        if ($LASTEXITCODE -ne 0) { throw "Falló Flyway $command. Si es 'password authentication failed', repite con -NewPassword." }
    }
    Write-Host 'Migraciones aplicadas y validadas. Reinicia Ktor con Start-DemoKtor.ps1.' -ForegroundColor Green
} finally {
    Remove-Item Env:FLYWAY_PASSWORD, Env:FLYWAY_USER, Env:FLYWAY_URL, Env:FLYWAY_MODE, Env:FLYWAY_SSL_MODE -ErrorAction SilentlyContinue
}
