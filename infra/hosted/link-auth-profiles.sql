-- Ejecutar como el administrador que preparó los roles, después de bootstrap-hosted.
BEGIN;

DO $$
BEGIN
    IF NOT pg_has_role(current_user, 'app_migrator', 'USAGE') THEN
        RAISE EXCEPTION 'Se requiere la pertenencia administrativa a app_migrator con INHERIT';
    END IF;
    IF NOT has_column_privilege(current_user, 'auth.users', 'id', 'REFERENCES') THEN
        RAISE EXCEPTION 'Se requiere REFERENCES en auth.users(id)';
    END IF;
    IF to_regclass('nexora.profiles') IS NULL OR to_regclass('nexora.flyway_schema_history') IS NULL THEN
        RAISE EXCEPTION 'Ejecuta bootstrap-hosted antes de enlazar Auth';
    END IF;
END $$;

ALTER TABLE nexora.profiles
    ADD CONSTRAINT profiles_id_fkey
    FOREIGN KEY (id) REFERENCES auth.users(id) ON DELETE RESTRICT;

COMMIT;
