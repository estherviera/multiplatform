<#
.SYNOPSIS
Prepara las cuentas ficticias de la demo en Supabase Auth: administrador global, organizador,
formador y cliente.

.DESCRIPTION
Lo ejecuta una persona con acceso de administración al proyecto Supabase (rol Owner o
Administrator de la organización, que puede ver Project Settings → API Keys → Secret keys).

- Pide la clave secreta (sb_secret_...) de forma oculta. Solo vive en este proceso.
- Reutiliza las cuentas que ya existen: nunca cambia su contraseña ni sus datos.
- Crea las que falten, ya confirmadas, con una contraseña aleatoria nueva.
- Muestra cada contraseña nueva una sola vez para entregarla por un canal privado y después
  limpia la pantalla. No escribe ninguna contraseña en disco ni en el repositorio.
- No toca la configuración de confirmación por correo del proyecto, ni los flujos de
  confirmación y recuperación existentes, ni el TOTP del administrador global.

Las membresías no se crean aquí: se preparan dentro de la app (consulta docs/demo-movil.md).

.PARAMETER Perfil
Perfil de infra/hosted: demo (Supabase compartido) o demo-aislado.

.PARAMETER SoloComprobar
Solo informa del estado de cada cuenta, sin crear nada.

.EXAMPLE
.\infra\hosted\Initialize-DemoAccounts.ps1 -SoloComprobar
.\infra\hosted\Initialize-DemoAccounts.ps1 -Dominio example.com
#>
[CmdletBinding()]
param(
    [ValidatePattern('^[a-z0-9-]+$')] [string] $Perfil = 'demo',
    [ValidatePattern('^[a-z0-9.-]+\.[a-z]{2,}$')] [string] $Dominio = 'example.com',
    [ValidatePattern('^[a-z0-9._-]+$')] [string] $Prefijo = 'nexora.demo',
    [switch] $SoloComprobar
)

. (Join-Path $PSScriptRoot 'DemoCommon.ps1')
$config = Get-DemoConfig $Perfil
$authUrl = $config.AuthUrl

$cuentas = @(
    [ordered]@{ Rol = 'Administrador global'; Clave = 'admin'; Nombre = 'Admin global (demo)' }
    [ordered]@{ Rol = 'Organizador'; Clave = 'organizador'; Nombre = 'Organizadora (demo)' }
    [ordered]@{ Rol = 'Formador'; Clave = 'formador'; Nombre = 'Formador (demo)' }
    [ordered]@{ Rol = 'Cliente'; Clave = 'cliente'; Nombre = 'Cliente (demo)' }
)
foreach ($c in $cuentas) { $c.Email = "$Prefijo.$($c.Clave)@$Dominio" }

Write-Host "Proyecto Supabase: $($config.ProjectRef) (perfil $Perfil)" -ForegroundColor Cyan
Write-Host 'Necesitas la clave secreta del proyecto (Project Settings → API Keys → Secret keys).'
Write-Host 'Si no tienes acceso, pide a un Owner o Administrator de la organización de Supabase que ejecute este script.'
$secret = Read-DemoSecret 'Clave secreta (sb_secret_...)'
if ($secret -notmatch '^sb_secret_[A-Za-z0-9_-]+$') { throw 'La clave debe ser una clave secreta de Supabase (sb_secret_...).' }
$headers = @{ apikey = $secret }

function New-DemoPassword {
    $alfabeto = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789'
    $bytes = New-Object byte[] 24
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    -join ($bytes | ForEach-Object { $alfabeto[$_ % $alfabeto.Length] })
}

