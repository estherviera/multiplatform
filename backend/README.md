# Backend de Nexora

La aplicación arranca Ktor con `run` o `runSaas`. El comando `runLegacyDemo` abre el servicio de demostración en Kotlin/JVM con SQLite. Requiere JDK 17 o superior. Desde la raíz del repositorio:

```powershell
.\gradlew.bat -p backend test
.\gradlew.bat -p backend runLegacyDemo
```

El servicio escucha en `http://127.0.0.1:3000`. Puedes cambiar el puerto con `PORT` y la ruta de SQLite con `DATABASE_PATH`. Por defecto, Gradle ejecuta el servicio desde `backend/` y la base se guarda en `backend/data/nexora.db`.

| Método | Ruta | Resultado |
| --- | --- | --- |
| GET | `/health` | Estado del servidor |
| GET | `/api/communities` | Comunidades guardadas |
| POST | `/api/communities` | Crea una comunidad con un cuerpo JSON como `{"name":"Nexora"}` |
| GET | `/api/communities/{id}` | Consulta una comunidad por su UUID |
| PUT | `/api/communities/{id}` | Cambia el nombre con el mismo formato JSON |
| DELETE | `/api/communities/{id}` | Elimina la comunidad y devuelve `204` |

Las rutas individuales devuelven `400` si el UUID es inválido y `404` si no existe la comunidad.

La API todavía no autentica a los usuarios y está pensada para desarrollo local.

## Arquitectura hexagonal

- `domain` contiene la entidad `Community` y sus invariantes.
- `application` define los puertos de entrada para crear y listar, el contrato de persistencia y el servicio de comunidades.
- `adapter/http` recibe solicitudes y llama a los puertos de entrada.
- `adapter/persistence` implementa el contrato del repositorio usando SQLite.
- `bootstrap/Main.kt` configura y conecta los componentes del servicio local heredado.
- `test/` contiene las pruebas unitarias y de integración.

## Base Ktor SaaS (Fase 1 · Incrementos 1A, 1B y 1C)

El backend SaaS en Ktor convive con el servicio local heredado mediante un punto de arranque separado (`bootstrap/SaasMain.kt`) y **nunca monta** las rutas de demostración `/api/communities` ni `/health`.

Para ejecutar el servidor Ktor desde la raíz del repositorio:

```powershell
.\gradlew.bat -p backend runSaas
```

Por defecto escucha en `http://127.0.0.1:8080`. Variables de entorno soportadas:

| Variable | Por defecto | Descripción |
| --- | --- | --- |
| `NEXORA_ENV` | `local` | Entorno (`local`, `test`, `staging`, `production`) |
| `NEXORA_HOST` | `127.0.0.1` | Interfaz de escucha |
| `NEXORA_PORT` | `8080` | Puerto TCP (`0..65535`) |
| `NEXORA_SERVICE_NAME` | `nexora-saas-api` | Nombre del servicio reportado en readiness |
| `NEXORA_CORS_ALLOWED_ORIGINS` | *(vacío)* | Lista separada por comas de orígenes `http(s)` permitidos (sin comodín `*`) |
| `NEXORA_READINESS_TOKEN` | *(vacío en local)* | Token operativo exigido en `X-Nexora-Readiness-Token` para `/health/ready` (obligatorio en `staging` y `production`) |
| `NEXORA_SHUTDOWN_GRACE_MS` | `1000` | Tiempo de gracia de apagado |
| `NEXORA_SHUTDOWN_TIMEOUT_MS` | `5000` | Tiempo máximo de apagado |
| `NEXORA_AUTH_ISSUER` | *(vacío en local)* | Emisor exacto esperado (`iss`), p.ej. `http://127.0.0.1:55421` en local o `https://<ref>.supabase.co/auth/v1` (obligatorio en `staging`/`production`) |
| `NEXORA_AUTH_AUDIENCE` | `authenticated` | Audiencia esperada (`aud`) |
| `NEXORA_AUTH_JWKS_URL` | *(vacío en local)* | URL exacta del documento JWKS, p.ej. `http://127.0.0.1:55421/.well-known/jwks.json` (solo `https://` fuera de loopback local/test; obligatorio en `staging`/`production`) |
| `NEXORA_AUTH_ALLOWED_ALGS` | `ES256` | Lista separada por comas de algoritmos asimétricos admitidos (`ES256`, `ES384`, `ES512`, `RS256`, `RS384`, `RS512`, `PS256`); rechaza `none` y `HS*` |
| `NEXORA_AUTH_CLOCK_SKEW_SECONDS` | `30` | Tolerancia de reloj acotada (`0..120` segundos) para `exp` y `nbf` |
| `NEXORA_AUTH_JWKS_CACHE_TTL_SECONDS` | `600` | TTL de caché JWKS (`5..3600` segundos) |
| `NEXORA_AUTH_JWKS_MIN_REFRESH_SECONDS` | `30` | Intervalo mínimo entre refrescos de JWKS ante `kid` desconocido (`0..300` segundos) |
| `NEXORA_AUTH_JWKS_TIMEOUT_MS` | `5000` | Timeout HTTP de consulta JWKS (`500..30000` ms) |
| `NEXORA_AUTH_ALLOW_ANONYMOUS` | `false` | Rechaza sesiones anónimas de Auth (`is_anonymous=true`) salvo habilitación explícita |
| `NEXORA_DB_ENABLED` | *(auto/false)* | Habilita (`true`) o deshabilita explícitamente (`false`) el pool PostgreSQL runtime. Si se omite y no hay variables `NEXORA_RUNTIME_*`, el backend arranca sin BD (compatible con 1A/1B) |
| `NEXORA_RUNTIME_JDBC_URL` | *(vacío)* | URL pgJDBC sin credenciales incrustadas, p.ej. `jdbc:postgresql://127.0.0.1:55422/postgres` |
| `NEXORA_RUNTIME_USER` | *(vacío)* | Rol de ejecución mínimo (`app_runtime`). Rechaza `postgres`, `supabase_admin`, `service_role` y `app_migrator` |
| `NEXORA_RUNTIME_PASSWORD` | *(vacío)* | Contraseña de `app_runtime` inyectada solo por entorno (nunca en URL, argumentos ni logs) |
| `NEXORA_RUNTIME_SCHEMA` | `nexora` | Esquema privado de trabajo |
| `NEXORA_RUNTIME_SSL_MODE` | `prefer` (`verify-full` en `staging`/`production`) | Modo TLS de pgJDBC; `staging`/`production` exigen `verify-ca` o `verify-full` |
| `NEXORA_DB_MAX_POOL_SIZE` | `10` | Tamaño máximo del pool HikariCP (`1..50`) |
| `NEXORA_DB_MIN_IDLE` | `2` (acotado al máximo) | Conexiones inactivas mínimas |
| `NEXORA_DB_CONNECTION_TIMEOUT_MS` | `5000` | Timeout de adquisición de conexión (`500..30000` ms) |
| `NEXORA_DB_STATEMENT_TIMEOUT_MS` | `10000` | `statement_timeout` por sesión (`500..120000` ms) |
| `NEXORA_DB_LOCK_TIMEOUT_MS` | `3000` | `lock_timeout` por sesión (`100..30000` ms) |
| `NEXORA_DB_IDLE_TX_TIMEOUT_MS` | `15000` | `idle_in_transaction_session_timeout` (`1000..120000` ms) |
| `NEXORA_DB_PREPARE_THRESHOLD` | *(por defecto del driver)* | Opcional (`0..100`); útil con valor `0` para poolers en modo transacción |
| `NEXORA_DB_IO_PARALLELISM` | `maxPoolSize` | Paralelismo acotado del dispatcher de E/S bloqueante (`1..64`) |

