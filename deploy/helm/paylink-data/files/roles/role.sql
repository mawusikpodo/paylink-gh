-- The role, and CONNECT on its database for it alone. Returns only what is missing, in order.
SELECT stmt FROM (
  SELECT 1, format('CREATE ROLE %I LOGIN', :'role')
   WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = :'role')
  UNION ALL
  SELECT 2, format('REVOKE ALL ON DATABASE %I FROM PUBLIC', d.datname)
    FROM pg_database d
   WHERE d.datname IN (:'db', 'postgres') AND has_database_privilege('public', d.datname, 'CONNECT')
  UNION ALL
  SELECT 3, format('GRANT CONNECT, TEMPORARY ON DATABASE %I TO %I', :'db', :'role')
   WHERE CASE WHEN EXISTS (SELECT FROM pg_roles WHERE rolname = :'role')
              THEN NOT has_database_privilege(:'role', :'db', 'CONNECT') ELSE true END
) AS s(ord, stmt) ORDER BY ord;
