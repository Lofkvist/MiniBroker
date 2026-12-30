-- People who log in. A CUSTOMER owns accounts; an OPERATOR manages instruments and owns none.
CREATE TABLE users (
    user_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username TEXT NOT NULL,
    -- BCrypt output: algorithm, cost, salt and hash in one string. Never the password itself.
    password_hash TEXT NOT NULL,
    role TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT users_username_unique UNIQUE (username),
    CONSTRAINT users_role_valid CHECK (role IN ('CUSTOMER', 'OPERATOR'))
);

-- The user who owns the account. EXTERNAL and BROKER accounts belong to nobody. Customer
-- accounts created before logins existed have no owner either, so the column stays nullable.
ALTER TABLE accounts
    ADD COLUMN owner_user_id BIGINT REFERENCES users (user_id),
    ADD CONSTRAINT accounts_owner_only_for_customers CHECK (account_type = 'CUSTOMER' OR owner_user_id IS NULL);

CREATE INDEX accounts_owner_user_id_idx ON accounts (owner_user_id);