### Endpoints implementados (Fase 1 + Fases 2C.1, 2C.2, 2C.3 y auditoría 2D)

| Método | Ruta | Autenticación | Resultado |
| --- | --- | --- | --- |
| GET | `/health/live` | Pública | Liveness pública mínima (`200`, `{"status":"ok"}`) |
| GET | `/health/ready` | Token operativo opcional/obligatorio | Readiness operativa con `Cache-Control: no-store` (`200` listo, `503` degradado, `401` si falta, se duplica o falla `X-Nexora-Readiness-Token` cuando está configurado). Cuando PostgreSQL está habilitado, incluye `checks.database` |
| GET | `/api/v1/auth/me` | `Authorization: Bearer <jwt>` | Identidad verificada (`userId` UUID de `sub`, `issuer`, `audience`, `sessionId`, `aal`, `expiresAt`) con `Cache-Control: no-store`. Rechaza cabeceras `Authorization` duplicadas (`401`), tokens ausentes/inválidos/expirados (`401`) y falla cerrado (`503`) si el verificador no está configurado o JWKS no responde |
| GET | `/api/v1/me/profile` | `Authorization: Bearer <jwt>` | Perfil propio (`200`) o `404 profile_not_found` si todavía no existe (`Cache-Control: no-store`) |
| PUT | `/api/v1/me/profile` | `Authorization: Bearer <jwt>` | Creación idempotente o actualización de `displayName` y `avatarPath` vinculados exclusivamente al `sub` del JWT (`200`, `400`, `409`, `413` > 16 KiB, `415`, `503`) |
| GET | `/api/v1/me/companies` | `Authorization: Bearer <jwt>` | Listado paginado (`limit` 1..100, `offset` 0..10000) de empresas activas donde el usuario es miembro activo junto a su rol |
| GET | `/api/v1/companies/{companyId}` | `Authorization: Bearer <jwt>` | Detalle de empresa activa (`200`), `400` si `companyId` no es UUID o `404` uniforme si no existe, está suspendida o es ajena |
| GET | `/api/v1/companies/{companyId}/membership` | `Authorization: Bearer <jwt>` | Membresía activa propia en esa empresa (`200`) o `404` uniforme |
| GET | `/api/v1/companies/{companyId}/memberships` | `Authorization: Bearer <jwt>` | Listado paginado de membresías visibles según RLS (`company_admin` ve todas las de su empresa; `trainer`/`member` solo su propia fila activa; `404` uniforme para empresas ajenas/suspendidas o sin membresía activa) |
| POST | `/api/v1/companies/{companyId}/invitations` | `Authorization: Bearer <jwt>` (`company_admin`) | Crea invitación idempotente para un usuario elegible con perfil verificado (`201`/`200`, `403`, `404`, `409`, `413` > 16 KiB, `415`) con auditoría |
| GET | `/api/v1/companies/{companyId}/invitations` | `Authorization: Bearer <jwt>` (`company_admin`) | Listado paginado de invitaciones de la empresa |
| GET | `/api/v1/me/invitations` | `Authorization: Bearer <jwt>` | Listado paginado de invitaciones dirigidas al usuario autenticado |
| GET | `/api/v1/me/invitations/{invitationId}` | `Authorization: Bearer <jwt>` (destinatario) | Consulta de invitación propia (`200`) o `404` si es ajena |
| POST | `/api/v1/me/invitations/{invitationId}/accept` | `Authorization: Bearer <jwt>` (destinatario) | Aceptación atómica e idempotente mediante `nexora.accept_company_invitation(...)` (`200`, `404`, `409`) con auditoría |
| POST | `/api/v1/me/invitations/{invitationId}/decline` | `Authorization: Bearer <jwt>` (destinatario) | Rechazo explícito e idempotente (`200`, `404`, `409`) con auditoría |
| PATCH | `/api/v1/companies/{companyId}/memberships/{userId}/role` | `Authorization: Bearer <jwt>` (`company_admin`) | Cambio de rol auditado; bloquea dejar la empresa sin administrador activo (`409 last_active_admin_required`, `413` > 16 KiB, `415`) |
| POST | `/api/v1/companies/{companyId}/memberships/{userId}/suspend` | `Authorization: Bearer <jwt>` (`company_admin`) | Suspensión auditada; protege al último administrador activo (`409`) |
| POST | `/api/v1/companies/{companyId}/memberships/{userId}/reactivate` | `Authorization: Bearer <jwt>` (`company_admin`) | Reactivación auditada de membresía suspendida (no salta aceptación de invitaciones) |
| POST | `/api/v1/companies/{companyId}/admins/replace` | `Authorization: Bearer <jwt>` (`company_admin`) | Sustitución atómica y auditada de un administrador activo por un sucesor activo (`413` > 16 KiB, `415`) |
| POST | `/api/v1/platform/companies` | `Authorization: Bearer <jwt>` (admin global + sesión viva + MFA `aal2` reciente) | Alta atómica e idempotente (`Idempotency-Key`) de empresa + primer `company_admin` vía `app_platform` (`201`/`200`, `400`, `401`, `403`, `409`, `413` > 8 KiB, `429`, `503`) |
| GET | `/api/v1/companies/{companyId}/branding` | `Authorization: Bearer <jwt>` (miembro activo) | Consulta del branding estructurado de una empresa activa (`200`, `404` si es ajena/suspendida, `Cache-Control: no-store`) |
| PUT | `/api/v1/companies/{companyId}/branding` | `Authorization: Bearer <jwt>` (`company_admin`) | Alta/actualización de branding estructurado sin HTML/JS ni traversal (`200`, `400`, `403`, `404`, `413`, `415`) con auditoría |
| GET | `/api/v1/catalog/companies/{companyId}/branding` | Pública | Proyección pública segura del branding de una empresa activa con cursos públicos publicados (`200`, `404`) |
| GET | `/api/v1/companies/{companyId}/reports/overview` | `Authorization: Bearer <jwt>` (`company_admin`) | Resumen académico agregado de cursos y matrículas de la empresa en solo lectura (`200`, `403`, `404`) con auditoría obligatoria |
| GET | `/api/v1/companies/{companyId}/courses/{courseId}/reports/progress` | `Authorization: Bearer <jwt>` (`company_admin` o formador asignado) | Progreso y calificaciones por inscripción de un curso en solo lectura sin emails ni chats (`200`, `403`, `404`) con auditoría |
| GET | `/api/v1/companies/{companyId}/audit-events` | `Authorization: Bearer <jwt>` (`company_admin`) | Listado paginado y filtrado de `audit_events` de la empresa bajo RLS (`200`, `403`, `404`) |
| POST | `/api/v1/enrollments/{enrollmentId}/certificate` | `Authorization: Bearer <jwt>` (titular) | Emisión atómica e idempotente del certificado ligado a la revisión fijada al completar el 100 % (`201`/`200`, `404`, `409`) con auditoría |
| GET | `/api/v1/me/certificates` | `Authorization: Bearer <jwt>` | Listado paginado de certificados propios emitidos (`Cache-Control: no-store`) |
| GET | `/api/v1/me/certificates/{certificateId}` | `Authorization: Bearer <jwt>` (titular) | Detalle de certificado propio (`200`) o `404` si es ajeno |
| GET | `/api/v1/companies/{companyId}/certificates` | `Authorization: Bearer <jwt>` (`company_admin`) | Listado paginado de certificados emitidos para cursos de la empresa bajo RLS (`courseId` opcional) |
| GET | `/api/v1/me/notifications` | `Authorization: Bearer <jwt>` | Bandeja duradera de notificaciones in-app propias (`unreadOnly` opcional, `unreadCount`, paginación, `Cache-Control: no-store`) |
| POST | `/api/v1/me/notifications/{notificationId}/read` | `Authorization: Bearer <jwt>` (destinatario) | Marca una notificación propia como leída de forma idempotente (`200`, `404` si es ajena) |
| POST | `/api/v1/me/notifications/read-all` | `Authorization: Bearer <jwt>` | Marca todas las notificaciones pendientes propias como leídas (`200`) |
| GET | `/api/v1/me/notification-preferences` | `Authorization: Bearer <jwt>` | Consulta preferencias efectivas de notificaciones in-app |
| PUT | `/api/v1/me/notification-preferences` | `Authorization: Bearer <jwt>` | Actualiza preferencias de notificaciones in-app por categoría (`200`, `400`, `409`) |

