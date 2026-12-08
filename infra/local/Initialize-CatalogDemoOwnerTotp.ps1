#requires -Version 7.2
param(
    [Parameter(Mandatory)][string]$Email,
    [ValidateRange(1024, 65535)][int]$AuthPort = 55421
)
$ErrorActionPreference = 'Stop'
$authUrl = "http://127.0.0.1:$AuthPort"
$binding = docker --context desktop-linux port nexora-catalog-auth 9999/tcp
if ($LASTEXITCODE -ne 0 -or $binding -ne "127.0.0.1:$AuthPort") { throw 'Inicia primero Supabase Auth de la demo con ese puerto.' }
$password = Read-Host 'Contraseña de tu cuenta local' -AsSecureString

try {
    $credentials = @{ email = $Email; password = ConvertFrom-SecureString $password -AsPlainText } | ConvertTo-Json -Compress
    $session = Invoke-RestMethod -Uri "$authUrl/token?grant_type=password" -Method Post `
        -NoProxy -MaximumRedirection 0 -ContentType 'application/json' -Body $credentials
    $headers = @{ Authorization = "Bearer $($session.access_token)" }
    $account = Invoke-RestMethod -Uri "$authUrl/user" -Headers $headers -NoProxy -MaximumRedirection 0
    if ($account.factors | Where-Object { $_.factor_type -eq 'totp' -and $_.status -eq 'verified' }) {
        Write-Host 'La cuenta ya tiene un autenticador TOTP verificado.'
        return
    }
    $factor = Invoke-RestMethod -Uri "$authUrl/factors" -Method Post -Headers $headers `
        -NoProxy -MaximumRedirection 0 -ContentType 'application/json' -Body '{"factor_type":"totp","friendly_name":"Nexora local"}'
    Write-Host 'Añade la siguiente clave en tu autenticador como cuenta TOTP (código temporal).'
    Write-Host $factor.totp.secret
    $challenge = Invoke-RestMethod -Uri "$authUrl/factors/$($factor.id)/challenge" -Method Post -Headers $headers `
        -NoProxy -MaximumRedirection 0 -ContentType 'application/json' -Body '{}'
    $code = Read-Host 'Código de seis dígitos del autenticador'
    if ($code -notmatch '^\d{6}$') { throw 'Código inválido.' }
    $verification = @{ challenge_id = $challenge.id; code = $code } | ConvertTo-Json -Compress
    Invoke-RestMethod -Uri "$authUrl/factors/$($factor.id)/verify" -Method Post -Headers $headers `
        -NoProxy -MaximumRedirection 0 -ContentType 'application/json' -Body $verification | Out-Null
    Write-Host 'Autenticador verificado. Puedes iniciar sesión en el panel.'
} catch {
    throw 'No se pudo inscribir el autenticador. Comprueba el puerto de Auth, las credenciales y el código.'
} finally {
    $password.Dispose()
}
