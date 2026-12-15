-- Application users.
--
-- Passwords are stored as encoded Argon2id PHC strings, for example:
--   $argon2id$v=19$m=19456,t=2,p=1$<salt>$<hash>
-- The application treats the password hash as an opaque value.
CREATE TABLE users (
    name VARCHAR(256) NOT NULL,
    password_hash VARCHAR(256) NOT NULL,
    is_admin BOOLEAN NOT NULL DEFAULT FALSE,
    created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (name),
    CONSTRAINT u_name_nonempty CHECK (name <> ''),
    CONSTRAINT u_hash_nonempty CHECK (password_hash <> '')
);
