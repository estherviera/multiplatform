# Perfil del proyecto Supabase alojado y AISLADO que solo se usa para enseñar «Crear cuenta».
# Ese proyecto tiene la confirmación de correo desactivada; el compartido (demo.psd1) no se toca.
# Solo valores públicos. Rellena ProjectRef, PoolerHost y PublishableKey con los del proyecto
# aislado, aquí o en demo-aislado.local.psd1 (ignorado por Git).
# Uso: Start-DemoKtor.ps1 -Perfil demo-aislado y Start-DemoAndroid.ps1 -Perfil demo-aislado.
# Antes de cambiar de perfil, cierra la sesión en la app mientras sigue en el proyecto anterior.
@{
    ProjectRef = 'REEMPLAZAR'
    PoolerHost = 'aws-0-eu-west-1.pooler.supabase.com'
    PoolerPort = 5432
    PublishableKey = ''
    CaCertificate = 'infra/hosted/certs/supabase-ca.crt'
    # Vacío: sin ámbito global en el proyecto aislado.
    GlobalAdminSub = ''
    DbMaxPoolSize = 3
    DbMinIdle = 1
    ApiPort = 8080
    StorageBucket = 'nexora-private'
    MediaScannerPort = 3310
}
