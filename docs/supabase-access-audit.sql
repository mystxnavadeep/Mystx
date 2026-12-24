-- Run in the Mystx Supabase SQL Editor. Only PostgreSQL metadata is read.
-- Review grants together with policy conditions. A grant alone does not imply row access.
-- Check that protected fields and subscription approval are controlled by the server.
-- A policy on profiles controls rows, not which columns someone can update.
WITH expected(table_name) AS (
    VALUES ('profiles'), ('subscriptions'), ('community_commands'), ('community_chat')
), clients AS (
    SELECT oid, rolname, rolbypassrls
    FROM pg_roles WHERE rolname IN ('anon', 'authenticated')
)
SELECT e.table_name, c.rolname AS client_role,
       t.oid IS NOT NULL AS table_found, t.relrowsecurity AS rls_enabled,
       c.rolbypassrls AS role_bypasses_rls,
       has_table_privilege(c.oid,t.oid,'DELETE') AS can_delete_before_rls,
       ARRAY(
           SELECT a.attname FROM pg_attribute a
           WHERE a.attrelid=t.oid AND a.attnum>0 AND NOT a.attisdropped
             AND has_column_privilege(c.oid,t.oid,a.attnum,'SELECT')
           ORDER BY a.attnum
       ) AS selectable_before_rls,
       ARRAY(
           SELECT a.attname FROM pg_attribute a
           WHERE a.attrelid=t.oid AND a.attnum>0 AND NOT a.attisdropped
             AND has_column_privilege(c.oid,t.oid,a.attnum,'INSERT')
           ORDER BY a.attnum
       ) AS insertable_before_rls,
       ARRAY(
           SELECT a.attname FROM pg_attribute a
           WHERE a.attrelid=t.oid AND a.attnum>0 AND NOT a.attisdropped
             AND has_column_privilege(c.oid,t.oid,a.attnum,'UPDATE')
           ORDER BY a.attnum
       ) AS updatable_before_rls,
       (SELECT jsonb_agg(jsonb_build_object(
           'name', p.policyname, 'roles', p.roles, 'command', p.cmd,
           'mode', p.permissive, 'using', p.qual, 'check', p.with_check
       ) ORDER BY p.policyname)
        FROM pg_policies p WHERE p.schemaname='public' AND p.tablename=e.table_name
       ) AS policies_for_all_roles
FROM expected e CROSS JOIN clients c
LEFT JOIN pg_class t ON t.oid=to_regclass(format('public.%I',e.table_name))
ORDER BY e.table_name,c.rolname;
