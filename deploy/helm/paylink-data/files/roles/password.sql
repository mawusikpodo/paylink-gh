-- The role's password, from the environment (never on a command line). Stored as SCRAM.
\getenv password ROLE_PASSWORD
SELECT format('ALTER ROLE %I WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD %L',
              :'role', :'password') \gexec
