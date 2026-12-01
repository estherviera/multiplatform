-- Ejecutar como administrador del proyecto alojado, antes de Flyway. No contiene contraseñas.
BEGIN;

DO $$
BEGIN
    IF current_setting('server_version_num')::integer < 160000 THEN
        RAISE EXCEPTION 'Se requiere PostgreSQL 16 o posterior';
    END IF;
    IF NOT has_schema_privilege(current_user, 'auth', 'USAGE') OR
       NOT has_column_privilege(current_user, 'auth.users', 'id', 'REFERENCES') THEN
        RAISE EXCEPTION 'El administrador debe poder referenciar auth.users(id)';
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname IN ('app_runtime', 'app_migrator', 'app_platform')) OR
       EXISTS (SELECT FROM pg_namespace WHERE nspname IN ('nexora', 'nexora_platform')) THEN
        RAISE EXCEPTION 'Ya existe un rol o esquema de Nexora. Revisar la instalación existente';
    END IF;
END $$;

CREATE ROLE app_runtime LOGIN NOINHERIT;
CREATE ROLE app_migrator LOGIN NOINHERIT;
CREATE ROLE app_platform LOGIN NOINHERIT;

-- El administrador conserva su permiso propio sobre Auth y ejerce la propiedad de Nexora
-- por pertenencia a app_migrator. Los roles del servicio no heredan del administrador.
GRANT app_migrator TO CURRENT_USER WITH INHERIT TRUE, SET TRUE;

CREATE SCHEMA nexora AUTHORIZATION app_migrator;
CREATE SCHEMA nexora_platform AUTHORIZATION app_migrator;

SET LOCAL ROLE app_migrator;
REVOKE ALL ON SCHEMA nexora, nexora_platform FROM PUBLIC;
GRANT USAGE ON SCHEMA nexora TO app_runtime;
GRANT USAGE ON SCHEMA nexora_platform TO app_platform;
ALTER DEFAULT PRIVILEGES REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC;
RESET ROLE;

COMMIT;