function Get-AuthUsers {
    $todos = @()
    $pagina = 1
    while ($true) {
        try {
            $respuesta = Invoke-RestMethod -Uri "$authUrl/admin/users?page=$pagina&per_page=200" -Headers $headers `
                -MaximumRedirection 0 -TimeoutSec 20
        } catch {
            throw "Supabase Auth rechazó la consulta de cuentas. Comprueba que la clave secreta es de este proyecto. $($_.Exception.Message)"
        }
        $usuarios = @($respuesta.users)
        $todos += $usuarios
        if ($usuarios.Count -lt 200) { return $todos }
        $pagina++
    }
}

try {
    $existentes = Get-AuthUsers
    $nuevas = @()
    $ahora = [DateTimeOffset]::UtcNow
    foreach ($c in $cuentas) {
        $u = $existentes | Where-Object { $_.email -and $_.email.ToLowerInvariant() -eq $c.Email } | Select-Object -First 1
        if ($u) {
            $c.Id = $u.id
            $suspendida = $u.PSObject.Properties.Name -contains 'banned_until' -and $u.banned_until -and
                ([DateTimeOffset]::Parse($u.banned_until) -gt $ahora)
            $confirmada = $u.PSObject.Properties.Name -contains 'email_confirmed_at' -and $u.email_confirmed_at
            $c.Estado = if ($suspendida) { 'existe, SUSPENDIDA: reactívala desde Usuarios en la app' }
                elseif (-not $confirmada) { 'existe, SIN CONFIRMAR: confírmala en el panel de Supabase Auth' }
                else { 'existe y está activa: se reutiliza sin cambios' }
            continue
        }
        if ($SoloComprobar) { $c.Estado = 'falta'; continue }
        $password = New-DemoPassword
        $cuerpo = @{ email = $c.Email; password = $password; email_confirm = $true
            user_metadata = @{ display_name = $c.Nombre } } | ConvertTo-Json -Compress
        try {
            $creada = Invoke-RestMethod -Uri "$authUrl/admin/users" -Method Post -Headers $headers `
                -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($cuerpo)) -MaximumRedirection 0
        } catch {
            throw "No se pudo crear $($c.Email): $($_.Exception.Message)"
        } finally { $cuerpo = $null }
        $c.Id = $creada.id
        $c.Estado = 'creada'
        $nuevas += [pscustomobject]@{ Rol = $c.Rol; Correo = $c.Email; Contrasena = $password }
        $password = $null
    }
} finally {
    $secret = $null
    $headers = $null
}

Write-Host ''
$cuentas | ForEach-Object { [pscustomobject]@{ Rol = $_.Rol; Correo = $_.Email; UUID = $_.Id; Estado = $_.Estado } } |
    Format-Table -AutoSize | Out-Host

if ($nuevas.Count -gt 0) {
    Write-Host 'Contraseñas de las cuentas NUEVAS. Se muestran una sola vez: entrégalas por un canal privado.' -ForegroundColor Yellow
    Write-Host 'No las pegues en el repositorio, en issues ni en chats compartidos.' -ForegroundColor Yellow
    $nuevas | Format-Table -AutoSize | Out-Host
    [void] (Read-Host 'Pulsa Intro cuando las hayas guardado para limpiar la pantalla')
    $nuevas = $null
    Clear-Host
    Write-Host 'Pantalla limpia. Las contraseñas ya no se pueden recuperar con este script; si se pierden, cámbialas desde el panel de Supabase.'
}

$admin = $cuentas[0]
Write-Host ''
Write-Host 'Siguientes pasos:' -ForegroundColor Cyan
if ($admin.Id) {
    Write-Host "1. GlobalAdminSub = '$($admin.Id)' en infra/hosted/$Perfil.local.psd1 (o $Perfil.psd1) y reinicia Ktor."
}
Write-Host "2. La persona titular del administrador global inscribe su TOTP: .\infra\hosted\Initialize-DemoAdminTotp.ps1 -Email $($admin.Email) -Perfil $Perfil"
Write-Host '3. En la app, el administrador global da de alta la empresa con el organizador (Usuarios y empresas).'
Write-Host '4. El organizador invita al formador por su correo exacto, con el rol de formador, y le asigna un curso.'
Write-Host '5. La invitación del cliente se hace en directo durante la demo.'
