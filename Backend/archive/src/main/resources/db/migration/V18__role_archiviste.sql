-- Le rôle EDITOR (éditeur) devient ARCHIVISTE. La ligne existante est renommée sur place : son identifiant ne change
-- pas, donc les rattachements des utilisateurs (user_role) sont conservés. Les anciennes entrées du journal d'audit
-- gardent la valeur EDITOR (journal chaîné et protégé : jamais modifié).
ALTER TABLE roles DROP CONSTRAINT IF EXISTS roles_name_check;
UPDATE roles SET name = 'ARCHIVISTE' WHERE name = 'EDITOR';
ALTER TABLE roles ADD CONSTRAINT roles_name_check
    CHECK (((name)::text = ANY ((ARRAY['ADMIN'::character varying, 'ADMIN_UO'::character varying, 'USER'::character varying, 'ARCHIVISTE'::character varying])::text[])));