Todas las respuestas incluyen la cabecera `X-Request-Id`. Los errores HTTP devuelven un sobre JSON uniforme sin trazas, contraseñas, tokens ni detalles internos:

```json
{
  "error": {
    "code": "not_found",
    "message": "Resource not found",
    "requestId": "..."
  }
}
```

La especificación OpenAPI está en [`docs/openapi/nexora-saas-v1.yaml`](../docs/openapi/nexora-saas-v1.yaml).

### Migraciones Flyway (proceso separado con `app_migrator`)

El servidor Ktor **nunca** ejecuta Flyway ni recibe credenciales `FLYWAY_*`. Las migraciones SQL viven en `backend/resources/db/migration/` (esquema `nexora`, tabla `nexora.flyway_schema_history`, con `cleanDisabled=true` y `baselineOnMigrate=false`) y se ejecutan explícitamente con la tarea `migrate`:

| Variable | Por defecto | Descripción |
| --- | --- | --- |
| `FLYWAY_URL` | *(obligatoria)* | URL pgJDBC sin contraseñas, p.ej. `jdbc:postgresql://127.0.0.1:55422/postgres` |
| `FLYWAY_USER` | *(obligatoria)* | Rol dedicado `app_migrator` (rechaza `app_runtime`, `postgres`, `supabase_admin`, `service_role`) |
| `FLYWAY_PASSWORD` | *(obligatoria)* | Contraseña de `app_migrator` inyectada en memoria desde DPAPI o gestor local |
| `FLYWAY_SCHEMA` | `nexora` | Esquema privado de migraciones (rechaza `auth`, `pg_catalog`, `information_schema`) |
| `FLYWAY_SSL_MODE` | `prefer` | Modo TLS de pgJDBC |

Ejemplo desde la raíz del repositorio en PowerShell 7.2+ reutilizando el archivo DPAPI local de cada desarrollador (`%LOCALAPPDATA%\Nexora\prephase-roles.dpapi`, generado previamente con `./infra/local/Initialize-LocalRoles.ps1`):

```powershell
$ciphertexts = @(Get-Content -LiteralPath (Join-Path $env:LOCALAPPDATA 'Nexora\prephase-roles.dpapi'))
$env:FLYWAY_URL = 'jdbc:postgresql://127.0.0.1:55422/postgres'
$env:FLYWAY_USER = 'app_migrator'
$env:FLYWAY_PASSWORD = ConvertFrom-SecureString (ConvertTo-SecureString $ciphertexts[1]) -AsPlainText
try {
    .\gradlew.bat -p backend migrate --args="migrate"
    .\gradlew.bat -p backend migrate --args="validate"
    .\gradlew.bat -p backend migrate --args="info"
} finally {
    Remove-Item Env:FLYWAY_PASSWORD -ErrorAction SilentlyContinue
}
```

### Ejecución de pruebas unitarias y de integración local

1. **Pruebas unitarias y HTTP (sin Docker ni BD):**

```powershell
.\gradlew.bat -p backend test
```

2. **Integración real con Supabase Auth local (`127.0.0.1:55421`):**

```powershell
.\gradlew.bat -p backend test "-Dnexora.test.localAuth=true"
```

3. **Integración real con PostgreSQL 17 local (`127.0.0.1:55422`, roles `app_runtime` y `app_migrator`):**

Cada miembro del equipo debe haber ejecutado previamente `./infra/local/Initialize-LocalRoles.ps1` en su propia máquina (ver [`docs/postgres-local.md`](../docs/postgres-local.md)) y tener activos `supabase_db_nexora_prephase` y `supabase_auth_nexora_prephase`. Las contraseñas se inyectan únicamente por variables de entorno en memoria (nunca por `-D` ni en archivos del repositorio):

```powershell
$ciphertexts = @(Get-Content -LiteralPath (Join-Path $env:LOCALAPPDATA 'Nexora\prephase-roles.dpapi'))
$env:NEXORA_RUNTIME_PASSWORD = ConvertFrom-SecureString (ConvertTo-SecureString $ciphertexts[0]) -AsPlainText
$env:FLYWAY_PASSWORD = ConvertFrom-SecureString (ConvertTo-SecureString $ciphertexts[1]) -AsPlainText
try {
    .\gradlew.bat -p backend test --tests com.nexora.backend.PostgresInfrastructureIntegrationTest "-Dnexora.test.localPostgres=true"
} finally {
    Remove-Item Env:NEXORA_RUNTIME_PASSWORD, Env:FLYWAY_PASSWORD -ErrorAction SilentlyContinue
}
```

