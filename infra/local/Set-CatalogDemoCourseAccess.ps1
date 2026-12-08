#requires -Version 7.2
param(
    [Parameter(Mandatory)][string]$Email,
    [Parameter(Mandatory)][ValidateSet('company_admin', 'trainer')][string]$Role,
    [guid]$CompanyId = 'f0000000-0000-4000-8000-000000000003',
    [ValidateLength(1, 120)][string]$DisplayName = 'Equipo de formación'
)
$ErrorActionPreference = 'Stop'

@'
BEGIN;
SELECT id FROM auth.users WHERE lower(email) = lower(:'account_email') AND email_confirmed_at IS NOT NULL
\gset account_

SELECT id FROM nexora.companies WHERE id = :'company_id' AND status = 'active'
\gset tenant_

INSERT INTO nexora.profiles (id, display_name) VALUES (:'account_id', :'display_name')
ON CONFLICT (id) DO NOTHING;

INSERT INTO nexora.company_memberships (company_id, user_id, role, status)
VALUES (:'tenant_id', :'account_id', :'member_role', 'active')
ON CONFLICT (company_id, user_id) DO NOTHING;

SELECT role FROM nexora.company_memberships WHERE company_id = :'tenant_id' AND user_id = :'account_id'
    AND role = :'member_role' AND status = 'active'
\gset granted_
COMMIT;
\echo Acceso activo con rol :granted_role
'@ | docker --context desktop-linux exec -i nexora-catalog-db psql -Xq -v ON_ERROR_STOP=1 -U supabase_admin -d postgres `
    -v "account_email=$Email" -v "company_id=$CompanyId" -v "member_role=$Role" -v "display_name=$DisplayName"

if ($LASTEXITCODE -ne 0) {
    throw 'Comprueba que la cuenta local esté confirmada, la empresa esté activa y la cuenta no tenga otro rol previo.'
}
