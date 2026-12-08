#requires -Version 7.2
param(
    [ValidateRange(1024, 65535)][int]$AuthPort = 55421,
    [ValidateRange(1024, 65535)][int]$DatabasePort = 55422,
    [ValidateRange(1024, 65535)][int]$ApiPort = 8080,
    [string]$OwnerEmail
)
$ErrorActionPreference = 'Stop'
Push-Location (Resolve-Path (Join-Path $PSScriptRoot '../..'))
try {
    $db = 'nexora-catalog-db'
    $auth = 'nexora-catalog-auth'
    $network = 'nexora-catalog-local'
    $credentialFile = Join-Path $env:LOCALAPPDATA 'Nexora/catalog-roles.dpapi'
    $platformCredentialFile = Join-Path $env:LOCALAPPDATA 'Nexora/catalog-platform.dpapi'
    $authUrl = "http://127.0.0.1:$AuthPort"
    $jdbcUrl = "jdbc:postgresql://127.0.0.1:$DatabasePort/postgres"

    function DockerChecked {
        & docker --context desktop-linux @args
        if ($LASTEXITCODE -ne 0) { throw "Docker falló en $($args[0])." }
    }
    function Wait-Ready($name, $check) {
        for ($attempt = 0; $attempt -lt 45; $attempt++) {
            if (& $check) { return }
            Start-Sleep -Seconds 1
        }
        throw "$name no está listo. Comprueba los puertos $AuthPort y $DatabasePort."
    }
    function Ensure-LocalBinding($name, $internalPort, $port) {
        $binding = DockerChecked inspect --format "{{with index .HostConfig.PortBindings `"$internalPort/tcp`"}}{{(index . 0).HostIp}}:{{(index . 0).HostPort}}{{end}}" $name
        if ($binding -ne "127.0.0.1:$port") {
            throw "$name usa $binding. Vuelve a iniciar con su puerto existente."
        }
    }
    $containers = @(DockerChecked ps -a --format '{{.Names}}')
    if (($AuthPort -eq 55421 -or $DatabasePort -eq 55422) -and 'nexora-audit-db' -in @(DockerChecked ps --format '{{.Names}}')) {
        throw 'Cierra primero la demo temporal para liberar los puertos 55421 y 55422.'
    }
    if ($network -notin @(DockerChecked network ls --format '{{.Name}}')) {
        DockerChecked network create $network | Out-Null
    }
    if ($db -notin $containers) {
        $env:POSTGRES_PASSWORD = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
        DockerChecked run -d --name $db --network $network -p "127.0.0.1:${DatabasePort}:5432" --mount 'type=volume,source=nexora-catalog-data,target=/var/lib/postgresql/data' -e POSTGRES_PASSWORD public.ecr.aws/supabase/postgres:17.11.0.004 | Out-Null
    } else {
        Ensure-LocalBinding $db 5432 $DatabasePort
        DockerChecked start $db | Out-Null
    }
    Wait-Ready 'PostgreSQL' {
        docker --context desktop-linux exec $db pg_isready -h 127.0.0.1 -U supabase_admin *> $null
        $LASTEXITCODE -eq 0
    }

    if ($auth -notin $containers) {
        $authPassword = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
        "ALTER ROLE supabase_auth_admin PASSWORD '$authPassword';" |
            docker --context desktop-linux exec -i $db psql -X -v ON_ERROR_STOP=1 -U supabase_admin -d postgres | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'No se pudo preparar la credencial local de Auth.' }

        $env:GOTRUE_DB_DATABASE_URL = "postgres://supabase_auth_admin:$authPassword@DB_HOST:5432/postgres?search_path=auth".Replace('DB_HOST', $db)
        $env:GOTRUE_JWT_SECRET = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
        $env:GOTRUE_JWT_KEYS = node -e "const k=require('node:crypto').generateKeyPairSync('ec',{namedCurve:'prime256v1'}).privateKey.export({format:'jwk'});process.stdout.write(JSON.stringify([{...k,kid:'catalog-local',alg:'ES256',use:'sig',key_ops:['sign','verify']}]))"
        if ($LASTEXITCODE -ne 0) { throw 'No se pudo generar la clave de Auth.' }
        $authArgs = @(
            'run','-d','--name',$auth,'--network',$network,'-p',"127.0.0.1:${AuthPort}:9999",
            '-e','GOTRUE_DB_DATABASE_URL','-e','GOTRUE_JWT_SECRET','-e','GOTRUE_JWT_KEYS',
            '-e','GOTRUE_DB_DRIVER=postgres','-e','GOTRUE_API_HOST=0.0.0.0','-e','GOTRUE_API_PORT=9999',
            '-e',"API_EXTERNAL_URL=$authUrl",'-e',"GOTRUE_JWT_ISSUER=$authUrl",
            '-e','GOTRUE_SITE_URL=http://localhost:8083','-e','GOTRUE_JWT_AUD=authenticated',
            '-e','GOTRUE_JWT_DEFAULT_GROUP_NAME=authenticated','-e','GOTRUE_EXTERNAL_EMAIL_ENABLED=true',
            '-e','GOTRUE_MAILER_AUTOCONFIRM=true','-e','GOTRUE_MFA_TOTP_ENROLL_ENABLED=true',
            '-e','GOTRUE_MFA_TOTP_VERIFY_ENABLED=true','public.ecr.aws/supabase/gotrue:v2.197.0'
        )
        DockerChecked @authArgs | Out-Null
    } else {
        Ensure-LocalBinding $auth 9999 $AuthPort
        DockerChecked start $auth | Out-Null
    }
    Wait-Ready 'Supabase Auth' {
        curl.exe -fsS --noproxy '*' --max-time 2 "$authUrl/health" *> $null
        $LASTEXITCODE -eq 0
    }

    Get-Content -Raw -Encoding UTF8 infra/local/roles.sql |
        docker --context desktop-linux exec -i $db psql -X -v ON_ERROR_STOP=1 -U supabase_admin -d postgres | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Falló la creación de roles de Nexora.' }

    if (!(Test-Path -LiteralPath $credentialFile)) {
        $runtime = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
        $migrator = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
        "ALTER ROLE app_runtime PASSWORD '$runtime'; ALTER ROLE app_migrator PASSWORD '$migrator';" |
            docker --context desktop-linux exec -i $db psql -X -v ON_ERROR_STOP=1 -U supabase_admin -d postgres | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Falló la configuración de credenciales locales.' }
        [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($credentialFile)) | Out-Null
        @($runtime, $migrator) | ForEach-Object { ConvertFrom-SecureString (ConvertTo-SecureString $_ -AsPlainText) } |
            Set-Content -LiteralPath $credentialFile
    }

    $roles = @(Get-Content -LiteralPath $credentialFile)
    if ($roles.Count -ne 2) { throw 'El archivo local de credenciales es inválido.' }
    $env:FLYWAY_MODE = 'standard'
    $env:FLYWAY_URL = $jdbcUrl
    $env:FLYWAY_USER = 'app_migrator'
    $env:FLYWAY_SSL_MODE = 'disable'
    $env:FLYWAY_PASSWORD = ConvertFrom-SecureString (ConvertTo-SecureString $roles[1]) -AsPlainText
    try {
        .\gradlew.bat -p backend migrate --args="migrate"
        if ($LASTEXITCODE -ne 0) { throw 'Fallaron las migraciones locales.' }
    } finally {
        Remove-Item Env:FLYWAY_PASSWORD -ErrorAction SilentlyContinue
    }
    Get-Content -Raw -Encoding UTF8 infra/local/seed-catalog-demo.sql |
        docker --context desktop-linux exec -i $db psql -X -v ON_ERROR_STOP=1 -U supabase_admin -d postgres | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Falló la semilla del catálogo.' }

    if ($OwnerEmail) {
        $owner = @'
SELECT id FROM auth.users WHERE lower(email) = lower(:'account_email') AND email_confirmed_at IS NOT NULL
\gset owner_
INSERT INTO nexora.profiles (id, display_name) VALUES (:'owner_id', 'Administración de Nexora')
ON CONFLICT (id) DO NOTHING;
\echo :owner_id
'@ | docker --context desktop-linux exec -i $db psql -XAtq -v ON_ERROR_STOP=1 -v "account_email=$OwnerEmail" -U supabase_admin -d postgres
        if ($LASTEXITCODE -ne 0 -or $owner -is [array] -or $owner -notmatch '^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$') {
            throw 'Registra y confirma una única cuenta local para el correo del dueño.'
        }
        if (!(Test-Path -LiteralPath $platformCredentialFile)) {
            $platform = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
            "ALTER ROLE app_platform PASSWORD '$platform';" |
                docker --context desktop-linux exec -i $db psql -X -v ON_ERROR_STOP=1 -U supabase_admin -d postgres | Out-Null
            if ($LASTEXITCODE -ne 0) { throw 'No se pudo preparar la credencial local de plataforma.' }
            ConvertFrom-SecureString (ConvertTo-SecureString $platform -AsPlainText) | Set-Content -LiteralPath $platformCredentialFile
        }
        $env:NEXORA_GLOBAL_ADMIN_SUB = $owner
        $env:NEXORA_PLATFORM_JDBC_URL = $jdbcUrl
        $env:NEXORA_PLATFORM_USER = 'app_platform'
        $env:NEXORA_PLATFORM_SSL_MODE = 'disable'
        $env:NEXORA_PLATFORM_PASSWORD = ConvertFrom-SecureString (ConvertTo-SecureString (Get-Content -LiteralPath $platformCredentialFile)) -AsPlainText
    }

    $env:NEXORA_ENV = 'local'
    $env:NEXORA_HOST = '127.0.0.1'
    $env:NEXORA_PORT = "$ApiPort"
    $env:NEXORA_DB_ENABLED = 'true'
    $env:NEXORA_RUNTIME_JDBC_URL = $jdbcUrl
    $env:NEXORA_RUNTIME_USER = 'app_runtime'
    $env:NEXORA_RUNTIME_SSL_MODE = 'disable'
    $env:NEXORA_RUNTIME_PASSWORD = ConvertFrom-SecureString (ConvertTo-SecureString $roles[0]) -AsPlainText
    $env:NEXORA_CORS_ALLOWED_ORIGINS = 'http://localhost:8083,http://127.0.0.1:8083'
    $env:NEXORA_AUTH_ISSUER = $authUrl
    $env:NEXORA_AUTH_JWKS_URL = "$authUrl/.well-known/jwks.json"
    .\gradlew.bat -p backend runSaas
    if ($LASTEXITCODE -ne 0) { throw 'Ktor terminó con un error.' }
} finally {
    Remove-Item Env:POSTGRES_PASSWORD, Env:GOTRUE_DB_DATABASE_URL, Env:GOTRUE_JWT_SECRET, Env:GOTRUE_JWT_KEYS, Env:NEXORA_RUNTIME_PASSWORD -ErrorAction SilentlyContinue
    if ($OwnerEmail) {
        Remove-Item Env:NEXORA_GLOBAL_ADMIN_SUB, Env:NEXORA_PLATFORM_JDBC_URL, Env:NEXORA_PLATFORM_USER, Env:NEXORA_PLATFORM_SSL_MODE, Env:NEXORA_PLATFORM_PASSWORD -ErrorAction SilentlyContinue
    }
    Pop-Location
}