**Migraciones aplicadas en el esquema `nexora`:**
- `V1__init_identity_context.sql` (Fase 1C): función `nexora.current_user_id()` (`SECURITY INVOKER`, sin tablas de negocio).
- `V2__create_multitenant_core_tables.sql` (Fase 2A): tablas iniciales multiempresa `nexora.profiles`, `nexora.companies` y `nexora.company_memberships` con FKs `ON DELETE RESTRICT`, restricciones, índices, trigger diferido de continuidad de administrador activo y RLS habilitado con denegación por defecto.
- `V3__multitenant_rls_policies_and_grants.sql` (Fase 2B): funciones auxiliares booleanas de alcance mínimo (`nexora.is_active_company_member(uuid)`, `nexora.is_active_company_admin(uuid)`), corrección `SECURITY DEFINER` del trigger `nexora.enforce_company_has_active_admin()` para funcionar bajo RLS real, privilegios mínimos por tabla/columna para `app_runtime`, políticas RLS explícitas (`USING`/`WITH CHECK`) y revocación explícita para `PUBLIC`, `anon` y `authenticated`.
- `V4__company_invitations_and_audit.sql` (Fase 2C.2): tablas `nexora.company_invitations` y `nexora.audit_events` con RLS, funciones acotadas `nexora.profile_exists(uuid)`, `nexora.record_audit_event(...)` y `nexora.accept_company_invitation(...)`, sin `INSERT`/`UPDATE`/`DELETE` directos sobre auditoría para `app_runtime`.
- `V5__harden_audit_and_invitation_guards.sql` (Fase 2C.2 · endurecimiento): revoca `EXECUTE` sobre `nexora.record_audit_event(...)` a `app_runtime` para impedir falsificación directa de auditoría, mueve la auditoría de invitaciones/membresías a triggers `SECURITY DEFINER`, añade guarda `BEFORE UPDATE` de inmutabilidad/transiciones en `company_invitations` y función atómica `nexora.replace_company_admin(...)`.
- `V6__defer_membership_audit_trigger.sql` (Fase 2C.2 · endurecimiento): convierte el trigger de auditoría de `company_memberships` en `CONSTRAINT TRIGGER ... DEFERRABLE INITIALLY DEFERRED` (`trg_z_company_memberships_audit`) para evitar deadlocks (`40P01`) con el bloqueo diferido `FOR UPDATE` del trigger de último administrador activo bajo concurrencia.
- `V7__platform_company_creation_and_idempotency.sql` (Fase 2C.3B): crea `nexora_platform.idempotency_keys` (con RLS y cero acceso directo), la función fija `nexora_platform.create_company_with_initial_admin(...)` (alta atómica e idempotente de empresa + primer `company_admin` activo + auditoría durable, respetando `trg_companies_require_active_admin`) y `nexora_platform.record_platform_audit_event(...)` (auditoría en transacción separada para denegaciones, fallos y rate limiting), concediendo `EXECUTE` exclusivamente al rol dedicado `app_platform`.
- `V8__harden_platform_functions_and_audit_controls.sql` (Fase 2C.3C): corrige el recorte de `p_correlation_id` con espacio en frontera de 64 caracteres, restringe `p_target_type` en `record_platform_audit_event` a `('platform_companies', 'company')` y acota `p_metadata` a objeto JSON `<= 4096` bytes.
- `V18__company_branding.sql` (Fase 8A): añade `nexora.company_branding` con checks de texto plano, `#RRGGBB` y rutas seguras, RLS para miembros/administradores de la empresa, auditoría automática en `audit_events`, ampliación retrocompatible de `nexora.public_course_catalog` y vista `nexora.public_company_branding`.
- `V19__company_reports_and_audit_queries.sql` (Fase 8B): añade funciones `SECURITY DEFINER` de solo lectura (`report_company_overview`, `report_company_active_learners`, `report_course_progress`, `course_exists_in_company`, `can_read_course_report`) con auditoría durable obligatoria en `audit_events` e índices para informes por empresa y curso.
- `V20__course_certificates.sql` (Fase 8C): añade `nexora.course_certificates` inmutable con FKs compuestas a `(enrollment_id, revision_id)`, políticas RLS para titular y `company_admin`, y función atómica e idempotente `nexora.issue_course_certificate(...)` con evento durable `certificate.issued`.
- `V21__notifications_and_preferences.sql` (Fase 8D): añade `nexora.notification_preferences` y `nexora.notifications` con RLS estricta por destinatario, lectura marcada únicamente mediante `mark_notification_read(...)` y `mark_all_notifications_read()`, y triggers `SECURITY DEFINER` sobre invitaciones, certificados y comentarios de comunidad que respetan el opt-out y omiten contenido privado o moderable.

### Administración global y creación segura de empresas (Fases 2C.3A y 2C.3B)

El endpoint `POST /api/v1/platform/companies` está deshabilitado por defecto si no se configura `NEXORA_GLOBAL_ADMIN_SUB` y permanece completamente separado de los roles empresariales, de `app_runtime` y de `app_migrator`:

- **Límite de confianza y modelo de amenazas**:
  - *Usuario HTTP no autorizado*: bloqueado por `PlatformRateLimiter` (agrupado por origen de red `remoteAddress`, resistente a rotación de cabeceras `Authorization`/`X-Forwarded-For`) y `DefaultGlobalAdminAuthorizer` (JWT `ES256`/JWKS, igualdad en tiempo constante con `NEXORA_GLOBAL_ADMIN_SUB`, sesión viva en Supabase Auth `GET /user`, MFA `aal2` y frescura en `amr[].timestamp`).
  - *Atacante con conexión SQL como `app_runtime`*: bloqueado por separación de roles PostgreSQL (`app_runtime` carece de `USAGE` en `nexora_platform`, de `EXECUTE` sobre las funciones de plataforma y de `INSERT` en `nexora.companies` → `42501`).
  - *Riesgo residual — compromiso directo de credenciales de `app_platform`*: PostgreSQL no puede verificar de forma independiente el JWT/MFA/sesión de Supabase Auth, por lo que un atacante que robe directamente la contraseña de `app_platform` podría invocar `create_company_with_initial_admin(...)` o `record_platform_audit_event(...)` sin pasar por Ktor. Aun así, su radio de impacto queda estrictamente acotado: no puede leer, modificar ni borrar empresas, perfiles, membresías o registros de auditoría existentes (`42501`), no puede falsificar eventos `platform.company_created`/`succeeded` vía `record_platform_audit_event` (`42501`), sigue sujeto al perfil existente y al trigger de administrador activo, y deja traza inmutable en `nexora.audit_events`. Mitigación: custodiar la contraseña en almacén aislado (`prephase-platform.dpapi` en local / gestor de secretos independiente en despliegue), acceso solo por red privada + TLS `verify-full` y rotación inmediata ante sospecha de compromiso.

