-- People who log in: customers (username = phone number) and admins. Passwords are BCrypt hashes
-- with Spring's {bcrypt} prefix, so the algorithm can change later without a migration.
CREATE TABLE users (
    id            uuid         PRIMARY KEY,
    username      varchar(100) NOT NULL,
    password_hash varchar(100) NOT NULL,
    enabled       boolean      NOT NULL DEFAULT true,
    created_at    timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT uk_users_username UNIQUE (username)
);

CREATE TABLE user_role (
    user_id uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    role    varchar(20) NOT NULL,
    PRIMARY KEY (user_id, role),
    CONSTRAINT ck_user_role_role CHECK (role IN ('CUSTOMER', 'ADMIN'))
);
