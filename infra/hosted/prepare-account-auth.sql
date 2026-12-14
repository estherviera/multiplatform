-- Run as the project database administrator, separately from Flyway.
BEGIN;
CREATE OR REPLACE VIEW nexora.auth_account_directory (id, email, confirmed) AS
SELECT id, lower(email), email_confirmed_at IS NOT NULL
FROM auth.users WHERE email IS NOT NULL AND COALESCE(is_anonymous, false) = false;
CREATE OR REPLACE VIEW nexora.auth_account_sessions (id, user_id, not_after) AS
SELECT id, user_id, not_after FROM auth.sessions;
REVOKE ALL ON nexora.auth_account_directory, nexora.auth_account_sessions FROM PUBLIC, anon, authenticated, app_runtime, app_platform;
GRANT SELECT ON nexora.auth_account_directory, nexora.auth_account_sessions TO app_migrator;
COMMIT;
