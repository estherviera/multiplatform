# Configuración compartible de la demo de Nexora con Supabase alojado.
# Solo contiene valores públicos o identificadores. Las contraseñas de los roles
# PostgreSQL, la clave secreta de Auth y la de Storage se piden de forma
# interactiva al arrancar Ktor y nunca se guardan aquí.
# Para ajustes de un único equipo, copia este archivo como demo.local.psd1
# (ignorado por Git) y deja en él solo las claves que cambien.
@{
    # Referencia del proyecto Supabase compartido. Confírmala con el equipo antes de la demo.
    ProjectRef = 'ujiypafbrieenwdvonsn'

    # Connect → Session pooler del proyecto. El usuario se forma como <rol>.<ProjectRef>.
    PoolerHost = 'aws-0-eu-west-1.pooler.supabase.com'
    PoolerPort = 5432

    # Clave publicable (sb_publishable_...). Es pública: puede compartirse y versionarse.
    # Si está vacía, los scripts la piden al arrancar.
    PublishableKey = 'sb_publishable_8ZkyCE5vHjZw6gM4A7x7hA_79fl703D'

    # Certificado raíz de PostgreSQL de Supabase (Database → Settings → SSL Configuration).
    # Ruta relativa a la raíz del repositorio. Es un certificado público de CA.
    CaCertificate = 'infra/hosted/certs/supabase-ca.crt'

    # UUID de Supabase Auth del administrador global (Authentication → Users). Es un
    # identificador, no un secreto. Vacío = ámbito global desactivado.
    GlobalAdminSub = 'ee18f90e-80f9-4c6e-b081-93f49a1de208'

    # Tamaño del pool de cada conexión: el Session pooler admite pocas conexiones por proyecto.
    DbMaxPoolSize = 3
    DbMinIdle = 1

    # Puertos locales del ordenador del presentador.
    ApiPort = 8080

    # Bucket privado para PDF (solo si arrancas con -WithStorage).
    StorageBucket = 'nexora-private'
    MediaScannerPort = 3310
}