| Variable | Por defecto | Descripción |
| --- | --- | --- |
| `NEXORA_GLOBAL_ADMIN_SUB` | *(deshabilitada)* | UUID canónico único del administrador global de plataforma (rechaza listas o valores malformados) |
| `NEXORA_GLOBAL_ADMIN_MFA_MAX_AGE_SECONDS` | `300` | Ventana máxima de frescura del desafío MFA (`30`–`900` s), evaluada sobre `amr[].timestamp` y nunca sobre `iat` |
| `NEXORA_GLOBAL_ADMIN_AUTH_USER_URL` | `<NEXORA_AUTH_ISSUER>/user` | Endpoint de Supabase Auth para verificar sesión viva, estado de cuenta y factores MFA verificados (HTTPS obligatorio fuera de loopback) |
| `NEXORA_GLOBAL_ADMIN_AUTH_TIMEOUT_MS` | `3000` | Timeout de conexión y petición HTTP hacia Supabase Auth (`500`–`15000` ms, `Redirect.NEVER`) |
| `NEXORA_AUTH_API_KEY` | *(opcional)* | Clave pública/anon para gateway de Supabase alojado (rechaza explícitamente cualquier clave `service_role`) |
| `NEXORA_PLATFORM_JDBC_URL` | *(deshabilitado)* | URL pgJDBC del ejecutor SQL dedicado de plataforma (sin contraseñas) |
| `NEXORA_PLATFORM_USER` | *(deshabilitado)* | Rol dedicado `app_platform` (rechaza `app_runtime`, `app_migrator`, `postgres`, `supabase_admin`, `service_role`) |
| `NEXORA_PLATFORM_PASSWORD` | *(deshabilitado)* | Contraseña exclusiva de `app_platform` (en local generada en `%LOCALAPPDATA%\Nexora\prephase-platform.dpapi`) |
| `NEXORA_PLATFORM_SCHEMA` | `nexora_platform` | Esquema privado del ejecutor de plataforma |
| `NEXORA_PLATFORM_SSL_MODE` | `prefer` (`verify-full` en staging/prod) | Modo TLS de pgJDBC para el pool de plataforma |
| `NEXORA_PLATFORM_DB_MAX_POOL_SIZE` | `2` | Tamaño máximo acotado del pool de plataforma (`1`–`5`) |
| `NEXORA_PLATFORM_RATE_LIMIT_MAX_REQUESTS` | `10` | Límite máximo de solicitudes por origen en la ventana (`1`–`1000`), con deduplicación de auditoría de violaciones |
| `NEXORA_PLATFORM_RATE_LIMIT_WINDOW_SECONDS` | `60` | Duración de la ventana deslizante de rate limiting (`1`–`3600` s) |
| `NEXORA_TRUSTED_PROXIES` | *(vacía — ninguno)* | Lista opcional de IPs literales de reverse proxies de confianza (rechaza `*`, nombres de host y `0.0.0.0`). Si está vacía o el peer TCP no está en la lista, se ignoran por completo `X-Forwarded-For` y `Forwarded`; si el peer es confiable, se toma el salto más a la derecha no confiable. |

**Verificación real en Supabase Auth local (`supabase_auth_nexora_prephase`, GoTrue v2.197.0 sobre `127.0.0.1:55421`):** el entorno local habilita MFA TOTP (`[auth.mfa.totp]` en `infra/local/supabase/config.toml` y `GOTRUE_MFA_TOTP_ENROLL_ENABLED=true` / `GOTRUE_MFA_TOTP_VERIFY_ENABLED=true` en `infra/local/Bind-LocalPorts.cjs`, conservando el enlace exclusivo a loopback). Se ha verificado de extremo a extremo contra GoTrue real y PostgreSQL 17 real: denegación de `aal1`, inscripción/desafío/verificación TOTP con autorización positiva `aal2`, alta atómica de empresa + primer `company_admin`, visibilidad inmediata bajo RLS real, idempotencia y concurrencia por `slug`/`Idempotency-Key`, rollback completo ante administrador inelegible, auditoría de éxitos/denegaciones/fallos, invariancia de `amr[totp].timestamp` al renovar, expiración MFA, revocación inmediata tras `POST /logout` y aislamiento `42501` frente a `app_runtime`.

**Pendiente de fases posteriores:** módulos educativos de Fase 3+ (cursos, catálogo público, matrículas, vídeo/Storage, chat y clientes Android/web), configuración de despliegue remoto/staging/CI y rate limiting distribuido para despliegues multirréplica.

## Matrícula gratuita y listado personal

`POST /api/v1/courses/{courseId}/enrollments` matricula al usuario autenticado en un curso público gratuito. Devuelve `201` al crear la matrícula y `200` si la cuenta ya la tiene. Si es su primera matrícula y la cuenta aún carece de perfil, crea un perfil básico en la misma transacción. Un perfil existente conserva su nombre y avatar.

`DELETE /api/v1/courses/{courseId}/enrollments` da de baja la matrícula activa de la identidad del token (`204`). Responde `404 enrollment_not_found` si no la hay y `409 paid_enrollment` si procede de una compra. La matrícula queda como `withdrawn` con su progreso y certificados como historial; el acceso al temario, la comunidad y el tutor termina, y la cuenta puede volver a matricularse con progreso nuevo. Los informes de empresa siguen contando las matrículas dadas de baja en sus listados históricos.

`GET /api/v1/me/enrollments` pagina las matrículas de la identidad del token. Solo incluye matrículas activas. Cada entrada incluye `courseTitle` cuando el curso figura en el catálogo público o, para cursos privados y no listados, cuando la cuenta tiene una matrícula activa en él (`nexora.enrolled_course_title(...)`, V32; nunca revela el título a otras cuentas). La matrícula sigue en el listado si el título no está disponible.

## Temario y progreso del alumno

`GET /api/v1/courses/{courseId}/learning` abre el temario para la cuenta matriculada y fija la revisión en el primer acceso. `POST /api/v1/courses/{courseId}/lessons/{lessonId}/complete` guarda la finalización de una lección de texto y devuelve el progreso calculado por Ktor. El servidor comprueba la matrícula, el estado del curso y los prerrequisitos. Repetir una finalización conserva el mismo avance.

La demo local publica un módulo con dos lecciones de texto para **Java desde cero** si el curso aún carece de temario.

## Archivos privados y eventos de chat

Los archivos de lecciones, publicaciones y mensajes requieren un bucket privado de Supabase Storage y ClamAV. Aplica primero las migraciones V16 y V17 al entorno que vayas a probar. Configura estas variables en el proceso de Ktor.

