-- Runs once, when the Postgres volume is first created.
-- Each service owns its own database; services never read another service's tables.
CREATE DATABASE account_db;
CREATE DATABASE transfer_db;
CREATE DATABASE auth_db;
CREATE DATABASE onboarding_db;
CREATE DATABASE notification_db;
CREATE DATABASE momo_db;
CREATE DATABASE ghipss_db;
