-- Inside the role's database: it owns its tables (so Flyway works), except audit_log (#131), which
-- stays the superuser's with its append-only trigger; the role may only add to it and read it.
-- Returns only what is missing, in order.
SELECT stmt FROM (
  SELECT 1, format('GRANT USAGE, CREATE ON SCHEMA public TO %I', :'role')
   WHERE NOT has_schema_privilege(:'role', 'public', 'CREATE')
  UNION ALL
  SELECT 2, format('ALTER TABLE public.%I OWNER TO %I', c.relname, :'role')
    FROM pg_class c
   WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r', 'p', 'v', 'm')
     AND c.relname <> 'audit_log' AND pg_get_userbyid(c.relowner) = :'su'
  UNION ALL
  SELECT 3, format('ALTER SEQUENCE public.%I OWNER TO %I', c.relname, :'role')
    FROM pg_class c
   WHERE c.relnamespace = 'public'::regnamespace AND c.relkind = 'S' AND pg_get_userbyid(c.relowner) = :'su'
     AND NOT EXISTS (SELECT FROM pg_depend d WHERE d.objid = c.oid AND d.deptype IN ('a', 'i'))
  UNION ALL
  SELECT 4, format('ALTER ROUTINE %s OWNER TO %I', p.oid::regprocedure, :'role')
    FROM pg_proc p
   WHERE p.pronamespace = 'public'::regnamespace AND p.proname <> 'audit_log_append_only'
     AND pg_get_userbyid(p.proowner) = :'su'
  UNION ALL
  -- A new database's audit_log is made by the service's own migration: take it back.
  SELECT 5, format('ALTER TABLE public.audit_log OWNER TO %I', :'su')
    FROM pg_class c
   WHERE c.oid = to_regclass('public.audit_log') AND pg_get_userbyid(c.relowner) <> :'su'
  UNION ALL
  SELECT 6, format('ALTER FUNCTION public.audit_log_append_only() OWNER TO %I', :'su')
    FROM pg_proc p
   WHERE p.oid = to_regprocedure('public.audit_log_append_only()') AND pg_get_userbyid(p.proowner) <> :'su'
  UNION ALL
  -- The role may add and read, nothing else. Granted also when audit_log is taken back just above:
  -- the role's own rights leave with the ownership.
  SELECT 7, format('GRANT SELECT, INSERT ON public.audit_log TO %I', :'role')
    FROM pg_class c
   WHERE c.oid = to_regclass('public.audit_log')
     AND (pg_get_userbyid(c.relowner) <> :'su'
          OR NOT has_table_privilege(:'role', c.oid, 'INSERT')
          OR NOT has_table_privilege(:'role', c.oid, 'SELECT'))
  UNION ALL
  SELECT 8, format('GRANT USAGE ON SEQUENCE %s TO %I', pg_get_serial_sequence('public.audit_log', 'id'), :'role')
    FROM pg_class c
   WHERE c.oid = to_regclass('public.audit_log')
     AND (pg_get_userbyid(c.relowner) <> :'su'
          OR NOT has_sequence_privilege(:'role', pg_get_serial_sequence('public.audit_log', 'id'), 'USAGE'))
) AS s(ord, stmt) ORDER BY ord;
