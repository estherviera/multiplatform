<#
.SYNOPSIS
Inscribe un autenticador TOTP en la cuenta del administrador global del Supabase de la demo
y muestra su UUID para GlobalAdminSub.

.DESCRIPTION
Ejecútalo la persona titular de la cuenta, en una terminal privada. Pide la contraseña de
forma oculta, muestra una sola vez la clave TOTP para añadirla al autenticador y verifica la
inscripción con un código. Usa solo la clave publicable del proyecto.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $Email,
    [ValidatePattern('^[a-z0-9-]+$')] [string] $Perfil = 'demo'
)

. (Join-Path $PSScriptRoot 'DemoCommon.ps1')
$config = Get-DemoConfig $Perfil
$publishableKey = Get-DemoPublishableKey $config
$authUrl = $config.AuthUrl
$base = @{ apikey = $publishableKey }

Write-Host "Proyecto Supabase: $($config.ProjectRef)" -ForegroundColor Cyan
$credentials = @{ email = $Email; password = (Read-DemoSecret 'Contraseña de la cuenta') } | ConvertTo-Json -Compress
try {
    $session = Invoke-RestMethod -Uri "$authUrl/token?grant_type=password" -Method Post -Headers $base `
        -ContentType 'application/json' -Body $credentials -MaximumRedirection 0
} catch {
    throw 'No se pudo iniciar sesión. Comprueba el correo, la contraseña y que la cuenta esté confirmada.'
} finally { $credentials = $null }

$headers = @{ apikey = $publishableKey; Authorization = "Bearer $($session.access_token)" }
$account = Invoke-RestMethod -Uri "$authUrl/user" -Headers $headers -MaximumRedirection 0
Write-Host "UUID de la cuenta (GlobalAdminSub): $($account.id)" -ForegroundColor Green

$factors = @()
if ($account.PSObject.Properties.Name -contains 'factors' -and $account.factors) { $factors = @($account.factors) }
if ($factors | Where-Object { $_.factor_type -eq 'totp' -and $_.status -eq 'verified' }) {
    Write-Host 'La cuenta ya tiene un autenticador TOTP verificado.'
    return
}

$body = @{ factor_type = 'totp'; friendly_name = "Nexora demo $(Get-Date -Format yyyyMMddHHmm)" } | ConvertTo-Json -Compress
$factor = Invoke-RestMethod -Uri "$authUrl/factors" -Method Post -Headers $headers -ContentType 'application/json' -Body $body
Write-Host ''
Write-Host 'Añade esta clave a tu autenticador como cuenta TOTP. No la compartas ni la guardes en el repositorio:'
Write-Host $factor.totp.secret -ForegroundColor Yellow
$challenge = Invoke-RestMethod -Uri "$authUrl/factors/$($factor.id)/challenge" -Method Post -Headers $headers `
    -ContentType 'application/json' -Body '{}'
$code = Read-Host 'Código de seis dígitos del autenticador'
if ($code -notmatch '^\d{6}$') { throw 'Código inválido.' }
$verification = @{ challenge_id = $challenge.id; code = $code } | ConvertTo-Json -Compress
try {
    Invoke-RestMethod -Uri "$authUrl/factors/$($factor.id)/verify" -Method Post -Headers $headers `
        -ContentType 'application/json' -Body $verification | Out-Null
} catch {
    throw 'El código no se aceptó. Comprueba la hora del equipo y vuelve a ejecutar el script.'
}
Clear-Host
Write-Host 'Autenticador verificado.' -ForegroundColor Green
Write-Host "UUID de la cuenta (GlobalAdminSub): $($account.id)"