| Variable | Uso |
| --- | --- |
| `NEXORA_STORAGE_URL` | URL base HTTPS del proyecto de Supabase. |
| `NEXORA_STORAGE_BUCKET` | Nombre del bucket privado, `nexora-private` por defecto. |
| `NEXORA_STORAGE_SERVICE_KEY` | Credencial secreta de servidor de Supabase. Guárdala en el gestor de secretos. |
| `NEXORA_MEDIA_SCANNER_PORT` | Puerto TCP de ClamAV en `127.0.0.1`. Configura `StreamMaxLength` para admitir archivos de hasta 5 MiB y mantén actualizadas las firmas. |

Mantén el bucket privado y sin políticas de acceso directo para el cliente. ClamAV debe escuchar en loopback. Cuando un fallo de red deje incierto si Storage guardó el objeto, su reserva sigue oculta y cuenta para la cuota hasta reconciliar el objeto y la fila. [Configuración de acceso de Storage](https://supabase.com/docs/guides/storage/security/access-control) · [Protocolo de ClamAV](https://docs.clamav.net/manual/Usage/ClamdProtocol.html)

La subida recibe bytes con el tipo de contenido correspondiente. El endpoint de descarga devuelve una URL temporal que se debe tratar como credencial. Para el chat, abre SSE con la cabecera de autorización y reanuda con el último ID de evento recibido. Los contratos están en [OpenAPI](../docs/openapi/nexora-saas-v1.yaml).

Un formador activo asignado puede consultar `GET /api/v1/companies/{companyId}/courses/{courseId}/revisions/latest` para obtener los IDs de las lecciones de la revisión actual. La respuesta incluye títulos e identificadores, con `404 syllabus_not_found` si falta el temario. La app Android utiliza la lección elegida en `POST /api/v1/media/lesson/{targetId}`, con bytes PDF en el cuerpo. El lector usa los IDs de la revisión fijada a la matrícula. Los límites de Nexora son 5 MiB por archivo, hasta cinco adjuntos por destino y 50 MiB por curso. Solo se listan archivos publicados tras completar el análisis y la subida.

## Alcance de Fase 8 (notificaciones in-app, certificados, branding e informes)

La Fase 8 implementa en servidor (`V18`–`V21`), y hoy en la app Android, branding estructurado no ejecutable, informes académicos agregados de solo lectura e historial de auditoría, certificados inmutables ligados a la revisión evaluada al 100 % y bandeja duradera de notificaciones in-app con preferencias opt-out por usuario. Quedan fuera de alcance de esta fase las notificaciones push externas (FCM/APNs) y el envío de correos SMTP.

## Contratos de curso, comunidad y tutoría

El catálogo y la taxonomía devuelven 503 persistence_unavailable si no hay una conexión utilizable o PostgreSQL se está recuperando. Los errores internos inesperados siguen la respuesta general de la API.

Para recorrer el feed de comunidad, envía el valor nextCursor como parámetro cursor. Las páginas avanzan de forma estricta por fecha e ID descendentes. Los elementos nuevos situados antes del corte aparecen al refrescar el feed. El parámetro histórico before y el campo nextBefore se conservan para clientes anteriores. Una petición que combine cursor y before devuelve 400.

Al abrir tutoría, el servidor devuelve 201 si crea la conversación y 200 si la matrícula ya tiene una conversación con ese formador. Las restricciones de PostgreSQL garantizan una conversación por par. Las lecturas y escrituras mantienen las reglas RLS y de pertenencia de la tutoría.

El contrato distingue la revisión publicada de la revisión visible por el alumno. La vista del alumno incluye el ID de cada lección y omite las respuestas correctas de los ejercicios. El código de invitación se devuelve al emitir la invitación.

El job backend-integration crea PostgreSQL y GoTrue desechables con credenciales efímeras y ejecuta todas las suites opt-in. Se puede repetir desde la raíz con node infra/ci/test-postgres.mjs y Docker local. GoTrue usa el puerto 55721 en loopback. El job falla si alguna prueba resulta omitida.

Al arrancar, Ktor comprueba current_user, session_user, los atributos del rol de persistencia y la propiedad efectiva del esquema y sus relaciones. La comprobación admite el sufijo del usuario del Session pooler. Se requiere una cuenta de runtime con uso del esquema y sin privilegios de administración ni propiedad.

## Panel de administración de cursos

Aplica la migración `V22__course_administration.sql` con Flyway y reinicia Ktor. La app Android usa JWT de Supabase y consulta `GET /api/v1/me/course-administration`. El servidor calcula las acciones disponibles para cada curso; los endpoints de escritura vuelven a comprobar los permisos y el estado actual al guardar.

El inventario personal incluye `staffAccess` para distinguir la falta de una membresía de gestión activa de un inventario vacío. `platformAvailable` habilita la entrada al inventario global para la identidad configurada cuando su ejecutor está disponible. El endpoint global exige MFA reciente en cada solicitud. Archivar un curso lo retira del catálogo y conserva la lectura de las revisiones fijadas a matrículas existentes, sin nuevo progreso. La operación global queda en el registro de auditoría.

La app Android lo muestra en **Perfil → Administración**. Cada cuenta inicia sesión con sus propias credenciales de Supabase Auth. Los permisos se determinan por su UUID y sus membresías o asignaciones activas. [Cuentas de la demo](../docs/demo-movil.md#cuentas-de-la-demo)

El editor carga el contenido completo mediante `GET .../revisions/editor`. Se puede elegir una versión anterior con `?number=N` y usarla para preparar una nueva revisión. El formador asignado accede por la ruta de su empresa y el administrador global por la ruta de plataforma con MFA reciente. Este último acceso requiere V24. Las matrículas que ya tienen una versión fijada conservan esa versión.

| Rol efectivo | Cursos visibles | Acciones |
| --- | --- | --- |
| Administración global | Todas las empresas, incluidas las suspendidas | En empresas activas: editar título y clasificación de borradores y publicados, publicar temarios y publicar cursos. Desde V31 archiva cualquier curso publicado, aunque la empresa esté suspendida o no haya formador principal activo. |
| `company_admin` activo | Todos los cursos de su empresa activa | Crear borradores, editar título, clasificación y temario, adjuntar PDF y publicar o archivar los cursos de su empresa sin validación previa (V30). También gestiona el equipo docente y designa al formador principal. No queda asignado como formador ni como tutor. |
| `trainer` activo asignado | Cursos en los que está asignado | Editar el borrador y publicar revisiones del temario. El formador principal activo puede publicar o archivar el curso. Un `trainer` activo puede crear borradores en su empresa y queda asignado al crearlo. |
| `member` u otra cuenta sin permiso | Inventario de administración vacío | Acceso al catálogo y a sus matrículas según las reglas habituales. |

El ámbito global se habilita con `NEXORA_GLOBAL_ADMIN_SUB` y la conexión dedicada `NEXORA_PLATFORM_JDBC_URL`, `NEXORA_PLATFORM_USER` y `NEXORA_PLATFORM_PASSWORD`. Ktor verifica la sesión viva y un TOTP reciente en cada solicitud global. Las funciones de V22 conceden a `app_platform` solo las operaciones globales de curso definidas y registran cada escritura en `nexora.audit_events` en la misma transacción. Mantén la contraseña del rol en el servidor, con la misma custodia y límites de red indicados para la creación de empresas.

El dueño de la plataforma necesita un perfil de Nexora para publicar temarios. La cuenta titular puede crearlo mediante `PUT /api/v1/me/profile` con `displayName`. Las revisiones son inmutables y las matrículas que ya tienen una revisión fijada la conservan. [Contrato OpenAPI](../docs/openapi/nexora-saas-v1.yaml)

### Publicación desde V30

- Publicar exige que la **revisión vigente** (la de mayor número, la que fijan las matrículas nuevas) tenga al menos una lección. Si no, la ruta de empresa y la global responden `409 course_revision_required`. Una revisión anterior con contenido no basta. La comprobación se hace bajo el mismo bloqueo del curso que la publicación.
- El organizador publica y archiva sin formador principal; la restricción `published_courses_require_primary` desaparece. El formador sigue necesitando ser principal activo (`409 active_primary_trainer_required`). La publicación global mantiene, por ahora, el requisito de formador principal activo.
- Un curso publicado sin formador principal no tiene tutor por defecto: `POST .../tutor/conversations` sin `tutorId` responde `409 tutor_not_available`. Si hay otros formadores asignados, el alumno puede indicar uno en `tutorId`; la app Android todavía no ofrece ese selector.
- La comunidad y la tutoría siguen limitadas a los formadores asignados: el organizador no las modera por publicar un curso.
- Compatibilidad: un cliente que publicaba antes de guardar el temario recibe ahora `409`; debe guardar primero una revisión.

### Moderación global desde V31

- `nexora_platform.change_admin_course` deja de exigir empresa activa y formador principal activo para **archivar**. El inventario global marca `actions.archive = true` en todo curso publicado, también de empresas suspendidas, para retirar cursos problemáticos desde la app Android (modo Toda la plataforma).
- Renombrar y clasificar se permiten también sobre cursos publicados (`409 course_archived` si ya está archivado). En una empresa suspendida, cualquier operación distinta de archivar responde `404 course_not_found`.
- Publicar sigue exigiendo empresa activa, borrador, temario utilizable y formador principal activo. El borrado definitivo no está implementado.
- Requiere Ktor con la credencial `app_platform` (sin `-WithoutPlatform`) y el administrador global con MFA `aal2`.

## Administración de usuarios y cuentas

Aplica Flyway hasta **V25** en la base de pruebas. Ejecuta [prepare-account-auth.sql](../infra/hosted/prepare-account-auth.sql) como administrador de esa base después de instalar Auth. Crea dos vistas privadas con identificador, correo, estado de confirmación y vigencia de sesión. Concede lectura a `app_migrator`. `app_runtime` y `app_platform` conservan sus permisos de tabla y solo ejecutan las funciones acotadas de V25. La API de gestión de usuarios necesita estas vistas. Instala V25 antes de reiniciar Ktor, también si solo vas a usar las pantallas anteriores.

| Variable en el servidor | Uso |
| --- | --- |
| `NEXORA_AUTH_API_KEY` | Clave publicable del mismo proyecto para las solicitudes normales de Auth. |
| `NEXORA_GLOBAL_ADMIN_SUB` | UUID de la única identidad con autorización global, con TOTP verificado. Configura también la conexión `app_platform`. |

El directorio global y cada operación global exigen MFA reciente y una sesión vigente. Un administrador de empresa ve únicamente su empresa y los correos de sus membresías o invitaciones. Los cambios de rol y estado de membresía mantienen las reglas anteriores. Para desactivar globalmente a una persona que administra una empresa, primero transfiere su responsabilidad y retira su rol activo. Ktor bloquea la cuenta en todo Nexora desde la siguiente petición con ese token. Reactivar la cuenta conserva las membresías, las matrículas, el progreso y el estado de cada sesión que aún siga vigente. La suspensión se aplica a Nexora. La identidad sigue alojada en Supabase Auth.

**Sin correos (fase 5 de la migración a Android).** Ktor ya no envía correos de Auth. Se retiraron `POST /api/v1/auth/recovery`, `POST /api/v1/platform/users/{id}/recovery`, la invitación por correo `POST .../user-administration/invitations` y su acción `resend`, junto con `NEXORA_AUTH_ADMIN_KEY` y `NEXORA_ACCOUNT_CALLBACK_URL`. Esas rutas responden ahora `404`. Las invitaciones a empresas se crean con `POST /api/v1/companies/{id}/invitations` y `inviteeUserId`: el organizador obtiene el UUID con la búsqueda exacta de candidatos por correo. Repetir la invitación devuelve la existente y solo esa cuenta puede aceptarla. `POST .../user-administration/invitations/{id}/revoke` sigue disponible. V25 no cambia; sus eventos históricos de envío de correo se conservan.

Tras cambiar la contraseña, la app solicita a Supabase el cierre global de sesiones. Ktor comprueba la sesión en PostgreSQL y rechaza desde la siguiente petición los JWT de sesiones que Auth eliminó. [Sesiones de Supabase](https://supabase.com/docs/guides/auth/sessions)

Para que una cuenta creada en la app pueda entrar, el proyecto debe tener desactivado **Confirm email**. Las cuentas de la demo se crean ya confirmadas con `infra/hosted/Initialize-DemoAccounts.ps1`.

Para verificar contra PostgreSQL y Auth aislados, ejecuta `node infra/ci/test-postgres.mjs`. Para el recorrido de cuentas (registro como cliente sin empresa, invitación por UUID idempotente que solo acepta su destinatario, revocación, membresías, cambio de contraseña, MFA y acciones globales), ejecuta `node infra/ci/test-postgres.mjs --account-smoke`. Usa una instancia Ktor en el puerto 18080. Ambos comandos destruyen sus contenedores y crean sus propias credenciales.

## Catálogo importado desde Android

La migración V23 añade una descripción opcional a `GET /api/v1/catalog/courses`. Las fichas anteriores sin descripción conservan su respuesta. `importAndroidCatalog` importa los seis cursos como borradores privados con UUID estables, temario inicial y una asignación de formador por curso. La simulación valida la configuración sin escribir. Consulta el [procedimiento alojado](../docs/postgres-hosted.md#importar-el-catálogo-del-prototipo-android) para preparar las empresas, las cuentas, el despliegue y la verificación.

## Empresas: ficha, muro, vídeos, recursos, favoritos e invitación dentro de la app

Migraciones **V26–V29**. Antes de aplicarlas en el proyecto alojado, comprueba que `nexora.flyway_schema_history` registra **V25** con éxito y que [prepare-account-auth.sql](../infra/hosted/prepare-account-auth.sql) ya creó `nexora.auth_account_directory`; V29 depende de esa vista. Después aplica Flyway con `app_migrator` y reinicia Ktor.

| Migración | Contenido |
| --- | --- |
| `V26__company_profile_directory_and_favorites.sql` | `category` (texto plano ≤60) e `icon` (un emoji) en `company_branding`; vista pública `public_company_directory`; tabla `course_favorites` con RLS. |
| `V27__company_feed.sql` | `company_feed_items`, `company_feed_reactions`, `company_feed_reports` con RLS por membresía; retirada y resolución auditadas; aviso `company_feed_comment`. |
| `V28__company_videos_and_resources.sql` | `company_videos` (uploading → scanning → published/failed, `upload_key` única por empresa) y `company_resources` (pdf, image, link); cuota de proyecto y auditoría. |
| `V29__company_invitation_candidates.sql` | `company_invitation_candidate`: búsqueda exacta por correo para `company_admin`, auditada sin guardar el correo. |
| `V32__enrolled_course_title.sql` | `enrolled_course_title(course)`: título de un curso privado o no listado solo para quien tiene matrícula activa; lo usa `GET /me/enrollments`. |
| `V33__enrollment_withdrawal.sql` | Baja voluntaria: `enrollments.status` admite `withdrawn` con `withdrawn_at`; `withdraw_enrollment(course)` solo sobre la matrícula activa propia y no pagada; `consume_course_invitation` permite volver a canjear el mismo código tras una baja (consume otro uso). |

Endpoints nuevos (detalle en [OpenAPI](../docs/openapi/nexora-saas-v1.yaml)):

- `GET /api/v1/catalog/companies` (público): directorio con branding, `category`, `icon`, miembros activos y cursos publicados. Solo aparecen empresas activas con algún curso público publicado. `PUT /companies/{id}/branding` acepta `category` e `icon`. El catálogo de cursos los incluye en `companyBranding`.
- Muro de empresa: `GET|POST /api/v1/companies/{id}/feed/posts` (cursor `nextCursor`), `GET /companies/{id}/feed/reports`, `GET|DELETE /api/v1/feed/items/{id}`, `POST /feed/items/{id}/comments`, `PUT|DELETE /feed/items/{id}/reactions/{kind}`, `POST /feed/items/{id}/reports`, `POST /feed/reports/{id}/resolve`. Leen y escriben los miembros activos. `company_admin` retira contenido ajeno y resuelve reportes. Para quien no es miembro, la empresa no existe (404).
- Vídeos: `GET|POST /api/v1/companies/{id}/videos`, `GET .../videos/{videoId}/playback`, `DELETE .../videos/{videoId}`, `GET /companies/{id}/storage-usage`. Suben `company_admin` y `trainer` activos; la reproducción solo se firma para miembros activos.
- Recursos: `GET|POST /api/v1/companies/{id}/resources`, `POST .../resources/files`, `PATCH|DELETE .../resources/{resourceId}`, `POST .../resources/{resourceId}/open`. Los miembros activos los leen; `company_admin` y `trainer` los gestionan.
- Favoritos: `GET /api/v1/me/favorites`, `PUT|DELETE /api/v1/me/favorites/{courseId}`.
- `GET /api/v1/companies/{id}/user-administration/candidates?email=`: un `company_admin` busca una cuenta por correo exacto, sin distinguir mayúsculas, y recibe `{"items":[{"id","email","displayName","member"}]}` con cero o un elemento (30 consultas por minuto, auditado). Después invita con `POST /api/v1/companies/{id}/invitations` y `inviteeUserId`. Repetir la invitación devuelve la misma; solo su destinatario puede aceptarla y al aceptarla obtiene la membresía. La invitación por correo y la recuperación de cuentas no cambian.
- `GET /health/ready` añade `checks.authProject`: la referencia de 20 caracteres del proyecto de Supabase derivada de `NEXORA_AUTH_ISSUER` (`https://<ref>.supabase.co/auth/v1`); se omite con otros emisores. Es informativa y no afecta a la readiness.

### Subida de vídeos

El cliente envía `POST /api/v1/companies/{id}/videos?uploadKey=<uuid>&title=...` con `Content-Type: video/mp4` y `Content-Length` exacto (sin él, 411). Ktor guarda el cuerpo en un temporal acotado, comprueba la firma MP4 y ClamAV y lo sube al bucket de vídeos. Responde 201 al publicar. Si la misma clave ya está publicada devuelve 200 con `X-Idempotency-Replayed: true` sin leer el cuerpo. Tras un fallo o un corte, repetir la clave reinicia el mismo registro; si otra subida con esa clave sigue viva, responde 409 `video_upload_in_progress`. No hay reanudación por rangos de bytes (TUS): un corte obliga a reenviar el archivo completo. Ktor atiende dos subidas de vídeo a la vez (503 `media_busy` en otro caso).

| Variable | Uso |
| --- | --- |
| `NEXORA_MEDIA_VIDEO_MAX_BYTES` | Tamaño máximo por vídeo. 20 000 000 por defecto; máximo 104 857 600. |
| `NEXORA_STORAGE_QUOTA_BYTES` | Cuota total de Storage que Nexora contabiliza (vídeos no fallidos, recursos y adjuntos). 1 000 000 000 por defecto, el límite del plan gratuito. |
| `NEXORA_STORAGE_VIDEO_BUCKET` | Bucket privado de vídeos, `nexora-videos` por defecto. Usa la misma URL y clave de servidor que `NEXORA_STORAGE_BUCKET`. |

Pasos del operador en el proyecto alojado:

1. Verifica V25 y `prepare-account-auth.sql` como se indica arriba y aplica V26–V29.
2. Crea en Supabase Storage el bucket **privado** `nexora-videos`, con límite de 20 MB por archivo y tipo permitido `video/mp4`, sin políticas de acceso para clientes.
3. Configura ClamAV con `StreamMaxLength` mayor o igual que `NEXORA_MEDIA_VIDEO_MAX_BYTES` (por ejemplo `25M`).
4. Los recursos de archivo (PDF, PNG o JPEG hasta 5 MiB) usan el bucket privado existente.
5. Reinicia Ktor y comprueba que `/health/ready` muestra el `authProject` esperado.

Si Storage no confirma un borrado, Ktor registra la ruta en el log y la fila ya no cuenta para la cuota; revisa esas rutas periódicamente. Sin Storage configurado, las rutas de vídeos y recursos responden 503 `media_storage_unavailable`; el muro y los favoritos solo necesitan la base de datos.
