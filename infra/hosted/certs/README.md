# Certificado CA de PostgreSQL

`supabase-ca.crt` es el certificado raíz «Supabase Root 2021 CA» del proyecto de la demo, descargado del panel. `Start-DemoKtor.ps1` lo usa para conectar Ktor con `verify-full`. Huella SHA-1: `A4:51:8A:09:33:AF:69:49:48:2C:CA:30:14:C0:07:C3:69:DF:9F:6F`, que coincide con la raíz que presenta el pooler (comprobado el 14-12-2026). Caduca el 26-04-2031.

Si cambias de proyecto o Supabase rota el certificado, sustitúyelo así:

1. En el panel de Supabase abre **Database → Settings → SSL Configuration** y pulsa **Download certificate**. El archivo se llama `prod-ca-2021.crt`.
2. Cópialo como `infra/hosted/certs/supabase-ca.crt`.
3. Comprueba que es la raíz esperada:

   ```powershell
   (New-Object Security.Cryptography.X509Certificates.X509Certificate2 'infra\hosted\certs\supabase-ca.crt').Subject
   ```

   Debe mostrar `CN=Supabase Root 2021 CA, O=Supabase Inc, ...`.

El certificado es público y se puede versionar para que cualquier compañero lo use. Descárgalo del panel en lugar de copiarlo desde la conexión TLS: esa copia no sirve para comprobar el servidor.
